/*
 * Copyright 2026 Danish Emergency Management Agency.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.niord.core.publication.series;

import jakarta.inject.Inject;

import org.niord.core.publication.series.vo.IssueReleaseVo;
import org.niord.core.service.BaseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Which issue a release makes: its own name at the cut-off, and the issue it opens after it.
 *
 * ONE RULE, two readers. The publish opens the next issue, and the issue page says beforehand whether it will and what
 * it will be called. A page that worked it out for itself knew the frequency alone: it promised a next issue
 * where a later one already stood, and it named both issues from the planned cut-off when the release was made
 * at another instant.
 */
@Service
public class IssueSuccession extends BaseService {

    @Inject
    IssueShape shape;

    /**
     * What a release at this cut-off would do. Writes nothing.
     *
     * @return the names and the next issue, or null where the issue is not open: a released issue has been named
     */
    @Transactional(readOnly = true)
    public IssueReleaseVo outlook(PublicationIssue issue, Date cutoff) {
        PublicationSeries series = issue.getSeries();
        if (series == null || issue.getStatus() != IssueStatus.OPEN) {
            return null;
        }
        PublicationIssue released = shape.asReleasedAt(issue, series, cutoff);
        IssueReleaseVo vo = new IssueReleaseVo();
        vo.setNames(namesOf(released));
        if (opensNext(issue, series, cutoff)) {
            PublicationIssue next = unshapedNext(series, cutoff);
            shape.applyAfter(next, series, released);
            vo.setOpensNext(true);
            vo.setNextNames(namesOf(next));
        }
        return vo;
    }

    /**
     * Whether releasing the issue at this cut-off opens the next one.
     *
     * A CADENCE IS THE AUTOMATION. A series that says it comes out every week and
     * is still active opens its next issue when one publishes, and that is true
     * whether its issues tile or overlap: an in-force publication comes out to a
     * schedule exactly as an interval-based one does, and the only difference is
     * what its next issue's period looks like once it exists.
     */
    boolean opensNext(PublicationIssue issue, PublicationSeries series, Date stamp) {
        boolean hasCadence = series.getCadence() != null && series.getCadence() != SeriesCadence.NONE;
        boolean active = series.getStatus() == SeriesStatus.ACTIVE;
        boolean autoCreate = series.getNextIssueCreation() == NextIssueCreation.AUTO_ON_PUBLISH;

        if (!(hasCadence && active && autoCreate)) {
            return false;
        }

        // NOTHING IS DUE WHEN SOMETHING IS ALREADY THERE, and this is not a
        // concurrency guard -- it is the ordinary outcome of recovering a missing
        // week. Publishing a recovered 2024 issue would otherwise mint a second
        // OPEN issue opening at the 2024 stamp, beside the real current one, and
        // the editor's publication panel then reports every message published
        // since as a live member of a two-year-old period.
        //
        // Both cases are "already there": a later PUBLISHED issue means the chain has
        // moved past this stamp, and an OPEN issue means the next one exists and is
        // still being worked on. A withdrawn issue is neither: its period is free
        // again, and an issue released in its place may have the earlier cut-off.
        return em.createQuery(
                        "SELECT COUNT(i) FROM PublicationIssue i WHERE i.series = :s AND i.id <> :self "
                                + "AND (i.status = :open "
                                + "OR (i.status = :published AND i.cutoffStampedAt > :stamp))", Long.class)
                .setParameter("s", series)
                .setParameter("self", issue.getId() == null ? -1 : issue.getId())
                .setParameter("open", IssueStatus.OPEN)
                .setParameter("published", IssueStatus.PUBLISHED)
                .setParameter("stamp", stamp)
                .getSingleResult() == 0;
    }

    /** The next issue of the series after a release stamped at this instant, shaped and not persisted. */
    PublicationIssue nextAfter(PublicationSeries series, Date stamp) {
        PublicationIssue next = unshapedNext(series, stamp);
        // The same shaping a hand-created issue gets, from the same helper: the
        // planned close on the series' schedule, the edition, the numbers that close
        // derives, and the per-language names. Without it the successor an admin finds every
        // week has no effective cut-off, sorts below every dated issue in its own
        // series, and the gap detector proposes a MISSING row for the very period
        // it covers.
        shape.apply(next, series, stamp);
        return next;
    }

    private static PublicationIssue unshapedNext(PublicationSeries series, Date stamp) {
        PublicationIssue next = new PublicationIssue();
        next.setSeries(series);
        next.setPublicId(java.util.UUID.randomUUID().toString());
        next.setRepoPath("publications/" + next.getPublicId());
        next.setStatus(IssueStatus.OPEN);
        // OPENS at the STAMP, not at the time that was planned: the messages
        // published between the two belong to one issue and no more. Where it
        // closes is the schedule's (CutoffSchedule), so a late release does not
        // move the ones after it.
        //
        // ONLY WHERE THE PERIODS TILE. An in-force issue says what stood at one
        // instant, so it has one bound and the create path refuses a second; its
        // successor therefore opens with no start at all, and the shaping
        // reads the instant just stamped as the anchor to measure its close from.
        if (series.getTimeRelation() != null && series.getTimeRelation().tiles()) {
            next.setIntervalFrom(stamp);
            next.setIntervalFromSource(IntervalBoundSource.STAMPED);
        } else {
            // THE SAME CHAINING, expressed on the only bound this issue has.
            //
            // A tiling successor pins itself to the stamp by writing it as the
            // lower bound, and the shaping then closes it on the schedule. An
            // in-force successor has no lower bound to write, so writing nothing
            // would leave the shaping to go looking for a neighbour to measure
            // from -- and the newest neighbour is not necessarily the issue just
            // published: a sibling that was never released carries no stamp and a
            // nominal close that can sit later than this one, and the guard above
            // lets it through because it is neither open nor stamped ahead. The
            // close is therefore computed here, from the instant just stamped, so
            // the scheduled time after the cut-off this release recorded is what the
            // successor carries rather than what a query happened to return.
            next.setIntervalTo(CutoffSchedule.nextAfter(series, stamp));
            next.setIntervalToSource(IntervalBoundSource.NOMINAL);
        }

        // One desc row per configured language, exactly as a hand-created issue
        // gets. This chain built none at all, so the issue an admin finds waiting
        // for them every week was the one issue with no name -- blank in every list
        // that shows it -- and with no per-language row for its file name either,
        // which is the failure the create path documents as surfacing at upload
        // time as "no such language".
        for (String lang : series.getLanguages()) {
            next.createDesc(lang);
        }
        return next;
    }

    private static Map<String, String> namesOf(PublicationIssue issue) {
        Map<String, String> names = new LinkedHashMap<>();
        for (PublicationIssueDesc desc : issue.getDescs()) {
            names.put(desc.getLang(), desc.getName());
        }
        return names;
    }
}
