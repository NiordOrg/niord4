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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.niord.core.message.Message;
import org.niord.core.repo.RepoStore;
import org.niord.core.util.UidUtils;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Deleting an area, a category, a message series, a chart or a promulgation type that is in use is refused with a 409
 * whose detail names the uses, and nothing is changed (ERR5). The foreign keys to these rows are NO ACTION: before the check, the delete
 * failed at the flush and answered 500 with no reason. The right path beside each refusal: once the use is removed,
 * the same delete goes through.
 *
 * <p>This is a framework-coupled test, see docs/framework-coupled-tests.md.
 */
class DeleteInUseRefusalsITTest extends RoundTripSupport {

    @Autowired
    RepoStore store;

    private final List<Runnable> cleanups = new ArrayList<>();

    @AfterEach
    void removeWhatTheTestMade() {
        // Last made, first removed
        for (int i = cleanups.size() - 1; i >= 0; i--) {
            try {
                cleanups.get(i).run();
            } catch (RuntimeException | AssertionError ignored) {
                // best effort
            }
        }
        cleanups.clear();
    }

    // ------------------------------------------------------------------------------------------- //
    // Areas
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anAreaWhoseSubAreaIsInUseIsRefusedWithTheUsesAndDeletedOnceTheyAreGone() {
        String name = "IT-del area " + unique();
        int a = area(name + " A", null);
        int b = area(name + " B", a);
        int c = area(name + " C", b);
        String uid = draftMessage(name, map("areas", list(map("id", c))));
        String domainId = domain(map("areas", list(map("id", b))));

        for (int target : List.of(a, b)) {
            delete("admin", "/rest/areas/area/" + target).statusCode(409)
                    .body("detail", allOf(containsString("1 message"), containsString("the domain " + domainId)));
        }
        assertEquals(List.of(3L, 1L), List.of(
                count("SELECT count(*) FROM public.\"Area\" WHERE id IN (?1, ?2, ?3)", a, b, c),
                count("SELECT count(*) FROM public.\"Message_Area\" WHERE areas_id = ?1", c)),
                "the area, its sub-areas and the message's link remain");
        assertEquals(List.of(b), ints("SELECT id FROM public.\"Area\" WHERE parent_id = ?1", a), "B stays under A");

        // The right path: the uses removed, the same delete removes the area and its subtree
        removeMessage(uid);
        delete("sysadmin", "/rest/domains/domain/" + domainId).statusCode(204);
        assertEquals("true", as("admin").when().delete("/rest/areas/area/" + a).then().statusCode(200)
                .extract().asString().trim());
        assertEquals(0L, count("SELECT count(*) FROM public.\"Area\" WHERE id IN (?1, ?2, ?3)", a, b, c));
    }

    // ------------------------------------------------------------------------------------------- //
    // Categories
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aCategoryUsedByAMessageIsRefusedWithTheUsesAndDeletedOnceTheyAreGone() {
        String name = "IT-del category " + unique();
        int x = category(name + " X", null);
        int y = category(name + " Y", x);
        String uid = draftMessage(name, map("categories", list(map("id", y))));

        delete("sysadmin", "/rest/categories/category/" + x).statusCode(409)
                .body("detail", containsString("1 message"));
        assertEquals(List.of(2L, 1L), List.of(
                count("SELECT count(*) FROM public.\"Category\" WHERE id IN (?1, ?2)", x, y),
                count("SELECT count(*) FROM public.\"Message_Category\" WHERE categories_id = ?1", y)),
                "the category, its sub-category and the message's link remain");

        // The right path
        removeMessage(uid);
        assertEquals("true", as("sysadmin").when().delete("/rest/categories/category/" + x).then().statusCode(200)
                .extract().asString().trim());
        assertEquals(0L, count("SELECT count(*) FROM public.\"Category\" WHERE id IN (?1, ?2)", x, y));
    }

    // ------------------------------------------------------------------------------------------- //
    // Message series
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aMessageSeriesInADomainIsRefusedWithTheDomainAndDeletedOnceItIsGone() {
        String seriesId = "it-del-series-" + unique();
        post("sysadmin", "/rest/message-series/series", map("seriesId", seriesId, "mainType", "NW",
                "types", list("LOCAL_WARNING"), "shortFormat", "IT-${number}", "numberSequenceType", "YEARLY"));
        cleanups.add(() -> delete("sysadmin", "/rest/message-series/series/" + seriesId));
        String domainId = domain(map("messageSeries", list(map("seriesId", seriesId))));

        delete("sysadmin", "/rest/message-series/series/" + seriesId).statusCode(409)
                .body("detail", containsString("the domain " + domainId));
        assertEquals(1L, count("SELECT count(*) FROM public.\"MessageSeries\" WHERE \"seriesId\" = ?1", seriesId),
                "the series remains");

        // The right path
        delete("sysadmin", "/rest/domains/domain/" + domainId).statusCode(204);
        delete("sysadmin", "/rest/message-series/series/" + seriesId).statusCode(204);
        assertEquals(0L, count("SELECT count(*) FROM public.\"MessageSeries\" WHERE \"seriesId\" = ?1", seriesId));
    }

    @Test
    void aMessageSeriesWithAMessageIsRefusedWithTheMessages() {
        String seriesId = "it-del-series-" + unique();
        post("sysadmin", "/rest/message-series/series", map("seriesId", seriesId, "mainType", "NW",
                "types", list("LOCAL_WARNING"), "shortFormat", "IT-${number}", "numberSequenceType", "YEARLY"));
        cleanups.add(() -> delete("sysadmin", "/rest/message-series/series/" + seriesId));
        // A message is written in a series of the editor's domain; it is moved into the new series in SQL, which no
        // domain lists, so the message is the series' only use
        String uid = draftMessage("IT-del series message " + unique(), map());
        execute("UPDATE public.\"Message\" SET \"messageSeries_id\" = (SELECT id FROM public.\"MessageSeries\""
                + " WHERE \"seriesId\" = ?1) WHERE uid = ?2", seriesId, uid);

        delete("sysadmin", "/rest/message-series/series/" + seriesId).statusCode(409)
                .body("detail", containsString("1 message"));
        assertEquals(1L, count("SELECT count(*) FROM public.\"MessageSeries\" WHERE \"seriesId\" = ?1", seriesId),
                "the series remains");

        // The right path
        removeMessage(uid);
        delete("sysadmin", "/rest/message-series/series/" + seriesId).statusCode(204);
        assertEquals(0L, count("SELECT count(*) FROM public.\"MessageSeries\" WHERE \"seriesId\" = ?1", seriesId));
    }

    // ------------------------------------------------------------------------------------------- //
    // Charts
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aChartOfAMessageIsRefusedWithTheMessagesAndDeletedOnceTheyAreGone() {
        String number = "IT-del-" + unique();
        post("admin", "/rest/charts/chart", map("chartNumber", number, "active", true, "scale", 1000));
        cleanups.add(() -> delete("admin", "/rest/charts/chart/" + number));
        String first = draftMessage("IT-del chart message 1 " + unique(), map("charts", list(map("chartNumber", number))));
        String second = draftMessage("IT-del chart message 2 " + unique(), map("charts", list(map("chartNumber", number))));

        delete("admin", "/rest/charts/chart/" + number).statusCode(409)
                .body("detail", equalTo("The chart is in use: 2 messages. Make it inactive instead, or take it out of"
                        + " use first."));
        removeMessage(first);
        delete("admin", "/rest/charts/chart/" + number).statusCode(409)
                .body("detail", containsString("in use: 1 message."));
        assertEquals(1L, count("SELECT count(*) FROM public.\"Message_Chart\" mc JOIN public.\"Chart\" c"
                + " ON c.id = mc.charts_id WHERE c.\"chartNumber\" = ?1", number), "the chart and the link remain");

        // The right path
        removeMessage(second);
        delete("admin", "/rest/charts/chart/" + number).statusCode(204);
        assertEquals(0L, count("SELECT count(*) FROM public.\"Chart\" WHERE \"chartNumber\" = ?1", number));
    }

    // ------------------------------------------------------------------------------------------- //
    // Promulgation types
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aPromulgationTypeWithATransmitterIsRefusedWithItAndDeletedOnceItIsGone() {
        String typeId = promulgationType("navtex");
        String transmitters = "/rest/promulgation/navtex/transmitters/" + typeId + "/transmitter";
        String name = "IT-del transmitter " + unique();
        post("sysadmin", transmitters, map("promulgationType", map("typeId", typeId), "name", name, "active", true,
                "areas", list()));
        cleanups.add(() -> delete("sysadmin", transmitters + "/" + name));

        deleteType(typeId).statusCode(409)
                .body("detail", equalTo("The promulgation type is in use: 1 NAVTEX transmitter. Delete those first,"
                        + " or make it inactive instead."));
        assertEquals(1L, types(typeId), "the type remains");

        // The right path
        delete("sysadmin", transmitters + "/" + name).statusCode(204);
        deleteType(typeId).statusCode(204);
        assertEquals(0L, types(typeId));
    }

    @Test
    void aPromulgationTypeWithASafetyNetAreaIsRefusedWithItAndDeletedOnceItIsGone() {
        String typeId = promulgationType("safetynet");
        execute("INSERT INTO public.\"SafetyNetArea\" (\"DTYPE\", id, active, name, \"sortOrder\", \"promulgationType_id\")"
                + " SELECT 'SafetyNetNavareaArea', nextval('public.\"SafetyNetArea_SEQ\"'), true, ?1, 1, id"
                + " FROM public.\"PromulgationType\" WHERE \"typeId\" = ?2", "IT-del area " + unique(), typeId);
        cleanups.add(() -> deleteOfType("SafetyNetArea", "promulgationType_id", typeId));

        deleteType(typeId).statusCode(409).body("detail", containsString("in use: 1 SafetyNET area."));
        assertEquals(1L, types(typeId), "the type remains");

        // The right path
        deleteOfType("SafetyNetArea", "promulgationType_id", typeId);
        deleteType(typeId).statusCode(204);
        assertEquals(0L, types(typeId));
    }

    @Test
    void aPromulgationTypeOfAMessageOrWithTwitterSettingsIsRefusedWithBoth() {
        String typeId = promulgationType("twitter");
        String uid = draftMessage("IT-del promulgation message " + unique(), map());
        cleanups.add(() -> deleteOfType("BaseMessagePromulgation", "type_id", typeId));
        cleanups.add(() -> deleteOfType("TwitterSettings", "promulgationType_id", typeId));
        execute("INSERT INTO public.\"BaseMessagePromulgation\" (id, version, promulgate, message_id, type_id)"
                + " SELECT nextval('public.\"BaseMessagePromulgation_SEQ\"'), 0, true, m.id, t.id FROM public.\"Message\" m,"
                + " public.\"PromulgationType\" t WHERE m.uid = ?1 AND t.\"typeId\" = ?2", uid, typeId);
        execute("INSERT INTO public.\"TwitterSettings\" (id, \"promulgationType_id\") SELECT"
                + " nextval('public.\"TwitterSettings_SEQ\"'), id FROM public.\"PromulgationType\" WHERE \"typeId\" = ?1",
                typeId);

        // Neither can be deleted, so the way out is to make the type inactive
        deleteType(typeId).statusCode(409)
                .body("detail", equalTo("The promulgation type is in use: 1 message; its Twitter settings. Make it"
                        + " inactive instead."));
        assertEquals(1L, types(typeId), "the type remains");

        deleteOfType("BaseMessagePromulgation", "type_id", typeId);
        deleteType(typeId).statusCode(409).body("detail", containsString("in use: its Twitter settings."));
        deleteOfType("TwitterSettings", "promulgationType_id", typeId);
        deleteType(typeId).statusCode(204);
        assertEquals(0L, types(typeId));
    }

    // ------------------------------------------------------------------------------------------- //
    // Helpers
    // ------------------------------------------------------------------------------------------- //

    /** An inactive promulgation type of the given service, removed at the end */
    private String promulgationType(String serviceId) {
        String typeId = "it-del-type-" + unique();
        post("sysadmin", "/rest/promulgations/promulgation-type", map("typeId", typeId, "serviceId", serviceId,
                "name", "IT-del type", "active", false, "priority", 99, "requirement", "OPTIONAL"));
        cleanups.add(() -> deleteType(typeId));
        return typeId;
    }

    private ValidatableResponse deleteType(String typeId) {
        return delete("sysadmin", "/rest/promulgations/promulgation-type/" + typeId);
    }

    private long types(String typeId) {
        return count("SELECT count(*) FROM public.\"PromulgationType\" WHERE \"typeId\" = ?1", typeId);
    }

    /** Deletes the rows of a table that refer to a promulgation type, past the interface */
    private void deleteOfType(String table, String column, String typeId) {
        execute("DELETE FROM public.\"" + table + "\" WHERE \"" + column + "\" IN (SELECT id FROM"
                + " public.\"PromulgationType\" WHERE \"typeId\" = ?1)", typeId);
    }

    private int area(String name, Integer parentId) {
        Map<String, Object> body = map("active", true, "descs", list(map("lang", "en", "name", name)));
        if (parentId != null) {
            body.put("parent", map("id", parentId));
        }
        int id = ((Number) post("admin", "/rest/areas/area", body).get("id")).intValue();
        cleanups.add(() -> delete("admin", "/rest/areas/area/" + id));
        return id;
    }

    private int category(String name, Integer parentId) {
        Map<String, Object> body = map("type", "CATEGORY", "active", true, "descs", list(map("lang", "en", "name", name)));
        if (parentId != null) {
            body.put("parent", map("id", parentId));
        }
        int id = ((Number) post("sysadmin", "/rest/categories/category", body).get("id")).intValue();
        cleanups.add(() -> delete("sysadmin", "/rest/categories/category/" + id));
        return id;
    }

    /** A domain with the given lists, removed at the end */
    private String domain(Map<String, Object> lists) {
        String domainId = "it-del-domain-" + unique();
        Map<String, Object> body = map("domainId", domainId, "name", "IT-del domain", "active", true,
                "sortOrder", 99, "timeZone", "Europe/Copenhagen", "lat", 56.0, "lon", 11.0, "zoomLevel", 6,
                "messageSortOrder", "ID ASC", "publish", false, "atons", false, "templates", false);
        body.putAll(lists);
        post("sysadmin", "/rest/domains/domain", body);
        cleanups.add(() -> delete("sysadmin", "/rest/domains/domain/" + domainId));
        return domainId;
    }

    /** A draft message in the series dma-nw, with the given fields added or replaced, removed at the end */
    private String draftMessage(String title, Map<String, Object> fields) {
        String uid = UidUtils.newUid();
        String editRepoPath = as("editor").when().get("/rest/repo/new-temp-dir").then().statusCode(200).extract().path("path");
        cleanups.add(() -> store.deleteFolder(editRepoPath));
        Map<String, Object> msg = map("id", uid, "repoPath", UidUtils.uidToHashedFolderPath("messages", uid),
                "editRepoPath", editRepoPath, "revision", 0, "mainType", "NW", "type", "LOCAL_WARNING", "status", "DRAFT",
                "autoTitle", false, "messageSeries", map("seriesId", "dma-nw", "mainType", "NW"),
                "descs", list(map("lang", "en", "title", title)));
        msg.putAll(fields);
        postRaw("editor", "/rest/messages/message", msg).statusCode(200);
        cleanups.add(() -> removeMessage(uid));
        return uid;
    }

    /** Removes a message and its history, as no REST call does: a deleted message keeps its row */
    private void removeMessage(String uid) {
        Tx.requiringNew().run(() -> {
            em.createQuery("delete from MessageHistory mh where mh.message.uid = :uid").setParameter("uid", uid).executeUpdate();
            em.createQuery("select m from Message m where m.uid = :uid", Message.class)
                    .setParameter("uid", uid).getResultStream().findFirst().ifPresent(em::remove);
        });
        store.deleteFolder(UidUtils.uidToHashedFolderPath("messages", uid));
    }
}
