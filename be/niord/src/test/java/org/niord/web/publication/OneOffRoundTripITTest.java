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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A one-off publication through the three writes of {@code OneOffRestService} over HTTP, read back each time: created
 * live in one call, edited, its read-back saved unchanged, its public period set and closed, withdrawn and put back;
 * and an uploaded one, created waiting for its file and released once the bytes are in. Every write is also sent by
 * the roles that may not make it and by an administrator of another domain, and a save from a stale copy is refused.
 */
class OneOffRoundTripITTest extends PublicationHttpFixture {

    private static final String BASE = "/rest/one-off-publications";
    private static final String ISSUES = "/rest/publication-issues";

    private static final long DAY = 24L * 3600 * 1000;

    private String categoryId;

    @BeforeEach
    void seedTheCategory() {
        categoryId = newCategory();
    }

    // ------------------------------------------------------------------------------------------- //
    // A link-backed one-off: create, edit, save unchanged
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aLinkOneOffIsLiveOnCreateAndKeepsItsTextsAndLinksThroughAnEditAndAnUnchangedSave() {
        String name = "IT one-off " + TestIds.suffix();
        Map<String, Object> created = object(as("admin").body(oneOff(name, "EXTERNAL_LINK", true,
                link("da", "https://example.org/da.pdf"), link("en", "https://example.org/en.pdf")))
                .post(BASE + "?lang=en"));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));

        assertEquals("ONE_OFF", mapOf(created, "series").get("kind"), "a one-off");
        assertEquals("ACTIVE", mapOf(created, "series").get("status"), "activated by the create");
        assertEquals("PUBLISHED", created.get("issueStatus"), "its issue released by the create");
        assertEquals(Boolean.TRUE, created.get("active"), "live");
        Map<String, Object> read = read(seriesId);
        assertEquals(Map.of("da", "https://example.org/da.pdf", "en", "https://example.org/en.pdf"), links(read),
                "the links, read back");
        assertEquals(name, descsByLang(mapOf(read, "series")).get("en").get("name"), "the English name");
        assertEquals("IT-kategori", read("da", seriesId).get("categoryName"), "the category's Danish name");
        assertEquals(1, issues(seriesId), "one issue");
        assertEquals(2, issueDescRows(seriesId), "one issue desc per language");

        // Edit: the English name and the Danish link changed, the sharing narrowed
        Map<String, Object> edit = read(seriesId);
        descsByLang(mapOf(edit, "series")).get("en").put("name", name + " (2nd ed.)");
        setLink(edit, "da", "https://example.org/da-2.pdf");
        mapOf(edit, "series").put("availability", "SELECTED_DOMAINS");
        mapOf(edit, "series").put("availableDomainIds", new ArrayList<>(List.of("niord-nm")));
        Map<String, Object> edited = object(as("admin").body(edit).put(BASE + "/" + seriesId + "?lang=en"));
        assertEquals(name + " (2nd ed.)", descsByLang(mapOf(edited, "series")).get("en").get("name"), "renamed");
        Map<String, Object> afterEdit = read(seriesId);
        assertEquals(Map.of("da", "https://example.org/da-2.pdf", "en", "https://example.org/en.pdf"), links(afterEdit),
                "the links after the edit");
        assertEquals(List.of("niord-nm"), mapOf(afterEdit, "series").get("availableDomainIds"), "the sharing");
        assertEquals("PUBLISHED", afterEdit.get("issueStatus"), "an edit does not move the publication");

        // The read-back saved unchanged
        Map<String, Object> again = object(as("admin").body(read(seriesId)).put(BASE + "/" + seriesId + "?lang=en"));
        assertEquals(links(afterEdit), links(again), "the links after an unchanged save");
        Map<String, Object> afterUnchanged = read(seriesId);
        assertEquals(descsByLang(mapOf(afterEdit, "series")).get("en").get("name"),
                descsByLang(mapOf(afterUnchanged, "series")).get("en").get("name"), "the name after an unchanged save");
        assertEquals(1, issues(seriesId), "still one issue");
        assertEquals(2, issueDescRows(seriesId), "still one issue desc per language");
        assertEquals(2, count("SELECT count(*) FROM public.\"PublicationSeriesDesc\" d JOIN public.\"PublicationSeries\""
                + " s ON s.id = d.entity_id WHERE s.\"seriesId\" = :s", "s", seriesId), "two series desc rows");
    }

    /**
     * An edit is in the history: one entry for the settings it changed, naming each with what it was and what it
     * became, and one for each link. A save that changes nothing adds nothing.
     */
    @Test
    void anEditIsInTheHistoryWithWhatItChanged() {
        String seriesId = createLinkOneOff();
        String publicId = (String) read(seriesId).get("issuePublicId");
        List<String> before = issueActions(seriesId);

        Map<String, Object> edit = read(seriesId);
        String name = (String) descsByLang(mapOf(edit, "series")).get("en").get("name");
        descsByLang(mapOf(edit, "series")).get("en").put("name", name + " (2nd ed.)");
        mapOf(edit, "series").put("sortOrder", 7);
        mapOf(edit, "series").put("availability", "SELECTED_DOMAINS");
        mapOf(edit, "series").put("availableDomainIds", new ArrayList<>(List.of("niord-nm")));
        setLink(edit, "da", "https://example.org/da-2.pdf");
        setLink(edit, "en", "");
        object(as("admin").body(edit).put(BASE + "/" + seriesId));

        List<Map<String, Object>> trail = array(as("admin").get(ISSUES + "/issue/" + publicId + "/audit"));
        List<Map<String, Object>> settings = trail.stream()
                .filter(e -> "SETTINGS_CHANGED".equals(e.get("action"))).toList();
        assertEquals(1, settings.size(), "one entry for the edit: " + issueActions(seriesId));
        Map<String, Map<String, Object>> changes = new LinkedHashMap<>();
        listOf(mapOf(settings.getFirst(), "detail"), "changes")
                .forEach(c -> changes.put(c.get("field") + "/" + c.get("lang"), c));
        assertEquals(java.util.Set.of("name/en", "sortOrder/null", "availability/null", "availableDomainIds/null"),
                changes.keySet(), "what the edit changed, and nothing else");
        assertEquals(name, changes.get("name/en").get("before"));
        assertEquals(name + " (2nd ed.)", changes.get("name/en").get("after"));
        assertEquals("SELECTED_DOMAINS", changes.get("availability/null").get("after"));
        assertEquals(List.of("niord-nm"), changes.get("availableDomainIds/null").get("after"));
        assertNotNull(settings.getFirst().get("actorLabel"), "who made it: " + settings.getFirst());

        Map<String, Object> set = trail.stream().filter(e -> "LINK_SET".equals(e.get("action"))).findFirst()
                .orElseThrow(() -> new AssertionError("the Danish link: " + trail));
        assertEquals("https://example.org/da-2.pdf", mapOf(set, "detail").get("link"));
        Map<String, Object> cleared = trail.stream().filter(e -> "LINK_CLEARED".equals(e.get("action"))).findFirst()
                .orElseThrow(() -> new AssertionError("the English link: " + trail));
        assertEquals("https://example.org/en.pdf", mapOf(cleared, "detail").get("link"), "the link that went");
        assertEquals(before.size() + 3, trail.size(), "three entries for the edit");

        object(as("admin").body(read(seriesId)).put(BASE + "/" + seriesId));
        assertEquals(before.size() + 3, issueActions(seriesId).size(), "a save that changes nothing writes nothing");
    }

    /**
     * A one-off has one name. Corrected after the release, it is the title on the public list and in the citation
     * picker too, in each language; a withdrawn one takes the correction as well, and comes back under it. A language
     * whose name is cleared keeps the title it had.
     */
    @Test
    void aCorrectedNameReachesThePublicListAndTheCitationPicker() {
        String seriesId = createLinkOneOff();
        String publicId = (String) read(seriesId).get("issuePublicId");

        rename(seriesId, "Harbour guide", "Havneguide");
        assertEquals("Harbour guide", publicTitle(publicId, "en"), "the public list in English");
        assertEquals("Havneguide", publicTitle(publicId, "da"), "the public list in Danish");
        assertEquals("Harbour guide", pickerTitle(seriesId, "en", "PUBLISHED"), "the picker in English");
        assertEquals("Havneguide", pickerTitle(seriesId, "da", "PUBLISHED"), "the picker in Danish");

        withdraw(publicId, "Printed with an error");
        rename(seriesId, "Harbour guide, corrected", "");
        assertEquals("Harbour guide, corrected", pickerTitle(seriesId, "en", "RETIRED"), "corrected while withdrawn");
        assertEquals("Havneguide", pickerTitle(seriesId, "da", "RETIRED"), "a cleared name leaves the title");
        assertEquals("RETIRED", read(seriesId).get("issueStatus"), "a correction does not put it back");
        object(as("admin").put(ISSUES + "/issue/" + publicId + "/reactivate"));
        assertEquals("Harbour guide, corrected", publicTitle(publicId, "en"), "published again under the new name");
    }

    /** A name typed on the issue itself before the release is a decision, and a save of the one-off leaves it. */
    @Test
    void aNameTypedOnTheIssueIsKeptWhenTheOneOffIsRenamed() {
        Map<String, Object> created = object(as("admin").body(oneOff("IT typed " + TestIds.suffix(), "EXTERNAL_LINK",
                false, link("da", "https://example.org/da.pdf"), link("en", "https://example.org/en.pdf"))).post(BASE));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));
        String publicId = (String) created.get("issuePublicId");
        object(as("admin").body(Map.of("names", Map.of("en", "Typed by hand"))).put(ISSUES + "/issue/" + publicId));

        rename(seriesId, "Harbour guide", "Havneguide");
        assertEquals("Typed by hand", pickerTitle(seriesId, "en", "OPEN"), "the typed name");
        assertEquals("Havneguide", pickerTitle(seriesId, "da", "OPEN"), "the other language follows the one-off");
    }

    // ------------------------------------------------------------------------------------------- //
    // The public period, the withdrawal and the reinstatement
    // ------------------------------------------------------------------------------------------- //

    @Test
    void thePublicPeriodIsSetAndClosedAndTheSwitchWithdrawsAndRestoresTheIssue() {
        String seriesId = createLinkOneOff();
        long now = System.currentTimeMillis();

        Map<String, Object> window = window(seriesId, now - DAY, now + 30 * DAY);
        assertEquals(now - DAY, millis(window.get("publicFrom")), "the period's start");
        assertEquals(now + 30 * DAY, millis(window.get("publicTo")), "the period's end");
        assertEquals(Boolean.TRUE, read(seriesId).get("active"), "live inside its period");
        assertTrue(issueActions(seriesId).contains("WINDOW_ADJUSTED")
                        || issueActions(seriesId).contains("VISIBILITY_WINDOW_CHANGED"),
                "the period change is in the issue's trail: " + issueActions(seriesId));

        refusedWith(windowCall(seriesId, now + DAY, now - DAY, version(seriesId)), 400,
                org.niord.core.publication.series.IssuePublicWindowService.INVALID, "a period that ends before it starts");

        // The period closed: off the public site, and the switch cannot put it back
        window(seriesId, now - 2 * DAY, now - DAY);
        Map<String, Object> closed = read(seriesId);
        assertEquals(Boolean.FALSE, closed.get("active"), "off once its period ended");
        Map<String, Object> turnOn = read(seriesId);
        turnOn.put("active", true);
        Response refusal = as("admin").body(turnOn).put(BASE + "/" + seriesId);
        refusedWith(refusal, 409, "PUBLIC_WINDOW_CLOSED", "switching on a publication whose period ended");
        assertEquals(now - DAY, refusal.jsonPath().getLong("publicTo"), "the refusal names the end");
        // A plain save of the closed publication is no transition
        object(as("admin").body(read(seriesId)).put(BASE + "/" + seriesId));
        assertEquals("PUBLISHED", read(seriesId).get("issueStatus"), "a save of a closed publication moves nothing");

        // Open-ended again, then withdrawn by the switch, and put back
        window(seriesId, now - DAY, null);
        Map<String, Object> off = read(seriesId);
        off.put("active", false);
        refusedWith(as("admin").body(off).put(BASE + "/" + seriesId), 400, "REASON_REQUIRED",
                "withdrawing without a reason");
        assertEquals("PUBLISHED", read(seriesId).get("issueStatus"), "a refused withdrawal leaves it released");
        off.put("reason", "Superseded by the printed edition");
        Map<String, Object> withdrawn = object(as("admin").body(off).put(BASE + "/" + seriesId));
        assertEquals("RETIRED", withdrawn.get("issueStatus"), "withdrawn");
        assertEquals(Boolean.FALSE, withdrawn.get("active"), "off");
        Map<String, Object> on = read(seriesId);
        on.put("active", true);
        Map<String, Object> restored = object(as("admin").body(on).put(BASE + "/" + seriesId));
        assertEquals("PUBLISHED", restored.get("issueStatus"), "put back");
        assertEquals(Boolean.TRUE, restored.get("active"), "live again");
        List<String> trail = issueActions(seriesId);
        assertTrue(trail.containsAll(List.of("PUBLISHED", "RETIRED", "REACTIVATED")), "the trail: " + trail);
    }

    // ------------------------------------------------------------------------------------------- //
    // An uploaded one-off
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anUploadedOneOffWaitsForItsFileAndIsReleasedOnceTheBytesAreIn() {
        Map<String, Object> created = object(as("admin").body(oneOff("IT uploaded " + TestIds.suffix(),
                "UPLOADED_FILE", true)).post(BASE));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));
        assertEquals(Boolean.FALSE, created.get("publishable"), "waiting for its file");
        assertEquals("OPEN", created.get("issueStatus"), "not released");
        assertNull(created.get("publishedAt"), "and so without a time of release");
        String publicId = (String) created.get("issuePublicId");

        uploadBothFiles(publicId);
        Map<String, Object> ready = read(seriesId);
        assertEquals(Boolean.TRUE, ready.get("publishable"), "publishable once both files are in");
        assertEquals(List.of("fyrliste-da.pdf", "fyrliste-en.pdf"),
                listOf(ready, "fileNames").stream().map(f -> (String) f.get("value")).sorted().toList(),
                "the file names, read back");

        int v = intOf(object(as("admin").get(ISSUES + "/editable-issue/" + publicId)), "version");
        object(as("admin").body(Map.of("version", v)).put(ISSUES + "/issue/" + publicId + "/publish"));
        Map<String, Object> live = read(seriesId);
        assertEquals("PUBLISHED", live.get("issueStatus"), "released");
        Object releasedAt = object(as("admin").get(ISSUES + "/editable-issue/" + publicId)).get("publishedAt");
        assertNotNull(releasedAt, "the issue holds the time of its release");
        assertEquals(millis(releasedAt), millis(live.get("publishedAt")), "and the publication reports the same");
        assertTrue(millis(live.get("publicFrom")) <= millis(live.get("publishedAt")),
                "a release made now never starts its public period after itself");
        assertEquals(Boolean.TRUE, live.get("active"), "live");

        // The read-back saved unchanged does not freeze the derived addresses into links
        object(as("admin").body(read(seriesId)).put(BASE + "/" + seriesId));
        assertEquals(0, count("SELECT count(*) FROM public.\"PublicationIssueDesc\" d JOIN public.\"PublicationIssue\" i"
                + " ON i.id = d.entity_id WHERE i.\"publicId\" = :p AND d.link IS NOT NULL", "p", publicId),
                "no explicit link stored by the save");
    }

    /** One file for every language: one upload releases it, and every language answers with that file's address. */
    @Test
    void anUploadedOneOffWithOneFileForEveryLanguageIsReleasedWithOne() {
        Map<String, Object> body = oneOff("IT one file " + TestIds.suffix(), "UPLOADED_FILE", true);
        mapOf(body, "series").put("languageSpecific", false);
        Map<String, Object> created = object(as("admin").body(body).post(BASE));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));
        String publicId = (String) created.get("issuePublicId");
        assertEquals(Boolean.FALSE, created.get("publishable"), "waiting for its file");

        uploadFile(publicId, "en");
        Map<String, Object> ready = read(seriesId);
        assertEquals(Boolean.TRUE, ready.get("publishable"), "publishable once the one file is in");
        String address = "/rest/repo/file/publications/" + publicId + "/fyrliste-en.pdf";
        assertEquals(Map.of("da", address, "en", address), links(ready), "the one file's address in every language");

        // The read-back saved unchanged stores the shared address in no language, and releases it
        object(as("admin").body(ready).put(BASE + "/" + seriesId));
        assertEquals(0, count("SELECT count(*) FROM public.\"PublicationIssueDesc\" d JOIN public.\"PublicationIssue\" i"
                + " ON i.id = d.entity_id WHERE i.\"publicId\" = :p AND d.link IS NOT NULL", "p", publicId),
                "no explicit link stored by the save");
        if (!"PUBLISHED".equals(read(seriesId).get("issueStatus"))) {
            int v = intOf(object(as("admin").get(ISSUES + "/editable-issue/" + publicId)), "version");
            object(as("admin").body(Map.of("version", v)).put(ISSUES + "/issue/" + publicId + "/publish"));
        }
        assertEquals("PUBLISHED", read(seriesId).get("issueStatus"), "released");

        for (String lang : List.of("da", "en")) {
            Map<String, Object> row = array(anonymous().get("/rest/public/v1/publications?lang=" + lang)).stream()
                    .filter(p -> publicId.equals(p.get("publicationId"))).findFirst().orElseThrow();
            assertTrue(row.toString().contains(address), "the public answer in " + lang + ": " + row);
        }
    }

    /** A language has its document when it has a link or a file, whichever of the two the one-off is made for. */
    @Test
    void aOneOffWithALinkInOneLanguageAndAFileInTheOtherIsPublishable() {
        for (String contentMode : List.of("UPLOADED_FILE", "EXTERNAL_LINK")) {
            Map<String, Object> created = object(as("admin").body(oneOff("IT mixed " + TestIds.suffix(), contentMode,
                    true, link("da", "https://example.org/da.pdf"))).post(BASE));
            String seriesId = track((String) mapOf(created, "series").get("seriesId"));
            String publicId = (String) created.get("issuePublicId");
            assertEquals(Boolean.FALSE, created.get("publishable"), contentMode + ": nothing in English yet");

            uploadFile(publicId, "en");
            Map<String, Object> ready = read(seriesId);
            assertEquals(Boolean.TRUE, ready.get("publishable"), contentMode + ": a document in each language");
            object(as("admin").body(Map.of("version", ready.get("issueVersion")))
                    .put(ISSUES + "/issue/" + publicId + "/publish"));
            Map<String, Object> live = read(seriesId);
            assertEquals("PUBLISHED", live.get("issueStatus"), contentMode + ": released");
            assertEquals(Map.of("da", "https://example.org/da.pdf",
                    "en", "/rest/repo/file/publications/" + publicId + "/fyrliste-en.pdf"), links(live),
                    contentMode + ": the document of each language");
        }
    }

    /** A link in every language is a complete one-off of the upload kind too, so it is released with the save. */
    @Test
    void anUploadedOneOffWithALinkInEveryLanguageIsLiveOnCreate() {
        Map<String, Object> created = object(as("admin").body(oneOff("IT upload links " + TestIds.suffix(),
                "UPLOADED_FILE", true, link("da", "https://example.org/da.pdf"),
                link("en", "https://example.org/en.pdf"))).post(BASE));
        track((String) mapOf(created, "series").get("seriesId"));
        assertEquals("PUBLISHED", created.get("issueStatus"), "released by the create");
        assertEquals(Map.of("da", "https://example.org/da.pdf", "en", "https://example.org/en.pdf"), links(created),
                "with its links");
    }

    // ------------------------------------------------------------------------------------------- //
    // A one-off created as a draft
    // ------------------------------------------------------------------------------------------- //

    /** A one-off that is complete from the start waits all the same when it is created as a draft, until its release. */
    @Test
    void aCompleteOneOffCreatedAsADraftWaitsForItsRelease() {
        List<Map<String, Object>> drafts = List.of(
                oneOff("IT draft link " + TestIds.suffix(), "EXTERNAL_LINK", false,
                        link("da", "https://example.org/da.pdf"), link("en", "https://example.org/en.pdf")),
                oneOff("IT draft reference " + TestIds.suffix(), "NONE", false));
        for (Map<String, Object> body : drafts) {
            String mode = (String) mapOf(body, "series").get("contentMode");
            Map<String, Object> created = object(as("admin").body(body).post(BASE));
            String seriesId = track((String) mapOf(created, "series").get("seriesId"));
            String publicId = (String) created.get("issuePublicId");
            assertEquals("OPEN", created.get("issueStatus"), mode + ": not released by the create");
            assertNull(created.get("publishedAt"), mode + ": and so without a time of release");
            assertEquals(Boolean.TRUE, created.get("publishable"), mode + ": complete, so it can be released");
            assertFalse(publiclyListed(publicId), mode + ": a draft is not on the public list");

            Map<String, Object> checklist = object(as("admin").get(ISSUES + "/issue/" + publicId + "/publish-checklist"));
            assertEquals(Boolean.TRUE, checklist.get("canPublish"), mode + ": the checklist: " + checklist);
            assertEquals("DRAFT", mapOf(read(seriesId), "series").get("status"), mode + ": reading changes nothing");

            object(as("admin").body(Map.of("version", created.get("issueVersion")))
                    .put(ISSUES + "/issue/" + publicId + "/publish"));
            Map<String, Object> live = read(seriesId);
            assertEquals("PUBLISHED", live.get("issueStatus"), mode + ": released");
            assertEquals("ACTIVE", mapOf(live, "series").get("status"), mode + ": the release activates it");
            assertEquals(Boolean.TRUE, live.get("active"), mode + ": live");
            assertTrue(publiclyListed(publicId), mode + ": and on the public list");
            assertEquals(1, count("SELECT count(*) FROM public.\"IssueAuditEntry\" a JOIN public.\"PublicationSeries\" s"
                    + " ON s.id = a.series_id WHERE s.\"seriesId\" = :s AND a.action = 'SERIES_ACTIVATED'",
                    "s", seriesId), mode + ": the activation is in the trail");
        }
    }

    /** An uploaded one-off created as a draft takes its files while it is a draft, and still waits for its release. */
    @Test
    void anUploadedDraftTakesItsFilesAndWaitsForItsRelease() {
        Map<String, Object> created = object(as("admin").body(oneOff("IT draft uploaded " + TestIds.suffix(),
                "UPLOADED_FILE", false)).post(BASE));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));
        String publicId = (String) created.get("issuePublicId");
        assertEquals("DRAFT", mapOf(created, "series").get("status"), "a draft");
        assertEquals(Boolean.FALSE, created.get("publishable"), "waiting for its file");

        uploadBothFiles(publicId);
        Map<String, Object> ready = read(seriesId);
        assertEquals(Boolean.TRUE, ready.get("publishable"), "publishable once both files are in");
        assertEquals("OPEN", ready.get("issueStatus"), "the files do not release it");
        assertEquals("DRAFT", mapOf(ready, "series").get("status"), "nor activate it");
        assertFalse(publiclyListed(publicId), "and it is not on the public list");

        object(as("admin").body(Map.of("version", ready.get("issueVersion")))
                .put(ISSUES + "/issue/" + publicId + "/publish"));
        Map<String, Object> live = read(seriesId);
        assertEquals("PUBLISHED", live.get("issueStatus"), "released");
        assertEquals("ACTIVE", mapOf(live, "series").get("status"), "and activated");
        assertEquals(Boolean.TRUE, live.get("active"), "live");
        assertTrue(publiclyListed(publicId), "and on the public list");
    }

    /** The release of a draft asks the rules an activation asks, and a refusal names them and changes nothing. */
    @Test
    void aDraftThatBreaksAnActivationRuleIsNotReleased() {
        Map<String, Object> body = oneOff("IT draft citable " + TestIds.suffix(), "NONE", false);
        mapOf(body, "series").put("messagePublication", "EXTERNAL");
        Map<String, Object> created = object(as("admin").body(body).post(BASE));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));
        String publicId = (String) created.get("issuePublicId");

        assertEquals(Boolean.FALSE, object(as("admin").get(ISSUES + "/issue/" + publicId + "/publish-checklist"))
                .get("canPublish"), "a citable one-off without a reference format");
        Response refusal = as("admin").body(Map.of("version", created.get("issueVersion")))
                .put(ISSUES + "/issue/" + publicId + "/publish");
        refusedWith(refusal, 400, "SERIES_INVALID", "its release");
        assertTrue(refusal.jsonPath().getList("fieldErrors.rule").contains("S-13"), refusal.asString());

        Map<String, Object> after = read(seriesId);
        assertEquals("OPEN", after.get("issueStatus"), "still a draft");
        assertEquals("DRAFT", mapOf(after, "series").get("status"), "and not activated");

        // The format added, it goes out
        for (Map<String, Object> d : listOf(mapOf(after, "series"), "descs")) {
            d.put("messageReferenceFormat", "IT (" + d.get("lang") + ")");
        }
        Map<String, Object> saved = object(as("admin").body(after).put(BASE + "/" + seriesId));
        assertEquals("OPEN", saved.get("issueStatus"), "a save of a draft leaves it a draft");
        object(as("admin").body(Map.of("version", saved.get("issueVersion")))
                .put(ISSUES + "/issue/" + publicId + "/publish"));
        assertEquals("PUBLISHED", read(seriesId).get("issueStatus"), "released");
    }

    // ------------------------------------------------------------------------------------------- //
    // A link that is not an address (ISSUE8)
    // ------------------------------------------------------------------------------------------- //

    /**
     * A one-off whose link is not an http or https address or a repository path is refused before anything is
     * written: no series row, no issue. It used to go live with the text as its document.
     */
    @Test
    void aOneOffWithALinkThatIsNotAnAddressIsNotCreated() {
        long series = count("SELECT count(*) FROM public.\"PublicationSeries\"");
        for (String typed : List.of("javascript:alert(1)", "not a url at all")) {
            refusedWith(as("admin").body(oneOff("IT bad link " + TestIds.suffix(), "EXTERNAL_LINK", true,
                    link("da", typed), link("en", "https://example.org/en.pdf"))).post(BASE), 400, "LINK_INVALID",
                    "a create with the link " + typed);
        }
        assertEquals(series, count("SELECT count(*) FROM public.\"PublicationSeries\""), "no series was created");
    }

    /** A link in a language the one-off does not have is not stored, on the create as on the save. */
    @Test
    void aLinkInALanguageTheOneOffDoesNotHaveIsNotStored() {
        Map<String, Object> created = object(as("admin").body(oneOff("IT other language " + TestIds.suffix(),
                "EXTERNAL_LINK", true, link("da", "https://example.org/da.pdf"),
                link("en", "https://example.org/en.pdf"), link("fr", "https://example.org/fr.pdf"),
                link("not a language", "https://example.org/x.pdf"))).post(BASE));
        String seriesId = track((String) mapOf(created, "series").get("seriesId"));
        Map<String, String> own = Map.of("da", "https://example.org/da.pdf", "en", "https://example.org/en.pdf");

        assertEquals(own, links(read(seriesId)), "the links of the one-off's languages");
        assertEquals(2, issueDescRows(seriesId), "one issue desc per language of the one-off");

        Map<String, Object> edit = read(seriesId);
        List<Map<String, Object>> links = new ArrayList<>(listOf(edit, "links"));
        links.add(link("fr", "https://example.org/fr.pdf"));
        edit.put("links", links);
        object(as("admin").body(edit).put(BASE + "/" + seriesId));

        assertEquals(own, links(read(seriesId)), "the links after the save");
        assertEquals(2, issueDescRows(seriesId), "still one issue desc per language");
    }

    /** A save that types a link that is not an address is refused, and the one-off is as it was. */
    @Test
    void aSaveWithALinkThatIsNotAnAddressIsRefusedAndChangesNothing() {
        String seriesId = createLinkOneOff();
        Map<String, Object> before = read(seriesId);
        Map<String, Object> edit = read(seriesId);
        setLink(edit, "da", "javascript:alert(1)");
        descsByLang(mapOf(edit, "series")).get("en").put("name", "Renamed with a bad link");

        refusedWith(as("admin").body(edit).put(BASE + "/" + seriesId), 400, "LINK_INVALID", "a save with a bad link");
        assertEquals(before, read(seriesId), "the one-off is as it was, its name and revision included");
    }

    // ------------------------------------------------------------------------------------------- //
    // A name in some language (PUB4) and an id the address firewall serves (PUBCAT2)
    // ------------------------------------------------------------------------------------------- //

    /**
     * A save that leaves a live one-off with no name in any language is refused with NAME_BLANK, as the create
     * refuses a one-off with no name, and the one-off is as it was. It used to answer 200 and leave it nameless.
     */
    @Test
    void aSaveThatLeavesNoNameIsRefusedAndChangesNothing() {
        String seriesId = createLinkOneOff();
        Map<String, Object> before = read(seriesId);

        Map<String, Object> blank = read(seriesId);
        for (Map<String, Object> d : listOf(mapOf(blank, "series"), "descs")) {
            d.put("name", "  ");
        }
        refusedWith(as("admin").body(blank).put(BASE + "/" + seriesId), 400, "NAME_BLANK",
                "a save that blanks every name");

        Map<String, Object> none = read(seriesId);
        mapOf(none, "series").put("descs", new ArrayList<>());
        refusedWith(as("admin").body(none).put(BASE + "/" + seriesId), 400, "NAME_BLANK",
                "a save that removes every name");
        assertEquals(before, read(seriesId), "the one-off is as it was, its names and revision included");

        // A name in one language of two is a name
        Map<String, Object> half = read(seriesId);
        descsByLang(mapOf(half, "series")).get("da").put("name", "");
        object(as("admin").body(half).put(BASE + "/" + seriesId));
    }

    /** A create that names its own seriesId still needs a name: the id alone used to make a nameless one-off. */
    @Test
    void aCreateWithAnIdButNoNameIsRefused() {
        String seriesId = track(TestIds.series());
        Map<String, Object> body = oneOff("unused", "EXTERNAL_LINK", false);
        mapOf(body, "series").put("seriesId", seriesId);
        mapOf(body, "series").put("descs", new ArrayList<>(List.of(
                new LinkedHashMap<>(Map.of("lang", "en", "name", " ")))));
        refusedWith(as("admin").body(body).post(BASE), 400, "NAME_BLANK", "a create with an id and no name");
        assertEquals(0, count("SELECT count(*) FROM public.\"PublicationSeries\" WHERE \"seriesId\" = :s",
                "s", seriesId), "no one-off was created");
    }

    /**
     * A one-off's id is the last segment of every address that reads or saves it, and the request firewall refuses a
     * segment holding a slash, a back slash, a percent sign or a semicolon, or one of {@code .} or {@code ..}. A
     * one-off created under such an id could never be opened or saved again.
     */
    @Test
    void aCreateWithAnIdTheAddressFirewallRefusesIsRefused() {
        List<String> ids = new ArrayList<>();
        for (String held : List.of("/", ";", "%", "\\")) {
            ids.add(TestIds.series() + held + "x");
        }
        ids.add(".");
        ids.add("..");
        for (String seriesId : ids) {
            track(seriesId);
            Map<String, Object> body = oneOff("IT unreachable " + TestIds.suffix(), "EXTERNAL_LINK", false);
            mapOf(body, "series").put("seriesId", seriesId);
            refusedWith(as("admin").body(body).post(BASE), 400, "SERIES_INVALID", "a create with the id " + seriesId);
            assertEquals(0, count("SELECT count(*) FROM public.\"PublicationSeries\" WHERE \"seriesId\" = :s",
                    "s", seriesId), "nothing is stored under the id " + seriesId);
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // The creation in the issue's trail
    // ------------------------------------------------------------------------------------------- //

    /**
     * Only an administrator may create a one-off, so a person is always behind it: the issue's CREATED entry names
     * that person, as a series issue's does, and not the system.
     */
    @Test
    void aOneOffsCreationIsRecordedAsTheAdministratorsAction() {
        String seriesId = createLinkOneOff();
        String publicId = (String) read(seriesId).get("issuePublicId");

        List<Object[]> created = rows("SELECT a.\"actorKind\", u.username FROM public.\"IssueAuditEntry\" a"
                + " JOIN public.\"PublicationIssue\" i ON i.id = a.issue_id"
                + " LEFT JOIN public.\"User\" u ON u.id = a.user_id"
                + " WHERE i.\"publicId\" = :p AND a.action = 'CREATED'", "p", publicId);
        assertEquals(1, created.size(), "one CREATED entry on the one-off's issue");
        assertEquals("USER", created.get(0)[0], "the creation is a person's action, not the system's");
        assertEquals("testadmin", created.get(0)[1], "the administrator who created it");
    }

    // ------------------------------------------------------------------------------------------- //
    // Concurrency and roles
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aSaveFromAStaleCopyIsRefusedAndWritesNothing() {
        String seriesId = createLinkOneOff();
        Map<String, Object> first = read(seriesId);
        Map<String, Object> second = read(seriesId);
        setLink(first, "da", "https://example.org/first.pdf");
        object(as("admin").body(first).put(BASE + "/" + seriesId));
        Map<String, Object> afterFirst = read(seriesId);

        setLink(second, "en", "https://example.org/stale.pdf");
        refusedWith(as("admin").body(second).put(BASE + "/" + seriesId), 409, "STALE_VERSION", "a stale save");
        refusedWith(windowCall(seriesId, 0L, null, intOf(mapOf(second, "series"), "version")), 409, "STALE_VERSION",
                "a stale public period");
        assertEquals(links(afterFirst), links(read(seriesId)), "the stale writes changed no link");
        assertEquals(afterFirst.get("publicFrom"), read(seriesId).get("publicFrom"), "nor the period");
    }

    /**
     * A withdrawal and a publishing again are changes of the one-off, so a save composed before either is refused:
     * it would carry back the state the one-off had when it was read.
     */
    @Test
    void aSaveFromBeforeAWithdrawalOrAReinstatementIsRefusedAndLeavesTheStatus() {
        String seriesId = createLinkOneOff();
        String publicId = (String) read(seriesId).get("issuePublicId");
        Map<String, Object> readWhilePublished = read(seriesId);
        withdraw(publicId, "Printed with an error");
        Map<String, Object> withdrawn = read(seriesId);
        List<Object> withdrawal = withdrawal(publicId);

        descsByLang(mapOf(readWhilePublished, "series")).get("en").put("name", "Harbour guide");
        refusedWith(as("admin").body(readWhilePublished).put(BASE + "/" + seriesId), 409, "STALE_VERSION",
                "a save read before the withdrawal");
        assertEquals("RETIRED", read(seriesId).get("issueStatus"), "still withdrawn");
        assertEquals(withdrawn, read(seriesId), "and otherwise as it was");
        assertEquals(withdrawal, withdrawal(publicId), "with its reason, its time and its person");
        assertFalse(publiclyListed(publicId), "and not on the public list");

        object(as("admin").put(ISSUES + "/issue/" + publicId + "/reactivate?version="
                + withdrawn.get("issueVersion")));
        refusedWith(as("admin").body(withdrawn).put(BASE + "/" + seriesId), 409, "STALE_VERSION",
                "a save read before the reinstatement");
        assertEquals("PUBLISHED", read(seriesId).get("issueStatus"), "still published");

        object(as("admin").body(read(seriesId)).put(BASE + "/" + seriesId));
    }

    /** Withdrawing and restoring by the save's own switch answer with the revisions they made, as every save does. */
    @Test
    void theAnswerToATransitionBySaveCarriesTheStoredRevisions() {
        String seriesId = createLinkOneOff();
        for (boolean active : List.of(false, true)) {
            Map<String, Object> body = read(seriesId);
            body.put("active", active);
            body.put("reason", "Printed with an error");
            Map<String, Object> answer = object(as("admin").body(body).put(BASE + "/" + seriesId));
            Map<String, Object> stored = read(seriesId);
            assertEquals(mapOf(stored, "series").get("version"), mapOf(answer, "series").get("version"),
                    "the series' revision, active " + active);
            assertEquals(stored.get("issueVersion"), answer.get("issueVersion"), "the issue's, active " + active);
        }
    }

    /**
     * The answer to a save is what the client writes its next save against, so it carries the revisions the save made
     * and not the ones it spent, whatever the save changed: a field, the sharing list or a link of the issue.
     */
    @Test
    void theAnswerToASaveCarriesTheRevisionTheNextSaveIsCheckedAgainst() {
        Map<String, Consumer<Map<String, Object>>> edits = new LinkedHashMap<>();
        edits.put("a field", o -> mapOf(o, "series").put("sortOrder", 41));
        edits.put("the sharing list", o -> {
            mapOf(o, "series").put("availability", "SELECTED_DOMAINS");
            mapOf(o, "series").put("availableDomainIds", List.of("niord-nm"));
        });
        edits.put("a link", o -> setLink(o, "da", "https://example.org/first.pdf"));
        List<String> behind = new ArrayList<>();
        edits.forEach((what, edit) -> {
            String seriesId = createLinkOneOff();
            Map<String, Object> body = read(seriesId);
            edit.accept(body);
            Map<String, Object> answer = object(as("admin").body(body).put(BASE + "/" + seriesId));
            Map<String, Object> stored = read(seriesId);
            String answered = mapOf(answer, "series").get("version") + "/" + answer.get("issueVersion");
            String kept = mapOf(stored, "series").get("version") + "/" + stored.get("issueVersion");
            if (!answered.equals(kept)) {
                behind.add(what + " answered " + answered + ", stored " + kept);
            }
        });
        assertEquals(List.of(), behind, "every answer carries the stored revisions of the series and its issue");
    }

    @Test
    void everyWriteIsRefusedToTheRolesThatMayNotMakeItAndChangesNothing() {
        String seriesId = createLinkOneOff();
        Map<String, Object> before = read(seriesId);
        long series = count("SELECT count(*) FROM public.\"PublicationSeries\"");
        Map<String, Object> body = oneOff("IT refused " + TestIds.suffix(), "EXTERNAL_LINK", true,
                link("da", "https://example.org/x"), link("en", "https://example.org/y"));
        Map<String, Object> period = Map.of("publicFrom", 0L);

        for (String role : List.of("editor", "user")) {
            refused(as(role).body(body).post(BASE), 403, role + " creating a one-off");
            refused(as(role).body(before).put(BASE + "/" + seriesId), 403, role + " saving a one-off");
            refused(as(role).body(period).put(BASE + "/" + seriesId + "/public-window"), 403,
                    role + " setting the public period");
            refused(as(role).get(BASE + "/" + seriesId), 403, role + " reading the one-off");
        }
        refused(anonymous().body(body).post(BASE), 401, "an anonymous create");
        refused(anonymous().body(before).put(BASE + "/" + seriesId), 401, "an anonymous save");
        refused(anonymous().body(period).put(BASE + "/" + seriesId + "/public-window"), 401,
                "an anonymous public period");

        refusedWith(as("admin", OTHER_DOMAIN).body(before).put(BASE + "/" + seriesId), 403, "NOT_IN_DOMAIN",
                "another desk saving the one-off");
        refusedWith(as("admin", OTHER_DOMAIN).body(period).put(BASE + "/" + seriesId + "/public-window"), 403,
                "NOT_IN_DOMAIN", "another desk setting the period");
        Map<String, Object> intoOther = oneOff("IT other desk " + TestIds.suffix(), "EXTERNAL_LINK", false);
        mapOf(intoOther, "series").put("domainId", OTHER_DOMAIN);
        refusedWith(as("admin").body(intoOther).post(BASE), 403, "NOT_IN_DOMAIN", "a create into another domain");

        assertEquals(before, read(seriesId), "the one-off is as it was");
        assertEquals(series, count("SELECT count(*) FROM public.\"PublicationSeries\""), "no series was created");
    }

    // ------------------------------------------------------------------------------------------- //
    // Helpers
    // ------------------------------------------------------------------------------------------- //

    private void uploadBothFiles(String publicId) {
        uploadFile(publicId, "da");
        uploadFile(publicId, "en");
    }

    private void uploadFile(String publicId, String lang) {
        int v = intOf(object(as("admin").get(ISSUES + "/editable-issue/" + publicId)), "version");
        given().auth().oauth2(accessToken("admin")).header("NiordDomain", DOMAIN)
                .multiPart("file", "fyrliste-" + lang + ".pdf", PdfFixtures.bytesWithHeader(lang),
                        "application/pdf")
                .post(ISSUES + "/issue/" + publicId + "/file/" + lang + "?version=" + v).then().statusCode(200);
    }

    /** Another administrator's withdrawal, through the issue's own action, as the pages make it. */
    private void withdraw(String publicId, String reason) {
        object(as("admin").put(ISSUES + "/issue/" + publicId + "/retire?reason=" + reason));
    }

    /** The reason, the time and the person of the withdrawal, as stored. */
    private List<Object> withdrawal(String publicId) {
        Object[] row = rows("SELECT i.\"retiredReason\", i.\"retiredAt\", u.username FROM public.\"PublicationIssue\" i"
                + " LEFT JOIN public.\"User\" u ON u.id = i.\"retiredBy_id\" WHERE i.\"publicId\" = :p",
                "p", publicId).getFirst();
        for (Object value : row) {
            assertNotNull(value, "the withdrawal is recorded: " + java.util.Arrays.toString(row));
        }
        return List.of(row);
    }

    private void rename(String seriesId, String en, String da) {
        Map<String, Object> edit = read(seriesId);
        descsByLang(mapOf(edit, "series")).get("en").put("name", en);
        descsByLang(mapOf(edit, "series")).get("da").put("name", da);
        object(as("admin").body(edit).put(BASE + "/" + seriesId));
    }

    private static String publicTitle(String publicId, String lang) {
        return array(anonymous().get("/rest/public/v1/publications?lang=" + lang)).stream()
                .filter(p -> publicId.equals(p.get("publicationId"))).findFirst()
                .map(p -> (String) descsByLang(p).get(lang).get("title")).orElse(null);
    }

    private static String pickerTitle(String seriesId, String lang, String status) {
        List<Map<String, Object>> rows = listOf(object(as("admin").get(ISSUES + "/picker?lang=" + lang
                + "&publicationSeriesId=" + seriesId + "&status=" + status)), "data");
        assertEquals(1, rows.size(), "one row in the picker for " + status + ": " + rows);
        return (String) descsByLang(rows.getFirst()).get(lang).get("title");
    }

    private boolean publiclyListed(String publicId) {
        return array(anonymous().get("/rest/public/v1/publications?lang=en")).stream()
                .anyMatch(p -> publicId.equals(p.get("publicationId")));
    }

    private String createLinkOneOff() {
        Map<String, Object> created = object(as("admin").body(oneOff("IT link " + TestIds.suffix(), "EXTERNAL_LINK",
                true, link("da", "https://example.org/da.pdf"), link("en", "https://example.org/en.pdf"))).post(BASE));
        return track((String) mapOf(created, "series").get("seriesId"));
    }

    @SafeVarargs
    private Map<String, Object> oneOff(String name, String contentMode, boolean active, Map<String, Object>... links) {
        Map<String, Object> series = new LinkedHashMap<>();
        series.put("categoryId", categoryId);
        series.put("domainId", DOMAIN);
        series.put("contentMode", contentMode);
        series.put("languages", new ArrayList<>(List.of("da", "en")));
        series.put("descs", new ArrayList<>(List.of(
                new LinkedHashMap<>(Map.of("lang", "en", "name", name)),
                new LinkedHashMap<>(Map.of("lang", "da", "name", name + " (da)")))));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("series", series);
        body.put("active", active);
        body.put("links", new ArrayList<>(List.of(links)));
        return body;
    }

    private static Map<String, Object> link(String lang, String value) {
        return new LinkedHashMap<>(Map.of("lang", lang, "value", value));
    }

    private static void setLink(Map<String, Object> oneOff, String lang, String value) {
        for (Map<String, Object> l : listOf(oneOff, "links")) {
            if (lang.equals(l.get("lang"))) {
                l.put("value", value);
            }
        }
    }

    private static Map<String, String> links(Map<String, Object> oneOff) {
        Map<String, String> out = new LinkedHashMap<>();
        listOf(oneOff, "links").stream().sorted(java.util.Comparator.comparing(l -> (String) l.get("lang")))
                .forEach(l -> out.put((String) l.get("lang"), (String) l.get("value")));
        return out;
    }

    private Map<String, Object> read(String seriesId) {
        return read("en", seriesId);
    }

    private Map<String, Object> read(String lang, String seriesId) {
        return object(as("admin").get(BASE + "/" + seriesId + "?lang=" + lang));
    }

    private int version(String seriesId) {
        return intOf(mapOf(read(seriesId), "series"), "version");
    }

    private Response windowCall(String seriesId, Long from, Long to, int version) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("publicFrom", from);
        body.put("publicTo", to);
        body.put("version", version);
        return as("admin").body(body).put(BASE + "/" + seriesId + "/public-window?lang=en");
    }

    private Map<String, Object> window(String seriesId, Long from, Long to) {
        return object(windowCall(seriesId, from, to, version(seriesId)));
    }

    private List<String> issueActions(String seriesId) {
        String publicId = (String) read(seriesId).get("issuePublicId");
        return PublicationSeriesRoundTripITTest.actionsInOrder(array(as("admin").get(ISSUES + "/issue/" + publicId
                + "/audit")));
    }

    private long issues(String seriesId) {
        return count("SELECT count(*) FROM public.\"PublicationIssue\" i JOIN public.\"PublicationSeries\" s"
                + " ON s.id = i.series_id WHERE s.\"seriesId\" = :s", "s", seriesId);
    }

    private long issueDescRows(String seriesId) {
        return count("SELECT count(*) FROM public.\"PublicationIssueDesc\" d JOIN public.\"PublicationIssue\" i"
                + " ON i.id = d.entity_id JOIN public.\"PublicationSeries\" s ON s.id = i.series_id"
                + " WHERE s.\"seriesId\" = :s", "s", seriesId);
    }
}
