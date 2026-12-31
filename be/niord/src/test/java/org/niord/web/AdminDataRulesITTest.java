package org.niord.web;

import io.restassured.response.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules the administration's data keeps, over REST as the administration application sends its requests: the place
 * of a new or moved area and category, what may lie below a template, an MRN that belongs to one entry, the order of
 * the template lists, the characters of a message series ID, an import that names an unknown promulgation service, and
 * the exports as files to download.
 *
 * <p>This is a framework-coupled test, see docs/framework-coupled-tests.md.
 */
class AdminDataRulesITTest extends ImportRoundTripSupport {

    /** The two trees that share their rules: their paths, their table and the field that names an entry in a body */
    private enum Tree {
        AREA("/rest/areas/area", "/rest/areas/move-area", "/rest/areas", "areaId", "\"Area\""),
        CATEGORY("/rest/categories/category", "/rest/categories/move-category", "/rest/categories", "categoryId",
                "\"Category\"");

        final String path;
        final String movePath;
        final String root;
        final String idField;
        final String table;

        Tree(String path, String movePath, String root, String idField, String table) {
            this.path = path;
            this.movePath = movePath;
            this.root = root;
            this.idField = idField;
            this.table = table;
        }
    }

    private final List<Runnable> cleanups = new ArrayList<>();

    @AfterEach
    void removeWhatTheTestMade() {
        for (int i = cleanups.size() - 1; i >= 0; i--) {
            try {
                cleanups.get(i).run();
            } catch (RuntimeException | AssertionError ignored) {
                // best effort
            }
        }
        cleanups.clear();
    }

    private static Map<String, Object> body(String name, Integer parentId, Object... more) {
        Map<String, Object> body = map("active", true, "descs", list(map("lang", "en", "name", name)));
        if (parentId != null) {
            body.put("parent", map("id", parentId));
        }
        body.putAll(map(more));
        return body;
    }

    /** Creates an area or a category as its editor does, with no sort order in the body */
    private int create(Tree tree, String name, Integer parentId, Object... more) {
        Map<String, Object> body = body(name, parentId, more);
        if (tree == Tree.CATEGORY) {
            body.putIfAbsent("type", "CATEGORY");
        }
        int id = ((Number) post("sysadmin", tree.path + "/", body).get("id")).intValue();
        cleanups.add(() -> delete("sysadmin", tree.path + "/" + id));
        return id;
    }

    private void arrow(Tree tree, int id, boolean up) {
        putRaw("sysadmin", tree.root + "/change-sort-order", map(tree.idField, id, "moveUp", up)).statusCode(200);
    }

    private Response move(Tree tree, int id, Integer parentId) {
        return putRaw("sysadmin", tree.movePath, map(tree.idField, id, "parentId", parentId)).extract().response();
    }

    /** The children in the order the pages show them */
    private List<Integer> children(Tree tree, int parentId) {
        return ints("SELECT id FROM public." + tree.table + " WHERE parent_id = ?1 ORDER BY \"siblingSortOrder\", id",
                parentId);
    }

    // ------------------------------------------------------------------------------------------- //
    // The place of a new and of a moved entry
    // ------------------------------------------------------------------------------------------- //

    /** Once the arrows have numbered the siblings 0, 1, 2 ..., a new entry still lands after the last of them */
    @Test
    void aNewEntryLandsLastAmongSiblingsThatWereMoved() {
        for (Tree tree : Tree.values()) {
            String u = "IT-last-" + unique();
            int parent = create(tree, u, null);
            int a = create(tree, u + "-a", parent);
            int b = create(tree, u + "-b", parent);
            int c = create(tree, u + "-c", parent);
            arrow(tree, c, true);
            arrow(tree, c, true);
            arrow(tree, c, false);
            arrow(tree, c, false);
            assertEquals(List.of(a, b, c), children(tree, parent), tree + ": the arrows put the entries back");

            int d = create(tree, u + "-d", parent);
            int e = create(tree, u + "-e", parent);

            assertEquals(List.of(a, b, c, d, e), children(tree, parent), tree + ": the new entries are last");
        }
    }

    /** An entry whose siblings were numbered, dropped on another parent, lands after the last of its new siblings */
    @Test
    void anEntryDraggedToAnotherParentLandsLastThere() {
        for (Tree tree : Tree.values()) {
            String u = "IT-drag-" + unique();
            int from = create(tree, u + "-from", null);
            int moved = create(tree, u + "-moved", from);
            int to = create(tree, u + "-to", null);
            int a = create(tree, u + "-a", to, "siblingSortOrder", 20.0);
            int b = create(tree, u + "-b", to, "siblingSortOrder", 30.0);

            assertEquals(200, move(tree, moved, to).statusCode());

            assertEquals(List.of(a, b, moved), children(tree, to), tree + ": the moved entry is last");
        }
    }

    /** A root dropped on another entry and back is the last root; one dropped where it is keeps its place */
    @Test
    void anEntryDraggedToTheTopLandsLastAndARootThatStaysKeepsItsPlace() {
        for (Tree tree : Tree.values()) {
            String u = "IT-top-" + unique();
            int parent = create(tree, u + "-parent", null, "siblingSortOrder", -5.0);
            int child = create(tree, u + "-child", parent);

            assertEquals(200, move(tree, child, null).statusCode());
            List<Integer> roots = ints("SELECT id FROM public." + tree.table
                    + " WHERE parent_id IS NULL ORDER BY \"siblingSortOrder\", id");
            assertEquals(child, roots.getLast(), tree + ": the entry is the last root");

            assertEquals(200, move(tree, parent, null).statusCode());
            assertEquals(1, count("SELECT count(*) FROM public." + tree.table
                    + " WHERE id = ?1 AND \"siblingSortOrder\" = -5", parent), tree + ": the root kept its place");
        }
    }

    /**
     * An active entry dropped under an inactive one makes the entries above it active, as saving it there does, and
     * an inactive entry dropped there makes nothing active.
     */
    @Test
    void anActiveAreaMovedUnderAnInactiveOneMakesTheAreasAboveItActive() {
        anActiveEntryMovedUnderAnInactiveOneMakesTheEntriesAboveItActive(Tree.AREA);
    }

    @Test
    void anActiveCategoryMovedUnderAnInactiveOneMakesTheCategoriesAboveItActive() {
        anActiveEntryMovedUnderAnInactiveOneMakesTheEntriesAboveItActive(Tree.CATEGORY);
    }

    private void anActiveEntryMovedUnderAnInactiveOneMakesTheEntriesAboveItActive(Tree tree) {
        String u = "IT-active-" + unique();
        int root = create(tree, u + "-root", null, "active", false);
        int parent = create(tree, u + "-parent", root, "active", false);
        int beside = create(tree, u + "-beside", root, "active", false);
        int inactive = create(tree, u + "-inactive", null, "active", false);
        int active = create(tree, u + "-active", null);
        assertEquals(List.of(active), active(tree, root, parent, beside, inactive, active), tree + ": as made");

        assertEquals(200, move(tree, inactive, parent).statusCode());
        assertEquals(List.of(active), active(tree, root, parent, beside, inactive, active),
                tree + ": an inactive entry makes nothing active");

        assertEquals(200, move(tree, active, parent).statusCode());
        assertEquals(List.of(root, parent, active), active(tree, root, parent, beside, inactive, active),
                tree + ": the parent and the root above it are active, the others are as they were");
        assertEquals(List.of(inactive, active), children(tree, parent), tree + ": and the entry was moved");
    }

    /** Those of the given entries that are active, in the order given */
    private List<Integer> active(Tree tree, int... ids) {
        return java.util.Arrays.stream(ids)
                .filter(id -> count("SELECT count(*) FROM public." + tree.table + " WHERE id = ?1 AND active", id) == 1)
                .boxed()
                .toList();
    }

    /** An API client that gives a sort order gets it */
    @Test
    void aSortOrderInTheBodyIsKept() {
        for (Tree tree : Tree.values()) {
            String u = "IT-given-" + unique();
            int parent = create(tree, u, null);
            int a = create(tree, u + "-a", parent, "siblingSortOrder", 7.0);
            int first = create(tree, u + "-first", parent, "siblingSortOrder", 0.0);

            assertEquals(List.of(first, a), children(tree, parent), tree + ": 0 is an order given, not one left out");
        }
    }

    /** Messages are sorted by the place of their area in the tree, so a new area's messages come after its siblings' */
    @Test
    void theMessagesOfANewAreaSortAfterThoseOfItsSiblings() {
        String u = "IT-msgorder-" + unique();
        int parent = create(Tree.AREA, u, null);
        int a = create(Tree.AREA, u + "-a", parent, "siblingSortOrder", 0.0);
        int b = create(Tree.AREA, u + "-b", parent, "siblingSortOrder", 1.0);

        int added = create(Tree.AREA, u + "-new", parent);
        as("sysadmin").when().put("/rest/areas/recompute-tree-sort-order").then().statusCode(200);

        assertEquals(List.of(a, b, added), ints("SELECT id FROM public.\"Area\" WHERE parent_id = ?1 "
                + "ORDER BY \"treeSortOrder\"", parent), "the order messages are sorted by");
    }

    /** Entries of an import file that gives no sort order keep the file's order, after what is there */
    @Test
    void anImportedAreaWithoutASortOrderLandsLast() {
        String u = "IT-implast-" + unique();
        int parent = create(Tree.AREA, u, null);
        int a = create(Tree.AREA, u + "-a", parent, "siblingSortOrder", 0.0);
        int b = create(Tree.AREA, u + "-b", parent, "siblingSortOrder", 1.0);

        JobEnd end = importRows("admin", "/rest/areas/upload-areas", "area-import", List.of(map("active", true,
                "siblingSortOrder", 0.0, "descs", list(map("lang", "en", "name", u)),
                "children", list(body(u + "-new", null)))));
        assertEquals("COMPLETED", end.status(), end.log());

        List<Integer> stored = children(Tree.AREA, parent);
        assertEquals(3, stored.size(), "the area was added");
        cleanups.add(() -> delete("sysadmin", "/rest/areas/area/" + stored.stream()
                .filter(id -> id != a && id != b).findFirst().orElseThrow()));
        assertEquals(List.of(a, b), stored.subList(0, 2), "the added area is last");
    }

    /**
     * A new entry with two sub-entries, in a file that gives no sort order, is met once for each of them: it stays
     * last. The file imported again moves nothing, also not what was moved by hand since, and an order the file gives
     * is still written.
     */
    @Test
    void anImportedEntryWithoutASortOrderKeepsItsPlace() {
        for (Tree tree : Tree.values()) {
            String u = "IT-impkeep-" + unique();
            int parent = create(tree, u, null, "siblingSortOrder", 5.5);
            int a = create(tree, u + "-a", parent, "siblingSortOrder", 0.0);
            int b = create(tree, u + "-b", parent, "siblingSortOrder", 1.0);
            Map<String, Object> added = entry(tree, u + "-new", entry(tree, u + "-new1"), entry(tree, u + "-new2"));
            List<Object> file = list(entry(tree, u, added));

            importTree(tree, file);
            int entry = idOf(tree, u + "-new");
            List<Integer> below = List.of(idOf(tree, u + "-new1"), idOf(tree, u + "-new2"));
            assertEquals(List.of(a, b, entry), children(tree, parent), tree + ": the added entry is last");
            assertEquals(below, children(tree, entry), tree + ": its sub-entries are in the file's order");

            importTree(tree, file);
            assertEquals(List.of(a, b, entry), children(tree, parent), tree + ": and still after a second import");
            assertEquals(below, children(tree, entry), tree + ": and so are its sub-entries");
            assertEquals(5.5, sortOrder(tree, parent), tree + ": the entry above them has kept its place");

            arrow(tree, entry, true);
            assertEquals(List.of(a, entry, b), children(tree, parent), tree + ": moved by hand");
            importTree(tree, file);
            assertEquals(List.of(a, entry, b), children(tree, parent), tree + ": and left there by the import");

            added.put("siblingSortOrder", -1.0);
            importTree(tree, file);
            assertEquals(List.of(entry, a, b), children(tree, parent), tree + ": an order the file gives is written");
        }
    }

    /** New entries at the top of the file, one of them with two sub-entries, stand in the file's order */
    @Test
    void importedRootsWithoutASortOrderStandInTheOrderOfTheFile() {
        for (Tree tree : Tree.values()) {
            String u = "IT-improots-" + unique();
            List<Object> file = list(
                    entry(tree, u + "-A", entry(tree, u + "-A1")),
                    entry(tree, u + "-B", entry(tree, u + "-B1")),
                    entry(tree, u + "-C", entry(tree, u + "-C1"), entry(tree, u + "-C2")));
            for (int time = 1; time <= 2; time++) {
                importTree(tree, file);
                List<Integer> added = List.of(idOf(tree, u + "-A"), idOf(tree, u + "-B"), idOf(tree, u + "-C"));
                if (time == 1) {
                    added.forEach(id -> cleanups.add(() -> delete("sysadmin", tree.path + "/" + id)));
                }
                List<Integer> roots = ints("SELECT id FROM public." + tree.table
                        + " WHERE parent_id IS NULL ORDER BY \"siblingSortOrder\", id");
                assertEquals(added, roots.subList(roots.size() - 3, roots.size()),
                        tree + ": the last roots, in the file's order, after import " + time);
            }
        }
    }

    /** An entry of an import file, with its sub-entries and no sort order */
    @SafeVarargs
    private static Map<String, Object> entry(Tree tree, String name, Map<String, Object>... children) {
        Map<String, Object> entry = body(name, null);
        if (tree == Tree.CATEGORY) {
            entry.put("type", "CATEGORY");
        }
        entry.put("children", list((Object[]) children));
        return entry;
    }

    private void importTree(Tree tree, List<Object> file) {
        JobEnd end = tree == Tree.AREA
                ? importRows("admin", "/rest/areas/upload-areas", "area-import", file)
                : importRows("sysadmin", "/rest/categories/upload-categories", "category-import", file);
        assertEquals("COMPLETED", end.status(), end.log());
    }

    private int idOf(Tree tree, String name) {
        List<Integer> ids = ints("SELECT entity_id FROM public." + tree.table.replaceFirst("\"$", "Desc\"")
                + " WHERE name = ?1", name);
        assertEquals(1, ids.size(), tree + ": one entry has the name " + name);
        return ids.getFirst();
    }

    private double sortOrder(Tree tree, int id) {
        return ((Number) column("SELECT \"siblingSortOrder\" FROM public." + tree.table + " WHERE id = ?1", id)
                .getFirst()).doubleValue();
    }

    // ------------------------------------------------------------------------------------------- //
    // A template has no sub-categories
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aTemplateGetsNoSubCategories() {
        String u = "IT-tmpl-" + unique();
        int template = create(Tree.CATEGORY, u + "-template", null, "type", "TEMPLATE");
        int category = create(Tree.CATEGORY, u + "-category", null);

        Response moved = move(Tree.CATEGORY, category, template);
        assertEquals(400, moved.statusCode(), moved.asString());
        assertTrue(moved.jsonPath().getString("detail").contains("'" + u + "-template' is a template"), moved.asString());

        postRaw("sysadmin", Tree.CATEGORY.path + "/", body(u + "-new", template, "type", "CATEGORY")).statusCode(400)
                .body("detail", containsString("a template cannot have sub-categories"));

        assertEquals(List.of(), children(Tree.CATEGORY, template), "nothing lies below the template");
    }

    @Test
    void aCategoryWithSubCategoriesIsNotMadeATemplate() {
        String u = "IT-totmpl-" + unique();
        int parent = create(Tree.CATEGORY, u, null);
        int child = create(Tree.CATEGORY, u + "-child", parent);

        putRaw("sysadmin", Tree.CATEGORY.path + "/" + parent, body(u, null, "id", parent, "type", "TEMPLATE"))
                .statusCode(400).body("detail", containsString("has sub-categories"));
        assertEquals("CATEGORY", getMap("sysadmin", Tree.CATEGORY.path + "/" + parent).get("type"));

        // Without sub-categories it is
        put("sysadmin", Tree.CATEGORY.path + "/" + child, body(u + "-child", null, "id", child, "type", "TEMPLATE"));
        assertEquals("TEMPLATE", getMap("sysadmin", Tree.CATEGORY.path + "/" + child).get("type"));
    }

    /** Restored data may hold a template with sub-categories: it can still be edited */
    @Test
    void aTemplateThatHasSubCategoriesAlreadyCanBeEdited() {
        String u = "IT-oldtmpl-" + unique();
        int parent = create(Tree.CATEGORY, u, null);
        create(Tree.CATEGORY, u + "-child", parent);
        List<Object> template = column("SELECT \"type\" FROM public.\"Category\" WHERE id = ?1",
                create(Tree.CATEGORY, u + "-t", null, "type", "TEMPLATE"));
        execute("UPDATE public.\"Category\" SET \"type\" = ?1 WHERE id = ?2", template.getFirst(), parent);
        evictCache();

        put("sysadmin", Tree.CATEGORY.path + "/" + parent, body(u + "-renamed", null, "id", parent, "type", "TEMPLATE"));

        assertEquals(u + "-renamed", descs(getMap("sysadmin", Tree.CATEGORY.path + "/" + parent), "name").get("en"));
    }

    private void evictCache() {
        em.getEntityManagerFactory().getCache().evictAll();
    }

    // ------------------------------------------------------------------------------------------- //
    // An MRN belongs to one area, and to one category
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anMrnAnotherEntryHasIsRefused() {
        for (Tree tree : Tree.values()) {
            String u = "IT-mrn-" + unique();
            String mrn = "urn:mrn:it:" + u.toLowerCase(java.util.Locale.ROOT);
            int first = create(tree, u + "-first", null, "mrn", mrn);
            int second = create(tree, u + "-second", null);
            String type = "CATEGORY";

            for (String same : List.of(mrn, mrn.toUpperCase(java.util.Locale.ROOT))) {
                Map<String, Object> update = body(u + "-second", null, "id", second, "mrn", same);
                Map<String, Object> create = body(u + "-third", null, "mrn", same);
                if (tree == Tree.CATEGORY) {
                    update.put("type", type);
                    create.put("type", type);
                }
                putRaw("sysadmin", tree.path + "/" + second, update).statusCode(409)
                        .body("detail", containsString("'" + u + "-first'"));
                postRaw("sysadmin", tree.path + "/", create).statusCode(409)
                        .body("detail", containsString("'" + u + "-first'"));
            }
            assertEquals(1, count("SELECT count(*) FROM public." + tree.table + " WHERE lower(mrn) = ?1", mrn),
                    tree + ": one entry has the MRN");

            // The entry that has it can be saved, and no MRN is not an MRN two entries share
            Map<String, Object> own = body(u + "-first", null, "id", first, "mrn", mrn);
            Map<String, Object> none = body(u + "-second", null, "id", second, "mrn", "");
            if (tree == Tree.CATEGORY) {
                own.put("type", type);
                none.put("type", type);
            }
            put("sysadmin", tree.path + "/" + first, own);
            put("sysadmin", tree.path + "/" + second, none);
            create(tree, u + "-fourth", null, "mrn", "");
        }
    }

    /** Two areas restored with one MRN: each can still be edited, until its MRN is changed to one that is taken */
    @Test
    void anAreaThatSharesItsMrnAlreadyCanBeEdited() {
        String u = "IT-mrntwin-" + unique();
        String mrn = "urn:mrn:it:" + u;
        create(Tree.AREA, u + "-1", null, "mrn", mrn);
        int twin = create(Tree.AREA, u + "-2", null);
        execute("UPDATE public.\"Area\" SET mrn = ?1 WHERE id = ?2", mrn, twin);
        evictCache();

        put("sysadmin", Tree.AREA.path + "/" + twin, body(u + "-renamed", null, "id", twin, "mrn", mrn));

        assertEquals(u + "-renamed", descs(getMap("sysadmin", Tree.AREA.path + "/" + twin), "name").get("en"));
    }

    // ------------------------------------------------------------------------------------------- //
    // The template lists
    // ------------------------------------------------------------------------------------------- //

    /** Alphabetical by the alphabet of the language asked for, and the list is cut after it is sorted, not before */
    @Test
    void theTemplateListIsAlphabeticalInTheLanguageAskedFor() {
        String u = "ITtmpl" + unique() + " ";
        List<String> danish = List.of("Øvelse", "Båke", "Ankerplads", "Åbning", "fyr", "Ærø");
        List<String> english = List.of("alpha", "Foxtrot", "echo", "Bravo", "delta", "Charlie");
        for (int i = 0; i < danish.size(); i++) {
            create(Tree.CATEGORY, "unused", null, "type", "TEMPLATE", "descs", list(
                    map("lang", "da", "name", u + danish.get(i)), map("lang", "en", "name", u + english.get(i))));
        }

        assertEquals(List.of("Ankerplads", "Båke", "fyr", "Ærø", "Øvelse", "Åbning"), templates(u, "da", 100));
        assertEquals(List.of("alpha", "Bravo", "Charlie", "delta", "echo", "Foxtrot"), templates(u, "en", 100));
        assertEquals(List.of("alpha", "Bravo"), templates(u, "en", 2), "the first two of the alphabet");
    }

    /**
     * A name is compared word by word, so the names that start with the same word stand together: "Fyr slukket" before
     * "Fyrskib". Capital letters part no such group.
     */
    @Test
    void theTemplatesThatStartWithTheSameWordStandTogether() {
        String u = "ITword" + unique() + " ";
        List<String> danish = List.of("Fyrskib udlagt", "Fyr uregelmæssig", "fyr slukket", "Fyr", "Fyr etableret");
        List<String> english = List.of("Lighted buoy adrift", "Light unlit", "light extinguished", "Light",
                "Light buoy unlit");
        for (int i = 0; i < danish.size(); i++) {
            create(Tree.CATEGORY, "unused", null, "type", "TEMPLATE", "descs", list(
                    map("lang", "da", "name", u + danish.get(i)), map("lang", "en", "name", u + english.get(i))));
        }

        assertEquals(List.of("Fyr", "Fyr etableret", "fyr slukket", "Fyr uregelmæssig", "Fyrskib udlagt"),
                templates(u, "da", 100));
        assertEquals(List.of("Light", "Light buoy unlit", "light extinguished", "Light unlit", "Lighted buoy adrift"),
                templates(u, "en", 100));
    }

    private List<String> templates(String prefix, String lang, int limit) {
        List<Map<String, Object>> found = as("editor").queryParam("type", "TEMPLATE").queryParam("lang", lang)
                .queryParam("name", prefix).queryParam("limit", limit)
                .when().get("/rest/categories/search").then().statusCode(200).extract().jsonPath().getList("");
        return found.stream().map(c -> ((String) descs(c, "name").get(lang)).substring(prefix.length())).toList();
    }

    // ------------------------------------------------------------------------------------------- //
    // The ID of a message series
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aSeriesIdHoldsOnlyLettersDigitsDotUnderscoreAndHyphen() {
        String u = "it-id-" + unique();
        for (String id : List.of(u + " x", u + "/x", u + "æ", u + "%", u + "+", u + ",x", " " + u, u + "\n")) {
            postRaw("sysadmin", "/rest/message-series/series/", series(id)).statusCode(400)
                    .body("detail", containsString("A-Z, a-z, 0-9, dot, underscore and hyphen"));
        }
        assertEquals(0, count("SELECT count(*) FROM public.\"MessageSeries\" WHERE \"seriesId\" LIKE ?1", "%" + u + "%"));

        String allowed = "IT_id.9-" + unique();
        cleanups.add(() -> delete("sysadmin", "/rest/message-series/series/" + allowed));
        assertEquals(allowed, post("sysadmin", "/rest/message-series/series/", series(allowed)).get("seriesId"));
    }

    /** A series from before the rule is not touched: it is read, and saved, as it is */
    @Test
    void aSeriesWhoseIdBreaksTheRuleCanStillBeSaved() {
        String id = "it-old-" + unique();
        String old = id.replace("it-old-", "it old ");
        post("sysadmin", "/rest/message-series/series/", series(id));
        cleanups.add(() -> execute("DELETE FROM public.\"MessageSeries\" WHERE \"seriesId\" IN (?1, ?2)", id, old));
        execute("UPDATE public.\"MessageSeries\" SET \"seriesId\" = ?1 WHERE \"seriesId\" = ?2", old, id);
        evictCache();

        Map<String, Object> update = series(old);
        update.put("shortFormat", "IT-${number}");
        as("sysadmin").body(update).when().put("/rest/message-series/series/{id}", old).then().statusCode(200);

        assertEquals(List.of("IT-${number}"),
                strings("SELECT \"shortFormat\" FROM public.\"MessageSeries\" WHERE \"seriesId\" = ?1", old));
    }

    private static Map<String, Object> series(String seriesId) {
        return map("seriesId", seriesId, "mainType", "NW", "numberSequenceType", "MANUAL");
    }

    // ------------------------------------------------------------------------------------------- //
    // Promulgation services
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aPromulgationTypeOfAnUnknownServiceIsRefused() {
        String known = "it-known-" + unique();
        String unknown = "it-unknown-" + unique();
        long jobs = jobsStarted("promulgation-type-import");

        Response answer = upload("sysadmin", "/rest/promulgations/upload-promulgation-types", "types.json",
                json(List.of(type(known, "navtex"), type(unknown, "nosuch"))).getBytes(StandardCharsets.UTF_8), Map.of());

        assertEquals(400, answer.statusCode(), answer.asString());
        String detail = answer.jsonPath().getString("detail");
        assertTrue(detail.contains("'nosuch'") && detail.contains(unknown) && !detail.contains(known), detail);
        assertEquals(0, jobsStarted("promulgation-type-import") - jobs, "no job started");

        postRaw("sysadmin", "/rest/promulgations/promulgation-type/", type(unknown, "nosuch")).statusCode(400)
                .body("detail", containsString("'nosuch'"));
        assertEquals(0, count("SELECT count(*) FROM public.\"PromulgationType\" WHERE \"typeId\" IN (?1, ?2)",
                known, unknown));
    }

    private static Map<String, Object> type(String typeId, String serviceId) {
        return map("typeId", typeId, "serviceId", serviceId, "name", typeId, "active", false, "priority", 99);
    }

    // ------------------------------------------------------------------------------------------- //
    // Exports
    // ------------------------------------------------------------------------------------------- //

    /** Every address the Export action of a page opens answers with a file to download, by its name */
    @Test
    void anExportIsAFileToDownload() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("/rest/areas/all", "areas.json");
        files.put("/rest/charts/all", "charts.json");
        files.put("/rest/sources/all", "sources.json");
        files.put("/rest/contacts/export", "contacts.csv");
        files.put("/rest/mailing-lists/export", "mailing-lists.json");
        files.put("/rest/domains/all?inactive=true", "domains.json");
        files.put("/rest/promulgations/promulgation-types/all", "promulgation-types.json");
        files.put("/rest/dictionaries/dictionary/web.json", "web.json");
        files.put("/rest/templates/parameter-types/export", "parameter-types.json");
        files.put("/rest/script-resources/all", "script-resources.json");
        files.put("/rest/categories/export", "categories.json");
        files.put("/rest/message-reports/all", "print-reports.json");
        files.put("/rest/settings/editable-settings", "settings.json");

        Map<String, String> expected = new LinkedHashMap<>();
        Map<String, String> outcome = new LinkedHashMap<>();
        files.forEach((path, file) -> {
            expected.put(path, "200 attachment; filename=\"" + file + "\"");
            Response answer = as("sysadmin").when().get(path);
            outcome.put(path, answer.statusCode() + " " + answer.getHeader("Content-Disposition"));
        });
        assertEquals(expected, outcome);

        // A refusal is an answer to read, not a file
        Response refused = as("user").when().get("/rest/settings/editable-settings");
        assertEquals("403 null", refused.statusCode() + " " + refused.getHeader("Content-Disposition"));
    }
}
