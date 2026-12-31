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

package org.niord.web.publication;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.niord.core.NiordApp;
import org.niord.core.TestDataLabel;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.IssueArchiveService;
import org.niord.core.repo.RepoCache;
import org.niord.core.repo.RepoStore;
import org.niord.core.settings.Setting;
import org.niord.test.PdfFixtures;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The administration download of a superseded publication document
 * ({@code GET /rest/publication-issues/issue/{publicId}/archive/{auditEntryId}/{lang}}) on a deployment that is not
 * production: an archived PDF is handed out as its copy with the test-data mark, whatever its name, one that cannot
 * carry the mark (a file that is no PDF among them) is refused, and the archived row is never changed; in production
 * the archived bytes come back as they are.
 *
 * <p>The documents are uploaded to an issue of an uploaded-file series, published and replaced, so each replacement
 * archives the released document. The suite runs in production, so the mode row is put back in a finally block.
 */
class PublicationArchiveTestDataITTest extends PublicationHttpFixture {

    private static final String SERIES = "/rest/publication-series";
    private static final String ISSUES = "/rest/publication-issues";

    @Autowired
    NiordApp app;

    @Autowired
    RepoStore store;

    @Autowired
    RepoCache cache;

    @Test
    void anArchivedPdfIsHandedOutMarkedOutsideProductionAndOneThatCannotBeMarkedIsRefused() {
        byte[] released = PdfFixtures.pdf("Released edition", 2);
        byte[] corrected = PdfFixtures.pdf("Corrected edition", 1);

        String seriesId = documentSeries(newCategory());
        String publicId = (String) object(as("admin").body(Map.of("seriesId", seriesId))
                .post(ISSUES + "/issue")).get("publicId");
        try {
            upload(publicId, "da", "notice.pdf", released);
            upload(publicId, "en", "notice-en.pdf", PdfFixtures.DAMAGED);
            publish(publicId);

            // Each replacement of a published document archives the released one
            upload(publicId, "da", "notice.pdf", corrected);
            Object daEntry = entry(publicId).get("id");
            upload(publicId, "en", "notice-en.pdf", corrected);
            Object enEntry = entry(publicId).get("id");
            String da = ISSUES + "/issue/" + publicId + "/archive/" + daEntry + "/da";
            String en = ISSUES + "/issue/" + publicId + "/archive/" + enEntry + "/en";

            assertFalse(app.isNonProduction(), "precondition: the suite runs in production");
            assertArrayEquals(released, archived(da), "production hands out the archived bytes");
            assertArrayEquals(PdfFixtures.DAMAGED, archived(en));

            Object originalMode = Tx.requiringNew().call(() -> em.find(Setting.class, "mode").getValue());
            try {
                putMode("test");

                Response marked = as("admin").get(da);
                marked.then().statusCode(200)
                        .header("Cache-Control", containsString("no-store"))
                        .header("Content-Disposition", containsString("notice.pdf"));
                byte[] body = marked.asByteArray();
                assertTrue(PdfFixtures.isMarked(body), "the archived PDF carries the marker");
                assertTrue(PdfFixtures.textOf(body, 1).contains(TestDataLabel.LONG), "the banner on page 1");
                assertTrue(PdfFixtures.textOf(body, 2).contains(TestDataLabel.SHORT), "the watermark on page 2");
                assertTrue(PdfFixtures.textOf(body, 2).contains("Released edition page 2"), "the archived content");

                String refusal = as("admin").get(en)
                        .then().statusCode(403)
                        .contentType(containsString("text/plain"))
                        .extract().asString();
                assertTrue(refusal.contains(TestDataLabel.LONG), refusal);
                assertTrue(refusal.contains("cannot be shown on a test system"), refusal);
            } finally {
                putMode(originalMode);
            }

            assertArrayEquals(released, archived(da), "the archived row is unchanged");
        } finally {
            store.deleteFolder(IssueArchiveService.archiveFolderFor(publicId));
            cache.evict(IssueArchiveService.archiveFolderFor(publicId));
        }
    }

    // This door answers every archived file as a PDF, so outside production every file is stamped, whatever its name

    @Test
    void anArchivedFileWithoutAPdfNameIsHandedOutMarkedOutsideProductionOrRefused() {
        byte[] released = PdfFixtures.pdf("Released edition", 2);
        byte[] text = "not a PDF at all".getBytes(StandardCharsets.UTF_8);
        byte[] corrected = PdfFixtures.pdf("Corrected edition", 1);

        String seriesId = documentSeries(newCategory());
        String publicId = (String) object(as("admin").body(Map.of("seriesId", seriesId))
                .post(ISSUES + "/issue")).get("publicId");
        try {
            upload(publicId, "da", "notice", released);
            // A file that is no PDF: refused as an upload today, and stored before the rule
            upload(publicId, "en", "notes", released);
            Tx.requiringNew().run(() -> store.write("publications/" + publicId + "/notes", text, Instant.now()));
            publish(publicId);

            upload(publicId, "da", "notice", corrected);
            Object daEntry = entry(publicId).get("id");
            upload(publicId, "en", "notes", corrected);
            Object enEntry = entry(publicId).get("id");
            String da = ISSUES + "/issue/" + publicId + "/archive/" + daEntry + "/da";
            String en = ISSUES + "/issue/" + publicId + "/archive/" + enEntry + "/en";

            assertFalse(app.isNonProduction(), "precondition: the suite runs in production");
            assertArrayEquals(released, archived(da), "production hands out the archived bytes");
            assertArrayEquals(text, archived(en));

            Object originalMode = Tx.requiringNew().call(() -> em.find(Setting.class, "mode").getValue());
            try {
                putMode("test");

                Response marked = as("admin").get(da);
                marked.then().statusCode(200)
                        .header("Content-Disposition", containsString("notice"));
                byte[] body = marked.asByteArray();
                assertTrue(PdfFixtures.isMarked(body), "the archived PDF without a PDF name carries the marker");
                assertTrue(PdfFixtures.textOf(body, 1).contains(TestDataLabel.LONG), "the banner on page 1");

                String refusal = as("admin").get(en)
                        .then().statusCode(403)
                        .contentType(containsString("text/plain"))
                        .extract().asString();
                assertTrue(refusal.contains("cannot be shown on a test system"), refusal);
                assertFalse(refusal.contains("not a PDF at all"), "nothing of the file: " + refusal);
            } finally {
                putMode(originalMode);
            }

            assertArrayEquals(released, archived(da), "production again hands out the archived bytes");
            assertArrayEquals(text, archived(en));
        } finally {
            store.deleteFolder(IssueArchiveService.archiveFolderFor(publicId));
            cache.evict(IssueArchiveService.archiveFolderFor(publicId));
        }
    }

    // ------------------------------------------------------------------------------------------- //

    /** The archived document's bytes, as an administrator downloads it */
    private byte[] archived(String address) {
        return as("admin").get(address).then().statusCode(200).extract().asByteArray();
    }

    /** An unscheduled series whose document is an uploaded file, in Danish and English, activated */
    private String documentSeries(String categoryId) {
        String seriesId = track(TestIds.series());
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("seriesId", seriesId);
        s.put("categoryId", categoryId);
        s.put("domainId", DOMAIN);
        s.put("kind", "UNSCHEDULED");
        s.put("contentMode", "UPLOADED_FILE");
        s.put("cadence", "NONE");
        s.put("cutoffDefault", "RELEASE_MOMENT");
        s.put("numberingScheme", "NONE");
        s.put("nextIssueCreation", "MANUAL");
        s.put("availability", "ALL_DOMAINS");
        s.put("languages", List.of("da", "en"));
        s.put("messagePublication", "NONE");
        s.put("descs", List.of(Map.of("lang", "da", "name", "IT dokument"), Map.of("lang", "en", "name", "IT document")));
        object(as("admin").body(s).post(SERIES + "/series"));
        int v = intOf(object(as("admin").get(SERIES + "/editable-series/" + seriesId)), "version");
        object(as("admin").body("\"ACTIVE\"").put(SERIES + "/series/" + seriesId + "/status?version=" + v));
        return seriesId;
    }

    private int version(String publicId) {
        return intOf(object(as("admin").get(ISSUES + "/editable-issue/" + publicId)), "version");
    }

    private void upload(String publicId, String lang, String fileName, byte[] content) {
        object(given().auth().oauth2(accessToken("admin")).header("NiordDomain", DOMAIN)
                .multiPart("file", fileName, content, "application/pdf")
                .post(ISSUES + "/issue/" + publicId + "/file/" + lang + "?version=" + version(publicId)));
    }

    /** Publishes at the release moment, acknowledging every warning the rail raises */
    private void publish(String publicId) {
        Map<String, Object> rail = object(as("admin").get(ISSUES + "/issue/" + publicId + "/publish-checklist"));
        List<String> codes = listOf(rail, "rows").stream()
                .filter(row -> Boolean.TRUE.equals(row.get("acknowledgeable")) && !Boolean.TRUE.equals(row.get("passed"))
                        && row.get("acknowledgeCode") != null)
                .map(row -> (String) row.get("acknowledgeCode"))
                .toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("acknowledgedWarnings", codes);
        body.put("version", version(publicId));
        object(as("admin").body(body).put(ISSUES + "/issue/" + publicId + "/publish"));
    }

    /** The newest manual replacement on the issue's trail */
    private Map<String, Object> entry(String publicId) {
        return array(as("admin").get(ISSUES + "/issue/" + publicId + "/audit")).stream()
                .filter(e -> "FILE_REPLACED_MANUALLY".equals(e.get("action")))
                .max(java.util.Comparator.comparing(e -> ((Number) e.get("id")).longValue()))
                .orElseThrow(() -> new AssertionError("no FILE_REPLACED_MANUALLY entry"));
    }

    /** Saves the mode through the Settings page's endpoint, as a sysadmin */
    private void putMode(Object value) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("key", "mode");
        body.put("value", value);
        given().auth().oauth2(accessToken())
                .contentType(ContentType.JSON)
                .body(body)
                .when().put("/rest/settings/setting/mode")
                .then().statusCode(200);
        assertEquals(NiordApp.isNonProductionMode(value == null ? null : value.toString()), app.isNonProduction(),
                "the saved mode is followed at once");
    }
}
