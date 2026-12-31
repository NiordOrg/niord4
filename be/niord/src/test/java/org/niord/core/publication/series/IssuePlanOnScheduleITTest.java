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
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.criteria.IssueCriteriaVo;
import org.niord.core.publication.series.criteria.MessageSeriesCriterionVo;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.series.vo.IssueDraftVo;
import org.niord.core.publication.series.vo.SystemPublicationIssueVo;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * An issue released late or early does not move the series' schedule.
 *
 * Every place that plans the next issue is asked after the same release, and each has to give the same cut-off: the
 * issue the release opens, the draft of the New issue dialog, an issue made by hand and the upcoming row of the list.
 */
public class IssuePlanOnScheduleITTest extends ITTest {

    private static final ZoneId CPH = ZoneId.of("Europe/Copenhagen");

    @Autowired
    IssuePublishService publishService;

    @Autowired
    IssueLifecycleService lifecycle;

    @Autowired
    IssueDraftService drafts;

    @Autowired
    IssueListService issueList;

    @Autowired
    PublicationIssueService issues;

    @PersistenceContext
    EntityManager em;

    private static Date at(LocalDateTime local) {
        return Date.from(local.atZone(CPH).toInstant());
    }

    private static LocalDateTime local(Date date) {
        return date == null ? null : LocalDateTime.ofInstant(date.toInstant(), CPH);
    }

    private PublicationSeries series(SeriesCadence cadence, TimeRelation relation, NextIssueCreation next) {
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
        s.setContentMode(ContentMode.GENERATED_FROM_QUERY);
        s.setReportId("some-report");
        s.setCadence(cadence);
        s.setTimeRelation(relation);
        s.setAliveAtCutoff(relation == TimeRelation.IN_FORCE_AT_CUTOFF);
        s.setReleaseMode(ReleaseMode.MANUAL_GATE);
        s.setNextIssueCreation(next);
        s.setMessagePublication(MessagePublication.NONE);
        s.setNumberingScheme(NumberingScheme.NONE);
        s.setCategory(c);
        IssueCriteriaVo doc = new IssueCriteriaVo();
        MessageSeriesCriterionVo node = new MessageSeriesCriterionVo();
        node.setValues(new ArrayList<>(List.of("dma-nm")));
        doc.getCriteria().add(node);
        s.setCriteria(doc);
        s.getLanguages().add("en");
        s.createDesc("en").setName("Test series");
        return s;
    }

    /** What a schedule is made of; each cadence uses its own part. */
    private record Schedule(SeriesCadence cadence, CutoffDay day, Integer dayOfMonth, Integer month, String time) {
    }

    private void assertNextClose(Schedule schedule, LocalDateTime stamp, LocalDateTime expected) {
        for (TimeRelation relation : List.of(TimeRelation.PUBLISHED_IN_INTERVAL, TimeRelation.IN_FORCE_AT_CUTOFF)) {
            String what = schedule + " " + relation + " released " + stamp + ": ";

            PublicationIssue opening = released(schedule, relation, NextIssueCreation.AUTO_ON_PUBLISH, stamp);
            PublicationIssue successor = successorOf(opening);
            assertNotNull(successor, what + "no next issue opened");
            assertEquals(expected, local(successor.getIntervalTo()), what + "the issue the release opened");
            assertEquals(IntervalBoundSource.NOMINAL, successor.getIntervalToSource());

            PublicationIssue last = released(schedule, relation, NextIssueCreation.MANUAL, stamp);
            PublicationSeries s = last.getSeries();
            IssueDraftVo draft = drafts.draft(s, null, null, null, at(stamp));
            assertEquals(expected, local(draft.getIntervalTo()), what + "the draft");
            assertEquals("NOMINAL", draft.getIntervalToSource());

            Date from = relation.tiles() ? at(stamp) : null;
            assertEquals(IntervalBoundSource.NOMINAL, drafts.boundSourcesFor(s, from, at(expected)).to(),
                    what + "the close the dialog sends back is the schedule's");

            // The rows of the list, before anybody makes the issue
            List<LocalDateTime> upcoming = issueList.forSeries(s, new Date(at(stamp).getTime() + 60_000L))
                    .getData().stream()
                    .map(SystemPublicationIssueVo.class::cast)
                    .filter(r -> "UPCOMING".equals(r.getPseudo()))
                    .map(r -> local(r.getIntervalTo())).toList();
            assertEquals(List.of(expected), upcoming, what + "the upcoming row");

            PublicationIssue byHand = lifecycle.create(s, from, IntervalBoundSource.STAMPED, null);
            assertEquals(expected, local(byHand.getIntervalTo()), what + "the issue made by hand");
        }
    }

    private PublicationIssue released(Schedule schedule, TimeRelation relation, NextIssueCreation next,
                                      LocalDateTime stamp) {
        PublicationSeries s = series(schedule.cadence(), relation, next);
        s.setNominalCutoffDay(schedule.day());
        s.setNominalCutoffDayOfMonth(schedule.dayOfMonth());
        s.setNominalCutoffMonth(schedule.month());
        s.setNominalCutoffTime(schedule.time());
        em.persist(s);
        PublicationIssue issue = lifecycle.create(s, relation.tiles() ? at(stamp.minusDays(20)) : null,
                relation.tiles() ? IntervalBoundSource.STAMPED : null, at(stamp), IntervalBoundSource.MANUAL, null);
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, at(stamp)));
        em.flush();
        return issue;
    }

    private PublicationIssue successorOf(PublicationIssue issue) {
        return em.createQuery("SELECT i FROM PublicationIssue i WHERE i.series = :s AND i.id <> :id",
                        PublicationIssue.class)
                .setParameter("s", issue.getSeries()).setParameter("id", issue.getId())
                .getResultStream().findFirst().orElse(null);
    }

    /** Wednesday at noon: ten hours late, across the autumn clock change, and a day early. */
    @Test
    @Transactional
    public void aWeeklySeriesGoesBackToItsWeekdayAndTime() {
        Schedule wednesdayNoon = new Schedule(SeriesCadence.WEEKLY, CutoffDay.WEDNESDAY, null, null, "12:00");
        assertNextClose(wednesdayNoon, LocalDateTime.of(2026, 10, 14, 21, 58), LocalDateTime.of(2026, 10, 21, 12, 0));
        assertNextClose(wednesdayNoon, LocalDateTime.of(2026, 10, 21, 21, 58), LocalDateTime.of(2026, 10, 28, 12, 0));
        assertNextClose(wednesdayNoon, LocalDateTime.of(2026, 10, 13, 9, 0), LocalDateTime.of(2026, 10, 21, 12, 0));
    }

    @Test
    @Transactional
    public void aDailySeriesGoesBackToItsTime() {
        Schedule noon = new Schedule(SeriesCadence.DAILY, null, null, null, "12:00");
        assertNextClose(noon, LocalDateTime.of(2026, 10, 14, 21, 58), LocalDateTime.of(2026, 10, 15, 12, 0));
        assertNextClose(noon, LocalDateTime.of(2026, 10, 14, 11, 0), LocalDateTime.of(2026, 10, 15, 12, 0));
    }

    /** The first of the month: two days early it is the month after, ten hours late it is the next one. */
    @Test
    @Transactional
    public void aMonthlySeriesGoesBackToItsDayOfTheMonth() {
        Schedule first = new Schedule(SeriesCadence.MONTHLY, null, 1, null, "12:00");
        assertNextClose(first, LocalDateTime.of(2026, 10, 30, 22, 13), LocalDateTime.of(2026, 12, 1, 12, 0));
        assertNextClose(first, LocalDateTime.of(2026, 10, 1, 22, 13), LocalDateTime.of(2026, 11, 1, 12, 0));
    }

    /** The turn of the year: two days early the next edition closes a year after it, not two days later. */
    @Test
    @Transactional
    public void aYearlySeriesGoesBackToItsDayOfTheYear() {
        Schedule newYear = new Schedule(SeriesCadence.YEARLY, null, 1, 1, "00:00");
        assertNextClose(newYear, LocalDateTime.of(2025, 12, 30, 22, 16), LocalDateTime.of(2027, 1, 1, 0, 0));
        assertNextClose(newYear, LocalDateTime.of(2026, 2, 7, 11, 28), LocalDateTime.of(2027, 1, 1, 0, 0));
    }

    /** A schedule that lacks its day cannot be followed, so the next issue is planned one period after the cut-off. */
    @Test
    @Transactional
    public void aSeriesWithoutACompleteScheduleKeepsTheCutoffPlusOnePeriod() {
        assertNextClose(new Schedule(SeriesCadence.WEEKLY, null, null, null, "12:00"),
                LocalDateTime.of(2026, 10, 14, 21, 58), LocalDateTime.of(2026, 10, 21, 21, 58));
        assertNextClose(new Schedule(SeriesCadence.WEEKLY, CutoffDay.WEDNESDAY, null, null, null),
                LocalDateTime.of(2026, 10, 14, 21, 58), LocalDateTime.of(2026, 10, 21, 21, 58));
    }

    /** Missing weeks in a row each close at the schedule, and the later ones open on it. */
    @Test
    @Transactional
    public void theMissingWeeksCloseAtTheSchedule() {
        PublicationIssue last = released(new Schedule(SeriesCadence.WEEKLY, CutoffDay.WEDNESDAY, null, null, "12:00"),
                TimeRelation.PUBLISHED_IN_INTERVAL, NextIssueCreation.MANUAL, LocalDateTime.of(2026, 10, 14, 21, 58));
        PublicationSeries s = last.getSeries();
        List<SystemPublicationIssueVo> rows = issueList.forSeries(s, at(LocalDateTime.of(2026, 10, 30, 9, 0)))
                .getData().stream().map(SystemPublicationIssueVo.class::cast)
                .filter(r -> r.getPseudo() != null).toList();
        assertEquals(List.of(LocalDateTime.of(2026, 11, 4, 12, 0), LocalDateTime.of(2026, 10, 28, 12, 0),
                LocalDateTime.of(2026, 10, 21, 12, 0)), rows.stream().map(r -> local(r.getIntervalTo())).toList());

        Date secondOpens = at(LocalDateTime.of(2026, 10, 21, 12, 0));
        Date secondCloses = at(LocalDateTime.of(2026, 10, 28, 12, 0));
        IssueDraftVo draft = drafts.draft(s, null, secondOpens, null, new Date());
        assertEquals(secondCloses, draft.getIntervalTo(), "the draft opened from the second missing week");
        assertEquals("NOMINAL", draft.getIntervalFromSource(), "nobody typed the start");
        assertNull(draft.getChainedFromPublicId());
    }

    /** An issue and its new edition close at the same time; a running number goes on from the later of the two. */
    @Test
    @Transactional
    public void aRunningNumberGoesOnFromTheNewEdition() {
        PublicationIssue last = released(new Schedule(SeriesCadence.WEEKLY, CutoffDay.WEDNESDAY, null, null, "12:00"),
                TimeRelation.PUBLISHED_IN_INTERVAL, NextIssueCreation.MANUAL, LocalDateTime.of(2026, 10, 14, 12, 0));
        last.getSeries().setNumberingScheme(NumberingScheme.EDITION_SEQUENCE);
        last.setEdition("7");
        PublicationIssue edition = lifecycle.newEdition(last, null, null);
        em.flush();
        assertEquals("8", edition.getEdition());

        String unique = UUID.randomUUID().toString().substring(0, 20);
        // Two rows with one cut-off are ordered by their id, which says nothing about which is the later edition
        for (List<String> ids : List.of(List.of("a", "b"), List.of("d", "c"))) {
            last.setPublicId(ids.get(0) + unique);
            edition.setPublicId(ids.get(1) + unique);
            em.flush();
            assertEquals("9", drafts.draft(last.getSeries(), null, null, null, new Date()).getEdition());
        }
    }
}
