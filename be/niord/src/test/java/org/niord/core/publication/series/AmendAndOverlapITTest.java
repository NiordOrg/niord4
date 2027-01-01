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
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.BindsRule;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.series.criteria.IssueCriteriaVo;
import org.niord.core.publication.series.criteria.MessageSeriesCriterionVo;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.core.user.User;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Amend, the new edition, and the period a released issue already covered.
 *
 * These are the three actions that can put two documents where the public
 * expects one. Amend replaces a document people have already cited, so what it
 * must NOT move is the whole of its contract; a new edition takes over from an
 * existing one, so the link between them cannot be a step somebody remembers;
 * and an interval reaching back into a released issue publishes the same
 * messages twice under two names.
 */
public class AmendAndOverlapITTest extends ITTest {

    @Autowired
    IssueLifecycleService lifecycle;

    @Autowired
    IssueEditService editService;

    @Autowired
    IssuePublishService publishService;

    @Autowired
    IssueAuditService auditService;

    @Autowired
    PublishChecklistService checklist;

    @Autowired
    IssueListService issueList;

    @PersistenceContext
    EntityManager em;

    private static final long WEEK = 7L * 24 * 3600_000L;

    // ------------------------------------------------------------------ fixtures

    private PublicationSeries series(TimeRelation relation) {
        PublicationCategory c = new PublicationCategory();
        c.setCategoryId(TestIds.category());
        c.setPriority(100);
        em.persist(c);

        PublicationSeries s = new PublicationSeries();
        s.setSeriesId(TestIds.series());
        s.setStatus(SeriesStatus.ACTIVE);
        s.setContentMode(ContentMode.GENERATED_FROM_QUERY);
        s.setReportId("some-report");
        s.setCadence(SeriesCadence.WEEKLY);
        s.setTimeRelation(relation);
        s.setAliveAtCutoff(relation == TimeRelation.IN_FORCE_AT_CUTOFF);
        s.setReleaseMode(ReleaseMode.MANUAL_GATE);
        s.setNextIssueCreation(NextIssueCreation.MANUAL);
        s.setMessagePublication(MessagePublication.NONE);
        s.setNumberingScheme(NumberingScheme.ISO_WEEK_YEAR);
        // No report configured: these tests are about what an amend preserves and
        // what an overlap refuses, and a rendered document is a different subject.
        s.setCategory(c);
        // Every publication names the desk that owns it: the column is NOT NULL and
        // S-20a refuses a save without one, so a fixture that left it out no longer
        // describes a state the system can be in.
        s.setDomain(TestOwnerDomain.of(em));
        s.getLanguages().add("da");

        IssueCriteriaVo doc = new IssueCriteriaVo();
        MessageSeriesCriterionVo node = new MessageSeriesCriterionVo();
        node.setValues(new ArrayList<>(List.of("dma-nm")));
        doc.getCriteria().add(node);
        s.setCriteria(doc);

        s.createDesc("da").setName("Test series");
        em.persist(s);
        return s;
    }

    private User user() {
        User u = new User();
        u.setUsername(TestIds.user());
        em.persist(u);
        return u;
    }

    private PublicationIssue publishedIssue(PublicationSeries s, Date from, Date stamp) {
        PublicationIssue i = lifecycle.create(s, from, IntervalBoundSource.STAMPED, user());
        em.flush();
        publishService.publish(i.getId(),
                new IssuePublishService.PublishRequest(IssuePublishService.PublishRequest.ALL_WARNINGS,
                        user(), stamp));
        em.flush();
        return em.find(PublicationIssue.class, i.getId());
    }

    // ================================================================== amend

    /**
     * Everything a reader or a citation depends on survives an amend.
     *
     * The list is not a style preference. publicId is what message HTML cites;
     * the file path is the address the citation resolves to; the public window
     * decides which issue the site calls current; and the stamped cut-off is the
     * instant this issue's content was decided at, which the issue before it
     * chains off. An amend that moved any of them would be a new publication
     * wearing an old one's name.
     */
    @Test
    @Transactional
    public void anAmendMovesNothingACitationDependsOn() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        Date stamp = new Date(1_700_000_000_000L);
        PublicationIssue issue = publishedIssue(s, new Date(1_699_000_000_000L), stamp);

        String publicId = issue.getPublicId();
        Date cutoffBefore = issue.getCutoffStampedAt();
        Date publicFromBefore = issue.getPublicFrom();
        Date publicToBefore = issue.getPublicTo();
        Date publishedAtBefore = issue.getPublishedAt();
        String repoPathBefore = issue.getRepoPath();
        PublicationIssueDesc descBefore = issue.getDescs().get(0);
        String filePathBefore = descBefore.getFilePath();
        String linkBefore = descBefore.getLink();

        publishService.amend(issue.getId(),
                new IssuePublishService.AmendRequest(IssuePublishService.PublishRequest.ALL_WARNINGS,
                        user(), "a chart number was wrong in three of the notices"));
        em.flush();
        em.clear();

        PublicationIssue after = em.createQuery(
                        "SELECT i FROM PublicationIssue i WHERE i.publicId = :id", PublicationIssue.class)
                .setParameter("id", publicId).getSingleResult();

        assertEquals(publicId, after.getPublicId(), "the id every citation carries");
        assertEquals(cutoffBefore, after.getCutoffStampedAt(),
                "the cut-off is the instant this content was decided at; an amend re-runs that "
                        + "decision rather than re-taking it");
        assertEquals(publicFromBefore, after.getPublicFrom());
        assertEquals(publicToBefore, after.getPublicTo());
        assertEquals(publishedAtBefore, after.getPublishedAt(),
                "the release happened once; correcting the document is not a second release");
        assertEquals(repoPathBefore, after.getRepoPath());
        assertEquals(IssueStatus.PUBLISHED, after.getStatus());

        PublicationIssueDesc descAfter = after.getDescs().get(0);
        assertEquals(filePathBefore, descAfter.getFilePath(), "the address the citation resolves to");
        assertEquals(linkBefore, descAfter.getLink());
    }

    /** An amend says why, and the trail carries it. */
    @Test
    @Transactional
    public void anAmendIsAuditedWithItsReason() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue issue = publishedIssue(s, new Date(1_699_000_000_000L),
                new Date(1_700_000_000_000L));

        publishService.amend(issue.getId(),
                new IssuePublishService.AmendRequest(IssuePublishService.PublishRequest.ALL_WARNINGS,
                        user(), "the wrong week was printed on the cover"));
        em.flush();

        List<IssueAuditEntry> amended = auditService.forIssue(issue).stream()
                .filter(a -> AuditAction.AMENDED == a.getAction()).toList();
        assertEquals(1, amended.size(), "one amend, one entry");
        assertEquals("the wrong week was printed on the cover", amended.get(0).getReason());
    }

    /** No reason, no amend: a correction nobody explained is unreviewable later. */
    @Test
    @Transactional
    public void anAmendWithoutAReasonIsRefused() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue issue = publishedIssue(s, new Date(1_699_000_000_000L),
                new Date(1_700_000_000_000L));

        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> publishService.amend(issue.getId(),
                                new IssuePublishService.AmendRequest(Set.of(), user(), "  ")));
        assertEquals("REASON_REQUIRED", e.code());
    }

    /** An open issue has nothing published to correct. */
    @Test
    @Transactional
    public void anOpenIssueCannotBeAmended() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue open = lifecycle.create(s, new Date(1_699_000_000_000L),
                IntervalBoundSource.STAMPED, user());
        em.flush();

        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> publishService.amend(open.getId(),
                                new IssuePublishService.AmendRequest(Set.of(), user(), "why not")));
        assertEquals("ISSUE_NOT_PUBLISHED", e.code());
    }

    // ============================================================== overlap

    /**
     * An issue opening where the previous one closed is the chain, not an overlap.
     *
     * This is every ordinary week, including one published early: the previous
     * issue closed when it was released, and the next one starts exactly there.
     * A rule that called this an overlap would refuse the normal case.
     */
    @Test
    @Transactional
    public void anIssueOpeningAtThePreviousCloseIsAccepted() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        Date stamp = new Date(1_700_000_000_000L);
        publishedIssue(s, new Date(1_699_000_000_000L), stamp);

        PublicationIssue next = lifecycle.create(s, stamp, IntervalBoundSource.STAMPED, user());
        em.flush();
        assertNotNull(next.getId(), "the chain continues where the previous issue ended");
    }

    /** An interval reaching back into a released issue is refused, and says which one. */
    @BindsRule({"I-8"})
    @Test
    @Transactional
    public void anIntervalInsideAReleasedIssueIsRefused() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        Date from = new Date(1_699_000_000_000L);
        Date stamp = new Date(1_700_000_000_000L);
        PublicationIssue released = publishedIssue(s, from, stamp);

        // Halfway through the period that has already gone out.
        Date inside = new Date((from.getTime() + stamp.getTime()) / 2);

        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> lifecycle.create(s, inside, IntervalBoundSource.MANUAL, user()));
        assertEquals("ISSUE_INTERVAL_OVERLAP", e.code());
        assertTrue(e.getMessage().contains(released.getPublicId()),
                "the refusal names the issue whose period this one reaches into");
    }

    /**
     * An in-force series is exempt, because its issues overlap by construction.
     *
     * The 2026 and 2027 firing-area editions share thirty-one of their
     * thirty-two members. Asking whether they overlap is a category error.
     *
     * The exemption is asserted PRESENT, not merely left untested: a rule that
     * refused these would refuse the only way this series can be run.
     */
    @BindsRule({"I-8"})
    @Test
    @Transactional
    public void anInForceSeriesIsExemptFromTheOverlapRule() {
        PublicationSeries s = series(TimeRelation.IN_FORCE_AT_CUTOFF);
        Date from = new Date(1_699_000_000_000L);
        Date stamp = new Date(1_700_000_000_000L);
        publishedIssue(s, from, stamp);

        Date inside = new Date((from.getTime() + stamp.getTime()) / 2);
        PublicationIssue overlapping = lifecycle.create(s, inside, IntervalBoundSource.MANUAL, user());
        em.flush();
        assertNotNull(overlapping.getId(), "overlapping editions are what this series is");
    }

    /**
     * A RETIRED neighbour does not claim its period, so its replacement may exist.
     *
     * This is the whole of how a wrong published issue is corrected. One carried
     * over from the previous system can never be amended -- its members were frozen
     * from the archive and its document is the one people cited -- so the remedy is
     * to withdraw it and publish a new issue for the same period. Counting the
     * withdrawn one as coverage refused precisely that issue, on behalf of a
     * document the same admin had just taken off the public list.
     *
     * The other half of the rule is unchanged and asserted next door: an interval
     * reaching into an issue that is still PUBLISHED is still refused.
     */
    @BindsRule({"I-8"})
    @Test
    @Transactional
    public void anIntervalCoveringARetiredIssuesPeriodIsAccepted() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        Date from = new Date(1_699_000_000_000L);
        Date stamp = new Date(from.getTime() + WEEK);
        PublicationIssue released = publishedIssue(s, from, stamp);

        lifecycle.retire(released, user(), "the week that went out carried the wrong chart numbers");
        em.flush();

        PublicationIssue replacement = lifecycle.retroCreate(s, from, stamp, user());
        em.flush();

        assertNotNull(replacement.getId(),
                "the replacement for a withdrawn week was refused as an overlap, which leaves a "
                        + "wrong published issue with no remedy at all");
        assertEquals(from, replacement.getIntervalFrom(),
                "the replacement covers exactly the period that was withdrawn");
    }

    /**
     * Retire, replace, release: the correction, end to end.
     *
     * Three weeks tile; the middle one is withdrawn and a new issue is created and
     * published for the same period with a past cut-off. What has to hold at the
     * end is that both rows are there -- the withdrawn one keeps its file, its
     * window and its citations -- and that the chain reads as covered again, with
     * the replacement rather than the withdrawn issue holding the period on the
     * public site.
     */
    @Test
    @Transactional
    public void aWithdrawnWeekIsCorrectedByPublishingANewIssueForItsPeriod() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        Date w33Close = new Date(1_699_000_000_000L);
        Date w34Close = new Date(w33Close.getTime() + WEEK);
        Date w35Close = new Date(w34Close.getTime() + WEEK);

        publishedIssue(s, new Date(w33Close.getTime() - WEEK), w33Close);
        PublicationIssue w34 = publishedIssue(s, w33Close, w34Close);
        publishedIssue(s, w34Close, w35Close);

        Date now = new Date(w35Close.getTime() + 86_400_000L);

        lifecycle.retire(w34, user(), "the week that went out carried the wrong chart numbers");
        em.flush();

        // The withdrawn period is offered back as a gap, which is where the
        // retro-create affordance lives.
        assertEquals(Integer.valueOf(1), issueList.forSeries(s, now).getGapCount(),
                "retiring the middle week left the chain reading as fully covered, so there is no "
                        + "row to create its replacement from");

        PublicationIssue replacement = lifecycle.retroCreate(s, w33Close, w34Close, user());
        em.flush();

        // A cut-off inside the withdrawn period: the rail must not brace the
        // replacement against the issue it replaces.
        Date corrected = new Date(w34Close.getTime() - 3600_000L);
        PublishChecklistService.Checklist rail =
                checklist.compute(replacement, corrected, false);
        assertTrue(rail.canPublish(),
                "the release rail refuses the correction: " + rail.blockingCodes());

        publishService.publish(replacement.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, user(), corrected));
        em.flush();

        assertEquals(IssueStatus.RETIRED, em.find(PublicationIssue.class, w34.getId()).getStatus(),
                "the withdrawn issue must survive the correction; people have cited it");
        assertEquals(IssueStatus.PUBLISHED,
                em.find(PublicationIssue.class, replacement.getId()).getStatus());

        // The replacement holds the period on the public site right up to the next
        // week's stamp. Capped against the WITHDRAWN issue instead, its window would
        // close an hour after it opened and the period it exists to cover would stay
        // empty while its row read PUBLISHED.
        assertEquals(w35Close.getTime() - 1,
                em.find(PublicationIssue.class, replacement.getId()).getPublicTo().getTime(),
                "the replacement's window was cut short by the issue it replaces");

        assertEquals(Integer.valueOf(0), issueList.forSeries(s, now).getGapCount(),
                "the period is still reported as missing after its replacement was published");
    }

    // ======================================================== putting back

    private static final Date PUT_BACK_FROM = new Date(1_699_000_000_000L);
    private static final Date PUT_BACK_CLOSE = new Date(PUT_BACK_FROM.getTime() + WEEK);

    /** A week's issue that was published and then retired. */
    private PublicationIssue retiredIssue(PublicationSeries s) {
        PublicationIssue issue = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        lifecycle.retire(issue, user(), "the week carried the wrong chart numbers");
        em.flush();
        return issue;
    }

    /** The issue is refused by the issue that covers its period, and is as it was. */
    private void assertPutBackRefused(PublicationIssue retired, PublicationIssue covering) {
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> lifecycle.reactivate(retired, user(), "it was right after all"));
        assertEquals("ISSUE_INTERVAL_OVERLAP", e.code());
        assertTrue(e.getMessage().contains(covering.getPublicId()),
                "the refusal names the issue that covers the period now");
        em.flush();
        em.clear();
        PublicationIssue after = em.find(PublicationIssue.class, retired.getId());
        assertEquals(IssueStatus.RETIRED, after.getStatus());
        assertEquals("the week carried the wrong chart numbers", after.getRetiredReason());
    }

    /** Two published issues for one period are what retiring the first one prevented. */
    @Test
    @Transactional
    public void aRetiredIssueIsNotPutBackWhileItsReplacementIsPublished() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue retired = retiredIssue(s);
        PublicationIssue replacement = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);

        assertPutBackRefused(retired, replacement);
    }

    /** A replacement that begins inside the period covers a part of it. */
    @Test
    @Transactional
    public void aRetiredIssueIsNotPutBackWhileAnIssueCoversAPartOfItsPeriod() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue retired = retiredIssue(s);
        PublicationIssue replacement = publishedIssue(s, new Date(PUT_BACK_FROM.getTime() + WEEK / 2),
                new Date(PUT_BACK_CLOSE.getTime() + WEEK / 2));

        assertPutBackRefused(retired, replacement);
    }

    /** The weeks before and after only touch the period: that is the chain. */
    @Test
    @Transactional
    public void aRetiredIssueIsPutBackBetweenItsNeighbours() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        publishedIssue(s, new Date(PUT_BACK_FROM.getTime() - WEEK), PUT_BACK_FROM);
        PublicationIssue retired = retiredIssue(s);
        publishedIssue(s, PUT_BACK_CLOSE, new Date(PUT_BACK_CLOSE.getTime() + WEEK));

        assertEquals(IssueStatus.PUBLISHED, lifecycle.reactivate(retired, user(), null).getStatus());
    }

    /** Once the replacement is retired too, the period is free again. */
    @Test
    @Transactional
    public void aRetiredIssueIsPutBackWhenItsReplacementIsRetiredToo() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue retired = retiredIssue(s);
        PublicationIssue replacement = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        lifecycle.retire(replacement, user(), "the first document was right");
        em.flush();

        assertEquals(IssueStatus.PUBLISHED, lifecycle.reactivate(retired, user(), null).getStatus());
    }

    /** An in-force series' editions overlap by construction, put back or not. */
    @Test
    @Transactional
    public void aRetiredIssueOfAnInForceSeriesIsPutBackBesideTheOthers() {
        PublicationSeries s = series(TimeRelation.IN_FORCE_AT_CUTOFF);
        PublicationIssue retired = retiredIssue(s);
        publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);

        assertEquals(IssueStatus.PUBLISHED, lifecycle.reactivate(retired, user(), null).getStatus());
    }

    /**
     * An edition is published beside the issue it supersedes, so it may be put back
     * there. The issue it supersedes may not be put back beside the edition.
     */
    @Test
    @Transactional
    public void anEditionIsPutBackBesideTheIssueItSupersedes_notTheOtherWay() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        PublicationIssue edition = lifecycle.newEdition(first, PUT_BACK_FROM, user());
        em.flush();
        publishService.publish(edition.getId(),
                new IssuePublishService.PublishRequest(IssuePublishService.PublishRequest.ALL_WARNINGS,
                        user(), new Date(PUT_BACK_CLOSE.getTime() - 3_600_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, edition.getId());
        lifecycle.retire(published, user(), "the edition went out too early");
        em.flush();
        assertEquals(IssueStatus.PUBLISHED, lifecycle.reactivate(published, user(), null).getStatus());

        lifecycle.retire(first, user(), "the week carried the wrong chart numbers");
        em.flush();
        assertPutBackRefused(first, published);
    }

    // ========================================================= new edition

    /**
     * The link is made with the edition; the cap waits for its publish.
     *
     * Capping at creation would close the predecessor's window while the new
     * edition is still OPEN and unreadable -- leaving the download site with no
     * current edition at all until somebody presses publish. The publish
     * transaction caps the predecessor at the new stamp minus one millisecond,
     * so the two windows meet exactly.
     */
    @Test
    @Transactional
    public void aNewEditionLinksAtCreateAndTakesOverAtPublish() {
        PublicationSeries s = series(TimeRelation.IN_FORCE_AT_CUTOFF);
        Date stamp = new Date(1_700_000_000_000L);
        PublicationIssue first = publishedIssue(s, null, stamp);
        assertNotNull(first.getPublicFrom());

        PublicationIssue second = lifecycle.newEdition(first, null, user());
        em.flush();

        assertEquals(first.getId(), second.getSupersedes().getId(), "the link is made at create");
        assertEquals(IssueStatus.OPEN, second.getStatus());
        assertNull(em.find(PublicationIssue.class, first.getId()).getPublicTo(),
                "the previous edition stays current while its replacement is unpublished");

        Date takeover = new Date(stamp.getTime() + 86_400_000L);
        publishService.publish(second.getId(),
                new IssuePublishService.PublishRequest(IssuePublishService.PublishRequest.ALL_WARNINGS,
                        user(), takeover));
        em.flush();

        PublicationIssue predecessor = em.find(PublicationIssue.class, first.getId());
        assertEquals(takeover.getTime() - 1, predecessor.getPublicTo().getTime(),
                "the windows meet exactly: no gap, and never two current editions");
    }

    /**
     * In a series that selects its messages by period, the new edition is for the period of the issue it replaces.
     *
     * With no period it listed every message the criteria had ever matched, and nothing could be published from it.
     */
    @Test
    @Transactional
    public void aNewEditionTakesThePeriodOfTheIssueItReplaces() {
        for (SeriesCadence cadence : List.of(SeriesCadence.WEEKLY, SeriesCadence.NONE)) {
            PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
            s.setCadence(cadence);
            PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);

            PublicationIssue edition = lifecycle.newEdition(first, null, user());
            em.flush();

            assertEquals(PUT_BACK_FROM, edition.getIntervalFrom(), cadence + ": the period start");
            assertEquals(PUT_BACK_CLOSE, edition.getIntervalTo(), cadence + ": the planned cut-off");
            assertEquals(IntervalBoundSource.STAMPED, edition.getIntervalFromSource());
            assertEquals(IntervalBoundSource.STAMPED, edition.getIntervalToSource());
            assertEquals(first.getWeek(), edition.getWeek(), "the week it is numbered by");
        }
    }

    /** The period can be typed as well: only the replaced issue gives way, a neighbour or another new issue does not. */
    @BindsRule({"I-8"})
    @Test
    @Transactional
    public void onlyTheNewEditionMayBeMovedIntoTheReplacedIssuesPeriod() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue before = publishedIssue(s, new Date(PUT_BACK_FROM.getTime() - WEEK), PUT_BACK_FROM);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        PublicationIssue edition = lifecycle.newEdition(first, PUT_BACK_CLOSE, user());
        em.flush();
        assertEquals(PUT_BACK_CLOSE, edition.getIntervalFrom(), "a start that is given is kept");

        move(edition, PUT_BACK_FROM, PUT_BACK_CLOSE);
        assertEquals(PUT_BACK_FROM, edition.getIntervalFrom());
        assertEquals(PUT_BACK_CLOSE, edition.getIntervalTo());

        assertMoveRefused(edition, new Date(PUT_BACK_FROM.getTime() - WEEK / 2), before);
        PublicationIssue unrelated = lifecycle.create(s, PUT_BACK_CLOSE, IntervalBoundSource.STAMPED, user());
        em.flush();
        assertMoveRefused(unrelated, PUT_BACK_FROM, first);
    }

    /** An edition of an edition is for the same period too, beside both the issues before it. */
    @Test
    @Transactional
    public void aThirdEditionTakesThePeriodAsWell() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        PublicationIssue second = lifecycle.newEdition(first, null, user());
        em.flush();
        Date earlier = new Date(PUT_BACK_CLOSE.getTime() - 3_600_000L);
        publishAt(second, earlier);
        assertTookOver(second, first);

        PublicationIssue third = lifecycle.newEdition(em.find(PublicationIssue.class, second.getId()), null, user());
        em.flush();
        assertEquals(PUT_BACK_FROM, third.getIntervalFrom());
        assertEquals(earlier, third.getIntervalTo());
        move(third, new Date(PUT_BACK_FROM.getTime() + 60_000L), PUT_BACK_CLOSE);

        // The first issue has its new edition already, and that one covers the period now
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> lifecycle.newEdition(em.find(PublicationIssue.class, first.getId()), null, user()));
        assertEquals("ISSUE_INTERVAL_OVERLAP", e.code());
    }

    /**
     * An edition stamped before the issue it replaces takes that issue's place at the moment it is released.
     *
     * The replaced issue has the later cut-off, which must not end the edition's public period; and the issue that
     * comes next ends the edition's period, not the replaced issue's a second time.
     */
    @Test
    @Transactional
    public void anEditionStampedBeforeTheIssueItReplacesBecomesTheCurrentOne() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue before = publishedIssue(s, new Date(PUT_BACK_FROM.getTime() - WEEK), PUT_BACK_FROM);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        Date beforeEnded = before.getPublicTo();
        Date firstOpened = first.getPublicFrom();
        assertEquals(PUT_BACK_CLOSE.getTime() - 1, beforeEnded.getTime());

        PublicationIssue edition = lifecycle.newEdition(first, null, user());
        em.flush();
        publishAt(edition, new Date(PUT_BACK_CLOSE.getTime() - 3_600_000L));

        assertTookOver(edition, first);
        assertEquals(firstOpened, first.getPublicFrom());
        assertEquals(beforeEnded, before.getPublicTo(), "the issue before the two is not touched");

        Date replacedEnded = first.getPublicTo();
        Date later = new Date(PUT_BACK_CLOSE.getTime() + WEEK);
        PublicationIssue next = publishedIssue(s, PUT_BACK_CLOSE, later);
        assertEquals(later.getTime() - 1, edition.getPublicTo().getTime(), "the next issue follows the edition");
        assertEquals(replacedEnded, first.getPublicTo(), "and not the issue the edition replaced");
        assertNull(next.getPublicTo());
    }

    /** The edition goes out at the replaced issue's own cut-off, or later, and takes its place on the public site then. */
    @Test
    @Transactional
    public void aNewEditionIsPublishedAtTheCutoffOfTheIssueItReplaces() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue before = publishedIssue(s, new Date(PUT_BACK_FROM.getTime() - WEEK), PUT_BACK_FROM);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        Date beforeEnded = before.getPublicTo();

        PublicationIssue edition = lifecycle.newEdition(first, null, user());
        em.flush();
        publishAt(edition, PUT_BACK_CLOSE);
        assertEquals(PUT_BACK_CLOSE, edition.getCutoffStampedAt());
        assertTookOver(edition, first);
        assertEquals(beforeEnded, before.getPublicTo(), "the issue before the two is not touched");
        Date firstEnded = first.getPublicTo();

        // An edition of the edition closes later than it, so the two cut-offs part their public periods
        PublicationIssue third = lifecycle.newEdition(edition, null, user());
        em.flush();
        Date later = new Date(PUT_BACK_CLOSE.getTime() + 3_600_000L);
        publishAt(third, later);
        assertEquals(later, third.getPublicFrom());
        assertNull(third.getPublicTo());
        assertEquals(later.getTime() - 1, edition.getPublicTo().getTime());
        assertEquals(firstEnded, first.getPublicTo());

        // The next issue follows the third edition alone
        Date nextClose = new Date(PUT_BACK_CLOSE.getTime() + WEEK);
        PublicationIssue next = publishedIssue(s, later, nextClose);
        assertEquals(nextClose.getTime() - 1, third.getPublicTo().getTime());
        assertEquals(firstEnded, first.getPublicTo());
        assertNull(next.getPublicTo());

        // It is a successor, not of the same period, so an edition still may not reach past it
        PublicationIssue fourth = lifecycle.newEdition(third, null, user());
        em.flush();
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> publishAt(fourth, nextClose));
        assertEquals("CUTOFF_AFTER_SUCCESSOR", e.code());
    }

    /** With one cut-off for two issues, the next issue ends the public period of the edition and not of the first. */
    @Test
    @Transactional
    public void theNextIssueEndsTheEditionThatSharesACutoff() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        PublicationIssue edition = lifecycle.newEdition(first, null, user());
        em.flush();
        publishAt(edition, PUT_BACK_CLOSE);
        Date firstEnded = first.getPublicTo();

        Date nextClose = new Date(PUT_BACK_CLOSE.getTime() + WEEK);
        PublicationIssue next = publishedIssue(s, PUT_BACK_CLOSE, nextClose);
        assertEquals(nextClose.getTime() - 1, edition.getPublicTo().getTime());
        assertEquals(firstEnded, first.getPublicTo());
        assertNull(next.getPublicTo());
    }

    /**
     * A new edition that was withdrawn does not stand between the next issue and the edition that took its place.
     *
     * The withdrawn one has the later cut-off, so it is the issue just before the next one; the published edition
     * is the one a reader sees, and is ended as well.
     */
    @BindsRule({"I-18"})
    @Test
    @Transactional
    public void theNextIssueEndsAnEditionStampedBeforeAWithdrawnOne() {
        assertNextIssueEndsBothEditions(new Date(PUT_BACK_CLOSE.getTime() + 3 * 24 * 3600_000L));
    }

    /**
     * The same with one cut-off for both. Both ends are asserted, so the test does not depend on which of two equal
     * cut-offs the database returns first.
     */
    @BindsRule({"I-18"})
    @Test
    @Transactional
    public void theNextIssueEndsAnEditionThatSharesItsCutoffWithAWithdrawnOne() {
        assertNextIssueEndsBothEditions(PUT_BACK_CLOSE);
    }

    private void assertNextIssueEndsBothEditions(Date withdrawnCutoff) {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue before = publishedIssue(s, new Date(PUT_BACK_FROM.getTime() - WEEK), PUT_BACK_FROM);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        PublicationIssue withdrawn = withdrawnEdition(first, withdrawnCutoff);
        PublicationIssue edition = lifecycle.newEdition(first, null, user());
        em.flush();
        publishAt(edition, PUT_BACK_CLOSE);
        assertNull(edition.getPublicTo(), "current until something follows it");
        Date beforeEnded = before.getPublicTo();
        Date firstEnded = first.getPublicTo();
        assertNotNull(firstEnded);

        Date nextClose = new Date(PUT_BACK_CLOSE.getTime() + WEEK);
        PublicationIssue next = publishedIssue(s, PUT_BACK_CLOSE, nextClose);

        assertNull(next.getPublicTo());
        assertEquals(List.of(next.getId()), currentIssues(s), "the next issue is the only current one");
        assertEquals(new Date(nextClose.getTime() - 1), edition.getPublicTo());
        assertEquals(new Date(nextClose.getTime() - 1), withdrawn.getPublicTo(),
                "put back, the withdrawn edition would be current beside the next issue");
        assertEquals(1, capsBy(next, edition), "the history of each issue tells which release ended its period");
        assertEquals(1, capsBy(next, withdrawn), "the history of each issue tells which release ended its period");
        assertEquals(0, capsBy(next, first), "an issue that already had an end is not touched");
        assertEquals(beforeEnded, before.getPublicTo(), "a period that has ended is not opened again");
        assertEquals(firstEnded, first.getPublicTo(), "a period that has ended is not opened again");
    }

    /** An issue that was put back after its new edition was withdrawn is ended by the next issue too. */
    @BindsRule({"I-18"})
    @Test
    @Transactional
    public void theNextIssueEndsAnIssuePutBackAfterItsEditionWasWithdrawn() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        PublicationIssue edition = lifecycle.newEdition(first, null, user());
        em.flush();
        lifecycle.retire(first, user(), "the week carried the wrong chart numbers");
        em.flush();
        publishAt(edition, PUT_BACK_CLOSE);
        lifecycle.retire(edition, user(), "the first one was right after all");
        lifecycle.reactivate(first, user(), "it was right after all");
        em.flush();
        assertNull(first.getPublicTo());

        PublicationIssue next = publishedIssue(s, PUT_BACK_CLOSE, new Date(PUT_BACK_CLOSE.getTime() + WEEK));
        assertEquals(List.of(next.getId()), currentIssues(s), "the next issue is the only current one");
    }

    /** An end that was set by hand on the published edition stays, also where a withdrawn one lies between. */
    @BindsRule({"I-19"})
    @Test
    @Transactional
    public void theNextIssueKeepsAnEndSetByHandBehindAWithdrawnEdition() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue first = publishedIssue(s, PUT_BACK_FROM, PUT_BACK_CLOSE);
        withdrawnEdition(first, new Date(PUT_BACK_CLOSE.getTime() + 3 * 24 * 3600_000L));
        PublicationIssue edition = lifecycle.newEdition(first, null, user());
        em.flush();
        publishAt(edition, PUT_BACK_CLOSE);
        Date handChosen = new Date(PUT_BACK_CLOSE.getTime() + 2 * WEEK);
        edition.setPublicTo(handChosen);
        edition.setPublicWindowSource(PublicWindowSource.MANUAL);
        em.flush();

        publishedIssue(s, PUT_BACK_CLOSE, new Date(PUT_BACK_CLOSE.getTime() + WEEK));
        assertEquals(handChosen, edition.getPublicTo());
    }

    private PublicationIssue withdrawnEdition(PublicationIssue replaced, Date cutoff) {
        PublicationIssue edition = lifecycle.newEdition(replaced, null, user());
        em.flush();
        publishAt(edition, cutoff);
        lifecycle.retire(edition, user(), "the edition carried the wrong chart numbers");
        em.flush();
        return edition;
    }

    /** The entries in an issue's history that say the given release ended its public period. */
    private long capsBy(PublicationIssue release, PublicationIssue capped) {
        return auditService.forIssue(capped).stream()
                .filter(e -> e.getAction() == AuditAction.VISIBILITY_CAPPED)
                .filter(e -> String.valueOf(e.getDetail()).contains(release.getPublicId()))
                .count();
    }

    /** The published issues whose public period has no end. */
    private List<Integer> currentIssues(PublicationSeries s) {
        return em.createQuery("SELECT i.id FROM PublicationIssue i WHERE i.series = :s AND i.status = :st "
                        + "AND i.publicTo IS NULL ORDER BY i.id", Integer.class)
                .setParameter("s", s)
                .setParameter("st", IssueStatus.PUBLISHED)
                .getResultList();
    }

    private void publishAt(PublicationIssue issue, Date cutoff) {
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, user(), cutoff));
        em.flush();
    }

    /** The edition is current from its release and has no end; the replaced issue ends a millisecond before. */
    private void assertTookOver(PublicationIssue edition, PublicationIssue replaced) {
        assertEquals(IssueStatus.PUBLISHED, edition.getStatus());
        assertNull(edition.getPublicTo(), "current until something follows it");
        assertEquals(edition.getPublishedAt(), edition.getPublicFrom(), "current from its release");
        assertEquals(edition.getPublishedAt().getTime() - 1, replaced.getPublicTo().getTime());
    }

    private void move(PublicationIssue issue, Date from, Date to) {
        editService.update(issue, new IssueEditService.IssueEdit(null, from, to, null), user());
        em.flush();
    }

    private void assertMoveRefused(PublicationIssue issue, Date from, PublicationIssue covering) {
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> editService.update(issue, new IssueEditService.IssueEdit(null, from, null, null),
                                user()));
        assertEquals("ISSUE_INTERVAL_OVERLAP", e.code());
        assertTrue(e.getMessage().contains(covering.getPublicId()), "the refusal names the covering issue");
    }

    /** The supersede is audited on the edition it replaces. */
    @Test
    @Transactional
    public void aNewEditionIsAuditedOnBothIssues() {
        PublicationSeries s = series(TimeRelation.IN_FORCE_AT_CUTOFF);
        PublicationIssue first = publishedIssue(s, null, new Date(1_700_000_000_000L));
        PublicationIssue second = lifecycle.newEdition(first, null, user());
        em.flush();

        assertTrue(auditService.forIssue(first).stream()
                        .anyMatch(a -> AuditAction.SUPERSEDED_BY == a.getAction()),
                "the replaced edition records what replaced it");
        assertTrue(auditService.forIssue(second).stream()
                        .anyMatch(a -> AuditAction.CREATED_NEW_EDITION == a.getAction()),
                "and the new one records what it is");
    }

    /** A reason of one keystroke is not a reason. */
    @Test
    @Transactional
    public void anAmendWithAnUnreadableReasonIsRefused() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue issue = publishedIssue(s, new Date(1_699_000_000_000L),
                new Date(1_700_000_000_000L));

        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> publishService.amend(issue.getId(),
                                new IssuePublishService.AmendRequest(Set.of(), user(), " x ")));
        assertEquals("REASON_REQUIRED", e.code());
    }

    /**
     * An imported issue is a historical record. Its members were frozen from the
     * archive and its document is the one people cited; re-deciding either is not
     * a correction but a different publication under the old name.
     */
    @Test
    @Transactional
    public void anImportedIssueCannotBeAmended() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue issue = publishedIssue(s, new Date(1_699_000_000_000L),
                new Date(1_700_000_000_000L));
        issue.setLegacyPublicationId(UUID.randomUUID().toString());
        issue.setMembershipProvenance(MembershipProvenance.IMPORTED);
        em.flush();

        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> publishService.amend(issue.getId(),
                                new IssuePublishService.AmendRequest(Set.of(), user(),
                                        "the archive had the wrong cover")));
        assertEquals("ISSUE_IMPORTED", e.code());
        assertTrue(auditService.forIssue(issue).stream().noneMatch(a -> AuditAction.AMENDED == a.getAction()),
                "a refusal records nothing");
    }

    /** Retiring takes a document off the public list; it says why, in words. */
    @Test
    @Transactional
    public void retiringWithoutAReadableReasonIsRefused() {
        PublicationSeries s = series(TimeRelation.PUBLISHED_IN_INTERVAL);
        PublicationIssue issue = publishedIssue(s, new Date(1_699_000_000_000L),
                new Date(1_700_000_000_000L));

        for (String reason : new String[] {null, "", "  ", "x"}) {
            IssueLifecycleService.TransitionRefusedException e =
                    assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                            () -> lifecycle.retire(issue, user(), reason), "reason: '" + reason + "'");
            assertEquals("REASON_REQUIRED", e.code());
        }
        assertEquals(IssueStatus.PUBLISHED, issue.getStatus(), "a refusal changes nothing");

        lifecycle.retire(issue, user(), "superseded by a corrected edition");
        assertEquals(IssueStatus.RETIRED, issue.getStatus());
    }

}
