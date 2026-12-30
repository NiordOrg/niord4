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

import io.restassured.http.ContentType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.niord.test.ITTest;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The category tree and the area tree of a domain ({@code /category-roots} and {@code /area-roots} with a
 * {@code domain}) offer what the search of that domain finds: a node the search does not find is there only when one
 * below it is offered, marked {@code offered: false}. Without a domain both trees are whole.
 *
 * <p>The data is made over REST and committed, and removed again, the domains before what they name.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class DomainTreesITTest extends ITTest {

    private static final String CATEGORIES = "/rest/categories";
    private static final String AREAS = "/rest/areas";

    private final Deque<String> made = new ArrayDeque<>();

    @AfterEach
    void cleanup() {
        while (!made.isEmpty()) {
            given().auth().oauth2(accessToken()).delete(made.pop());
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // Categories
    // ------------------------------------------------------------------------------------------- //

    @Test
    void theCategoryTreeOfADomainOffersWhatItsSearchFinds() {
        String prefix = "IT-tree-" + System.nanoTime();
        int root = category(prefix + " root", null, Map.of());
        int own = category(prefix + " own", root, Map.of());
        int child = category(prefix + " child", own, Map.of());
        int inactive = category(prefix + " inactive", own, Map.of("active", false));
        int foreign = category(prefix + " foreign", own, Map.of("domains", List.of(Map.of("domainId", "niord-nw"))));
        int foreignChild = category(prefix + " foreign child", foreign, Map.of());
        int foreignLeaf = category(prefix + " foreign leaf", own,
                Map.of("domains", List.of(Map.of("domainId", "niord-nw"))));
        int outside = category(prefix + " outside", root, Map.of());
        // The domain's own Categories name the middle of the tree
        String domain = domain(Map.of("categories", List.of(Map.of("id", own))));

        Tree tree = tree(CATEGORIES + "/category-roots", domain);
        assertEquals(Set.of(own, child, foreignChild), tree.offered(), "what the tree offers");
        assertEquals(Set.of(root, foreign), tree.pathOnly(), "the parents there only for a category below them");
        assertEquals(tree.offered(), search(CATEGORIES, domain, prefix), "typing finds the same");
        assertEquals(List.of(root, own, foreign, foreignChild), tree.pathTo(foreignChild));

        // Without a domain, and with a blank one, the tree is whole and nothing is marked
        for (String none : new String[] {null, ""}) {
            Tree whole = tree(CATEGORIES + "/category-roots", none);
            assertTrue(whole.offered().containsAll(
                    List.of(root, own, child, inactive, foreign, foreignChild, foreignLeaf, outside)));
            assertEquals(Set.of(), whole.pathOnly());
        }
    }

    @Test
    void theCategoryTreeOfAnUnknownDomainOffersWhatItsSearchFinds() {
        String prefix = "IT-tree-" + System.nanoTime();
        int root = category(prefix + " root", null, Map.of());
        int inactive = category(prefix + " inactive", root, Map.of("active", false));

        Tree tree = tree(CATEGORIES + "/category-roots", "no-such-domain");
        assertTrue(tree.offered().contains(root));
        assertFalse(tree.offered().contains(inactive));
        assertEquals(Set.of(root), search(CATEGORIES, "no-such-domain", prefix));
    }

    // ------------------------------------------------------------------------------------------- //
    // Areas
    // ------------------------------------------------------------------------------------------- //

    @Test
    void theAreaTreeOfADomainOffersWhatItsSearchFinds() {
        String prefix = "IT-tree-" + System.nanoTime();
        int root = area(prefix + " root", null, true);
        int own = area(prefix + " own", root, true);
        int child = area(prefix + " child", own, true);
        int inactive = area(prefix + " inactive", own, false);
        int outside = area(prefix + " outside", root, true);
        String domain = domain(Map.of("areas", List.of(Map.of("id", own))));

        Tree tree = tree(AREAS + "/area-roots", domain);
        assertEquals(Set.of(own, child), tree.offered(), "what the tree offers");
        assertEquals(Set.of(root), tree.pathOnly(), "the parent there only for an area below it");
        assertEquals(tree.offered(), search(AREAS, domain, prefix), "typing finds the same");

        for (String none : new String[] {null, ""}) {
            Tree whole = tree(AREAS + "/area-roots", none);
            assertTrue(whole.offered().containsAll(List.of(root, own, child, inactive, outside)));
            assertEquals(Set.of(), whole.pathOnly());
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // Helpers
    // ------------------------------------------------------------------------------------------- //

    private int category(String name, Integer parentId, Map<String, Object> fields) {
        Map<String, Object> body = entity(name, parentId, true);
        body.put("type", "CATEGORY");
        body.putAll(fields);
        return create(CATEGORIES + "/category", body);
    }

    private int area(String name, Integer parentId, boolean active) {
        return create(AREAS + "/area", entity(name, parentId, active));
    }

    private static Map<String, Object> entity(String name, Integer parentId, boolean active) {
        Map<String, Object> body = new HashMap<>();
        body.put("active", active);
        body.put("descs", List.of(Map.of("lang", "en", "name", name)));
        if (parentId != null) {
            body.put("parent", Map.of("id", parentId));
        }
        return body;
    }

    private int create(String path, Map<String, Object> body) {
        int id = given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(body)
                .when().post(path).then().statusCode(200).extract().path("id");
        made.push(path + "/" + id);
        return id;
    }

    /** A domain with the given lists */
    private String domain(Map<String, Object> lists) {
        String domainId = "it-tree-domain-" + System.nanoTime();
        Map<String, Object> body = new HashMap<>(lists);
        body.put("domainId", domainId);
        body.put("name", "IT-tree domain");
        body.put("active", true);
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(body)
                .when().post("/rest/domains/domain").then().statusCode(200);
        made.push("/rest/domains/domain/" + domainId);
        return domainId;
    }

    private static Set<Integer> search(String path, String domain, String name) {
        List<Integer> ids = given().queryParam("lang", "en").queryParam("name", name).queryParam("domain", domain)
                .queryParam("limit", 100)
                .when().get(path + "/search").then().statusCode(200).extract().path("id");
        return new HashSet<>(ids);
    }

    private static Tree tree(String path, String domain) {
        var request = given().queryParam("lang", "en");
        if (domain != null) {
            request.queryParam("domain", domain);
        }
        Tree tree = new Tree(new HashSet<>(), new HashSet<>(), new HashMap<>());
        tree.add(request.when().get(path).then().statusCode(200).extract().path("$"), null);
        return tree;
    }

    /** A tree as the endpoint answers it: the ids it offers, those only on the way to one, and each one's parent */
    private record Tree(Set<Integer> offered, Set<Integer> pathOnly, Map<Integer, Integer> parents) {

        @SuppressWarnings("unchecked")
        private void add(Collection<Map<String, Object>> nodes, Integer parent) {
            for (Map<String, Object> node : nodes) {
                Integer id = (Integer) node.get("id");
                (Boolean.FALSE.equals(node.get("offered")) ? pathOnly : offered).add(id);
                parents.put(id, parent);
                if (node.get("children") != null) {
                    add((Collection<Map<String, Object>>) node.get("children"), id);
                }
            }
        }

        private List<Integer> pathTo(Integer id) {
            Deque<Integer> path = new ArrayDeque<>();
            for (Integer i = id; i != null; i = parents.get(i)) {
                path.push(i);
            }
            return List.copyOf(path);
        }
    }
}
