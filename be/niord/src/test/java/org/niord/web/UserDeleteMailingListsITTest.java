/*
 * Copyright 2026 Danish Maritime Authority.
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

import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecord;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.keycloak.KeycloakIntegrationService;
import org.niord.core.mail.ScheduledMail;
import org.niord.core.mail.ScheduledMailRecipient;
import org.niord.core.mailinglist.MailingList;
import org.niord.core.user.User;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.niord.test.UserTestFactory;
import org.niord.test.http.HttpStub;
import org.niord.test.http.KeycloakAdminStub;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.niord.core.mail.ScheduledMailRecipient.RecipientType.TO;

/**
 * Deleting a user ({@code DELETE /rest/users/kc-user/{userId}}, Admin > Users & Contacts > Users) also stops Niord's
 * own record of the user from mailing the user (USER1): the user is taken off every mailing list and off the mails
 * queued for the user, and the record's e-mail address is cleared, so that the Manage Recipients drawer no longer
 * offers the user. The record stays, for the history the user made. Niord's part is committed before the Keycloak
 * account is deleted, so a failed delete is repaired by deleting again.
 *
 * <p>The Keycloak admin API is not reachable from the suite, so the real {@link KeycloakIntegrationService} is pointed
 * at a stub for the test, by its {@code authServerUrl} setting field, and pointed back afterwards. The realm the
 * service addresses is the one the suite's token issuer names, {@code niord}, which is the stub's. The users, lists and
 * mails are committed, as the request runs in a transaction of its own, and removed afterwards. The queued mails are
 * due tomorrow, so that the mail sender, which runs every minute, leaves them alone.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class UserDeleteMailingListsITTest extends ITTest {

    private static final String KEYCLOAK_ID = "kc-it-user1-leaver";
    private static final String KEYCLOAK_USER_PATH = "/admin/realms/niord/users/" + KEYCLOAK_ID;
    private static final String LEAVER = "it-user1-leaver";
    private static final String STAYER = "it-user1-stayer";
    private static final String LIST_A = "IT-USER1-A";
    private static final String LIST_B = "IT-USER1-B";

    /** The addresses a mailing list queues its mails to (what {@code User.computeInternetAddress()} gives). */
    private static final String LEAVER_ADDRESS = "Test " + LEAVER + " <" + LEAVER + "@test.niord>";
    private static final String STAYER_ADDRESS = "Test " + STAYER + " <" + STAYER + "@test.niord>";

    /** The mails: queued for the leaver alone, queued for both, sent to the leaver, queued for the stayer alone. */
    private static final String MAIL_TO_LEAVER = "IT-USER1 queued for the leaver";
    private static final String MAIL_TO_BOTH = "IT-USER1 queued for both";
    private static final String MAIL_SENT = "IT-USER1 sent to the leaver";
    private static final String MAIL_TO_STAYER = "IT-USER1 queued for the stayer";
    /** Held under the LOG mail filter: not sent, and a system administrator may still send them again */
    private static final String MAIL_HELD_FOR_LEAVER = "IT-USER1 held for the leaver";
    private static final String MAIL_HELD_FOR_BOTH = "IT-USER1 held for both";
    /** Failed after an attempt: not sent, and a system administrator may still send them again */
    private static final String MAIL_FAILED_FOR_LEAVER = "IT-USER1 failed for the leaver";
    private static final String MAIL_FAILED_FOR_BOTH = "IT-USER1 failed for both";
    /** A record of a failure (Error with no attempt): never sent, so it keeps the addresses it names */
    private static final String MAIL_RECORD = "IT-USER1 Not sent: a record naming the leaver";

    @Autowired
    KeycloakIntegrationService keycloakIntegrationService;

    @PersistenceContext
    EntityManager em;

    private Object originalAuthServerUrl;

    @BeforeEach
    void createUsersListsAndMails() {
        originalAuthServerUrl = ReflectionTestUtils.getField(keycloakTarget(), "authServerUrl");
        Tx.requiringNew().run(() -> {
            User leaver = UserTestFactory.user(LEAVER);
            User stayer = UserTestFactory.user(STAYER);
            em.persist(leaver);
            em.persist(stayer);
            assertEquals(LEAVER_ADDRESS, leaver.computeInternetAddress());
            em.persist(list(LIST_A, leaver, stayer));
            em.persist(list(LIST_B, leaver));
            em.persist(mail(MAIL_TO_LEAVER, ScheduledMail.Status.PENDING, LEAVER_ADDRESS));
            em.persist(mail(MAIL_TO_BOTH, ScheduledMail.Status.PENDING, LEAVER_ADDRESS, STAYER_ADDRESS));
            em.persist(mail(MAIL_SENT, ScheduledMail.Status.SENT, LEAVER_ADDRESS));
            em.persist(mail(MAIL_TO_STAYER, ScheduledMail.Status.PENDING, STAYER_ADDRESS));
            em.persist(mail(MAIL_HELD_FOR_LEAVER, ScheduledMail.Status.HELD, LEAVER_ADDRESS));
            em.persist(mail(MAIL_HELD_FOR_BOTH, ScheduledMail.Status.HELD, LEAVER_ADDRESS, STAYER_ADDRESS));
            em.persist(failed(mail(MAIL_FAILED_FOR_LEAVER, ScheduledMail.Status.ERROR, LEAVER_ADDRESS)));
            em.persist(failed(mail(MAIL_FAILED_FOR_BOTH, ScheduledMail.Status.ERROR, LEAVER_ADDRESS, STAYER_ADDRESS)));
            em.persist(mail(MAIL_RECORD, ScheduledMail.Status.ERROR, LEAVER_ADDRESS));
        });
    }

    @AfterEach
    void removeUsersListsAndMails() {
        ReflectionTestUtils.setField(keycloakTarget(), "authServerUrl", originalAuthServerUrl);
        Tx.requiringNew().run(() -> {
            em.createQuery("select m from ScheduledMail m where m.subject like 'IT-USER1 %'", ScheduledMail.class)
                    .getResultList()
                    .forEach(em::remove);
            for (String id : List.of(LIST_A, LIST_B)) {
                em.createNamedQuery("MailingList.findByMailingListId", MailingList.class)
                        .setParameter("mailingListId", id)
                        .getResultList()
                        .forEach(em::remove);
            }
            em.flush();
            for (String username : List.of(LEAVER, STAYER)) {
                em.createNamedQuery("User.findByUsername", User.class)
                        .setParameter("username", username)
                        .getResultList()
                        .forEach(em::remove);
            }
        });
    }

    /** The detail of the newest record of the thing, which has the action and the login of the caller */
    private Object lastRecord(ChangeKind kind, String objectKey, ChangeAction action) {
        ChangeRecord record = em.createQuery("select c from ChangeRecord c where c.kind = :kind and c.objectKey = :key"
                        + " order by c.id desc", ChangeRecord.class)
                .setParameter("kind", kind).setParameter("key", objectKey).setMaxResults(1).getSingleResult();
        assertEquals(action, record.getAction());
        assertEquals("sysadmin", record.getUsername());
        return record.getDetail() == null ? Map.of() : record.getDetail();
    }

    @Test
    void deletingAUserStopsEveryMailToTheUser() throws Exception {
        try (KeycloakAdminStub keycloak = KeycloakAdminStub.start().withUser(KEYCLOAK_ID, LEAVER)) {
            pointKeycloakAt(keycloak.baseUrl());

            deleteLeaver().statusCode(204);

            assertEquals(List.of("GET", "DELETE"), keycloakCalls(keycloak.http()),
                    "the account is read for its user name, then deleted");
        }

        assertStoppedMailingTheLeaver();

        // Who deleted the user is recorded, and so are the lists the user went off
        assertEquals(Map.of(), lastRecord(ChangeKind.USER, LEAVER, ChangeAction.DELETED));
        assertEquals(Map.of("users", Map.of("removed", List.of(LEAVER))),
                lastRecord(ChangeKind.MAILING_LIST, LIST_B, ChangeAction.UPDATED));

        // The Manage Recipients drawer offers only users with an address
        given().auth().oauth2(accessToken())
                .when().get("/rest/mailing-lists/mailing-list/" + LIST_B + "/users")
                .then().statusCode(200)
                .body("availableRecipients.username", not(hasItem(LEAVER)))
                .body("availableRecipients.username", hasItem(STAYER));
    }

    /**
     * A page opened before the user was deleted still names the user, with the address the user had. The kept record
     * is no recipient: the drawer's save stores the others, and Join is refused with the reason.
     */
    @Test
    void aDeletedUserIsNotMadeARecipientAgain() throws Exception {
        try (KeycloakAdminStub keycloak = KeycloakAdminStub.start().withUser(KEYCLOAK_ID, LEAVER)) {
            pointKeycloakAt(keycloak.baseUrl());
            deleteLeaver().statusCode(204);
        }

        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(List.of(userBody(LEAVER), userBody(STAYER)))
                .when().put("/rest/mailing-lists/mailing-list/" + LIST_B + "/users")
                .then().statusCode(200)
                .body("selectedRecipients.username", equalTo(List.of(STAYER)));
        assertEquals(List.of(STAYER), Tx.requiringNew().call(() -> recipients(LIST_B)));

        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(Map.of("user", userBody(LEAVER), "recipient", true))
                .when().put("/rest/mailing-lists/mailing-list/" + LIST_B + "/update-status")
                .then().statusCode(400)
                .body("detail", containsString("no e-mail address for the user " + LEAVER));
        assertEquals(List.of(STAYER), Tx.requiringNew().call(() -> recipients(LIST_B)));
    }

    /** A list that already holds such a record can be read, and the record can be taken off, in both ways */
    @Test
    void aRecipientWithoutAnAddressCanBeTakenOffTheList() {
        Tx.requiringNew().run(() -> user(LEAVER).setEmail(null));

        given().auth().oauth2(accessToken())
                .when().get("/rest/mailing-lists/mailing-list/" + LIST_A + "/users")
                .then().statusCode(200)
                .body("selectedRecipients.username", hasItem(LEAVER));

        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(Map.of("user", userBody(LEAVER), "recipient", false))
                .when().put("/rest/mailing-lists/mailing-list/" + LIST_B + "/update-status")
                .then().statusCode(200).body(equalTo("true"));
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(List.of(userBody(STAYER)))
                .when().put("/rest/mailing-lists/mailing-list/" + LIST_A + "/users")
                .then().statusCode(200)
                .body("selectedRecipients.username", equalTo(List.of(STAYER)));

        Tx.requiringNew().run(() -> {
            assertEquals(List.of(STAYER), recipients(LIST_A));
            assertEquals(List.of(), recipients(LIST_B));
        });
    }

    /** The user as a page read it before the user was deleted */
    private static Map<String, Object> userBody(String username) {
        return Map.of("username", username, "email", username + "@test.niord");
    }

    @Test
    void whenKeycloakCannotReadTheAccountNothingChanges() throws Exception {
        // A Keycloak that answers 404 to everything: the account cannot be read, so it is not deleted
        try (KeycloakAdminStub keycloak = KeycloakAdminStub.start()) {
            pointKeycloakAt(keycloak.baseUrl() + "/nowhere");

            deleteLeaver().statusCode(404);
        }

        Tx.requiringNew().run(() -> {
            assertEquals(List.of(LEAVER, STAYER), recipients(LIST_A));
            assertEquals(List.of(LEAVER), recipients(LIST_B));
            assertEquals(LEAVER + "@test.niord", user(LEAVER).getEmail());
            assertEquals(List.of(LEAVER_ADDRESS), addresses(MAIL_TO_LEAVER));
            assertEquals(List.of(LEAVER_ADDRESS, STAYER_ADDRESS), addresses(MAIL_TO_BOTH));
        });
    }

    @Test
    void aFailedKeycloakDeleteIsRepairedByDeletingAgain() throws Exception {
        // A Keycloak that reads the account but fails its delete. When the delete reaches it, Niord's part is committed.
        AtomicReference<Object> atTheDelete = new AtomicReference<>();
        try (HttpStub keycloak = HttpStub.start()) {
            keycloak.respond(request -> {
                // The roles are read before anything changes: the account holds none
                if (request.path().equals("/admin/realms/niord/clients")) {
                    return HttpStub.StubResponse.json("[{\"id\":\"rm\",\"clientId\":\"realm-management\"}]");
                }
                if (request.path().equals(KEYCLOAK_USER_PATH + "/role-mappings/clients/rm/composite")) {
                    return HttpStub.StubResponse.json("[]");
                }
                if (!request.path().equals(KEYCLOAK_USER_PATH)) {
                    return HttpStub.StubResponse.status(404);
                }
                if (request.method().equals("GET")) {
                    return HttpStub.StubResponse.json(
                            "{\"id\":\"" + KEYCLOAK_ID + "\",\"username\":\"" + LEAVER + "\"}");
                }
                try {
                    atTheDelete.set(Tx.requiringNew().call(() -> List.of(recipients(LIST_B), user(LEAVER).getEmail() == null)));
                } catch (RuntimeException e) {
                    atTheDelete.set(e);
                }
                return HttpStub.StubResponse.status(500);
            });
            pointKeycloakAt(keycloak.baseUrl());

            deleteLeaver().statusCode(500);

            assertEquals(List.of("GET", "DELETE"), keycloakCalls(keycloak));
            assertEquals(List.of(List.of(), true), atTheDelete.get(),
                    "Niord's part is committed before the account is deleted");
        }
        assertStoppedMailingTheLeaver();

        // The account is still there: deleting again reads it, finds nothing left to do in Niord, and deletes it
        try (KeycloakAdminStub keycloak = KeycloakAdminStub.start().withUser(KEYCLOAK_ID, LEAVER)) {
            pointKeycloakAt(keycloak.baseUrl());

            deleteLeaver().statusCode(204);

            assertEquals(List.of("GET", "DELETE"), keycloakCalls(keycloak.http()));
        }
        assertStoppedMailingTheLeaver();
    }

    /**
     * The leaver is off both lists and the queued, held and failed mails, the sent mail and the record of a failure
     * are as they were, and the stayer is untouched.
     */
    private void assertStoppedMailingTheLeaver() {
        Tx.requiringNew().run(() -> {
            assertEquals(List.of(STAYER), recipients(LIST_A), "the other recipient stays on the list");
            assertEquals(List.of(), recipients(LIST_B));

            assertNull(mailBySubject(MAIL_TO_LEAVER), "a queued mail with no recipient left is removed");
            assertEquals(List.of(STAYER_ADDRESS), addresses(MAIL_TO_BOTH));
            assertEquals(List.of(LEAVER_ADDRESS), addresses(MAIL_SENT), "a sent mail is history");
            assertEquals(List.of(STAYER_ADDRESS), addresses(MAIL_TO_STAYER));
            assertNull(mailBySubject(MAIL_HELD_FOR_LEAVER), "a held mail with no recipient left is removed");
            assertEquals(List.of(STAYER_ADDRESS), addresses(MAIL_HELD_FOR_BOTH), "a held mail loses the leaver");
            assertNull(mailBySubject(MAIL_FAILED_FOR_LEAVER), "a failed mail with no recipient left is removed");
            assertEquals(List.of(STAYER_ADDRESS), addresses(MAIL_FAILED_FOR_BOTH),
                    "a failed mail, which may be sent again, loses the leaver");
            assertEquals(List.of(LEAVER_ADDRESS), addresses(MAIL_RECORD), "a record of a failure is never sent");

            User leaver = user(LEAVER);
            assertNotNull(leaver, "the record stays, for the history the user made");
            assertNull(leaver.getEmail(), "the record keeps no address to mail");
            assertEquals(STAYER + "@test.niord", user(STAYER).getEmail());
        });
    }

    private ValidatableResponse deleteLeaver() {
        return given().auth().oauth2(accessToken())
                .when().delete("/rest/users/kc-user/" + KEYCLOAK_ID)
                .then();
    }

    /** Points the service object behind the proxy at the given Keycloak. */
    private void pointKeycloakAt(String url) {
        ReflectionTestUtils.setField(keycloakTarget(), "authServerUrl", url);
    }

    private KeycloakIntegrationService keycloakTarget() {
        return AopTestUtils.getTargetObject(keycloakIntegrationService);
    }

    /** The methods of the calls on the leaver's account, in order. */
    private static List<String> keycloakCalls(HttpStub keycloak) {
        return keycloak.requests().stream()
                .filter(r -> r.path().equals(KEYCLOAK_USER_PATH))
                .map(HttpStub.RecordedRequest::method)
                .toList();
    }

    private static MailingList list(String mailingListId, User... users) {
        MailingList mailingList = new MailingList();
        mailingList.setMailingListId(mailingListId);
        mailingList.setActive(true);
        mailingList.createDesc("en").setName(mailingListId);
        mailingList.getUsers().addAll(List.of(users));
        return mailingList;
    }

    private static ScheduledMail mail(String subject, ScheduledMail.Status status, String... addresses) throws Exception {
        ScheduledMail mail = new ScheduledMail();
        mail.setSubject(subject);
        mail.setHtmlContents("<p>" + subject + "</p>");
        mail.setStatus(status);
        mail.setSendDate(new Date(System.currentTimeMillis() + 24L * 60 * 60 * 1000));
        for (String address : addresses) {
            mail.addRecipient(new ScheduledMailRecipient(TO, address));
        }
        return mail;
    }

    /** The mail as one the sender job gave up after an attempt: a system administrator may send it again */
    private static ScheduledMail failed(ScheduledMail mail) {
        mail.setAttempts(1);
        return mail;
    }

    /** The user names of the list's recipients, sorted. */
    private List<String> recipients(String mailingListId) {
        return em.createNamedQuery("MailingList.findByMailingListId", MailingList.class)
                .setParameter("mailingListId", mailingListId)
                .getSingleResult()
                .getUsers().stream()
                .map(User::getUsername)
                .sorted()
                .toList();
    }

    private User user(String username) {
        return em.createNamedQuery("User.findByUsername", User.class)
                .setParameter("username", username)
                .getSingleResult();
    }

    private ScheduledMail mailBySubject(String subject) {
        return em.createQuery("select m from ScheduledMail m where m.subject = :subject", ScheduledMail.class)
                .setParameter("subject", subject)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    /** The addresses of the mail's recipients, sorted. */
    private List<String> addresses(String subject) {
        return mailBySubject(subject).getRecipients().stream()
                .map(ScheduledMailRecipient::getAddress)
                .sorted()
                .toList();
    }
}
