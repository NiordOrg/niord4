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

import io.restassured.http.ContentType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.area.Area;
import org.niord.core.message.Message;
import org.niord.core.message.MessageHistory;
import org.niord.core.message.MessagePart;
import org.niord.core.message.MessageQueryService;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageService;
import org.niord.model.message.MessagePartType;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Integration tests for {@code PUT /rest/messages/change-area-sort-order} as the sort dialog uses it: the list is read
 * in area order, a row is moved between two others, and the list is read again. The moved row stands where it was
 * dropped, and the other rows keep the order they had, also when messages have the same stored area sort order.
 *
 * <p>The requests run in the server's own transactions, so the areas and messages are committed, and removed again in
 * {@link #cleanup()}.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class MessageAreaSortMoveITTest extends ITTest {

    /** Places in the area tree that no area of the test data has */
    private static final int TREE_SORT_ORDER = 800_001;

    @Autowired
    MessageService messageService;

    @Autowired
    MessageQueryService messageQueryService;

    @PersistenceContext
    EntityManager em;

    private final List<String> uids = new ArrayList<>();

    private Integer areaId;

    private Integer nextAreaId;

    @BeforeEach
    void createAreas() {
        areaId = createArea("IT sort move", TREE_SORT_ORDER);
        nextAreaId = createArea("IT sort move, next area", TREE_SORT_ORDER + 1);
    }

    @AfterEach
    void cleanup() {
        Tx.requiringNew().run(() -> {
            for (String uid : uids) {
                Message message = messageQueryService.findByUid(uid);
                em.createNamedQuery("MessageHistory.findByMessageId", MessageHistory.class)
                        .setParameter("messageId", message.getId())
                        .getResultList()
                        .forEach(em::remove);
                em.remove(message);
            }
            em.flush();
            em.remove(em.find(Area.class, areaId));
            em.remove(em.find(Area.class, nextAreaId));
        });
        uids.clear();
    }

    private Integer createArea(String name, int treeSortOrder) {
        return Tx.requiringNew().call(() -> {
            Area area = new Area();
            area.checkCreateDesc("en").setName(name + " " + System.nanoTime());
            area.setTreeSortOrder(treeSortOrder);
            em.persist(area);
            area.updateLineage();
            return area.getId();
        });
    }

    /** A committed draft in the area with the given area sort order. Its publish date keeps it from being published */
    private String createDraft(Integer inArea, double areaSortOrder) {
        String uid = createDraft(inArea);
        Tx.requiringNew().run(() -> messageQueryService.findByUid(uid).setAreaSortOrder(areaSortOrder));
        return uid;
    }

    /** A committed draft with the area sort order that a new message without a position gets */
    private String createDraft(Integer inArea) {
        String uid = Tx.requiringNew().call(() -> {
            Calendar publishDate = Calendar.getInstance();
            publishDate.clear();
            publishDate.set(2999, Calendar.JUNE, 15, 12, 0, 0);

            Message message = new Message();
            message.setMessageSeries(new MessageSeries("dma-nw"));
            message.setType(Type.COASTAL_WARNING);
            message.setPublishDateFrom(publishDate.getTime());
            MessagePart part = new MessagePart(MessagePartType.DETAILS);
            part.createDesc("en").setDetails("details");
            message.addPart(part);
            message.createDesc("en").setTitle("IT sort move");
            message.getAreas().add(em.find(Area.class, inArea));
            return messageService.createMessage(message).getUid();
        });
        uids.add(uid);
        return uid;
    }

    /** The messages in area order, as the dialog reads them */
    private List<String> listed(String scope) {
        return given().auth().oauth2(accessToken())
                .header("NiordDomain", "niord-nw")
                .when().get("/rest/messages/search?" + scope + "&sortBy=AREA&sortOrder=ASC&maxSize=1000")
                .then().statusCode(200)
                .extract().jsonPath().getList("data.id", String.class);
    }

    private List<String> drafts() {
        return listed("area=" + areaId + "&status=DRAFT");
    }

    /** Moves a message as the dialog does: to stand after the one and before the other; either may be null */
    private void move(String uid, String afterUid, String beforeUid) {
        given().auth().oauth2(accessToken())
                .header("NiordDomain", "niord-nw")
                .contentType(ContentType.JSON)
                .body("{\"id\":\"" + uid + "\",\"afterId\":" + quoted(afterUid)
                        + ",\"beforeId\":" + quoted(beforeUid) + "}")
                .when().put("/rest/messages/change-area-sort-order")
                .then().statusCode(204);
    }

    private static String quoted(String uid) {
        return uid == null ? "null" : "\"" + uid + "\"";
    }

    private double sortOrderOf(String uid) {
        return Tx.requiringNew().call(() -> messageQueryService.findByUid(uid).getAreaSortOrder());
    }

    @Test
    void theFirstOfThreeMessagesWithoutAPositionIsDroppedInSecondPlace() {
        String a = createDraft(areaId, 0);
        String b = createDraft(areaId, 0);
        String c = createDraft(areaId, 0);
        assertEquals(List.of(a, b, c), drafts());

        move(a, b, c);

        assertEquals(List.of(b, a, c), drafts());
    }

    @Test
    void theLastOfFourMessagesWithoutAPositionIsMovedUpOnePlaceAtATime() {
        String a = createDraft(areaId, 0);
        String b = createDraft(areaId, 0);
        String c = createDraft(areaId, 0);
        String d = createDraft(areaId, 0);

        move(d, b, c);
        assertEquals(List.of(a, b, d, c), drafts());

        move(d, a, b);
        assertEquals(List.of(a, d, b, c), drafts());
    }

    /** The dialog lists one status at a time: a message it leaves out keeps its place among the others too */
    @Test
    void aMessageTheDialogDoesNotListKeepsItsPlace() {
        String a = createDraft(areaId, 0);
        String b = createDraft(areaId, 0);
        String verifiedBefore = createDraft(areaId, 0);
        String c = createDraft(areaId, 0);
        String verifiedAfter = createDraft(areaId, 0);
        String d = createDraft(areaId, 0);
        Tx.requiringNew().run(() -> {
            messageService.updateStatus(verifiedBefore, Status.VERIFIED);
            messageService.updateStatus(verifiedAfter, Status.VERIFIED);
        });
        assertEquals(List.of(a, b, c, d), drafts());

        move(a, b, c);

        assertEquals(List.of(b, a, c, d), drafts());
        assertEquals(List.of(b, verifiedBefore, a, c, verifiedAfter, d),
                listed("area=" + areaId + "&status=DRAFT&status=VERIFIED"));
    }

    /** A new message without a position is listed last among those without one, also after messages were moved */
    @Test
    void aMessageCreatedAfterAMoveIsListedLast() {
        String a = createDraft(areaId);
        String b = createDraft(areaId);
        String c = createDraft(areaId);

        move(a, b, c);
        String d = createDraft(areaId);
        assertEquals(List.of(b, a, c, d), drafts());

        move(d, b, a);
        String e = createDraft(areaId);
        assertEquals(List.of(b, d, a, c, e), drafts());
    }

    /** A draft listed after the drop, which nobody moved, keeps its place when an editor saves it unchanged */
    @Test
    void aMessageAfterTheDropKeepsItsPlaceWhenItIsSaved() {
        String a = createDraft(areaId);
        String b = createDraft(areaId);
        String c = createDraft(areaId);
        String d = createDraft(areaId);

        move(a, b, c);
        for (String uid : List.of(c, d)) {
            Tx.requiringNew().run(() ->
                    messageService.computeMessageAreaSortingOrder(messageQueryService.findByUid(uid)));
        }

        assertEquals(List.of(b, a, c, d), drafts());
    }

    /** Only the tied messages listed before the drop get a new value, and none of them counts as edited */
    @Test
    void theMessagesThatNeedNotMakeRoomAreLeftAlone() {
        String lower = createDraft(areaId, -0.0005);
        String a = createDraft(areaId, 0);
        String b = createDraft(areaId, 0);
        String c = createDraft(areaId, 0);
        String d = createDraft(areaId, 0);
        String upper = createDraft(areaId, 0.5);
        String nextArea = createDraft(nextAreaId, 0);
        int version = Tx.requiringNew().call(() -> messageQueryService.findByUid(b).getVersion());
        Date updated = Tx.requiringNew().call(() -> messageQueryService.findByUid(b).getUpdated());

        move(a, b, c);

        assertEquals(List.of(lower, b, a, c, d, upper), drafts());
        assertEquals(-0.0005, sortOrderOf(lower));
        assertEquals(0.0, sortOrderOf(c));
        assertEquals(0.0, sortOrderOf(d));
        assertEquals(0.5, sortOrderOf(upper));
        assertEquals(0.0, sortOrderOf(nextArea));
        assertEquals(version, Tx.requiringNew().call(() -> messageQueryService.findByUid(b).getVersion()));
        assertEquals(updated, Tx.requiringNew().call(() -> messageQueryService.findByUid(b).getUpdated()));
    }

    /** Many moves to one place use up the numbers between two neighbours: the messages before it make room */
    @Test
    void aMessageIsDroppedBetweenNeighboursWithNoNumberBetweenThem() {
        double value = 55.5;
        String moved = createDraft(areaId, 70);
        String lowest = createDraft(areaId, 50);
        String a = createDraft(areaId, Math.nextDown(Math.nextDown(value)));
        String b = createDraft(areaId, Math.nextDown(value));
        String c = createDraft(areaId, value);
        String d = createDraft(areaId, 60);

        move(moved, b, c);

        assertEquals(List.of(lowest, a, b, moved, c, d), drafts());
        assertEquals(50, sortOrderOf(lowest));
        assertEquals(value, sortOrderOf(c));
        assertEquals(60, sortOrderOf(d));
    }

    /** The dialog of an area heading lists sub-areas as well: the row below the last of an area is another area's */
    @Test
    void aMessageIsDroppedInTheLastAndTheFirstPlaceOfItsAreaBesideAnotherArea() {
        String a = createDraft(areaId, 5);
        String b = createDraft(areaId, 5);
        String c = createDraft(nextAreaId, 0);
        String d = createDraft(nextAreaId, 0);
        String both = "area=" + areaId + "&area=" + nextAreaId + "&status=DRAFT";
        assertEquals(List.of(a, b, c, d), listed(both));

        move(a, b, c);
        assertEquals(List.of(b, a, c, d), listed(both));

        move(d, a, c);
        assertEquals(List.of(b, a, d, c), listed(both));
    }
}
