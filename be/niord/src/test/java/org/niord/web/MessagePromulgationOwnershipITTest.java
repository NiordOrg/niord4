/*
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

import io.restassured.response.Response;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.niord.core.domain.DomainLookupService;
import org.niord.core.geojson.Feature;
import org.niord.core.geojson.FeatureCollection;
import org.niord.core.message.Message;
import org.niord.core.message.MessageHistory;
import org.niord.core.message.MessagePart;
import org.niord.core.message.MessagePartDesc;
import org.niord.core.message.MessageQueryService;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageService;
import org.niord.core.promulgation.AudioMessagePromulgation;
import org.niord.core.promulgation.BaseMessagePromulgation;
import org.niord.core.promulgation.NavtexMessagePromulgation;
import org.niord.core.promulgation.PromulgationType;
import org.niord.core.promulgation.PromulgationTypeService;
import org.niord.core.repo.RepoStore;
import org.niord.core.util.UidUtils;
import org.niord.model.message.MessagePartType;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A message's save changes only the message's own promulgations and geometry, and adds only promulgation types that are
 * active for its message series. Anything else is a 400, and nothing of any message is changed.
 *
 * <p>In the seed the active types, {@code navtex} and {@code audio}, belong to the domain niord-nw (series dma-nw); a
 * test that needs a type of niord-nm (series dma-nm) makes one.
 */
class MessagePromulgationOwnershipITTest extends ITTest {

    private static final String NAVTEX = "navtex";
    private static final String AUDIO = "audio";
    private static final String CHANGED = "IT-OWN CHANGED TEXT";

    @Autowired
    MessageService messageService;

    @Autowired
    MessageQueryService messageQueryService;

    @Autowired
    PromulgationTypeService promulgationTypeService;

    @Autowired
    RepoStore store;

    @Autowired
    DomainLookupService domainLookupService;

    @PersistenceContext
    EntityManager em;

    private final List<String> uids = new ArrayList<>();
    private final List<String> typeIds = new ArrayList<>();

    /** What the database holds of a message: its promulgations by id, and its first part's subject and geometry */
    private record State(Status status, int version, String subject, Map<Integer, String> promulgations,
                         String collectionUid, Map<String, String> positions) {
    }

    @AfterEach
    void removeMessages() {
        for (String uid : uids) {
            Tx.requiringNew().run(() -> {
                Message m = messageQueryService.findByUid(uid);
                if (m != null) {
                    em.createNamedQuery("MessageHistory.findByMessageId", MessageHistory.class)
                            .setParameter("messageId", m.getId()).getResultList().forEach(em::remove);
                    em.remove(m);
                }
            });
            store.deleteFolder(UidUtils.uidToHashedFolderPath("messages", uid));
        }
        uids.clear();
        typeIds.forEach(promulgationTypeService::deletePromulgationType);
        typeIds.clear();
    }

    // ------------------------------------------------------------------------------------------- //
    // The promulgations of an update
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anUpdateNamingAPromulgationOfAPublishedMessageOfAnotherDomainIsRefused() {
        assertUpdateRefused(storedMessage("dma-nm", Type.TEMPORARY_NOTICE, Status.PUBLISHED));
    }

    @Test
    void anUpdateNamingAPromulgationOfAVerifiedMessageOfAnotherDomainIsRefused() {
        assertUpdateRefused(storedMessage("dma-nm", Type.TEMPORARY_NOTICE, Status.VERIFIED));
    }

    @Test
    void anUpdateNamingAPromulgationOfAnotherMessageOfTheSameDomainIsRefused() {
        assertUpdateRefused(storedMessage("dma-nw", Type.COASTAL_WARNING, Status.PUBLISHED));
    }

    @Test
    void anUpdateNamingAPromulgationThatDoesNotExistIsRefused() {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        State before = state(own);

        update(own, promulgation(Integer.MAX_VALUE, NAVTEX)).then().statusCode(400);

        assertEquals(before, state(own));
    }

    @Test
    void anUpdateNamingAnOwnPromulgationTwiceOrAsAnotherKindIsRefused() {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        State before = state(own);
        Integer id = navtexId(own);

        update(own, promulgation(id, NAVTEX), promulgation(id, NAVTEX)).then().statusCode(400);
        update(own, promulgation(id, AUDIO)).then().statusCode(400);

        assertEquals(before, state(own));
    }

    @Test
    void anUpdateChangesTheOwnPromulgationAndKeepsItsRow() {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        Integer id = navtexId(own);

        update(own, promulgation(id, NAVTEX)).then().statusCode(200);

        assertEquals(Map.of(id, NAVTEX + " " + CHANGED), state(own).promulgations());
    }

    @Test
    void anUpdateAddsANewPromulgationAndRemovesTheOneLeftOut() {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        Integer id = navtexId(own);

        update(own, promulgation(null, AUDIO)).then().statusCode(200);

        Map<Integer, String> after = state(own).promulgations();
        assertEquals(List.of(AUDIO + " " + CHANGED), List.copyOf(after.values()));
        assertFalse(after.containsKey(id), "a new row");
        assertNull(Tx.requiringNew().call(() -> em.find(BaseMessagePromulgation.class, id)), "the row left out is gone");
    }

    // ------------------------------------------------------------------------------------------- //
    // The promulgations of a create
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aCreateGivesTheMessageItsOwnPromulgationWhateverIdTheBodyHas() {
        String other = storedMessage("dma-nw", Type.COASTAL_WARNING, Status.PUBLISHED);
        State before = state(other);
        Integer id = navtexId(other);

        String uid = newUid();
        create(body(uid, "dma-nw", promulgation(id, NAVTEX))).then().statusCode(200);

        Map<Integer, String> created = state(uid).promulgations();
        assertEquals(List.of(NAVTEX + " " + CHANGED), List.copyOf(created.values()));
        assertFalse(created.containsKey(id), "a row of its own");
        assertEquals(before, state(other));
    }

    // ------------------------------------------------------------------------------------------- //
    // The geometry
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aSaveNamingTheGeometryOfAnotherMessageIsRefused() {
        String other = storedMessage("dma-nm", Type.TEMPORARY_NOTICE, Status.PUBLISHED);
        State otherBefore = state(other);
        String otherFeature = otherBefore.positions().keySet().iterator().next();
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        State ownBefore = state(own);

        String[][] geometries = {
                {otherBefore.collectionUid(), newUuid()},
                {newUuid(), otherFeature},
                {ownBefore.collectionUid(), otherFeature}};
        for (String[] g : geometries) {
            Map<String, Object> update = body(own, "dma-nw");
            withGeometry(update, g[0], g[1]);
            update(update).then().statusCode(400);
            assertEquals(ownBefore, state(own));
            assertEquals(otherBefore, state(other));

            String uid = newUid();
            Map<String, Object> create = body(uid, "dma-nw");
            withGeometry(create, g[0], g[1]);
            create(create).then().statusCode(400);
            assertFalse(exists(uid), "a refused message is not stored");
            assertEquals(ownBefore, state(own));
            assertEquals(otherBefore, state(other));
        }
    }

    @Test
    void anUpdateAddsAFeatureToTheOwnCollectionAndKeepsTheUids() {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        State before = state(own);
        String kept = before.positions().keySet().iterator().next();
        String added = newUuid();

        Map<String, Object> update = body(own, "dma-nw");
        withGeometry(update, before.collectionUid(), kept, added);
        update(update).then().statusCode(200);

        State after = state(own);
        assertEquals(before.collectionUid(), after.collectionUid());
        assertEquals(new TreeMap<>(Map.of(kept, "POINT (1 2)", added, "POINT (1 2)")), after.positions());
    }

    @Test
    void aBlankUidCountsAsNoneAndGivesTheFeatureAUidOfItsOwn() {
        String uid = newUid();
        Map<String, Object> create = body(uid, "dma-nw");
        withGeometry(create, "", "", " ");
        create(create).then().statusCode(200);

        State created = state(uid);
        assertFalse(created.collectionUid().isBlank(), "the collection has a uid");
        assertEquals(2, created.positions().size(), "each feature has a uid of its own");
        assertTrue(created.positions().keySet().stream().noneMatch(String::isBlank), created.positions().toString());

        String kept = created.positions().keySet().iterator().next();
        Map<String, Object> update = body(uid, "dma-nw");
        withGeometry(update, created.collectionUid(), kept, "", " ");
        update(update).then().statusCode(200);

        State updated = state(uid);
        assertEquals(created.collectionUid(), updated.collectionUid());
        assertEquals(3, updated.positions().size(), "each feature has a uid of its own");
        assertTrue(updated.positions().containsKey(kept), "the named feature keeps its uid");
        assertTrue(updated.positions().keySet().stream().noneMatch(String::isBlank), updated.positions().toString());
    }

    // ------------------------------------------------------------------------------------------- //
    // The promulgation types
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aTypeOfAnotherDomainIsRefusedAndNothingIsStored() {
        String foreignType = nmType();
        String uid = newUid();
        create(body(uid, "dma-nw", promulgation(null, foreignType))).then().statusCode(400)
                .body("detail", containsString(foreignType));
        assertFalse(exists(uid), "a refused message is not stored");

        create(body(uid, "dma-nw", promulgation(null, AUDIO))).then().statusCode(200);
        State before = state(uid);
        assertEquals(List.of(AUDIO + " " + CHANGED), List.copyOf(before.promulgations().values()));

        update(uid, promulgation(null, foreignType)).then().statusCode(400)
                .body("detail", containsString(foreignType));
        assertEquals(before, state(uid));
    }

    @Test
    void aTypeTheMessageAlreadyHasStaysWhenItIsNoLongerActive() {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        Integer id = navtexId(own);
        setNavtexActive(false);
        try {
            update(own, promulgation(id, NAVTEX)).then().statusCode(200);
            assertEquals(Map.of(id, NAVTEX + " " + CHANGED), state(own).promulgations());

            String uid = newUid();
            create(body(uid, "dma-nw", promulgation(null, NAVTEX))).then().statusCode(400);
            assertFalse(exists(uid), "a new message does not get the type");
        } finally {
            setNavtexActive(true);
        }
    }

    @Test
    void aCopyKeepsOnlyThePromulgationTypesOfTheOwnDomain() {
        String nmType = nmType();
        String other = storedMessage("dma-nw", Type.COASTAL_WARNING, Status.PUBLISHED);
        Tx.requiringNew().run(() -> {
            AudioMessagePromulgation audio = new AudioMessagePromulgation();
            audio.setType(promulgationTypeService.getPromulgationType(nmType));
            audio.setPromulgate(true);
            audio.setText("IT-own audio");
            messageQueryService.findByUid(other).addPromulgation(audio);
        });

        List<Map<String, Object>> copied = given().auth().oauth2(accessToken()).header("NiordDomain", "niord-nm")
                .when().get("/rest/messages/copy-message-template/" + other)
                .then().statusCode(200).extract().path("promulgations");

        assertEquals(1, copied.size(), "the types of niord-nm: " + copied);
        assertEquals(nmType, ((Map<?, ?>) copied.getFirst().get("type")).get("typeId"));
        assertNull(copied.getFirst().get("id"), "a new promulgation");
    }

    // ------------------------------------------------------------------------------------------- //
    // Helpers
    // ------------------------------------------------------------------------------------------- //

    /** An update of an own draft that names the other message's promulgation is a 400, and neither message changes */
    private void assertUpdateRefused(String other) {
        String own = storedMessage("dma-nw", Type.LOCAL_WARNING, Status.DRAFT);
        State ownBefore = state(own);
        State otherBefore = state(other);
        assertNotEquals(navtexId(own), navtexId(other));

        update(own, promulgation(navtexId(other), NAVTEX)).then().statusCode(400);

        assertEquals(otherBefore, state(other), "the other message keeps its promulgation, text and status");
        assertEquals(ownBefore, state(own), "nothing of the refused save is stored");
    }

    /** A committed message with one position and a NAVTEX promulgation, taken to the given status */
    private String storedMessage(String series, Type type, Status status) {
        String uid = Tx.requiringNew().call(() -> {
            Message m = new Message();
            m.setMessageSeries(new MessageSeries(series));
            m.setType(type);
            m.setPublishDateFrom(publishDate(status));
            MessagePart part = new MessagePart(MessagePartType.DETAILS);
            MessagePartDesc desc = part.createDesc("en");
            desc.setSubject("stored subject");
            desc.setDetails("details");
            FeatureCollection fc = new FeatureCollection();
            Feature f = new Feature();
            f.setGeometry(new GeometryFactory().createPoint(new Coordinate(11, 55)));
            fc.addFeature(f);
            part.setGeometry(fc);
            m.addPart(part);
            m.createDesc("en").setTitle("IT-own message");
            NavtexMessagePromulgation navtex = new NavtexMessagePromulgation();
            navtex.setType(promulgationTypeService.getPromulgationType(NAVTEX));
            navtex.setPromulgate(true);
            navtex.setText("IT-own stored text");
            m.addPromulgation(navtex);
            String created = messageService.createMessage(m).getUid();
            if (status != Status.DRAFT) {
                messageService.updateStatus(created, Status.VERIFIED);
            }
            if (status == Status.PUBLISHED) {
                messageService.updateStatus(created, Status.PUBLISHED);
            }
            return created;
        });
        uids.add(uid);
        return uid;
    }

    /** A committed, active type of the audio service that belongs to niord-nm only */
    private String nmType() {
        String typeId = "it-nm-" + System.nanoTime();
        Tx.requiringNew().run(() -> {
            PromulgationType type = new PromulgationType();
            type.setTypeId(typeId);
            type.setServiceId(AUDIO);
            type.setName(typeId);
            type.setActive(true);
            type.getDomains().add(domainLookupService.findByDomainId("niord-nm"));
            promulgationTypeService.createPromulgationType(type);
        });
        typeIds.add(typeId);
        return typeId;
    }

    /**
     * A far-past date, so that a number given at publication stays out of the current year's sequence; for a message
     * that stays VERIFIED a far-future one, which no publication of due messages finds
     */
    private static Date publishDate(Status status) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(status == Status.VERIFIED ? 2999 : 2001, Calendar.JUNE, 15, 12, 0, 0);
        return c.getTime();
    }

    private void setNavtexActive(boolean active) {
        Tx.requiringNew().run(() -> promulgationTypeService.getPromulgationType(NAVTEX).setActive(active));
    }

    private boolean exists(String uid) {
        return Tx.requiringNew().call(() -> messageQueryService.findByUid(uid) != null);
    }

    private Integer navtexId(String uid) {
        return state(uid).promulgations().keySet().iterator().next();
    }

    private State state(String uid) {
        return Tx.requiringNew().call(() -> {
            Message m = messageQueryService.findByUid(uid);
            Map<Integer, String> promulgations = new TreeMap<>();
            for (BaseMessagePromulgation<?> p : m.getPromulgations()) {
                String text = p instanceof NavtexMessagePromulgation n ? n.getText() : ((AudioMessagePromulgation) p).getText();
                promulgations.put(p.getId(), p.getType().getTypeId() + " " + text);
            }
            MessagePart part = m.getParts().getFirst();
            Map<String, String> positions = new TreeMap<>();
            if (part.getGeometry() != null) {
                part.getGeometry().getFeatures().forEach(f -> positions.put(f.getUid(), f.getGeometry().toText()));
            }
            return new State(m.getStatus(), m.getVersion(), part.getDesc("en").getSubject(), promulgations,
                    part.getGeometry() == null ? null : part.getGeometry().getUid(), positions);
        });
    }

    private String newUid() {
        String uid = UidUtils.newUid();
        uids.add(uid);
        return uid;
    }

    private static String newUuid() {
        return java.util.UUID.randomUUID().toString();
    }

    @SafeVarargs
    private static Map<String, Object> body(String uid, String series, Map<String, Object>... promulgations) {
        boolean nw = series.equals("dma-nw");
        String editRepoPath = given().auth().oauth2(accessToken())
                .when().get("/rest/repo/new-temp-dir").then().statusCode(200).extract().path("path");
        Map<String, Object> m = new HashMap<>();
        m.put("id", uid);
        m.put("repoPath", UidUtils.uidToHashedFolderPath("messages", uid));
        m.put("editRepoPath", editRepoPath);
        m.put("revision", 0);
        m.put("mainType", nw ? "NW" : "NM");
        m.put("type", nw ? "LOCAL_WARNING" : "TEMPORARY_NOTICE");
        m.put("status", "DRAFT");
        m.put("autoTitle", false);
        m.put("messageSeries", Map.of("seriesId", series, "mainType", nw ? "NW" : "NM"));
        m.put("descs", List.of(Map.of("lang", "en", "title", "IT-own message")));
        m.put("parts", List.of(new HashMap<>(Map.of("type", "DETAILS",
                "descs", List.of(Map.of("lang", "en", "subject", "sent subject", "details", "d"))))));
        m.put("promulgations", List.of(promulgations));
        return m;
    }

    private static Map<String, Object> promulgation(Integer id, String typeId) {
        Map<String, Object> p = new HashMap<>();
        p.put("@class", "org.niord.core.promulgation.vo."
                + (typeId.equals(NAVTEX) ? "NavtexMessagePromulgationVo" : "AudioMessagePromulgationVo"));
        p.put("id", id);
        p.put("type", Map.of("typeId", typeId, "serviceId", typeId.equals(NAVTEX) ? NAVTEX : AUDIO));
        p.put("promulgate", true);
        p.put("text", CHANGED);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static void withGeometry(Map<String, Object> body, String collectionUid, String... featureUids) {
        List<Map<String, Object>> features = new ArrayList<>();
        for (String uid : featureUids) {
            features.add(Map.of("type", "Feature", "id", uid, "properties", Map.of(),
                    "geometry", Map.of("type", "Point", "coordinates", List.of(1.0, 2.0))));
        }
        ((List<Map<String, Object>>) body.get("parts")).getFirst().put("geometry",
                Map.of("type", "FeatureCollection", "id", collectionUid, "features", features));
    }

    @SafeVarargs
    private static Response update(String uid, Map<String, Object>... promulgations) {
        return update(body(uid, "dma-nw", promulgations));
    }

    private static Response update(Map<String, Object> body) {
        return request(body).put("/rest/messages/message/" + body.get("id"));
    }

    private static Response create(Map<String, Object> body) {
        return request(body).post("/rest/messages/message");
    }

    private static io.restassured.specification.RequestSpecification request(Map<String, Object> body) {
        String series = (String) ((Map<?, ?>) body.get("messageSeries")).get("seriesId");
        return given().auth().oauth2(accessToken()).header("NiordDomain", series.replace("dma-", "niord-"))
                .contentType("application/json").body(body).when();
    }
}
