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
import io.restassured.response.Response;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.niord.core.NiordApp;
import org.niord.core.TestDataLabel;
import org.niord.core.repo.RepoCache;
import org.niord.core.repo.RepoFileInfo;
import org.niord.core.repo.RepoStore;
import org.niord.core.settings.Setting;
import org.niord.test.ITTest;
import org.niord.test.PdfFixtures;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET /rest/repo/file/...} of a stored PDF on a deployment that is not production: the copy with the test-data
 * mark is served, from the cache tree, with an ETag of its own, a 304 on that tag, a {@code HEAD} and a {@code Range}
 * answered from the copy; the row is never changed; a PDF that cannot carry the mark is refused; another file is
 * served as it is; and in production every answer is the one it always was.
 *
 * <p>The suite runs in production, so the tests that switch the mode put the row back in a finally block, and no
 * other class sees another mode. The files are rows written here under unique folders, deleted after each test with
 * their cached copies.
 */
class RepositoryTestDataPdfITTest extends ITTest {

    @Autowired
    RepoStore store;

    @Autowired
    RepoCache cache;

    @Autowired
    NiordApp app;

    @PersistenceContext
    EntityManager em;

    private final List<String> folders = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (String folder : folders) {
            store.deleteFolder(folder);
            cache.evict(folder);
        }
        folders.clear();
    }

    @Test
    void outsideProductionAStoredPdfIsServedAsItsMarkedCopyAndInProductionAsItIs() throws Exception {
        String folder = folder("messages/it-testdata-");
        String path = folder + "/notice.pdf";
        byte[] stored = PdfFixtures.pdf("Notice", 2);
        RepoFileInfo row = store.write(path, stored, Instant.now());
        String text = folder + "/notes.txt";
        RepoFileInfo textRow = store.write(text, "plain notes".getBytes(StandardCharsets.UTF_8), Instant.now());

        // Production: the row, under the row's tag
        assertFalse(app.isNonProduction(), "precondition: the suite runs in production");
        Response before = get(path);
        assertArrayEquals(stored, before.asByteArray());
        assertEquals(row.etag(), before.header("ETag"));

        Object originalMode = mode();
        String stampedEtag;
        try {
            putMode("test");

            Response marked = given().when().get("/rest/repo/file/" + path);
            marked.then().statusCode(200)
                    .contentType(containsString("application/pdf"))
                    .header("Content-Disposition", startsWith("inline"))
                    .header("Content-Disposition", containsString("notice.pdf"))
                    .header("X-Content-Type-Options", "nosniff");
            byte[] body = marked.asByteArray();
            assertTrue(PdfFixtures.isMarked(body), "the served PDF carries the marker");
            assertTrue(PdfFixtures.textOf(body, 1).contains(TestDataLabel.LONG), "the banner on page 1");
            assertTrue(PdfFixtures.textOf(body, 2).contains(TestDataLabel.SHORT), "the watermark on page 2");
            assertTrue(PdfFixtures.textOf(body, 2).contains("Notice page 2"), "the content is kept");

            stampedEtag = marked.header("ETag");
            assertNotEquals(row.etag(), stampedEtag, "the copy's tag is never the row's");
            assertTrue(stampedEtag.startsWith("W/\"testdata_"), stampedEtag);

            // A conditional GET on the copy's tag; the row's tag revalidates into the copy
            given().header("If-None-Match", stampedEtag)
                    .when().get("/rest/repo/file/" + path)
                    .then().statusCode(304)
                    .header("Content-Disposition", startsWith("inline"));
            assertArrayEquals(body, given().header("If-None-Match", row.etag())
                    .when().get("/rest/repo/file/" + path)
                    .then().statusCode(200).extract().asByteArray());

            // HEAD and Range come from the copy
            given().when().head("/rest/repo/file/" + path)
                    .then().statusCode(200)
                    .header("Content-Length", String.valueOf(body.length))
                    .header("ETag", stampedEtag);
            Response range = given().header("Range", "bytes=0-99").when().get("/rest/repo/file/" + path);
            range.then().statusCode(206)
                    .header("Content-Range", "bytes 0-99/" + body.length);
            assertArrayEquals(Arrays.copyOf(body, 100), range.asByteArray(), "the range is the copy's");

            // Another file is served as it is stored
            Response plain = get(text);
            assertEquals("plain notes", plain.asString());
            assertEquals(textRow.etag(), plain.header("ETag"));

            // The row is never changed
            RepoFileInfo after = store.stat(path).orElseThrow();
            assertEquals(row, after, "the row's hash, size and times are as written");
            assertArrayEquals(stored, store.readAll(after), "the row's bytes are as written");
        } finally {
            putMode(originalMode);
        }

        // Production again: the row, under the row's tag; a client holding the copy's tag revalidates into the row
        assertFalse(app.isNonProduction());
        Response again = given().header("If-None-Match", stampedEtag).when().get("/rest/repo/file/" + path);
        again.then().statusCode(200);
        assertArrayEquals(stored, again.asByteArray());
        assertEquals(row.etag(), again.header("ETag"));
    }

    @Test
    void outsideProductionAPdfThatCannotCarryTheMarkIsRefused() {
        String folder = folder("messages/it-testdata-refused-");
        String path = folder + "/damaged.pdf";
        store.write(path, PdfFixtures.DAMAGED, Instant.now());

        Object originalMode = mode();
        try {
            putMode("staging");

            String body = given().when().get("/rest/repo/file/" + path)
                    .then().statusCode(403)
                    .contentType(containsString("text/plain"))
                    .header("X-Content-Type-Options", "nosniff")
                    .extract().asString();
            assertTrue(body.contains(TestDataLabel.LONG), body);
            assertTrue(body.contains("cannot be shown on a test system"), body);
            assertFalse(body.contains("%PDF"), "nothing of the document: " + body);

            given().when().get("/rest/repo/file/" + path).then().statusCode(403);
        } finally {
            putMode(originalMode);
        }

        assertArrayEquals(PdfFixtures.DAMAGED, get(path).asByteArray(), "production serves it as it always did");
    }

    @Test
    void outsideProductionAPdfStoredUnderANameWithoutAnExtensionIsServedMarked() throws Exception {
        String folder = folder("messages/it-testdata-noext-");
        String path = folder + "/notice";
        byte[] stored = PdfFixtures.pdf("Notice", 2);
        RepoFileInfo row = store.write(path, stored, Instant.now());
        String other = folder + "/readme";
        byte[] notes = "plain notes".getBytes(StandardCharsets.UTF_8);
        RepoFileInfo otherRow = store.write(other, notes, Instant.now());

        assertFalse(app.isNonProduction(), "precondition: the suite runs in production");
        Response before = get(path);
        assertArrayEquals(stored, before.asByteArray(), "production serves it as it is");
        assertEquals(row.etag(), before.header("ETag"));

        Object originalMode = mode();
        try {
            putMode("test");

            Response marked = get(path);
            // The headers its name gives it, as before: an attachment of no known type, under its own name
            marked.then()
                    .contentType(containsString("application/octet-stream"))
                    .header("Content-Disposition", startsWith("attachment"))
                    .header("Content-Disposition", containsString("notice"))
                    .header("X-Content-Type-Options", "nosniff");
            byte[] body = marked.asByteArray();
            assertTrue(PdfFixtures.isMarked(body), "the served bytes are the marked copy");
            assertTrue(PdfFixtures.textOf(body, 1).contains(TestDataLabel.LONG), "the banner on page 1");
            assertNotEquals(row.etag(), marked.header("ETag"), "the copy's tag");

            // A file without an extension that is no PDF is served as it is stored
            Response plain = get(other);
            assertArrayEquals(notes, plain.asByteArray());
            assertEquals(otherRow.etag(), plain.header("ETag"));
        } finally {
            putMode(originalMode);
        }

        assertArrayEquals(stored, get(path).asByteArray(), "production again serves it as it is");
    }

    @Test
    void aDeletedFileTakesItsMarkedCopyWithIt() {
        String folder = folder("temp/it-testdata-");
        String path = folder + "/notice.pdf";
        store.write(path, PdfFixtures.pdf("Draft", 1), Instant.now());

        Object originalMode = mode();
        try {
            putMode("test");
            get(path);
            assertEquals(1, cache.testDataCopiesOf(path).size(), "the copy is in the cache tree");

            given().auth().oauth2(accessToken())
                    .when().delete("/rest/repo/file/" + path)
                    .then().statusCode(200);

            assertEquals(List.of(), cache.testDataCopiesOf(path), "the copy goes with its row");
        } finally {
            putMode(originalMode);
        }
    }

    // ------------------------------------------------------------------------------------------- //

    private String folder(String prefix) {
        String folder = prefix + System.nanoTime();
        folders.add(folder);
        return folder;
    }

    private static Response get(String path) {
        Response response = given().when().get("/rest/repo/file/" + path);
        response.then().statusCode(200);
        return response;
    }

    private Object mode() {
        return Tx.requiringNew().call(() -> em.find(Setting.class, "mode").getValue());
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
