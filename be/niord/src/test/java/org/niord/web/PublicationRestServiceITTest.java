/*
 * Copyright 2024 Danish Maritime Authority.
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
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.publication.Publication;
import org.niord.core.publication.PublicationService;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.ContentMode;
import org.niord.core.publication.series.IssueStatus;
import org.niord.core.publication.series.NextIssueCreation;
import org.niord.core.publication.series.NumberingScheme;
import org.niord.core.publication.series.PublicationIssue;
import org.niord.core.publication.series.PublicationIssueDesc;
import org.niord.core.publication.series.PublicationSeries;
import org.niord.core.publication.series.ReleaseMode;
import org.niord.core.publication.series.SeededSeries;
import org.niord.core.publication.series.SeriesCadence;
import org.niord.core.publication.series.SeriesStatus;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.core.repo.RepoStore;
import org.niord.core.util.UidUtils;
import org.niord.test.ITTest;
import org.niord.test.KeycloakTestTokens;
import org.niord.test.LegacyPublicationRows;
import org.niord.test.RepoRows;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for {@link PublicationRestService}: the HTTP contract and authorization of the
 * {@code /rest/publications} endpoints.
 *
 * <p><b>Authorization model under test.</b> The class is annotated {@code @PermitAll}, so by default
 * every method is open to anonymous callers. The read endpoints {@code /search}, {@code /all} and
 * {@code /publication/{ids}} keep that class default and require no authentication, but a caller
 * who is not a signed-in user of a domain reads the <em>public tier</em> of {@code /search} and
 * {@code /all}: ACTIVE publications of main type PUBLICATION in a publishing category, whatever the
 * request asks for. A {@code user} token with the {@code NiordDomain} header keeps the unfiltered
 * lists. Two reads tighten the gate with method-level {@code @RolesAllowed}: {@code /search-details}
 * and {@code /editable-publication/{id}} require {@code ADMIN}. One read, {@code /export}, stays
 * {@code @PermitAll} but enforces {@code ADMIN} <em>programmatically</em> inside the handler via
 * {@code userService.isCallerInRole(ADMIN)}. Because {@code @PermitAll} lets even an anonymous caller
 * reach the handler, {@code /export} rejects the wrong identity with {@code 403} (the programmatic
 * check throws {@code NiordWebException(403)}) rather than the container's {@code 401}.
 *
 * <p><b>Tier oracle.</b> The role hierarchy is {@code sysadmin > admin > editor > user}
 * (see {@link org.niord.core.user.Roles}). The seeded identities (see {@link KeycloakTestTokens})
 * give one token per tier. Every authenticated request carries {@code NiordDomain: niord-nw} so
 * the domain augmentor realizes the full role chain (the only source of the {@code user} role). A
 * missing token yields the container's {@code 401} on {@code @RolesAllowed} endpoints; an authenticated
 * identity one tier too low yields {@code 403}. A token <em>without</em> the {@code NiordDomain} header
 * never gains the {@code user} role, so even an editor token is rejected with {@code 403} on the
 * {@code ADMIN}-tier {@code /search-details} endpoint.
 *
 * <p><b>Seeded data oracle.</b> The seed contains eight publications: ACTIVE {@code PUBLICATION}s in
 * the publishing category {@code dk-dma-publications}, others in the non-publishing categories
 * {@code dk-external-publications} and {@code dk-dma-internal-publications}, and two
 * {@code TEMPLATE}s. The seed regenerates publication UUIDs on every rebuild, so ids are resolved
 * at runtime: a public one from the anonymous {@code /all}, the status, main type and category of
 * every row from the admin {@code /export}. An unknown id on {@code /publication/<ids>} returns an
 * empty list (the lookup splits on commas and silently drops misses).
 *
 * <p><b>Reads only.</b> The old model is read-only: the addresses that wrote it answer {@code 405} where a
 * read shares the path and {@code 404} otherwise, and change nothing.
 *
 * <p>HTTP requests run in the server's own transaction. A test that needs a publication of its own commits it
 * through {@link LegacyPublicationRows}, since no endpoint makes one, and {@link #cleanup()} removes it; seeded
 * data is never mutated.
 *
 * <p>This is a framework-coupled test - see docs/framework-coupled-tests.md.
 */
class PublicationRestServiceITTest extends ITTest {

    /** Domain whose role chain the augmentor grants when named in the {@code NiordDomain} header. */
    private static final String NW_DOMAIN = "niord-nw";

    private static final String SEARCH         = "/rest/publications/search";
    private static final String SEARCH_DETAILS = "/rest/publications/search-details";
    private static final String ALL            = "/rest/publications/all";
    private static final String PUBLICATION    = "/rest/publications/publication/";
    private static final String EDITABLE       = "/rest/publications/editable-publication/";
    private static final String EXPORT         = "/rest/publications/export";

    /** The seeded publishing category ({@code publish = true}). */
    private static final String PUBLISHING_CATEGORY = "dk-dma-publications";

    /**
     * The publicationId of a seeded publication (status ACTIVE, mainType PUBLICATION). The seed's
     * publication UUIDs are regenerated on every rebuild, so we resolve a real one at runtime from the
     * anonymous {@code /all} endpoint instead of hard-coding a UUID that drifts across regenerations.
     */
    private String seededId;

    @BeforeEach
    void resolveSeededPublicationId() {
        seededId = given().when().get(ALL)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(1))
                .extract().path("[0].publicationId");
    }

    /** A request carrying the given bearer token and the {@code NiordDomain} header (full role chain). */
    private static RequestSpecification as(String token) {
        return given().auth().oauth2(token).header("NiordDomain", NW_DOMAIN);
    }

    @Autowired
    PublicationService publicationService;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RepoStore store;

    @PersistenceContext
    EntityManager em;

    /** Publications committed by a test, removed in {@link #cleanup()}. */
    private final List<String> createdPublicationIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String id : createdPublicationIds) {
            LegacyPublicationRows.remove(publicationService, id);
        }
        createdPublicationIds.clear();
    }

    /**
     * Commits a DRAFT publication in the PUBLISHING category, so the only thing keeping it from the
     * public tier is its status.
     */
    private String createDraftInAPublishingCategory() {
        return create(Map.of(
                "publicationId", UidUtils.newUid(),
                "mainType", "PUBLICATION",
                "type", "LINK",
                "status", "DRAFT",
                "category", Map.of("categoryId", PUBLISHING_CATEGORY)));
    }

    /** Commits an old publication, which no endpoint makes, and tracks it for {@link #cleanup()}. */
    private String create(Map<String, Object> body) {
        String id = LegacyPublicationRows.create(publicationService, body);
        createdPublicationIds.add(id);
        return id;
    }

    /** An old publication of niord-nw with every field set, in two languages. */
    private static Map<String, Object> fullBody(String id, String type, String status) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("publicationId", id);
        p.put("mainType", "PUBLICATION");
        p.put("type", type);
        p.put("status", status);
        p.put("category", Map.of("categoryId", PUBLISHING_CATEGORY));
        p.put("domain", Map.of("domainId", NW_DOMAIN));
        p.put("publishDateFrom", Instant.parse("2026-09-01T00:00:00Z").toEpochMilli());
        p.put("publishDateTo", Instant.parse("2026-12-31T23:00:00Z").toEpochMilli());
        p.put("edition", 3);
        p.put("periodicalType", "MONTHLY");
        p.put("messagePublication", "EXTERNAL");
        p.put("messageTagFilter", "msg.status == Status.PUBLISHED");
        p.put("languageSpecific", true);
        p.put("printSettings", Map.of("pageSize", "A4"));
        p.put("reportParams", Map.of("subtitle", "IT"));
        p.put("descs", List.of(
                Map.of("lang", "da", "title", "IT old da", "link", "https://example.org/da.pdf",
                        "messagePublicationFormat", "Se IT old da"),
                Map.of("lang", "en", "title", "IT old en", "link", "https://example.org/en.pdf",
                        "messagePublicationFormat", "See IT old en")));
        return p;
    }

    /**
     * The ids of the legacy rows OUTSIDE the public tier -- not ACTIVE, not a PUBLICATION, or in a
     * category that does not publish -- read from the admin export, which carries status and main
     * type. Asserted non-empty with a template and an internal-category row among them, so a test
     * built on it cannot pass over nothing.
     */
    private Set<String> idsOutsideThePublicTier() {
        List<Map<String, Object>> rows = as(accessToken("admin")).when().get(EXPORT)
                .then().statusCode(200).extract().jsonPath().getList("$");
        Set<String> outside = new HashSet<>();
        boolean template = false;
        boolean internal = false;
        for (Map<String, Object> row : rows) {
            @SuppressWarnings("unchecked")
            Map<String, Object> category = (Map<String, Object>) row.get("category");
            boolean publishes = category != null && Boolean.TRUE.equals(category.get("publish"));
            boolean isTemplate = "TEMPLATE".equals(row.get("mainType"));
            template |= isTemplate;
            internal |= !publishes;
            if (!"ACTIVE".equals(row.get("status")) || isTemplate || !publishes) {
                outside.add((String) row.get("publicationId"));
            }
        }
        assertTrue(template && internal,
                "the seed no longer holds a template and a row in a non-publishing category; "
                        + "the public-tier assertions below would prove nothing");
        return outside;
    }

    /** The publicationIds of a JSON array response. */
    private static Set<String> ids(List<Map<String, Object>> rows) {
        Set<String> out = new HashSet<>();
        rows.forEach(r -> out.add((String) r.get("publicationId")));
        return out;
    }

    /** Every row of an anonymous response sits in a publishing category, as the wire says. */
    private static void assertAllInAPublishingCategory(List<Map<String, Object>> rows) {
        for (Map<String, Object> row : rows) {
            @SuppressWarnings("unchecked")
            Map<String, Object> category = (Map<String, Object>) row.get("category");
            assertTrue(category != null && Boolean.TRUE.equals(category.get("publish")),
                    "an anonymous caller was served " + row.get("publicationId")
                            + ", which is not in a publishing category");
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // GET /search — @PermitAll. Anonymous reads the public tier; a signed-in user reads everything.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void search_anonymousReturnsPagedResult() {
        given().when().get(SEARCH)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("data", notNullValue())
                .body("total", greaterThanOrEqualTo(1));
    }

    /**
     * The request cannot widen the anonymous search: the status, the main type and the publish flag
     * are the public tier's whatever the query string says.
     */
    @Test
    void search_anonymousReadsOnlyThePublicTierWhateverItAsksFor() {
        String draft = createDraftInAPublishingCategory();
        Set<String> outside = idsOutsideThePublicTier();

        List<Map<String, List<String>>> queries = List.of(
                Map.of(),
                Map.of("status", List.of("DRAFT", "RECORDING", "INACTIVE", "ACTIVE")),
                Map.of("mainType", List.of("TEMPLATE")),
                Map.of("category", List.of("dk-external-publications")));
        for (Map<String, List<String>> query : queries) {
            RequestSpecification request = given().queryParam("maxSize", 1000);
            query.forEach((name, values) -> request.queryParam(name, values.toArray()));
            List<Map<String, Object>> rows = request.when().get(SEARCH)
                    .then().statusCode(200).extract().jsonPath().getList("data");
            assertAllInAPublishingCategory(rows);
            Set<String> leaked = ids(rows);
            leaked.retainAll(outside);
            assertTrue(leaked.isEmpty(), "anonymous /search " + query
                    + " served rows outside the public tier: " + leaked);
            assertFalse(ids(rows).contains(draft), "anonymous /search " + query + " served a DRAFT");
        }
    }

    /**
     * The anonymous page size is the caller's, kept within the ceiling of the message searches: a size
     * below 1 is one row, not the whole list.
     */
    @Test
    void search_anonymousPageSizeIsKeptWithinTheCeiling() {
        JsonPath page = given().queryParam("maxSize", 0).when().get(SEARCH)
                .then().statusCode(200).extract().jsonPath();
        assertTrue(page.getLong("total") >= 2,
                "the seed no longer holds two public-tier rows; the assertion below would prove nothing");
        // FAILS on the pre-fix code (a size below 1 served every matching row).
        assertEquals(1, page.getList("data").size());
    }

    /** A signed-in user's picker keeps the unfiltered search, drafts and internal categories included. */
    @Test
    void search_userStillReadsDraftsAndInternalCategories() {
        String draft = createDraftInAPublishingCategory();

        List<Map<String, Object>> drafts = as(accessToken("user")).queryParam("status", "DRAFT")
                .queryParam("maxSize", 1000)
                .when().get(SEARCH)
                .then().statusCode(200).extract().jsonPath().getList("data");
        assertTrue(ids(drafts).contains(draft), "a signed-in user lost the DRAFT row the picker offers");

        List<Map<String, Object>> internal = as(accessToken("user"))
                .queryParam("category", "dk-dma-internal-publications")
                .when().get(SEARCH)
                .then().statusCode(200).extract().jsonPath().getList("data");
        assertFalse(internal.isEmpty(), "a signed-in user lost the internal-category rows");
    }

    // ------------------------------------------------------------------------------------------- //
    // GET /all — @PermitAll. Anonymous reads the public tier; a signed-in user reads every row.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void all_anonymousReturnsSeededPublications() {
        given().when().get(ALL)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(1));
    }

    /**
     * Anonymous /all holds only the public tier -- no template, no internal-category row, no draft --
     * while a signed-in user's /all still holds all of them.
     */
    @Test
    void all_anonymousReadsOnlyThePublicTierAndAUserReadsEverything() {
        String draft = createDraftInAPublishingCategory();
        Set<String> outside = idsOutsideThePublicTier();

        List<Map<String, Object>> anonymous = given().when().get(ALL)
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertAllInAPublishingCategory(anonymous);
        Set<String> leaked = ids(anonymous);
        leaked.retainAll(outside);
        assertTrue(leaked.isEmpty(), "anonymous /all served rows outside the public tier: " + leaked);

        Set<String> signedIn = ids(as(accessToken("user")).when().get(ALL)
                .then().statusCode(200).extract().jsonPath().getList("$"));
        assertTrue(signedIn.containsAll(outside),
                "a signed-in user's /all lost rows outside the public tier; it is meant to be unchanged");
        assertTrue(signedIn.contains(draft));
    }

    // ------------------------------------------------------------------------------------------- //
    // GET /publication/{ids} — @PermitAll. Open to anonymous; known id -> one element, unknown -> none.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void getPublication_knownIdReturnsSingleMatch() {
        given().when().get(PUBLICATION + seededId)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("size()", is(1))
                .body("[0].publicationId", is(seededId));
    }

    @Test
    void getPublication_unknownIdReturnsEmptyList() {
        given().when().get(PUBLICATION + "no-such-id")
                .then().statusCode(200)
                .body("size()", is(0));
    }

    /**
     * An unreleased publication: an anonymous caller still gets the row and its title, so a stored citation keeps
     * rendering, but not the address of its document. A signed-in user gets that too.
     */
    @Test
    void getPublication_anonymousIsNotHandedTheDocumentAddressOfADraft() {
        String id = create(fullBody(UidUtils.newUid(), "LINK", "DRAFT"));

        given().queryParam("lang", "en")
                .when().get(PUBLICATION + id)
                .then().statusCode(200)
                .body("size()", is(1))
                .body("[0].descs.find { it.lang == 'en' }.title", is("IT old en"))
                .body("[0].descs.find { it.lang == 'en' }.link", nullValue())
                .body("[0].descs.find { it.lang == 'en' }.fileName", nullValue());

        as(accessToken("user")).queryParam("lang", "en")
                .when().get(PUBLICATION + id)
                .then().statusCode(200)
                .body("[0].descs.find { it.lang == 'en' }.link", is("https://example.org/en.pdf"));
    }

    // ------------------------------------------------------------------------------------------- //
    // GET /search-details — @RolesAllowed(ADMIN), like /publication-series/search-details: the system
    // shape carries every domain's administration configuration. anon -> 401; editor token WITHOUT
    // the NiordDomain header -> 403; user and editor WITH it -> 403; admin -> 200 + data list.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void searchDetails_rejectsAnonymousWith401() {
        given().when().get(SEARCH_DETAILS).then().statusCode(401);
    }

    @Test
    void searchDetails_withoutDomainHeaderForbidsEditorWith403() {
        // No NiordDomain header: the editor is still a user and an editor on niord-client-master's roles,
        // but /search-details asks for admin, which an editor never holds -> 403 (not the missing header).
        given().auth().oauth2(accessToken("editor")).when().get(SEARCH_DETAILS).then().statusCode(403);
    }

    @Test
    void searchDetails_forbidsUserAndEditorWith403() {
        as(accessToken("user")).when().get(SEARCH_DETAILS).then().statusCode(403);
        as(accessToken("editor")).when().get(SEARCH_DETAILS).then().statusCode(403);
    }

    @Test
    void searchDetails_allowsAdminAndReturnsPagedResult() {
        as(accessToken("admin")).when().get(SEARCH_DETAILS)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("data", notNullValue())
                .body("total", greaterThanOrEqualTo(0));
    }

    // ------------------------------------------------------------------------------------------- //
    // GET /editable-publication/{id} — @RolesAllowed(ADMIN). anon -> 401; editor one tier too low -> 403;
    // admin -> 200 with the seeded publication's id.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void editablePublication_rejectsAnonymousWith401() {
        given().when().get(EDITABLE + seededId).then().statusCode(401);
    }

    @Test
    void editablePublication_forbidsEditorWith403() {
        // KEY adjacent-tier case: an authenticated editor lacks 'admin'.
        as(accessToken("editor")).when().get(EDITABLE + seededId).then().statusCode(403);
    }

    @Test
    void editablePublication_allowsAdminAndReturnsSeededPublication() {
        as(accessToken("admin")).when().get(EDITABLE + seededId)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("publicationId", is(seededId));
    }

    /** The read carries every stored field in every language, and makes no folder to edit in. */
    @Test
    void editablePublication_carriesEveryFieldAndNoFolderToEditIn() {
        Map<String, Object> stored = fullBody(UidUtils.newUid(), "LINK", "DRAFT");
        String id = create(stored);

        JsonPath read = as(accessToken("admin")).when().get(EDITABLE + id)
                .then().statusCode(200).extract().jsonPath();
        for (String field : List.of("publicationId", "mainType", "type", "status", "edition", "periodicalType",
                "messagePublication", "messageTagFilter", "languageSpecific", "printSettings", "reportParams")) {
            assertEquals(stored.get(field), read.get(field), field);
        }
        assertEquals(PUBLISHING_CATEGORY, read.getString("category.categoryId"));
        assertEquals(NW_DOMAIN, read.getString("domain.domainId"));
        for (String lang : List.of("da", "en")) {
            assertEquals("IT old " + lang, read.getString("descs.find { it.lang == '" + lang + "' }.title"));
            assertEquals("https://example.org/" + lang + ".pdf",
                    read.getString("descs.find { it.lang == '" + lang + "' }.link"));
        }
        assertEquals(UidUtils.uidToHashedFolderPath(Publication.PUBLICATION_REPO_FOLDER, id),
                read.getString("repoPath"), "the publication's own folder");
        assertNull(read.getString("editRepoPath"), "a read makes no folder to edit in");
    }

    // ------------------------------------------------------------------------------------------- //
    // The old model is read-only: no address creates, changes, releases or removes a publication or puts a
    // file in its folder, whoever asks. PublicationRestServiceReadOnlyTest holds the same over the handlers.
    // ------------------------------------------------------------------------------------------- //

    /** The requests that wrote the old model, for the publication; each as the administrator of its domain. */
    private Map<String, Response> formerWrites(String id) {
        String base = "/rest/publications";
        Map<String, Object> body = fullBody(id, "LINK", "ACTIVE");
        Map<String, Response> answers = new LinkedHashMap<>();
        answers.put("create", json().body(fullBody(UidUtils.newUid(), "LINK", "DRAFT")).post(base + "/publication"));
        answers.put("create, with a slash",
                json().body(fullBody(UidUtils.newUid(), "LINK", "DRAFT")).post(base + "/publication/"));
        answers.put("save", json().body(body).put(base + "/publication/" + id));
        answers.put("delete", json().delete(base + "/publication/" + id));
        answers.put("status", json().body(Map.of("publicationId", id, "status", "ACTIVE")).put(base + "/update-status"));
        answers.put("release", json().put(base + "/release-publication/" + id));
        answers.put("report", json().body(Map.of("lang", "en"))
                .post(base + "/generate-publication-report/temp/it?report=standard"));
        answers.put("file", as(accessToken("admin")).multiPart("data", "{\"lang\":\"en\"}")
                .multiPart("file", "it.txt", "it".getBytes(StandardCharsets.UTF_8))
                .post(base + "/upload-publication-file/temp/it"));
        answers.put("import", as(accessToken("admin"))
                .multiPart("file", "it.json", "[]".getBytes(StandardCharsets.UTF_8), "application/json")
                .post(base + "/upload-publications"));
        answers.put("new template", json().get(base + "/new-publication-template"));
        answers.put("copy template", json().get(base + "/copy-publication-template/" + id));
        return answers;
    }

    private RequestSpecification json() {
        return as(accessToken("admin")).contentType(ContentType.JSON);
    }

    /** The publication's row and its description rows, every column, as the database holds them. */
    private List<String> storedRows(String id) {
        List<String> rows = new ArrayList<>(jdbc.queryForList(
                "SELECT to_jsonb(p)::text FROM public.\"Publication\" p WHERE p.\"publicationId\" = ?",
                String.class, id));
        rows.addAll(jdbc.queryForList("SELECT to_jsonb(d)::text FROM public.\"PublicationDesc\" d"
                + " JOIN public.\"Publication\" p ON p.id = d.entity_id WHERE p.\"publicationId\" = ?"
                + " ORDER BY d.lang", String.class, id));
        return rows;
    }

    private long rowsOf(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM public.\"" + table + "\"", Long.class);
    }

    @Test
    void noAddressWritesAnOldPublication() {
        String id = create(fullBody(UidUtils.newUid(), "LINK", "DRAFT"));
        List<String> before = storedRows(id);
        assertEquals(3, before.size(), "the publication and its two descriptions");
        long publications = rowsOf("Publication");
        long jobs = rowsOf("BatchData");

        Map<String, Integer> served = new LinkedHashMap<>();
        formerWrites(id).forEach((what, answer) -> {
            if (answer.statusCode() != 404 && answer.statusCode() != 405) {
                served.put(what, answer.statusCode());
            }
        });

        assertEquals(Map.of(), served, "addresses that answer something else than 404 or 405");
        assertEquals(before, storedRows(id), "the publication is as it was");
        assertEquals(publications, rowsOf("Publication"), "no publication was made or removed");
        assertEquals(jobs, rowsOf("BatchData"), "no import was started");
    }

    /**
     * An issue imported from an old publication serves its document from that publication's folder. A save of the old
     * publication is refused, and the issue's document is served byte for byte as before.
     */
    @Test
    void theDocumentOfAnImportedIssueStaysAsReleasedAfterARefusedSave() {
        String id = UidUtils.newUid();
        String file = UidUtils.uidToHashedFolderPath(Publication.PUBLICATION_REPO_FOLDER, id) + "/1/released.txt";
        String address = "/rest/repo/file/" + file;
        Map<String, Object> body = fullBody(id, "REPOSITORY", "ACTIVE");
        body.put("revision", 1);
        create(body);
        RepoRows.writeText(store, file, "the released document");
        Integer seriesId = null;
        try {
            seriesId = importedIssueOf(id, file, address);
            assertEquals("the released document", given().when().get(address).then().statusCode(200).extract().asString());

            json().body(body).when().put(PUBLICATION + id).then().statusCode(405);

            assertEquals("the released document", given().when().get(address).then().statusCode(200).extract().asString());
            // The citation resolves to the issue, whose link is that file's address
            given().when().get(PUBLICATION + id).then().statusCode(200)
                    .body("size()", is(1))
                    .body("[0].descs[0].link", endsWith(address));
        } finally {
            Integer made = seriesId;
            if (made != null) {
                Tx.requiringNew().run(() -> SeededSeries.delete(em, List.of(made)));
            }
            store.deleteFolder(file.substring(0, file.indexOf("/1/")));
        }
    }

    /** Commits a published issue that took over the old publication's id and folder; answers its series' row id. */
    private Integer importedIssueOf(String publicationId, String file, String address) {
        return Tx.requiringNew().call(() -> {
            Publication old = publicationService.findByPublicationId(publicationId);
            PublicationSeries series = new PublicationSeries();
            series.setSeriesId(TestIds.series());
            series.setStatus(SeriesStatus.ACTIVE);
            series.setContentMode(ContentMode.UPLOADED_FILE);
            series.setCadence(SeriesCadence.NONE);
            series.setReleaseMode(ReleaseMode.MANUAL_GATE);
            series.setNextIssueCreation(NextIssueCreation.MANUAL);
            series.setMessagePublication(MessagePublication.NONE);
            series.setNumberingScheme(NumberingScheme.NONE);
            series.setCategory(old.getCategory());
            series.setDomain(old.getDomain());
            series.getLanguages().add("en");
            series.createDesc("en").setName("IT imported series");
            em.persist(series);

            PublicationIssue issue = new PublicationIssue();
            issue.setPublicId(publicationId);
            issue.setLegacyPublicationId(publicationId);
            issue.setSeries(series);
            issue.setRepoPath(old.getRepoPath());
            issue.setStatus(IssueStatus.PUBLISHED);
            issue.setPublishedAt(new Date());
            issue.setPublicFrom(new Date());
            PublicationIssueDesc desc = issue.createDesc("en");
            desc.setName("IT imported issue");
            desc.setFileName("released.txt");
            desc.setFilePath(file);
            desc.setLink(address);
            em.persist(issue);
            return series.getId();
        });
    }

    // ------------------------------------------------------------------------------------------- //
    // GET /export — @PermitAll, but ADMIN enforced programmatically -> wrong identity is 403, not 401
    // (the @PermitAll handler is reached, then throws NiordWebException(403)). admin -> 200 + array.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void export_rejectsAnonymousWith403() {
        given().when().get(EXPORT).then().statusCode(403);
    }

    @Test
    void export_forbidsEditorWith403() {
        as(accessToken("editor")).when().get(EXPORT).then().statusCode(403);
    }

    @Test
    void export_allowsAdminAndReturnsJsonArray() {
        as(accessToken("admin")).when().get(EXPORT)
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(0));
    }
}
