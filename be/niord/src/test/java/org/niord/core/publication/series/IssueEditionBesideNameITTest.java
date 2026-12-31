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
import org.niord.core.message.PublicationMemberSetSource.Audience;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.PublicationResolver;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Two editions of an issue often carry one name. The answers a reader picks from, which are the citation picker's and
 * the public list's, then carry the edition, so that the two can be told apart. No other issue carries it there.
 *
 * Read from the JSON, as a client reads it.
 */
public class IssueEditionBesideNameITTest extends ITTest {

    private static final long DAY = 24 * 3600_000L;
    private static final Date FROM = new Date(1_700_000_000_000L);
    private static final Date STAMP = new Date(FROM.getTime() + 7 * DAY);
    /** What the answers say of an issue whose name alone is enough. */
    private static final String NONE = "";

    @Autowired
    IssueLifecycleService lifecycle;

    @Autowired
    IssuePublishService publishService;

    @Autowired
    IssuePickerService picker;

    @Autowired
    PublicationPublicAdapter adapter;

    @Autowired
    PublicationResolver resolver;

    @PersistenceContext
    EntityManager em;

    /** The second issue has the name of the first, as every issue of a series without a name pattern, and is no edition of it. */
    @Test
    @Transactional
    public void anIssueWithoutALaterEditionIsShownAsBefore() {
        PublicationSeries s = series();
        PublicationIssue first = publishAt(lifecycle.create(s, FROM, IntervalBoundSource.STAMPED, null), STAMP);
        PublicationIssue next = publishAt(lifecycle.create(s, STAMP, IntervalBoundSource.STAMPED, null),
                new Date(STAMP.getTime() + 7 * DAY));

        Map<String, String> none = editions(first, NONE, next, NONE);
        assertEquals(none, inThePicker(s));
        assertEquals(none, onThePublicList(s, "da"));
    }

    /** Until its release a new edition is no matter of the public's, and leaves the row of the issue it replaces alone. */
    @Test
    @Transactional
    public void anOpenNewEditionIsMarkedAndTheReleasedIssueIsNotYet() {
        PublicationSeries s = series();
        PublicationIssue first = publishAt(lifecycle.create(s, FROM, IntervalBoundSource.STAMPED, null), STAMP);
        PublicationIssue second = lifecycle.newEdition(first, null, null);
        flushAndClear();

        assertEquals(editions(first, NONE, second, "2"), inThePicker(s));
        assertEquals(editions(first, NONE), onThePublicList(s, "da"));
        assertEquals(editions(first, NONE), byIds(first));
    }

    @Test
    @Transactional
    public void editionsWithOneNameCarryTheirEdition() {
        PublicationSeries s = series();
        PublicationIssue first = publishAt(lifecycle.create(s, FROM, IntervalBoundSource.STAMPED, null), STAMP);
        PublicationIssue second = publishAt(lifecycle.newEdition(first, null, null), new Date(STAMP.getTime() + DAY));

        Map<String, String> both = editions(first, "1", second, "2");
        assertEquals(both, inThePicker(s));
        assertEquals(both, byIds(first, second));
        assertEquals(both, onThePublicList(s, "da"));
        assertEquals(both, onThePublicList(s, null));
        // The issue has no text in this language and is listed in the one it has
        assertEquals(both, onThePublicList(s, "en"));
        assertEquals("2", edition(resolver.publicVo(second.getPublicId(), "da", Audience.PUBLIC)));

        // An issue from before the field was filled in counts as the first edition
        em.find(PublicationIssue.class, first.getId()).setEdition(null);
        flushAndClear();
        assertEquals(both, onThePublicList(s, "da"));
    }

    @Test
    @Transactional
    public void editionsWithNamesOfTheirOwnCarryNoEdition() {
        PublicationSeries s = series();
        PublicationIssue first = publishAt(lifecycle.create(s, FROM, IntervalBoundSource.STAMPED, null), STAMP);
        PublicationIssue second = publishAt(lifecycle.newEdition(first, null, null), new Date(STAMP.getTime() + DAY));
        em.find(PublicationIssue.class, second.getId()).getDescs().getFirst().setName("Test series, corrected");
        flushAndClear();

        Map<String, String> none = editions(first, NONE, second, NONE);
        assertEquals(none, inThePicker(s));
        assertEquals(none, byIds(first, second));
        assertEquals(none, onThePublicList(s, "da"));
    }

    // ------------------------------------------------------------------ the answers

    private Map<String, String> inThePicker(PublicationSeries s) {
        return editionsOf(picker.search(new IssuePickerService.PickerQuery(null, null, s.getSeriesId(),
                IssuePickerService.DEFAULT_STATUSES, null, null, null, 0, 100)).getData());
    }

    private Map<String, String> byIds(PublicationIssue... issues) {
        return editionsOf(picker.byIds(List.of(issues).stream().map(PublicationIssue::getPublicId).toList(), null, true));
    }

    /** The public list of all time, without the publications of other series. */
    private Map<String, String> onThePublicList(PublicationSeries s, String lang) {
        List<String> ids = em.createQuery("SELECT i.publicId FROM PublicationIssue i WHERE i.series.id = :s", String.class)
                .setParameter("s", s.getId()).getResultList();
        return editionsOf(adapter.listVo(null, null, lang).stream()
                .filter(p -> ids.contains(p.getPublicationId())).toList());
    }

    private static Map<String, String> editionsOf(List<?> rows) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Object row : rows) {
            JsonNode json = json(row);
            out.put(json.path("publicId").asString(json.path("publicationId").asString("")), edition(row));
        }
        return out;
    }

    private static String edition(Object row) {
        return json(row).path("edition").asString(NONE);
    }

    private static JsonNode json(Object row) {
        return JsonMapper.builderWithJackson2Defaults().build().valueToTree(row);
    }

    private static Map<String, String> editions(PublicationIssue issue, String edition) {
        return Map.of(issue.getPublicId(), edition);
    }

    private static Map<String, String> editions(PublicationIssue one, String edition, PublicationIssue other, String otherEdition) {
        return Map.of(one.getPublicId(), edition, other.getPublicId(), otherEdition);
    }

    // ------------------------------------------------------------------ fixtures

    private PublicationIssue publishAt(PublicationIssue issue, Date stamp) {
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, stamp));
        flushAndClear();
        return em.find(PublicationIssue.class, issue.getId());
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }

    private PublicationSeries series() {
        PublicationCategory c = new PublicationCategory();
        c.setCategoryId(TestIds.category());
        c.setPublish(true);
        c.setPriority(100);
        em.persist(c);

        PublicationSeries s = new PublicationSeries();
        s.setSeriesId(TestIds.series());
        s.setStatus(SeriesStatus.ACTIVE);
        s.setContentMode(ContentMode.GENERATED_FROM_QUERY);
        s.setReportId("some-report");
        s.setCadence(SeriesCadence.WEEKLY);
        s.setTimeRelation(TimeRelation.PUBLISHED_IN_INTERVAL);
        s.setAliveAtCutoff(false);
        s.setReleaseMode(ReleaseMode.MANUAL_GATE);
        s.setNextIssueCreation(NextIssueCreation.MANUAL);
        s.setMessagePublication(MessagePublication.NONE);
        s.setNumberingScheme(NumberingScheme.ISO_WEEK_YEAR);
        s.setCategory(c);
        s.setDomain(TestOwnerDomain.of(em));
        s.getLanguages().add("da");
        s.createDesc("da").setName("Test series");
        em.persist(s);
        return s;
    }
}
