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

package org.niord.web.publication;

import io.restassured.http.Method;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.niord.core.publication.Publication;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.StubIssueRenderService;
import org.niord.core.publication.vo.PublicationMainType;
import org.niord.core.publication.vo.PublicationStatus;
import org.niord.core.repo.RepoStore;
import org.niord.model.publication.PublicationType;
import org.niord.test.PdfFixtures;
import org.niord.test.Tx;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import javax.imageio.ImageIO;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who is given the files of a publication issue, before its release and after. The document of an OPEN issue lies at its
 * final address, and the repository answers a user of the domain that owns the series there, by sign-in or by ticket,
 * and everybody else as for a missing file. Released it is everybody's, and it stays so when the issue is retired.
 * <p>
 * The issue is a one-off of the domain {@code niord-nw} with an uploaded PDF for each language. Beside them lies a picture, as a
 * folder from the earlier system can hold one: only a picture has a thumbnail of its own.
 */
class UnreleasedDocumentITTest extends PublicationHttpFixture {

    private static final String ISSUES = "/rest/publication-issues";
    private static final String FILE = "/rest/repo/file/";
    private static final String THUMB = "/rest/repo/thumb/";
    private static final String LIST = "/rest/repo/list/";
    private static final String FILE_NAME = "chart-cover-en.pdf";
    private static final String PICTURE_NAME = "chart-cover.png";

    @Autowired
    RepoStore store;

    private String seriesId;

    private String publicId;

    private String folder;

    private String path;

    private String picture;

    private byte[] document;

    @BeforeEach
    void anOpenIssueWithAnUploadedDocument() throws Exception {
        String categoryId = newCategory();
        StubIssueRenderService.reset();
        document = PdfFixtures.pdf("Chart cover", 1);

        Map<String, Object> series = new LinkedHashMap<>();
        series.put("categoryId", categoryId);
        series.put("domainId", DOMAIN);
        series.put("contentMode", "UPLOADED_FILE");
        series.put("languages", List.of("da", "en"));
        series.put("descs", List.of(Map.of("lang", "en", "name", "IT unreleased " + TestIds.suffix()),
                Map.of("lang", "da", "name", "IT ikke udgivet " + TestIds.suffix())));
        Map<String, Object> created = object(as("admin").body(Map.of("series", series, "active", true,
                "links", new ArrayList<>())).post("/rest/one-off-publications"));
        seriesId = track((String) mapOf(created, "series").get("seriesId"));
        publicId = (String) created.get("issuePublicId");
        for (String lang : List.of("da", "en")) {
            given().auth().oauth2(accessToken("admin")).header("NiordDomain", DOMAIN)
                    .multiPart("file", "chart-cover-" + lang + ".pdf", document, "application/pdf")
                    .post(ISSUES + "/issue/" + publicId + "/file/" + lang + "?version=" + version())
                    .then().statusCode(200);
        }
        folder = (String) rows("SELECT i.\"repoPath\" FROM public.\"PublicationIssue\" i WHERE i.\"publicId\" = :id",
                "id", publicId).getFirst()[0];
        path = folder + "/" + FILE_NAME;
        picture = folder + "/" + PICTURE_NAME;
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", png);
        Tx.requiringNew().run(() -> store.write(picture, png.toByteArray(), Instant.now()));
        cleanupSql.add("DELETE FROM public.\"RepoFile\" WHERE path LIKE '" + folder + "/%'");
    }

    private int version() {
        return intOf(object(as("admin").get(ISSUES + "/editable-issue/" + publicId)), "version");
    }

    private static RequestSpecification caller(String token, String domain) {
        RequestSpecification request = given().redirects().follow(false);
        if (token != null) {
            request.auth().oauth2(token);
        }
        return domain == null ? request : request.header("NiordDomain", domain);
    }

    /** The callers from outside the domain: no sign-in, with or without the header, and a user of another domain */
    private static List<RequestSpecification> outsiders() {
        return List.of(caller(null, null), caller(null, DOMAIN), caller(accessToken(), OTHER_DOMAIN));
    }

    private void assertServedToEverybody() {
        for (RequestSpecification caller : outsiders()) {
            Response response = caller.get(FILE + path);
            assertEquals(200, response.statusCode());
            assertNotNull(response.header("Expires"), "a public file may be kept for a while");
        }
        assertTrue(List.of(200, 302).contains(caller(null, null).get(THUMB + picture).statusCode()),
                "the thumbnail answers with the picture or with its icon");
        assertTrue(listed(caller(accessToken(), OTHER_DOMAIN)).contains(FILE_NAME));
    }

    private List<String> listed(RequestSpecification caller) {
        return caller.get(LIST + folder).then().statusCode(200).extract().jsonPath().getList("name");
    }

    @Test
    void anUnreleasedDocumentIsAMissingFileOutsideItsDomain() {
        String etag = caller(accessToken("user"), DOMAIN).get(FILE + path).then().statusCode(200).extract()
                .header("ETag");
        Response missing = caller(null, null).get(FILE + folder + "/no-such-file.pdf");
        assertEquals(404, missing.statusCode());

        for (RequestSpecification caller : outsiders()) {
            Response file = caller.get(FILE + path);
            assertEquals(404, file.statusCode());
            assertEquals(missing.asString(), file.asString(), "answered as a missing file is");
            assertNull(file.header("ETag"));
        }
        for (RequestSpecification caller : outsiders()) {
            assertEquals(404, caller.request(Method.HEAD, FILE + path).statusCode());
        }
        for (RequestSpecification caller : outsiders()) {
            assertEquals(404, caller.header("If-None-Match", etag).get(FILE + path).statusCode(),
                    "a copy from before is not confirmed");
        }
        for (RequestSpecification caller : outsiders()) {
            assertEquals(404, caller.get(THUMB + picture).statusCode());
        }
        // The listing asks for the editor role before it looks at the folder
        assertEquals(401, caller(null, null).get(LIST + folder).statusCode());
        assertEquals(401, caller(null, DOMAIN).get(LIST + folder).statusCode());
        assertEquals(List.of(), listed(caller(accessToken(), OTHER_DOMAIN)));
    }

    @Test
    void anUnreleasedDocumentIsGivenToAUserOfItsDomainAndKeptByNoCache() {
        Response file = caller(accessToken("user"), DOMAIN).get(FILE + path);
        assertEquals(200, file.statusCode());
        assertArrayEquals(document, file.asByteArray());
        assertEquals("no-store", file.header("Cache-Control"));
        assertNull(file.header("Expires"));

        Response unchanged = caller(accessToken("user"), DOMAIN).header("If-None-Match", file.header("ETag"))
                .get(FILE + path);
        assertEquals(304, unchanged.statusCode());
        assertEquals("no-store", unchanged.header("Cache-Control"));

        assertEquals("no-store", caller(accessToken("user"), DOMAIN).get(THUMB + picture).header("Cache-Control"));
        assertTrue(listed(caller(accessToken("editor"), DOMAIN)).contains(FILE_NAME));
    }

    /** The administration app opens the document in a tab of its own, which a ticket signs in */
    @Test
    void anUnreleasedDocumentOpensWithATicketOfItsDomainOnly() {
        String own = caller(accessToken("user"), DOMAIN).queryParam("role", "user").get("/rest/tickets/ticket")
                .then().statusCode(200).extract().asString().trim();
        String other = caller(accessToken(), OTHER_DOMAIN).queryParam("role", "user").get("/rest/tickets/ticket")
                .then().statusCode(200).extract().asString().trim();

        assertEquals(404, given().queryParam("ticket", other).get(FILE + path).statusCode());
        assertEquals(200, given().queryParam("ticket", own).get(FILE + path).statusCode());
    }

    @Test
    void aReleasedDocumentIsEverybodysAndStaysSoWhenTheIssueIsRetired() {
        object(as("admin").body(Map.of("version", version())).put(ISSUES + "/issue/" + publicId + "/publish"));
        assertServedToEverybody();

        object(as("admin").put(ISSUES + "/issue/" + publicId + "/retire?reason=Withdrawn&version=" + version()));
        assertServedToEverybody();
    }

    /** An issue taken over from the old publication model keeps the folder of the publication it was */
    @Test
    void aFolderSharedWithAReleasedPublicationOfTheOldModelIsServed() {
        Integer id = Tx.requiringNew().call(() -> {
            Publication publication = new Publication();
            publication.setPublicationId(UUID.randomUUID().toString());
            publication.setStatus(PublicationStatus.DRAFT);
            publication.setMainType(PublicationMainType.PUBLICATION);
            publication.setType(PublicationType.REPOSITORY);
            publication.setCategory(em.createQuery("select c from PublicationCategory c order by c.id",
                    PublicationCategory.class).setMaxResults(1).getSingleResult());
            publication.setRepoPath(folder);
            em.persist(publication);
            return publication.getId();
        });
        cleanupSql.add("DELETE FROM public.\"Publication\" WHERE id = " + Objects.requireNonNull(id));

        assertEquals(404, caller(null, null).get(FILE + path).statusCode(), "neither of the two is released");
        for (String released : List.of("ACTIVE", "INACTIVE")) {
            execute("UPDATE public.\"Publication\" SET status = :status WHERE id = :id", "status", released, "id", id);
            assertServedToEverybody();
        }
    }
}
