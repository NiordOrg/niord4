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

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.junit.jupiter.api.Test;
import org.niord.core.domain.Domain;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.series.vo.IssueReleaseVo;
import org.niord.core.publication.series.criteria.IssueCriteriaVo;
import org.niord.core.publication.series.criteria.MessageSeriesCriterionVo;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.test.ITTest;
import org.niord.core.publication.TestIds;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the release dialog is told a release will do is what the release does.
 *
 * Each case asks for the outlook at a cut-off, publishes the issue at that same cut-off, and compares the
 * two: the name in every language, whether a next issue opened, and what it is called. One case per kind of
 * publication, because the name and the next issue are derived differently in each.
 */
public class IssueSuccessionITTest extends ITTest {

    @Autowired
    IssueSuccession succession;

    @Autowired
    IssuePublishService publishService;

    @Autowired
    IssueLifecycleService lifecycle;

    @Autowired
    IssueDeleteService deletion;

    @Autowired
    PublicationIssueService issues;

    @PersistenceContext
    EntityManager em;

    // ------------------------------------------------------------------ fixtures

    private static Date at(int year, int month, int day, int hour) {
        return Date.from(LocalDateTime.of(year, month, day, hour, 0)
                .atZone(ZoneId.of("Europe/Copenhagen")).toInstant());
    }

    private PublicationSeries series(ContentMode mode, SeriesCadence cadence, TimeRelation relation,
                                     NumberingScheme numbering, String pattern) {
        PublicationCategory c = new PublicationCategory();
        c.setCategoryId(TestIds.category());
        c.setPriority(100);
        em.persist(c);
        Domain d = new Domain();
        d.setDomainId(TestIds.domain());
        d.setName("Test domain");
        d.setTimeZone("Europe/Copenhagen");
        em.persist(d);

        PublicationSeries s = new PublicationSeries();
        s.setSeriesId(TestIds.series());
        s.setStatus(SeriesStatus.ACTIVE);
        s.setDomain(d);
        s.setContentMode(mode);
        s.setCadence(cadence);
        s.setTimeRelation(relation);
        s.setReleaseMode(ReleaseMode.MANUAL_GATE);
        s.setNextIssueCreation(NextIssueCreation.AUTO_ON_PUBLISH);
        s.setMessagePublication(MessagePublication.NONE);
        s.setNumberingScheme(numbering);
        s.setCategory(c);
        if (mode == ContentMode.GENERATED_FROM_QUERY && relation != TimeRelation.COMPILED_FROM_SOURCE) {
            s.setReportId("some-report");
            s.setAliveAtCutoff(relation == TimeRelation.IN_FORCE_AT_CUTOFF);
            IssueCriteriaVo doc = new IssueCriteriaVo();
            MessageSeriesCriterionVo node = new MessageSeriesCriterionVo();
            node.setValues(new ArrayList<>(List.of("dma-nm")));
            doc.getCriteria().add(node);
            s.setCriteria(doc);
        }
        for (String lang : List.of("da", "en")) {
            s.getLanguages().add(lang);
            PublicationSeriesDesc desc = s.createDesc(lang);
            desc.setName("Series " + lang);
            desc.setNameSuggestionPattern(pattern == null ? null : pattern + " " + lang);
            desc.setFileNamePattern("doc-" + lang + "-${year}-${week-2-digits}.pdf");
        }
        em.persist(s);
        return s;
    }

    /** An open issue as the system makes it: shaped, numbered and named from its planned close. */
    private PublicationIssue open(PublicationSeries s, Date from, Date to) {
        PublicationIssue i = lifecycle.create(s, from, from == null ? null : IntervalBoundSource.STAMPED,
                to, to == null ? null : IntervalBoundSource.NOMINAL, null);
        for (PublicationIssueDesc d : i.getDescs()) {
            if (s.getContentMode() == ContentMode.UPLOADED_FILE) {
                d.setFileName(d.getLang() + ".pdf");
                d.setFilePath(i.getRepoPath() + "/" + d.getLang() + ".pdf");
                d.setFileSource(FileSource.UPLOADED);
                d.setFileSourceSticky(true);
            } else if (s.getContentMode() == ContentMode.EXTERNAL_LINK) {
                d.setLink("https://example.org/" + d.getLang());
            }
        }
        em.flush();
        return i;
    }

    private PublicationIssue released(PublicationSeries s, Date from, Date stamp, IssueStatus status, String edition) {
        PublicationIssue i = new PublicationIssue();
        i.setSeries(s);
        i.setPublicId(UUID.randomUUID().toString());
        i.setRepoPath("publications/" + i.getPublicId());
        i.setStatus(status);
        i.setIntervalFrom(from);
        i.setIntervalTo(stamp);
        i.setCutoffStampedAt(stamp);
        i.setPublishedAt(stamp);
        i.setPublicFrom(stamp);
        i.setEdition(edition);
        for (String lang : s.getLanguages()) {
            i.createDesc(lang).setName("Earlier " + lang);
        }
        em.persist(i);
        em.flush();
        return i;
    }

    private static Map<String, String> namesOf(PublicationIssue issue) {
        Map<String, String> names = new LinkedHashMap<>();
        issue.getDescs().forEach(d -> names.put(d.getLang(), d.getName()));
        return names;
    }

    /** The outlook at the cut-off, compared with what the release at that cut-off then does. */
    private IssueReleaseVo assertHolds(PublicationIssue issue, Date stamp) {
        Map<String, String> before = namesOf(issue);
        long count = em.createQuery("SELECT COUNT(i) FROM PublicationIssue i", Long.class).getSingleResult();
        IssueReleaseVo outlook = succession.outlook(issue, stamp);
        em.flush();
        assertEquals(before, namesOf(issue), "asking renamed the issue");
        assertNull(issue.getCutoffStampedAt(), "asking stamped the issue");
        assertEquals(count, em.createQuery("SELECT COUNT(i) FROM PublicationIssue i", Long.class).getSingleResult(),
                "asking made an issue");

        var result = publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, stamp));
        em.flush();
        assertEquals(namesOf(issue), outlook.getNames(), "the name the issue was released under");
        assertEquals(result.successorId() != null, outlook.isOpensNext(), "whether a next issue opened");
        assertEquals(result.successorId() == null ? Map.of()
                : namesOf(issues.findByPublicId(result.successorId())), outlook.getNextNames(), "its name");
        assertNull(succession.outlook(issue, stamp), "a released issue is not going to be released");
        return outlook;
    }

    // ------------------------------------------------------------------ the kinds

    /** A weekly released a week early is the week it goes out in, and the week it was called opens after it. */
    @Test
    @Transactional
    public void aWeeklyReleasedEarlyIsNamedForTheWeekItGoesOutIn() {
        PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.ISO_WEEK_YEAR, "Week ${week} - ${year}");
        PublicationIssue i = open(s, at(2025, 12, 23, 12), at(2026, 1, 6, 12));

        IssueReleaseVo outlook = assertHolds(i, at(2025, 12, 26, 12));
        assertEquals("Week 52 - 2025 en", outlook.getNames().get("en"));
        assertTrue(outlook.isOpensNext());
        assertEquals("Week 1 - 2026 en", outlook.getNextNames().get("en"));
    }

    /** An in-force weekly that skipped a week is named for both, read off the issue before it. */
    @Test
    @Transactional
    public void anInForceWeeklyThatSkippedAWeekIsNamedForBoth() {
        PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.IN_FORCE_AT_CUTOFF, NumberingScheme.ISO_WEEK_YEAR, "Week ${week}+${weekTo} - ${year}");
        released(s, null, at(2025, 8, 27, 12), IssueStatus.PUBLISHED, "1");
        PublicationIssue i = open(s, null, at(2025, 9, 3, 12));

        IssueReleaseVo outlook = assertHolds(i, at(2025, 9, 10, 12));
        assertEquals("Week 36+37 - 2025 en", outlook.getNames().get("en"));
        assertEquals("Week 38 - 2025 en", outlook.getNextNames().get("en"), "measured from this release");
    }

    /** A yearly compilation released before the year is over is the year it was cut off in. */
    @Test
    @Transactional
    public void aYearlyCompilationReleasedBeforeNewYearIsTheYearItClosesIn() {
        PublicationSeries source = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.ISO_WEEK_YEAR, "Week ${week}");
        PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.YEARLY,
                TimeRelation.COMPILED_FROM_SOURCE, NumberingScheme.NONE, "Accumulated ${year}");
        s.setReportId("some-report");
        s.setSourceSeries(source);
        s.setCutoffDefault(CutoffDefault.PERIOD_END);
        PublicationIssue i = open(s, at(2025, 1, 1, 0), at(2026, 1, 1, 0));
        assertEquals("Accumulated 2026 en", namesOf(i).get("en"));

        IssueReleaseVo outlook = assertHolds(i, at(2025, 12, 30, 12));
        assertEquals("Accumulated 2025 en", outlook.getNames().get("en"));
        assertEquals("Accumulated 2026 en", outlook.getNextNames().get("en"));
    }

    /** Uploads, links and references with a frequency open their next issue as any other series does. */
    @Test
    @Transactional
    public void aSeriesThatSelectsNothingOpensItsNextIssueToo() {
        for (ContentMode mode : List.of(ContentMode.UPLOADED_FILE, ContentMode.EXTERNAL_LINK, ContentMode.NONE)) {
            PublicationSeries s = series(mode, SeriesCadence.MONTHLY, null, NumberingScheme.NONE,
                    "Tables ${month} ${year}");
            PublicationIssue i = open(s, null, at(2025, 6, 1, 0));

            IssueReleaseVo outlook = assertHolds(i, at(2025, 5, 20, 12));
            assertEquals("Tables 5 2025 en", outlook.getNames().get("en"), mode + "");
            assertEquals("Tables 6 2025 en", outlook.getNextNames().get("en"), mode + "");
        }
    }

    /** A running number goes on from the issue being released, which has not been stamped when the page asks. */
    @Test
    @Transactional
    public void aRunningNumberGoesOnFromTheIssueBeingReleased() {
        PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.EDITION_SEQUENCE, "No ${edition}");
        released(s, at(2025, 8, 20, 12), at(2025, 8, 27, 12), IssueStatus.PUBLISHED, "6");
        PublicationIssue i = open(s, at(2025, 8, 27, 12), null);

        IssueReleaseVo outlook = assertHolds(i, at(2025, 9, 1, 12));
        assertEquals("No 7 en", outlook.getNames().get("en"));
        assertEquals("No 8 en", outlook.getNextNames().get("en"));
    }

    /** Without a frequency, and where the next issue is made by hand, the release opens nothing. */
    @Test
    @Transactional
    public void aSeriesWithoutAFrequencyOrMadeByHandOpensNothing() {
        PublicationSeries unscheduled = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.NONE,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.NONE, "Notice ${year}");
        assertFalse(assertHolds(open(unscheduled, at(2025, 8, 27, 12), null), at(2025, 9, 3, 12)).isOpensNext());

        PublicationSeries byHand = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.ISO_WEEK_YEAR, "Week ${week}");
        byHand.setNextIssueCreation(NextIssueCreation.MANUAL);
        assertFalse(assertHolds(open(byHand, at(2025, 8, 27, 12), null), at(2025, 9, 3, 12)).isOpensNext());
    }

    /** A missed week opens nothing while a later issue stands, open or published. */
    @Test
    @Transactional
    public void aMissedWeekBeforeALaterIssueOpensNothing() {
        for (IssueStatus later : List.of(IssueStatus.OPEN, IssueStatus.PUBLISHED)) {
            PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                    TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.ISO_WEEK_YEAR, "Week ${week}");
            PublicationIssue missed = open(s, at(2025, 8, 27, 12), at(2025, 9, 3, 12));
            if (later == IssueStatus.OPEN) {
                open(s, at(2025, 9, 3, 12), at(2025, 9, 10, 12));
            } else {
                released(s, at(2025, 9, 3, 12), at(2025, 9, 10, 12), later, "1");
            }
            IssueReleaseVo outlook = assertHolds(missed, at(2025, 9, 3, 12));
            assertFalse(outlook.isOpensNext(), "a later issue that is " + later);
            assertEquals("Week 36 en", outlook.getNames().get("en"));
        }
    }

    /**
     * An issue released late and withdrawn, and another released at the planned cut-off in its place.
     *
     * The withdrawn one has the later cut-off, and no issue stands after the replacement, so the next one opens
     * where the replacement closed.
     */
    @Test
    @Transactional
    public void aWithdrawnLaterIssueDoesNotKeepTheNextOneFromOpening() {
        for (TimeRelation relation : List.of(TimeRelation.PUBLISHED_IN_INTERVAL, TimeRelation.IN_FORCE_AT_CUTOFF)) {
            boolean tiles = relation.tiles();
            PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                    relation, NumberingScheme.ISO_WEEK_YEAR, "Week ${week}");
            Date from = tiles ? at(2025, 8, 27, 12) : null;
            PublicationIssue late = open(s, from, at(2025, 9, 3, 12));
            var first = publishService.publish(late.getId(), new IssuePublishService.PublishRequest(
                    IssuePublishService.PublishRequest.ALL_WARNINGS, null, at(2025, 9, 3, 20)));
            deletion.delete(issues.findByPublicId(first.successorId()), null, "The week is made again");
            lifecycle.retire(late, null, "Released with the wrong document");
            em.flush();

            Date stamp = at(2025, 9, 3, 12);
            PublicationIssue replacement = open(s, from, stamp);
            IssueReleaseVo outlook = assertHolds(replacement, stamp);
            assertTrue(outlook.isOpensNext(), "no issue stands after it: " + relation);
            assertEquals("Week 37 en", outlook.getNextNames().get("en"), relation + "");

            List<PublicationIssue> open = em.createQuery(
                            "SELECT i FROM PublicationIssue i WHERE i.series = :s AND i.status = :open",
                            PublicationIssue.class)
                    .setParameter("s", s).setParameter("open", IssueStatus.OPEN).getResultList();
            assertEquals(1, open.size(), relation + "");
            assertEquals(tiles ? stamp : null, open.get(0).getIntervalFrom(), relation + "");
            assertEquals(at(2025, 9, 10, 12), open.get(0).getIntervalTo(), relation + "");
        }
    }

    /** The next issue has the number after the one just released, also where a withdrawn issue closed later. */
    @Test
    @Transactional
    public void aRunningNumberGoesOnFromTheReplacementOfAWithdrawnIssue() {
        PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.EDITION_SEQUENCE, "No ${edition}");
        released(s, at(2025, 8, 20, 12), at(2025, 8, 27, 12), IssueStatus.PUBLISHED, "6");
        released(s, at(2025, 8, 27, 12), at(2025, 9, 3, 20), IssueStatus.RETIRED, "7");
        PublicationIssue replacement = open(s, at(2025, 8, 27, 12), at(2025, 9, 3, 12));

        IssueReleaseVo outlook = assertHolds(replacement, at(2025, 9, 3, 12));
        assertEquals("No 8 en", outlook.getNames().get("en"));
        assertEquals("No 9 en", outlook.getNextNames().get("en"));
    }

    /** A name somebody typed is the name it goes out under, in that language alone. */
    @Test
    @Transactional
    public void aNameTypedByHandIsKept() {
        PublicationSeries s = series(ContentMode.GENERATED_FROM_QUERY, SeriesCadence.WEEKLY,
                TimeRelation.PUBLISHED_IN_INTERVAL, NumberingScheme.ISO_WEEK_YEAR, "Week ${week}");
        PublicationIssue i = open(s, at(2025, 8, 27, 12), at(2025, 9, 3, 12));
        i.getDescs().get(0).setName("Summer issue");
        i.getDescs().get(0).setNameOverridden(true);
        em.flush();

        IssueReleaseVo outlook = assertHolds(i, at(2025, 9, 1, 12));
        assertNotNull(outlook);
        assertEquals(Map.of("da", "Summer issue", "en", "Week 36 en"), outlook.getNames());
    }
}
