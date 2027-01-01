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
package org.niord.web;

import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.domain.Domain;
import org.niord.core.message.Message;
import org.niord.core.message.MessageDesc;
import org.niord.core.message.MessageSeries;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.ContentMode;
import org.niord.core.publication.series.CutoffDefault;
import org.niord.core.publication.series.IssueOverride;
import org.niord.core.publication.series.IssueStatus;
import org.niord.core.publication.series.NextIssueCreation;
import org.niord.core.publication.series.NumberingScheme;
import org.niord.core.publication.series.OverrideKind;
import org.niord.core.publication.series.PublicationIssue;
import org.niord.core.publication.series.PublicationSeries;
import org.niord.core.publication.series.ReleaseMode;
import org.niord.core.publication.series.SeriesCadence;
import org.niord.core.publication.series.SeriesStatus;
import org.niord.core.publication.series.criteria.AreaCriterionVo;
import org.niord.core.publication.series.criteria.IssueCriteriaVo;
import org.niord.core.publication.series.criteria.IssueCriterionVo;
import org.niord.core.publication.series.criteria.MessageSeriesCriterionVo;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.core.user.User;
import org.niord.model.message.MainType;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.test.ITTest;
import org.niord.test.Tx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * Who is told what an issue nobody has released yet holds, when the message search names it with
 * {@code publication=}: staff only, and of a message that is not public its own domain's staff only.
 *
 * <p>The issue belongs to the domain {@code niord-nw}. It holds two messages of that domain: a published
 * one its criteria select, and a draft an administrator added by hand. A second published message is left
 * out by hand. The rows are committed, since a request runs in a transaction of its own; their dates lie in
 * a week of 2003, which no other test uses.
 */
class OpenIssueMessageSearchITTest extends ITTest {

    private static final Date OPENS = new Date(1_046_500_000_000L);

    private static final Date IN_THE_PERIOD = new Date(1_046_800_000_000L);

    private static final Date CLOSES = new Date(1_047_100_000_000L);

    @PersistenceContext
    EntityManager em;

    /** The committed rows, removed in the opposite order */
    private final List<Object> created = new ArrayList<>();

    private String issueId;

    private String published;

    private String draft;

    private String leftOut;

    @BeforeEach
    void openIssue() {
        MessageSeriesCriterionVo criterion = new MessageSeriesCriterionVo();
        criterion.setValues(new ArrayList<>(List.of("dma-nw")));
        Tx.requiringNew().run(() -> {
            published = message(Status.PUBLISHED).getUid();
            leftOut = message(Status.PUBLISHED).getUid();
            draft = message(Status.DRAFT).getUid();

            PublicationIssue issue = issueOf(criterion);
            issueId = issue.getPublicId();
            User author = new User();
            author.setUsername(TestIds.user());
            persist(author);
            decide(issue, author, draft, OverrideKind.INCLUDE);
            decide(issue, author, leftOut, OverrideKind.EXCLUDE);
        });
    }

    @AfterEach
    void cleanup() {
        Tx.requiringNew().run(() -> {
            for (Object row : created.reversed()) {
                em.remove(em.merge(row));
                em.flush();
            }
        });
        created.clear();
    }

    // ------------------------------------------------------------------ staff

    @Test
    void anEditorOfTheDomainGetsWhatTheIssueHolds() {
        search(as("editor", "niord-nw"), issueId)
                .statusCode(200)
                .body("data.id", containsInAnyOrder(published, draft))
                .body("total", is(2));
    }

    /** The issue is no secret among staff, but a draft is its own domain's: neither listed nor counted elsewhere */
    @Test
    void anEditorOfAnotherDomainGetsThePublicMessagesOfTheIssueOnly() {
        search(as("editor", "niord-nm"), issueId)
                .statusCode(200)
                .body("data.id", is(List.of(published)))
                .body("total", is(1));
        search(as("editor", "niord-nm").queryParam("status", "DRAFT"), issueId)
                .statusCode(200)
                .body("data", empty())
                .body("total", is(0));
    }

    /** The print and the export of an editor's list search with a ticket for the user role, and hold what the list shows */
    @Test
    void aTicketWithTheUserRoleGetsWhatTheListShows() {
        String ticket = ticket(as("editor", "niord-nw").queryParam("role", "user"));
        search(given().queryParam("ticket", ticket), issueId)
                .statusCode(200)
                .body("data.id", containsInAnyOrder(published, draft))
                .body("total", is(2));
    }

    /** A ticket asked for without a role is still staff's, and opens the public messages only */
    @Test
    void aTicketWithoutARoleGetsThePublicMessagesOfTheIssue() {
        search(given().queryParam("ticket", ticket(as("editor", "niord-nw"))), issueId)
                .statusCode(200)
                .body("data.id", is(List.of(published)))
                .body("total", is(1));
    }

    /** An area that is gone from the database makes the criteria unreadable: no messages, never a failed search */
    @Test
    void anOpenIssueWhoseCriteriaCannotBeReadHoldsNothing() {
        AreaCriterionVo gone = new AreaCriterionVo();
        gone.setValues(new ArrayList<>(List.of("urn:mrn:test:no-such-area")));
        String unreadable = Tx.requiringNew().call(() -> issueOf(gone).getPublicId());

        search(as("editor", "niord-nw"), unreadable)
                .statusCode(200)
                .body("data", empty());
        // As the issue's own member list answers
        as("admin", "niord-nw").when().get("/rest/publication-issues/issue/" + unreadable + "/members")
                .then().statusCode(200)
                .body("", empty());
    }

    // ----------------------------------------------------------------- others

    @Test
    void aVisitorIsRefusedTheIssueLikeAnIdNobodyHas() {
        refusedLikeAnUnknownId(() -> given());
        // The header names a domain, and proves nothing
        refusedLikeAnUnknownId(() -> given().header("NiordDomain", "niord-nw"));
        refusedLikeAnUnknownId(() -> given().queryParam("domain", "niord-nw").queryParam("status", "DRAFT"));
    }

    /** The account has roles in the domains only, so without the domain header it holds none */
    @Test
    void anAccountWithoutARoleInTheDomainIsRefusedTheIssueLikeAnIdNobodyHas() {
        refusedLikeAnUnknownId(() -> given().auth().oauth2(accessToken("user")));

        String ticket = ticket(given().auth().oauth2(accessToken("user")));
        refusedLikeAnUnknownId(() -> given().queryParam("ticket", ticket));
    }

    /** The public API answers as the public, whoever calls it */
    @Test
    void thePublicApiRefusesTheIssueToEverybody() {
        for (RequestSpecification caller : List.of(given(), as("editor", "niord-nw"))) {
            caller.queryParam("publication", issueId)
                    .when().get("/rest/public/v1/messages")
                    .then().statusCode(400)
                    .body(not(containsString(published)));
        }
        given().when().get("/rest/public/v1/publications")
                .then().statusCode(200)
                .body(not(containsString(issueId)));
        given().when().get("/rest/public/v1/publication/" + issueId)
                .then().statusCode(404);
    }

    // --------------------------------------------------------------- requests

    private static RequestSpecification as(String tier, String domain) {
        return given().auth().oauth2(accessToken(tier)).header("NiordDomain", domain);
    }

    private static ValidatableResponse search(RequestSpecification caller, String publicationId) {
        return caller.queryParam("publication", publicationId)
                .when().get("/rest/messages/search")
                .then();
    }

    private static String ticket(RequestSpecification caller) {
        return caller.when().get("/rest/tickets/ticket")
                .then().statusCode(200)
                .extract().asString().trim();
    }

    /** Refused, and in the same words as an id no publication has, so the refusal does not tell that the issue exists */
    private void refusedLikeAnUnknownId(java.util.function.Supplier<RequestSpecification> caller) {
        String unknown = UUID.randomUUID().toString();
        String refusal = search(caller.get(), unknown).statusCode(400)
                .body("code", is("PUBLICATION_UNRESOLVABLE"))
                .body("message", is("The publication does not exist, or it is not available to you: " + unknown))
                .extract().asString();
        search(caller.get(), issueId).statusCode(400)
                .body(is(refusal.replace(unknown, issueId)));
    }

    // --------------------------------------------------------------- fixtures

    private <T> T persist(T row) {
        em.persist(row);
        created.add(row);
        return row;
    }

    private Message message(Status status) {
        Message message = new Message();
        message.setUid(UUID.randomUUID().toString());
        message.setMessageSeries(em.createQuery(
                "select s from MessageSeries s where s.seriesId = 'dma-nw'", MessageSeries.class).getSingleResult());
        message.setMainType(MainType.NW);
        message.setType(Type.COASTAL_WARNING);
        message.setStatus(status);
        message.setPublishDateFrom(IN_THE_PERIOD);
        MessageDesc desc = message.createDesc("en");
        desc.setTitle("In an open issue");
        return persist(message);
    }

    /** An open issue of a series with the criterion, read at the end of its period since that is over */
    private PublicationIssue issueOf(IssueCriterionVo criterion) {
        PublicationCategory category = new PublicationCategory();
        category.setCategoryId(TestIds.category());
        category.setPublish(true);
        persist(category);

        IssueCriteriaVo criteria = new IssueCriteriaVo();
        criteria.getCriteria().add(criterion);
        PublicationSeries series = new PublicationSeries();
        series.setSeriesId(TestIds.series());
        series.setStatus(SeriesStatus.ACTIVE);
        series.setContentMode(ContentMode.GENERATED_FROM_QUERY);
        series.setReportId("some-report");
        series.setCadence(SeriesCadence.WEEKLY);
        series.setTimeRelation(TimeRelation.PUBLISHED_IN_INTERVAL);
        series.setCutoffDefault(CutoffDefault.PERIOD_END);
        series.setAliveAtCutoff(false);
        series.setReleaseMode(ReleaseMode.MANUAL_GATE);
        series.setNextIssueCreation(NextIssueCreation.MANUAL);
        series.setMessagePublication(MessagePublication.NONE);
        series.setNumberingScheme(NumberingScheme.ISO_WEEK_YEAR);
        series.setCategory(category);
        series.setDomain(em.createQuery(
                "select d from Domain d where d.domainId = 'niord-nw'", Domain.class).getSingleResult());
        series.setCriteria(criteria);
        series.getLanguages().add("en");
        series.createDesc("en").setName("Open issue search");
        persist(series);

        PublicationIssue issue = new PublicationIssue();
        issue.setSeries(series);
        issue.setPublicId(UUID.randomUUID().toString());
        issue.setRepoPath(TestIds.id("publications/test/"));
        issue.setStatus(IssueStatus.OPEN);
        issue.setIntervalFrom(OPENS);
        issue.setIntervalTo(CLOSES);
        return persist(issue);
    }

    private void decide(PublicationIssue issue, User author, String messageUid, OverrideKind kind) {
        IssueOverride decision = new IssueOverride();
        decision.setIssue(issue);
        decision.setMessageUid(messageUid);
        decision.setKind(kind);
        decision.setAuthor(author);
        decision.setReason("Decided by hand");
        persist(decision);
    }
}
