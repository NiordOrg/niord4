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

import io.restassured.response.ValidatableResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.util.UidUtils;
import org.niord.model.message.Status;
import org.niord.test.ITTest;
import org.niord.test.Tx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A save of a published message cannot take away its short id or its last title: a message has both when it is
 * published, and readers find and name it by them. The save is refused with a reason and changes nothing. A message
 * that lacks one already can still be saved, a draft can lose both, and one title of several can go.
 *
 * <p>{@code dma-fa} of the seed is a series numbered by hand, whose messages keep the short id of the request body.
 */
class MessageRestServicePublishedIdAndTitleITTest extends ITTest {

    private static final String NO_ID = "A published message must keep its ID";
    private static final String NO_TITLE = "A published message must keep a title";

    @PersistenceContext
    EntityManager em;

    private String uid;
    private String shortId;

    @BeforeEach
    void createTheMessage() {
        uid = UidUtils.newUid();
        shortId = "IT-" + uid.substring(0, 8);
        given().auth().oauth2(accessToken()).header("NiordDomain", "niord-fa").contentType("application/json")
                .body(body("DRAFT", shortId, "Title", "Titel"))
                .when().post("/rest/messages/message")
                .then().statusCode(200);
    }

    @AfterEach
    void deleteTheMessage() {
        Tx.requiringNew().run(() -> {
            em.createQuery("delete from MessageHistory mh where mh.message.uid = :uid")
                    .setParameter("uid", uid).executeUpdate();
            em.createQuery("select m from Message m where m.uid = :uid")
                    .setParameter("uid", uid).getResultStream().findFirst().ifPresent(em::remove);
        });
    }

    @Test
    void aSaveThatTakesTheIdOfAPublishedMessageIsRefused() {
        store(Status.PUBLISHED);
        for (String none : Arrays.asList(null, "", "  ")) {
            save(body("PUBLISHED", none, "Changed", "Titel")).statusCode(400).body("detail", is(NO_ID));
        }
        assertEquals(shortId, storedShortId());
        assertEquals(List.of("Title", "Titel"), storedTitles(), "nothing of the save is kept");
    }

    @Test
    void aSaveThatTakesTheLastTitleOfAPublishedMessageIsRefused() {
        store(Status.PUBLISHED);
        save(body("PUBLISHED", shortId, null, null)).statusCode(400).body("detail", is(NO_TITLE));
        save(body("PUBLISHED", shortId, " ", "")).statusCode(400).body("detail", is(NO_TITLE));
        assertEquals(List.of("Title", "Titel"), storedTitles());

        // The title Niord makes itself can come out empty too: this message has no area, and here no subject
        Map<String, Object> automatic = body("PUBLISHED", shortId, "Title", "Titel");
        automatic.put("autoTitle", true);
        automatic.put("parts", new ArrayList<>());
        save(automatic).statusCode(400).body("detail", is(NO_TITLE));
        assertEquals(List.of("Title", "Titel"), storedTitles());
    }

    @Test
    void aTitleNiordMakesItselfCountsAndSoDoesOneOfSeveral() {
        store(Status.PUBLISHED);
        save(body("PUBLISHED", shortId, "Title", null)).statusCode(200);

        Map<String, Object> automatic = body("PUBLISHED", shortId, "Title", null);
        automatic.put("autoTitle", true);
        save(automatic).statusCode(200);
        assertEquals(List.of("Subject."), storedTitles(), "the title is made from the subject");
    }

    @Test
    void anIdOrTitleOfAPublishedMessageCanBeChanged() {
        store(Status.PUBLISHED);
        shortId = shortId + "-b";
        save(body("PUBLISHED", shortId, "Other", "Andet")).statusCode(200);
        assertEquals(shortId, storedShortId());
        assertEquals(List.of("Other", "Andet"), storedTitles());
    }

    @Test
    void aPublishedMessageThatLacksThemAlreadyCanStillBeSaved() {
        save(body("DRAFT", null, null, null)).statusCode(200);
        store(Status.PUBLISHED);
        save(body("PUBLISHED", null, null, null)).statusCode(200);
        assertNull(storedShortId());
    }

    @Test
    void aDraftCanLoseBoth() {
        save(body("DRAFT", null, null, null)).statusCode(200);
        assertNull(storedShortId());
        assertEquals(List.of(), storedTitles());
    }

    private ValidatableResponse save(Map<String, Object> body) {
        return given().auth().oauth2(accessToken()).header("NiordDomain", "niord-fa").contentType("application/json")
                .body(body)
                .when().put("/rest/messages/message/" + uid)
                .then();
    }

    /** Sets the stored status directly: how the message was published does not matter here */
    private void store(Status status) {
        Tx.requiringNew().run(() -> em.createQuery("update Message m set m.status = :status where m.uid = :uid")
                .setParameter("status", status).setParameter("uid", uid).executeUpdate());
    }

    private Map<String, Object> body(String status, String shortId, String english, String danish) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("id", uid);
        msg.put("repoPath", UidUtils.uidToHashedFolderPath("messages", uid));
        msg.put("revision", 0);
        msg.put("mainType", "NM");
        msg.put("type", "MISCELLANEOUS_NOTICE");
        msg.put("status", status);
        msg.put("shortId", shortId);
        msg.put("autoTitle", false);
        msg.put("messageSeries", Map.of("seriesId", "dma-fa", "mainType", "NM"));
        Map<String, Object> part = new HashMap<>();
        part.put("type", "DETAILS");
        part.put("descs", List.of(Map.of("lang", "en", "subject", "Subject", "details", "Body")));
        msg.put("parts", List.of(part));
        List<Map<String, Object>> descs = new ArrayList<>();
        for (List<String> title : List.of(Arrays.asList("en", english), Arrays.asList("da", danish))) {
            Map<String, Object> desc = new HashMap<>();
            desc.put("lang", title.get(0));
            desc.put("title", title.get(1));
            descs.add(desc);
        }
        msg.put("descs", descs);
        return msg;
    }

    private String storedShortId() {
        return Tx.requiringNew().call(() ->
                em.createQuery("select m.shortId from Message m where m.uid = :uid", String.class)
                        .setParameter("uid", uid).getResultList().get(0));
    }

    /** The stored titles, English first */
    private List<String> storedTitles() {
        return Tx.requiringNew().call(() ->
                em.createQuery("select d.title from MessageDesc d where d.entity.uid = :uid and d.title is not null "
                                + "order by d.lang desc", String.class)
                        .setParameter("uid", uid).getResultList());
    }
}
