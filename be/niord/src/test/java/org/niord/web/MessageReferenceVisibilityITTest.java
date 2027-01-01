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

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.message.Message;
import org.niord.core.message.MessageDesc;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageService;
import org.niord.core.message.MessageVisibility;
import org.niord.core.message.Reference;
import org.niord.model.message.MessageVo;
import org.niord.model.message.ReferenceType;
import org.niord.model.message.ReferenceVo;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A published message with four references: to a published message, to a draft by its uid and by its short id, and to an
 * id Niord does not know. An answer holds the references to messages its reader may read, and to unknown ids, on every
 * way a message is given out ({@link MessageVisibility}); the stored message keeps all four.
 * <p>
 * The rows are committed, since the requests run in transactions of their own, and removed after each test. The publish
 * date lies in 2001, so that the number the series gives comes from that year's sequence.
 */
class MessageReferenceVisibilityITTest extends ITTest {

    @Autowired
    MessageService messageService;

    @Autowired
    MessageVisibility messageVisibility;

    @PersistenceContext
    EntityManager em;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    private final List<Integer> created = new ArrayList<>();

    private String uid;

    private String publicId;

    private String draftUid;

    private String draftShortId;

    private String unknownId;

    @BeforeEach
    void aPublishedMessageWithFourReferences() throws Exception {
        String unique = String.valueOf(System.nanoTime());
        publicId = publish(create("Referenced " + unique, null, List.of())).getShortId();
        draftUid = create("Draft " + unique, null, List.of()).getUid();
        draftShortId = "IT-REF-" + unique;
        create("Draft with a short id " + unique, draftShortId, List.of());
        unknownId = "IT-OLD-" + unique;
        uid = publish(create("Referring " + unique, null,
                List.of(publicId, draftUid.toUpperCase(Locale.ROOT), draftShortId, unknownId))).getUid();
    }

    @AfterEach
    void removeTheMessages() {
        Tx.requiringNew().run(() -> {
            em.createQuery("delete from MessageHistory mh where mh.message.id in (:ids)")
                    .setParameter("ids", created).executeUpdate();
            created.forEach(id -> em.remove(em.find(Message.class, id)));
        });
        created.clear();
    }

    private Message create(String title, String shortId, List<String> references) throws Exception {
        Message message = new Message();
        message.setMessageSeries(new MessageSeries("dma-nw"));
        message.setType(Type.COASTAL_WARNING);
        message.setAutoTitle(false);
        message.setShortId(shortId);
        message.setPublishDateFrom(publishDate());
        MessageDesc desc = message.createDesc("en");
        desc.setTitle(title);
        for (String messageId : references) {
            Reference reference = new Reference();
            reference.setMessageId(messageId);
            reference.setType(ReferenceType.REFERENCE);
            message.addReference(reference);
        }
        Message stored = messageService.createMessage(message);
        created.add(stored.getId());
        return stored;
    }

    private static Date publishDate() {
        return new GregorianCalendar(2001, Calendar.JUNE, 15, 12, 0).getTime();
    }

    /** In one transaction, so that no scheduled job sees the message in between */
    private Message publish(Message message) {
        return Tx.requiringNew().call(() -> {
            messageService.updateStatus(message.getUid(), Status.VERIFIED);
            return messageService.updateStatus(message.getUid(), Status.PUBLISHED);
        });
    }

    private List<String> shown() {
        return List.of(publicId, unknownId);
    }

    private List<String> all() {
        return List.of(publicId, draftUid.toUpperCase(Locale.ROOT), draftShortId, unknownId);
    }

    private void assertStoredReferencesAreKept() {
        assertEquals(all(), Tx.requiringNew().call(() -> em.createQuery(
                        "select r.messageId from Reference r where r.message.uid = :uid order by r.indexNo", String.class)
                .setParameter("uid", uid).getResultList()));
    }

    @Test
    void aMessageIsReadWithTheReferencesTheReaderMayFollow() {
        given().when().get("/rest/messages/message/" + uid)
                .then().statusCode(200).body("references.messageId", is(shown()));
        given().auth().oauth2(accessToken()).header("NiordDomain", "niord-nm")
                .when().get("/rest/messages/message/" + uid)
                .then().statusCode(200).body("references.messageId", is(shown()));
        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw")
                .when().get("/rest/messages/message/" + uid)
                .then().statusCode(200).body("references.messageId", is(all()));

        // What the editor loads, and saves again, holds every reference
        given().auth().oauth2(accessToken()).header("NiordDomain", "niord-nw")
                .when().get("/rest/messages/editable-message/" + uid)
                .then().statusCode(200).body("references.messageId", is(all()));
        assertStoredReferencesAreKept();
    }

    @Test
    void aSearchGivesTheReferencesTheReaderMayFollow() {
        String references = "data.find { it.id == '" + uid + "' }.references.messageId";
        given().queryParam("maxSize", 1000)
                .when().get("/rest/messages/search")
                .then().statusCode(200).body(references, is(shown()));
        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw").queryParam("maxSize", 1000)
                .when().get("/rest/messages/search")
                .then().statusCode(200).body(references, is(all()));
    }

    /** The public API answers everybody alike, a signed-in user of the message's domain too */
    @Test
    void thePublicApiGivesReferencesToPublicMessagesOnly() {
        for (boolean signedIn : new boolean[] { false, true }) {
            given().headers(signedIn
                            ? Map.of("Authorization", "Bearer " + accessToken(), "NiordDomain", "niord-nw")
                            : Map.of())
                    .when().get("/rest/public/v1/message/" + uid)
                    .then().statusCode(200).body("references.messageId", is(shown()));
            given().headers(signedIn
                            ? Map.of("Authorization", "Bearer " + accessToken(), "NiordDomain", "niord-nw")
                            : Map.of())
                    .queryParam("messageSeries", "dma-nw")
                    .when().get("/rest/public/v1/messages")
                    .then().statusCode(200)
                    .body("find { it.id == '" + uid + "' }.references.messageId", is(shown()));
        }
        assertStoredReferencesAreKept();
    }

    @Test
    void aReferenceShowsOnceItsMessageIsPublished() throws Exception {
        Message draft = create("Later " + System.nanoTime(), null, List.of());
        String referring = publish(create("Only one " + System.nanoTime(), null, List.of(draft.getUid()))).getUid();

        given().when().get("/rest/messages/message/" + referring)
                .then().statusCode(200).body("references", nullValue());
        publish(draft);
        given().when().get("/rest/messages/message/" + referring)
                .then().statusCode(200).body("references.messageId", is(List.of(draft.getUid())));
    }

    /**
     * A cancelling reference that holds a UID tells the short id of its message while that message is everybody's to
     * read, and in no other status, not even to a user of the message's domain. Any other reference, and one that
     * holds a short id, tells nothing but what it holds.
     */
    @Test
    void aCancellingReferenceTellsTheShortIdOfAPublicMessageOnly() throws Exception {
        String shortId = "IT-SHOWN-" + System.nanoTime();
        Message target = create("Cancelled " + shortId, shortId, List.of());
        Message referring = create("Cancelling " + shortId, null, List.of(target.getUid(), target.getUid(), shortId));
        Tx.requiringNew().run(() -> {
            List<Reference> references = em.find(Message.class, referring.getId()).getReferences();
            references.get(0).setType(ReferenceType.CANCELLATION);
            references.get(2).setType(ReferenceType.CANCELLATION);
        });

        for (Status status : Status.values()) {
            Tx.requiringNew().run(() -> em.createNativeQuery(
                            "update public.\"Message\" set status = ?1 where id = ?2")
                    .setParameter(1, status.name()).setParameter(2, target.getId()).executeUpdate());
            List<String> shown = Tx.requiringNew().call(() -> em.find(Message.class, referring.getId())
                    .toVo(MessageVo.class, Message.MESSAGE_DETAILS_FILTER).getReferences().stream()
                    .map(ReferenceVo::getShortId).toList());
            assertEquals(Arrays.asList(status.isPublic() ? shortId : null, null, null), shown, status.name());
        }
    }

    @Test
    void theReferencesOfAWholeAnswerAreLookedUpInOneQuery() {
        List<MessageVo> messages = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            MessageVo message = new MessageVo();
            message.setReferences(List.of(reference(i % 2 == 0 ? draftUid : draftShortId), reference("IT-NONE-" + i)));
            messages.add(message);
        }
        messages.add(new MessageVo());

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            // Counted by the query itself: the statistics are the application's, with the work of its other threads
            long before = referenceLookUps(statistics);
            messageVisibility.dropHiddenReferences(messages, Set.of());
            assertEquals(1, referenceLookUps(statistics) - before, () -> List.of(statistics.getQueries()).toString());
        } finally {
            statistics.setStatisticsEnabled(wasEnabled);
        }

        for (int i = 0; i < 100; i++) {
            assertEquals(List.of("IT-NONE-" + i),
                    messages.get(i).getReferences().stream().map(ReferenceVo::getMessageId).toList());
        }
        assertNull(messages.getLast().getReferences());
    }

    private static long referenceLookUps(Statistics statistics) {
        return Arrays.stream(statistics.getQueries())
                .filter(query -> query.contains("lower(m.uid) in"))
                .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionCount())
                .sum();
    }

    private static ReferenceVo reference(String messageId) {
        ReferenceVo reference = new ReferenceVo();
        reference.setMessageId(messageId);
        reference.setType(ReferenceType.REFERENCE);
        return reference;
    }
}
