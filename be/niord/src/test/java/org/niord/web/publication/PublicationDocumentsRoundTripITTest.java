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

import io.restassured.response.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.publication.TestIds;
import org.niord.test.PdfFixtures;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a save of a publication does to the documents of its issues, over HTTP: a one-off's own save and the save of a
 * series, with the settings, the type, the languages and the links changed, on a draft, a published and a withdrawn
 * publication. The document of each language is read on the one-off, on the public list and in the citation picker.
 *
 * <p>This is a framework-coupled test, see docs/framework-coupled-tests.md.
 */
class PublicationDocumentsRoundTripITTest extends PublicationHttpFixture {

    private static final String ONE_OFFS = "/rest/one-off-publications";
    private static final String SERIES = "/rest/publication-series";
    private static final String ISSUES = "/rest/publication-issues";

    private static final String DA_LINK = "https://example.org/da.pdf";
    private static final String EN_LINK = "https://example.org/en.pdf";

    private static final List<String> STATUSES = List.of("OPEN", "PUBLISHED", "RETIRED");

    private String categoryId;

    @BeforeEach
    void seedTheCategory() {
        categoryId = newCategory();
    }

    // ------------------------------------------------------------------------------------------- //
    // A file per language, turned on and off
    // ------------------------------------------------------------------------------------------- //

    /** Both languages keep the published file, and a new version of it replaces it for both */
    @Test
    void aPublishedOneOffWithOneFileCanBeGivenAFilePerLanguage() {
        String id = oneFile("PUBLISHED");
        String file = address(id, "tables.pdf");

        saved(id, o -> series(o).put("languageSpecific", true));

        assertEquals(both(file), links(id));
        assertEquals(both("FILE/da"), documents(id), "still one file, filed under Danish");
        assertServed(id, both(file));
        upload(id, "en", "tables.pdf");
        assertEquals(both("FILE/da"), documents(id));
        assertServed(id, both(file));
    }

    /** Each language of a withdrawn one-off keeps the shared file until a file of its own comes */
    @Test
    void aWithdrawnOneOffCanBeSplitIntoAFilePerLanguage() {
        String id = oneFile("RETIRED");
        saved(id, o -> series(o).put("languageSpecific", true));
        assertEquals(both(address(id, "tables.pdf")), links(id));

        upload(id, "en", "tables-en.pdf");
        Map<String, String> expected = Map.of("da", address(id, "tables.pdf"), "en", address(id, "tables-en.pdf"));
        assertEquals(expected, links(id));
        assertEquals(Map.of("da", "FILE/da", "en", "FILE/en"), documents(id));
        reinstate(id);
        assertServed(id, expected);
    }

    @Test
    void aSplitOneOffPublishedAgainStillServesBothLanguages() {
        String id = oneFile("RETIRED");
        saved(id, o -> series(o).put("languageSpecific", true));
        reinstate(id);
        assertServed(id, both(address(id, "tables.pdf")));
    }

    @Test
    void aDraftGivenAFilePerLanguageWaitsForTheOtherFile() {
        String id = oneFile("OPEN");
        assertEquals(both("FILE/da"), documents(id));
        Map<String, Object> after = saved(id, o -> series(o).put("languageSpecific", true));
        assertEquals(address(id, "tables.pdf"), links(id).get("da"));
        assertEquals(null, links(id).get("en"));
        assertEquals("null/null", documents(id).get("en"));
        assertEquals(Boolean.FALSE, after.get("publishable"), "the English file is asked for");
    }

    /** Refused in every status, whether the box is unticked or the type changed to uploads with the box unticked */
    @Test
    void aFilePerLanguageIsNotTurnedOffWhileTheFilesDiffer() {
        for (String status : STATUSES) {
            String id = twoFiles(status);
            Map<String, Object> before = read(id);

            refusedWith(save(id, o -> series(o).put("languageSpecific", false)), 409, "FILES_DIFFER_BY_LANGUAGE",
                    status);
            assertEquals(before, read(id), status + ": the one-off is as it was");
            saved(id, o -> series(o).put("sortOrder", 41));

            saved(id, o -> series(o).put("contentMode", "EXTERNAL_LINK"));
            saved(id, o -> series(o).put("languageSpecific", false));
            refusedWith(save(id, o -> series(o).put("contentMode", "UPLOADED_FILE")), 409,
                    "FILES_DIFFER_BY_LANGUAGE", status + ", back to uploads");
        }

        String draft = twoFiles("OPEN");
        clear(draft, "en");
        saved(draft, o -> series(o).put("languageSpecific", false));
        assertEquals(both(address(draft, "dansk.pdf")), links(draft), "one file left, for both languages");
    }

    /** One file, or links: the setting is true of both, and so is taken in either direction */
    @Test
    void aFilePerLanguageIsTurnedOffWhereTheLanguagesShareTheFile() {
        for (String status : STATUSES) {
            String file = oneFile(status);
            String links = oneOff("UPLOADED_FILE", true, status, link("da", DA_LINK), link("en", EN_LINK));
            for (boolean perLanguage : List.of(true, false)) {
                saved(file, o -> series(o).put("languageSpecific", perLanguage));
                saved(links, o -> series(o).put("languageSpecific", perLanguage));
                assertEquals(Map.of("da", DA_LINK, "en", EN_LINK), links(links), status);
            }
            assertEquals(both(address(file, "tables.pdf")), links(file), status);
        }
    }

    /** A released language that came to answer with the other's file keeps it, whatever the settings are changed to */
    @Test
    void aLanguageThatWasGivenTheOneFileByASettingKeepsIt() {
        Map<String, Consumer<Map<String, Object>>> changes = new LinkedHashMap<>();
        changes.put("a file per language", o -> series(o).put("languageSpecific", true));
        changes.put("links", o -> series(o).put("contentMode", "EXTERNAL_LINK"));
        changes.forEach((what, change) -> {
            for (String status : List.of("PUBLISHED", "RETIRED")) {
                for (boolean inOneSave : List.of(true, false)) {
                    String id = oneOff("UPLOADED_FILE", true, "OPEN", link("en", EN_LINK));
                    upload(id, "da", "dansk.pdf");
                    takenTo(id, status);
                    String file = address(id, "dansk.pdf");
                    String when = what + ", " + status + ", in one save: " + inOneSave;

                    saved(id, o -> {
                        series(o).put("languageSpecific", false);
                        if (inOneSave) {
                            links(o, link("en", ""));
                        }
                    });
                    if (!inOneSave) {
                        saved(id, o -> links(o, link("en", "")));
                    }
                    assertEquals(both(file), links(id), when);

                    saved(id, change);
                    assertEquals(both(file), links(id), when);
                    assertEquals(0, storedLinks(id), when);
                    if ("RETIRED".equals(status)) {
                        reinstate(id);
                    }
                    assertEquals(both("FILE/da"), documents(id), when);
                    assertServed(id, both(file));
                }
            }
        });
    }

    /** The link may be emptied in the very save that changes the setting */
    @Test
    void aFileBehindALinkIsKeptWhenTheLinkAndTheSettingGoTogether() {
        String id = oneOff("UPLOADED_FILE", true, "OPEN", link("en", EN_LINK));
        upload(id, "da", "dansk.pdf");
        takenTo(id, "PUBLISHED");
        saved(id, o -> series(o).put("languageSpecific", false));
        assertEquals("LINK/da", documents(id).get("en"));

        saved(id, o -> {
            series(o).put("languageSpecific", true);
            links(o, link("en", ""));
        });
        assertServed(id, both(address(id, "dansk.pdf")));
    }

    /** The setting is judged when everything else of the save is done: one of the two files goes with its language */
    @Test
    void aSettingIsJudgedByTheLanguagesTheSaveLeaves() {
        String id = twoFiles("PUBLISHED");
        saved(id, o -> {
            series(o).put("languageSpecific", false);
            languages(o, "da");
        });
        assertEquals(Map.of("da", address(id, "dansk.pdf")), links(id));

        String reference = oneOff("EXTERNAL_LINK", true, "OPEN", link("en", EN_LINK));
        saved(reference, o -> {
            series(o).put("contentMode", "NONE");
            languages(o, "da");
        });
        assertEquals(Map.of("da", "null/null"), documents(reference));
    }

    // ------------------------------------------------------------------------------------------- //
    // The type
    // ------------------------------------------------------------------------------------------- //

    /** The body is the one just read, so its links hold the file's address, also for the language that has no file */
    @Test
    void anAddressAsReadIsNeverStoredAsALinkWhateverElseTheSaveChanges() {
        Map<String, Consumer<Map<String, Object>>> changes = new LinkedHashMap<>();
        changes.put("a file per language", o -> series(o).put("languageSpecific", true));
        changes.put("links", o -> series(o).put("contentMode", "EXTERNAL_LINK"));
        changes.forEach((what, change) -> {
            for (String status : STATUSES) {
                String id = oneFile(status);
                saved(id, change);
                assertEquals(0, storedLinks(id), what + ", " + status + ": no link is stored");
                assertEquals(List.of(), actions(id, "LINK_SET"), what + ", " + status);
                assertEquals(address(id, "tables.pdf"), links(id).get("da"), what + ", " + status);
                if (!"OPEN".equals(status)) {
                    assertEquals(both(address(id, "tables.pdf")), links(id), what + ", " + status);
                }
            }
        });
    }

    /** A publication that has a file or a link stays what it is, until the document is gone */
    @Test
    void aPublicationWithADocumentIsNotMadeReferenceOnly() {
        for (String status : STATUSES) {
            for (String id : List.of(oneFile(status), twoFiles(status),
                    oneOff("EXTERNAL_LINK", true, status, link("da", DA_LINK), link("en", EN_LINK)))) {
                Map<String, Object> before = read(id);
                refusedWith(save(id, o -> series(o).put("contentMode", "NONE")), 409, "DOCUMENT_STILL_SERVED", status);
                assertEquals(before, read(id), status + ": the one-off is as it was");
            }
        }

        String draft = oneFile("OPEN");
        clear(draft, "en");
        saved(draft, o -> series(o).put("contentMode", "NONE"));
        assertEquals(both("null/null"), documents(draft));
    }

    @Test
    void emptyingTheLinksAndChangingToReferenceOnlyIsOneSave() {
        String id = oneOff("EXTERNAL_LINK", true, "PUBLISHED", link("da", DA_LINK), link("en", EN_LINK));
        saved(id, o -> {
            series(o).put("contentMode", "NONE");
            links(o, link("da", ""), link("en", ""));
        });
        assertEquals(both("null/null"), documents(id));
        assertEquals(2, actions(id, "LINK_CLEARED").size());
    }

    /** On the create as on a save, and nothing is created */
    @Test
    void aReferenceOnlyPublicationTakesNoLink() {
        long before = count("SELECT count(*) FROM public.\"PublicationSeries\"");
        refusedWith(as("admin").body(body("NONE", true, link("da", DA_LINK))).post(ONE_OFFS), 409,
                "DOCUMENT_STILL_SERVED", "a create");
        assertEquals(before, count("SELECT count(*) FROM public.\"PublicationSeries\""), "no series was created");

        String id = oneOff("NONE", true, "OPEN");
        refusedWith(save(id, o -> links(o, link("da", DA_LINK))), 409, "DOCUMENT_STILL_SERVED", "a save");
        assertEquals(both("null/null"), documents(id));
    }

    /** One that has had a document from before can be edited, and the document stays */
    @Test
    void aStoredReferenceOnlyPublicationWithALinkCanStillBeEdited() {
        String id = oneOff("EXTERNAL_LINK", true, "PUBLISHED", link("da", DA_LINK));
        execute("UPDATE public.\"PublicationSeries\" SET \"contentMode\" = 'NONE' WHERE \"seriesId\" = :s", "s", id);
        saved(id, o -> series(o).put("sortOrder", 41));
        assertEquals("LINK/null", documents(id).get("da"));
        refusedWith(save(id, o -> links(o, link("da", EN_LINK))), 409, "DOCUMENT_STILL_SERVED", "another link");
    }

    /** The file that comes after the type is changed is the document of every language, and the old links go */
    @Test
    void aLinkPublicationMadeOneFileIsServedByTheFileInEveryLanguage() {
        String id = oneOff("EXTERNAL_LINK", true, "PUBLISHED", link("da", DA_LINK), link("en", EN_LINK));
        saved(id, o -> {
            series(o).put("contentMode", "UPLOADED_FILE");
            series(o).put("languageSpecific", false);
        });
        assertServed(id, Map.of("da", DA_LINK, "en", EN_LINK));
        assertEquals(both("LINK/null"), documents(id));

        upload(id, "da", "tables.pdf");
        assertServed(id, both(address(id, "tables.pdf")));
        assertEquals(both("FILE/da"), documents(id));
    }

    // ------------------------------------------------------------------------------------------- //
    // The languages of a one-off
    // ------------------------------------------------------------------------------------------- //

    @Test
    void droppingTheLanguageThatHoldsTheFileKeepsItForTheOthers() {
        for (String status : STATUSES) {
            String id = oneFile(status);
            saved(id, o -> languages(o, "en"));
            assertEquals(Map.of("en", address(id, "tables.pdf")), links(id), status);
            assertEquals(Map.of("en", "FILE/en"), documents(id), status);
            assertEquals(List.of(), actions(id, "FILE_CLEARED"), status + ": the file did not go");
            if ("PUBLISHED".equals(status)) {
                assertServed(id, Map.of("en", address(id, "tables.pdf")));
            }
        }
    }

    @Test
    void aFileOutlivesItsLanguageAlsoWhenTheSettingChanges() {
        String id = oneFile("OPEN");
        saved(id, o -> {
            languages(o, "en");
            series(o).put("languageSpecific", true);
        });
        assertEquals(Map.of("en", address(id, "tables.pdf")), links(id));
        assertEquals(Map.of("en", "FILE/en"), documents(id));
        assertEquals(0, storedLinks(id), "the address of the file is not stored as a link");
    }

    /** Without a link in the body; with one file for every language it answers with the file, and takes a new one */
    @Test
    void aLanguageAddedToAOneOffGetsItsRow() {
        for (String status : STATUSES) {
            String id = oneFile(status);
            saved(id, o -> languages(o, "da", "en", "de"));
            assertEquals("FILE/da", documents(id).get("de"), status);
            assertEquals(address(id, "tables.pdf"), links(id).get("de"), status);
            assertEquals("IT documents (de)", descsByLang(issue(id)).get("de").get("name"), status + ": its name");
            upload(id, "de", "tables.pdf");
        }

        String own = twoFiles("OPEN");
        Map<String, Object> after = saved(own, o -> languages(o, "da", "en", "de"));
        assertEquals("null/null", documents(own).get("de"));
        assertEquals(Boolean.FALSE, after.get("publishable"), "its own document is asked for");
        upload(own, "de", "deutsch.pdf");
    }

    /** The file and the link of a language that goes are in the history, and a link sent along for it is not */
    @Test
    void whatALanguageTakesWithItIsInTheHistory() {
        String id = oneOff("EXTERNAL_LINK", true, "OPEN", link("da", DA_LINK), link("en", EN_LINK));
        saved(id, o -> {
            languages(o, "en");
            links(o, link("da", "https://example.org/other.pdf"), link("en", EN_LINK),
                    link("fr", "https://example.org/fr.pdf"));
        });
        assertEquals(Map.of("en", EN_LINK), links(id));
        assertEquals(List.of(DA_LINK), actions(id, "LINK_CLEARED").stream()
                .map(e -> mapOf(e, "detail").get("link")).toList());
    }

    // ------------------------------------------------------------------------------------------- //
    // Two people at once
    // ------------------------------------------------------------------------------------------- //

    /** A changed link or setting moves the issue's version, so nobody releases what he has not seen */
    @Test
    void aReleaseFromBeforeAChangedLinkIsRefused() {
        Map<String, Consumer<Map<String, Object>>> changes = new LinkedHashMap<>();
        changes.put("a link", o -> links(o, link("da", "https://example.org/other.pdf"), link("en", EN_LINK)));
        changes.put("a setting", o -> series(o).put("languageSpecific", false));
        changes.forEach((what, change) -> {
            String id = oneOff("EXTERNAL_LINK", true, "OPEN", link("da", DA_LINK), link("en", EN_LINK));
            Map<String, Object> seen = read(id);
            Map<String, Object> answer = saved(id, change);
            assertEquals(read(id).get("issueVersion"), answer.get("issueVersion"), what + ": the answer's version");
            refusedWith(release(seen), 409, "STALE_VERSION", what);
            object(release(answer));
        });
    }

    @Test
    void anUnchangedSaveMovesNothingOnTheIssue() {
        for (String status : STATUSES) {
            String id = oneFile(status);
            Map<String, Object> before = read(id);
            Map<String, Object> after = saved(id, o -> {
            });
            assertEquals(before.get("issueVersion"), after.get("issueVersion"), status);
            assertEquals(status, after.get("issueStatus"));
            assertEquals(0, storedLinks(id), status);
        }
    }

    /** A colleague's file or link moves the issue's version alone, and a save from before it would put a link over it */
    @Test
    void aSaveFromBeforeAnUploadIsRefused() {
        String id = oneOff("EXTERNAL_LINK", true, "PUBLISHED", link("da", DA_LINK), link("en", EN_LINK));
        Map<String, Object> seen = read(id);
        upload(id, "da", "dansk.pdf");
        links(seen, link("da", "https://example.org/other.pdf"), link("en", EN_LINK));
        refusedWith(as("admin").body(seen).put(ONE_OFFS + "/" + id), 409, "STALE_VERSION", "a save after an upload");
        assertEquals(address(id, "dansk.pdf"), links(id).get("da"), "the colleague's file is the document");

        seen = read(id);
        object(as("admin").body(Map.of("link", "https://example.org/new.pdf"))
                .put(ISSUES + "/issue/" + seen.get("issuePublicId") + "/link/en"));
        refusedWith(as("admin").body(seen).put(ONE_OFFS + "/" + id), 409, "STALE_VERSION", "a save after a link");

        seen.remove("issueVersion");
        links(seen);
        object(as("admin").body(seen).put(ONE_OFFS + "/" + id));
    }

    @Test
    void anAddressReadBeforeAnUploadIsNotStoredAfterIt() {
        for (String status : List.of("OPEN", "RETIRED")) {
            String id = oneFile(status);
            Map<String, Object> seen = read(id);
            upload(id, "da", "tables-2.pdf");
            refusedWith(as("admin").body(seen).put(ONE_OFFS + "/" + id), 409, "STALE_VERSION", status);
            assertEquals(both(address(id, "tables-2.pdf")), links(id), status);
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // The save of a series
    // ------------------------------------------------------------------------------------------- //

    /** Whatever the series is changed to; and an issue released with a file per language keeps both files */
    @Test
    void aSettingChangedAfterAReleaseLeavesTheReleasedDocuments() {
        for (boolean perLanguage : List.of(false, true)) {
            String seriesId = activeSeries(perLanguage);
            String publicId = newIssue(seriesId);
            uploadTo(publicId, "da", "dansk.pdf");
            if (perLanguage) {
                uploadTo(publicId, "en", "english.pdf");
            }
            publishIssue(publicId);
            Map<String, String> expected = Map.of("da", fileAddress(publicId, "dansk.pdf"),
                    "en", fileAddress(publicId, perLanguage ? "english.pdf" : "dansk.pdf"));

            saveSeries(seriesId, s -> s.put("languageSpecific", !perLanguage));
            assertServedFrom(publicId, seriesId, expected);
            for (String mode : List.of("EXTERNAL_LINK", "NONE", "UPLOADED_FILE")) {
                saveSeries(seriesId, s -> s.put("contentMode", mode));
                assertServedFrom(publicId, seriesId, expected);
            }
        }
    }

    /** A link emptied on a released issue leaves the one file in its place, also after the series is changed back */
    @Test
    void aFileThatTakesTheClearedLinksPlaceStaysWhenTheSeriesIsChangedBack() {
        String seriesId = activeSeries(true);
        String publicId = newIssue(seriesId);
        uploadTo(publicId, "da", "dansk.pdf");
        setLink(publicId, "en", EN_LINK);
        publishIssue(publicId);
        saveSeries(seriesId, s -> s.put("languageSpecific", false));
        assertServedFrom(publicId, seriesId, Map.of("da", fileAddress(publicId, "dansk.pdf"), "en", EN_LINK));

        setLink(publicId, "en", "");
        assertServedFrom(publicId, seriesId, both(fileAddress(publicId, "dansk.pdf")));
        saveSeries(seriesId, s -> s.put("languageSpecific", true));
        assertServedFrom(publicId, seriesId, both(fileAddress(publicId, "dansk.pdf")));
    }

    /** A language added or taken away: the open issue follows, the released one keeps what it went out with */
    @Test
    void anOpenIssueFollowsItsSeriesLanguages() {
        String seriesId = activeSeries(true);
        String released = newIssue(seriesId);
        uploadTo(released, "da", "dansk.pdf");
        uploadTo(released, "en", "english.pdf");
        publishIssue(released);
        String open = newIssue(seriesId);
        uploadTo(open, "da", "ny.pdf");
        uploadTo(open, "en", "new.pdf");
        Map<String, Object> seen = editable(open);

        saveSeries(seriesId, s -> languagesOf(s, "da", "de"));

        assertEquals(List.of("da", "de"), descsByLang(editable(open)).keySet().stream().sorted().toList());
        assertEquals("IT documents (de)", descsByLang(editable(open)).get("de").get("name"));
        List<Map<String, Object>> cleared = trail(open, "FILE_CLEARED");
        assertEquals(1, cleared.size());
        assertEquals("new.pdf", mapOf(cleared.getFirst(), "detail").get("fileName"));
        assertTrue(cleared.getFirst().get("actorLabel") != null, "who saved the series");
        refusedWith(as("admin").body(Map.of("version", seen.get("version"))).put(ISSUES + "/issue/" + open
                + "/publish"), 409, "STALE_VERSION", "a release from before the new language");
        refusedWith(as("admin").body(Map.of("version", editable(open).get("version"))).put(ISSUES + "/issue/" + open
                + "/publish"), 409, "MISSING_FILE_FOR_LANGUAGE", "a release without its document");

        assertServedFrom(released, seriesId, Map.of("da", fileAddress(released, "dansk.pdf"),
                "en", fileAddress(released, "english.pdf")));
    }

    /** The other way to save a one-off does the same for its languages, and asks the same of its settings */
    @Test
    void aOneOffSavedAsASeriesFollowsItsLanguages() {
        String id = oneFile("PUBLISHED");
        saveSeries(id, s -> languagesOf(s, "en", "de"));
        assertEquals(Map.of("en", address(id, "tables.pdf"), "de", address(id, "tables.pdf")), links(id));
        assertEquals(List.of(), actions(id, "FILE_CLEARED"));
        refusedWith(seriesSave(id, s -> s.put("contentMode", "NONE")), 409, "DOCUMENT_STILL_SERVED", "its type");

        String two = twoFiles("PUBLISHED");
        refusedWith(seriesSave(two, s -> s.put("languageSpecific", false)), 409, "FILES_DIFFER_BY_LANGUAGE",
                "its setting");
        saveSeries(two, s -> languagesOf(s, "da"));
        assertEquals(Map.of("da", address(two, "dansk.pdf")), links(two));
        assertEquals(1, actions(two, "FILE_CLEARED").size());
    }

    // ------------------------------------------------------------------------------------------- //
    // One-offs
    // ------------------------------------------------------------------------------------------- //

    /** A one-off with one file for every language, uploaded in Danish, taken to the status */
    private String oneFile(String status) {
        String id = oneOff("UPLOADED_FILE", false, "OPEN");
        upload(id, "da", "tables.pdf");
        return takenTo(id, status);
    }

    /** A one-off with a file per language, and two files, taken to the status */
    private String twoFiles(String status) {
        String id = oneOff("UPLOADED_FILE", true, "OPEN");
        upload(id, "da", "dansk.pdf");
        upload(id, "en", "english.pdf");
        return takenTo(id, status);
    }

    @SafeVarargs
    private String oneOff(String contentMode, boolean perLanguage, String status, Map<String, Object>... links) {
        Map<String, Object> created = object(as("admin").body(body(contentMode, perLanguage, links)).post(ONE_OFFS));
        String id = track((String) series(created).get("seriesId"));
        return takenTo(id, status);
    }

    private String takenTo(String id, String status) {
        if (!"OPEN".equals(status) && Boolean.TRUE.equals(read(id).get("publishable"))) {
            object(release(read(id)));
        } else if (!"OPEN".equals(status)) {
            // A publication with a document in one language alone cannot be released; the state is written
            execute("UPDATE public.\"PublicationIssue\" SET status = 'PUBLISHED' WHERE \"publicId\" = :p",
                    "p", publicId(id));
        }
        if ("RETIRED".equals(status)) {
            object(as("admin").put(ISSUES + "/issue/" + publicId(id) + "/retire?reason=Printed with an error"));
        }
        assertEquals(status, read(id).get("issueStatus"));
        return id;
    }

    @SafeVarargs
    private Map<String, Object> body(String contentMode, boolean perLanguage, Map<String, Object>... links) {
        Map<String, Object> series = new LinkedHashMap<>();
        series.put("categoryId", categoryId);
        series.put("domainId", DOMAIN);
        series.put("contentMode", contentMode);
        series.put("languageSpecific", perLanguage);
        languagesOf(series, "da", "en");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("series", series);
        body.put("active", false);
        links(body, links);
        return body;
    }

    private static Map<String, Object> series(Map<String, Object> oneOff) {
        return mapOf(oneOff, "series");
    }

    private static Map<String, Object> link(String lang, String value) {
        return new LinkedHashMap<>(Map.of("lang", lang, "value", value));
    }

    @SafeVarargs
    private static void links(Map<String, Object> oneOff, Map<String, Object>... links) {
        oneOff.put("links", new ArrayList<>(List.of(links)));
    }

    private static void languages(Map<String, Object> oneOff, String... languages) {
        languagesOf(series(oneOff), languages);
    }

    private static void languagesOf(Map<String, Object> series, String... languages) {
        series.put("languages", new ArrayList<>(Arrays.asList(languages)));
        List<Map<String, Object>> descs = new ArrayList<>();
        for (String lang : languages) {
            descs.add(new LinkedHashMap<>(Map.of("lang", lang, "name", "IT documents (" + lang + ")")));
        }
        series.put("descs", descs);
    }

    private Map<String, Object> read(String id) {
        return object(as("admin").get(ONE_OFFS + "/" + id + "?lang=en"));
    }

    /** The one-off as it is now, changed and saved. */
    private Response save(String id, Consumer<Map<String, Object>> change) {
        Map<String, Object> body = read(id);
        change.accept(body);
        return as("admin").body(body).put(ONE_OFFS + "/" + id + "?lang=en");
    }

    private Map<String, Object> saved(String id, Consumer<Map<String, Object>> change) {
        return object(save(id, change));
    }

    private String publicId(String id) {
        return (String) read(id).get("issuePublicId");
    }

    private Map<String, Object> issue(String id) {
        return editable(publicId(id));
    }

    private void upload(String id, String lang, String fileName) {
        uploadTo(publicId(id), lang, fileName);
    }

    private void clear(String id, String lang) {
        Map<String, Object> issue = issue(id);
        as("admin").delete(ISSUES + "/issue/" + issue.get("publicId") + "/file/" + lang + "?version="
                + issue.get("version")).then().statusCode(200);
    }

    private static Response release(Map<String, Object> oneOff) {
        return as("admin").body(Map.of("version", oneOff.get("issueVersion")))
                .put(ISSUES + "/issue/" + oneOff.get("issuePublicId") + "/publish");
    }

    private void reinstate(String id) {
        object(as("admin").put(ISSUES + "/issue/" + publicId(id) + "/reactivate"));
    }

    private String address(String id, String fileName) {
        return fileAddress(publicId(id), fileName);
    }

    private static Map<String, String> both(String value) {
        return Map.of("da", value, "en", value);
    }

    /** The address of each language on the one-off. */
    private Map<String, String> links(String id) {
        Map<String, String> out = new TreeMap<>();
        listOf(read(id), "links").forEach(l -> out.put((String) l.get("lang"), (String) l.get("value")));
        return out;
    }

    /** Each language's document on the one-off, as {@code servedBy/fileHeldBy}. */
    private Map<String, String> documents(String id) {
        Map<String, String> out = new TreeMap<>();
        listOf(read(id), "documents")
                .forEach(d -> out.put((String) d.get("lang"), d.get("servedBy") + "/" + d.get("fileHeldBy")));
        return out;
    }

    private long storedLinks(String id) {
        return count("SELECT count(*) FROM public.\"PublicationIssueDesc\" d JOIN public.\"PublicationIssue\" i"
                + " ON i.id = d.entity_id WHERE i.\"publicId\" = :p AND d.link IS NOT NULL", "p", publicId(id));
    }

    private List<Map<String, Object>> actions(String id, String action) {
        return trail(publicId(id), action);
    }

    private void assertServed(String id, Map<String, String> expected) {
        assertServedFrom(publicId(id), id, expected);
    }

    // ------------------------------------------------------------------------------------------- //
    // Series and issues
    // ------------------------------------------------------------------------------------------- //

    /** An active, unscheduled series of uploaded files in Danish and English. */
    private String activeSeries(boolean perLanguage) {
        String seriesId = track(TestIds.series());
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("seriesId", seriesId);
        s.put("categoryId", categoryId);
        s.put("domainId", DOMAIN);
        s.put("kind", "UNSCHEDULED");
        s.put("contentMode", "UPLOADED_FILE");
        s.put("languageSpecific", perLanguage);
        s.put("cadence", "NONE");
        s.put("cutoffDefault", "RELEASE_MOMENT");
        s.put("numberingScheme", "NONE");
        s.put("nextIssueCreation", "MANUAL");
        s.put("availability", "ALL_DOMAINS");
        s.put("messagePublication", "NONE");
        languagesOf(s, "da", "en");
        object(as("admin").body(s).post(SERIES + "/series"));
        object(as("admin").body("\"ACTIVE\"").put(SERIES + "/series/" + seriesId + "/status"));
        return seriesId;
    }

    private Response seriesSave(String seriesId, Consumer<Map<String, Object>> change) {
        Map<String, Object> body = object(as("admin").get(SERIES + "/editable-series/" + seriesId));
        change.accept(body);
        return as("admin").body(body).put(SERIES + "/series/" + seriesId);
    }

    private void saveSeries(String seriesId, Consumer<Map<String, Object>> change) {
        object(seriesSave(seriesId, change));
    }

    private String newIssue(String seriesId) {
        return (String) object(as("admin").body(Map.of("seriesId", seriesId)).post(ISSUES + "/issue")).get("publicId");
    }

    private Map<String, Object> editable(String publicId) {
        return object(as("admin").get(ISSUES + "/editable-issue/" + publicId));
    }

    private void uploadTo(String publicId, String lang, String fileName) {
        given().auth().oauth2(accessToken("admin")).header("NiordDomain", DOMAIN)
                .multiPart("file", fileName, PdfFixtures.bytesWithHeader(fileName), "application/pdf")
                .post(ISSUES + "/issue/" + publicId + "/file/" + lang + "?version=" + editable(publicId).get("version"))
                .then().statusCode(200);
    }

    private void setLink(String publicId, String lang, String link) {
        object(as("admin").body(Map.of("link", link, "version", editable(publicId).get("version")))
                .put(ISSUES + "/issue/" + publicId + "/link/" + lang));
    }

    private void publishIssue(String publicId) {
        object(as("admin").body(Map.of("version", editable(publicId).get("version")))
                .put(ISSUES + "/issue/" + publicId + "/publish"));
    }

    private static List<Map<String, Object>> trail(String publicId, String action) {
        return array(as("admin").get(ISSUES + "/issue/" + publicId + "/audit")).stream()
                .filter(e -> action.equals(e.get("action"))).toList();
    }

    private static String fileAddress(String publicId, String fileName) {
        return "/rest/repo/file/publications/" + publicId + "/" + fileName;
    }

    /** What the anonymous public list and the citation picker give as the published issue's document, per language. */
    private void assertServedFrom(String publicId, String seriesId, Map<String, String> expected) {
        expected.forEach((lang, address) -> {
            Map<String, Object> listed = array(anonymous().get("/rest/public/v1/publications?lang=" + lang)).stream()
                    .filter(p -> publicId.equals(p.get("publicationId"))).findFirst().orElseThrow();
            Object link = descsByLang(listed).get(lang).get("link");
            assertTrue(String.valueOf(link).endsWith(address), "the public list in " + lang + ": " + link);
            assertNotEquals("null", String.valueOf(link));
            Map<String, Object> picked = listOf(object(as("admin").get(ISSUES + "/picker?lang=" + lang
                    + "&publicationSeriesId=" + seriesId + "&status=PUBLISHED")), "data").stream()
                    .filter(p -> publicId.equals(p.get("publicId"))).findFirst().orElseThrow();
            assertTrue(String.valueOf(descsByLang(picked).get(lang).get("link")).endsWith(address),
                    "the picker in " + lang + ": " + picked);
        });
    }
}
