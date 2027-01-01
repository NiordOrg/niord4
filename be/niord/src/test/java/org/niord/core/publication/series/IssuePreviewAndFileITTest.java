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

package org.niord.core.publication.series;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.series.vo.IssuePreviewVo;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.core.user.User;
import org.niord.test.ITTest;
import org.niord.test.PdfFixtures;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import org.niord.test.RepoRows;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Previews, and per-language file upload and clear. */
public class IssuePreviewAndFileITTest extends ITTest {

    @Autowired
    IssuePreviewService previews;

    @Autowired
    IssueFileService files;

    @Autowired
    IssueLifecycleService lifecycle;

    @Autowired
    IssuePublishService publishService;

    @Autowired
    PublicationPathService paths;

    @Autowired
    org.niord.core.repo.RepoStore store;


    @Autowired
    IssueAuditService audit;

    @PersistenceContext
    EntityManager em;

    /**
     * The stubbed renderer is one bean for the whole module and what it produces
     * is a static, so a test that changes it and does not put it back leaves
     * every later test in the JVM rendering somebody else's document.
     */
    @org.junit.jupiter.api.AfterEach
    public void restoreTheRenderer() {
        StubIssueRenderService.reset();
    }

    /**
     * An OPEN issue whose series is configured for two languages.
     *
     * D-3 is a rule ACROSS languages, so it cannot be shown on the single-language
     * issue the rest of this suite uses.
     */
    private PublicationIssue anIssueInTwoLanguages() {
        PublicationIssue issue = anIssue();
        PublicationSeries s = issue.getSeries();
        if (!s.getLanguages().contains("en")) {
            s.getLanguages().add("en");
            s.createDesc("en").setName("Test series");
        }
        issue.createDesc("en").setName("Test issue");
        em.flush();
        return issue;
    }

    /**
     * A distinct file name per language, which a two-language release needs.
     *
     * Without a pattern every language falls back to the issue's public id, so
     * both would be written to one path -- a collision that says nothing about
     * the render and would hide everything these two tests are about.
     */
    private void namePerLanguage(PublicationSeries s) {
        for (PublicationSeriesDesc d : s.getDescs()) {
            d.setFileNamePattern("doc-" + d.getLang() + ".pdf");
        }
    }

    private PublicationIssue anIssue() {
        PublicationCategory c = new PublicationCategory();
        c.setCategoryId(TestIds.category());
        em.persist(c);

        PublicationSeries s = new PublicationSeries();
        s.setSeriesId(TestIds.series());
        s.setStatus(SeriesStatus.ACTIVE);
        s.setContentMode(ContentMode.GENERATED_FROM_QUERY);
        s.setReportId("some-report");
        s.setCadence(SeriesCadence.WEEKLY);
        s.setTimeRelation(TimeRelation.PUBLISHED_IN_INTERVAL);
        s.setAliveAtCutoff(false);
        s.setReleaseMode(ReleaseMode.MANUAL_GATE);
        s.setNextIssueCreation(NextIssueCreation.MANUAL);
        s.setMessagePublication(MessagePublication.NONE);
        s.setNumberingScheme(NumberingScheme.ISO_WEEK_YEAR);
        s.setCategory(c);
        // Every publication names the desk that owns it: the column is NOT NULL and
        // S-20a refuses a save without one, so a fixture that left it out no longer
        // describes a state the system can be in.
        s.setDomain(TestOwnerDomain.of(em));
        s.getLanguages().add("da");
        s.createDesc("da").setName("Test series");
        em.persist(s);

        User u = new User();
        u.setUsername(TestIds.user());
        em.persist(u);

        PublicationIssue i = lifecycle.create(s, new Date(1_699_000_000_000L),
                IntervalBoundSource.STAMPED, u);
        em.flush();
        return i;
    }

    private User user() {
        User u = new User();
        u.setUsername(TestIds.user());
        em.persist(u);
        return u;
    }

    // ================================================================= previews

    /** Nothing rendered is no row at all, so a caller cannot mistake an absence for a file. */
    @Test
    @Transactional
    public void anIssueWithNothingRenderedReportsNoPreviewRows() {
        PublicationIssue issue = anIssue();

        assertTrue(previews.newest(issue, "da").isEmpty(),
                "a language with nothing on disk answered with a generation");
        assertTrue(previews.stored(issue).isEmpty(),
                "an issue nobody has previewed reported a row the download endpoint cannot serve");

        previews.record(issue, "da", "test.pdf", "first".getBytes(StandardCharsets.UTF_8));

        List<IssuePreviewVo> stored = previews.stored(issue);
        assertEquals(1, stored.size(), "the recorded generation did not reach the stored rows");
        assertEquals("da", stored.get(0).lang());
        assertEquals(previews.newest(issue, "da").orElseThrow().renderedAt().getTime(),
                stored.get(0).renderedAt(),
                "the row names an instant other than the generation it stands for");
    }

    /** Generations accumulate rather than overwrite, so preview-then-compare works. */
    @Test
    @Transactional
    public void generationsAccumulateAndTheNewestWins() throws Exception {
        PublicationIssue issue = anIssue();

        previews.record(issue, "da", "test.pdf", "first".getBytes(StandardCharsets.UTF_8));
        Thread.sleep(5);
        IssuePreviewService.Preview second =
                previews.record(issue, "da", "test.pdf", "second".getBytes(StandardCharsets.UTF_8));

        Path dir = paths.previewRoot().resolve(issue.getPublicId()).resolve("da");
        try (var list = Files.list(dir)) {
            assertTrue(list.count() >= 2, "the second generation overwrote the first");
        }

        assertEquals(second.generation(), previews.newest(issue, "da").orElseThrow().generation(),
                "the newest generation is not the one that comes back");
    }

    /** A preview refuses the file name the release refuses, before it renders, and writes nothing */
    @Test
    @Transactional
    public void aPreviewWhoseFileNameIsNotABareOneIsRefused() {
        PublicationIssue issue = anIssue();
        issue.getSeries().getDescs().get(0).setFileNamePattern("notice-${week}/${year}.pdf");
        em.flush();
        StubIssueRenderService.reset();

        var refusal = assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                () -> publishService.preview(issue.getId()));

        assertEquals("FILE_NAME_INVALID", refusal.code());
        assertTrue(StubIssueRenderService.requests().isEmpty(), "a bad name must be refused before rendering");
        assertFalse(Files.exists(paths.previewRoot().resolve(issue.getPublicId())), "no file is written");
    }

    /** A preview is written to its language's own folder below the preview root, or not at all */
    @Test
    @Transactional
    public void aPreviewLiesInItsLanguagesFolder() {
        PublicationIssue issue = anIssue();
        String publicId = issue.getPublicId();

        assertEquals(paths.previewRoot().resolve(publicId).resolve("da").resolve("7-test.pdf").normalize(),
                paths.previewPathFor(publicId, "da", 7, "test.pdf"));
        for (String lang : List.of("", ".", "..", "da/en")) {
            assertThrows(IllegalArgumentException.class, () -> paths.previewPathFor(publicId, lang, 7, "test.pdf"));
            assertTrue(previews.newest(issue, lang).isEmpty(), "no preview of a language that names no folder");
        }
    }

    @Test
    @Transactional
    public void theSweepRemovesOnlyExpiredGenerations() {
        PublicationIssue issue = anIssue();
        previews.record(issue, "da", "test.pdf", "recent".getBytes(StandardCharsets.UTF_8));

        assertEquals(0, previews.sweep(new Date()), "the sweep removed a generation inside its TTL");

        Date farFuture = new Date(System.currentTimeMillis() + 2 * IssuePreviewService.PREVIEW_TTL_MILLIS);
        assertTrue(previews.sweep(farFuture) >= 1, "the sweep left an expired generation behind");
    }

    /** X-6 again, from the other side: previews are not written under the served root. */
    @Test
    @Transactional
    public void previewsAreWrittenOutsideTheServedRepository() {
        PublicationIssue issue = anIssue();
        IssuePreviewService.Preview p =
                previews.record(issue, "da", "test.pdf", "bytes".getBytes(StandardCharsets.UTF_8));

        Path previewRoot = paths.previewRoot().toAbsolutePath().normalize();
        Path written = p.path().toAbsolutePath().normalize();
        assertTrue(written.startsWith(previewRoot),
                "a preview landed outside the preview root at " + written);
        assertFalse(store.hasAny(issue.getRepoPath()),
                "a preview was written into the served repository; every unpublished draft would be publicly readable");
    }

    // ================================================================= files

    /** Upload on a PUBLISHED issue is the post-publish correction path, and it archives first. */
    @BindsRule({"D-6"})
    @Test
    @Transactional
    public void uploadingOntoAPublishedIssueArchivesWhatItReplaces() throws Exception {
        PublicationIssue issue = anIssue();

        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();

        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        assertEquals(IssueStatus.PUBLISHED, published.getStatus());
        PublicationIssueDesc da = published.getDescs().stream()
                .filter(d -> "da".equals(d.getLang())).findFirst().orElseThrow();
        assertNull(da.getReplacedBy(), "a first upload replaces nothing, and records no corrector");
        assertNull(da.getReplacedAt());

        // The correction. Legal on a published issue by design.
        User corrector = user();
        files.upload(published, "da", "first.pdf", PdfFixtures.bytesWithHeader("corrected"), corrector);
        em.flush();

        // The issue itself says its file is not the one that was published.
        assertEquals(corrector.getId(), da.getReplacedBy().getId());
        assertNotNull(da.getReplacedAt());

        String archiveDir = IssueArchiveService.archiveFolderFor(published.getPublicId()) + "/da";
        List<org.niord.core.repo.RepoFileInfo> archived = store.listTree(archiveDir);
        assertFalse(archived.isEmpty(), "the replaced bytes were not archived");
        assertEquals(PdfFixtures.withHeader("original"), RepoRows.readText(store, archived.get(0).path()),
                "the archive does not hold the bytes that were replaced");

        String live = published.getRepoPath() + "/first.pdf";
        assertEquals(PdfFixtures.withHeader("corrected"), RepoRows.readText(store, live),
                "the correction was not written");
    }

    /** The sticky flag stops the next publish regenerating over a hand correction. */
    @Test
    @Transactional
    public void anUploadedFileIsStickySoPublishDoesNotOverwriteIt() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "hand.pdf", PdfFixtures.bytesWithHeader("by hand"), user());
        em.flush();

        PublicationIssueDesc desc = issue.getDescs().get(0);
        assertTrue(desc.isFileSourceSticky(),
                "the upload was not marked sticky; the next publish would regenerate over it");
        assertEquals(FileSource.UPLOADED, desc.getFileSource());
    }

    /**
     * An amendment keeps an uploaded document and generates the others again, so its history names the generated ones
     * alone as replaced, and no copy of the kept one is stored. FAILS where the upload is archived with the rest.
     */
    @Test
    @Transactional
    public void anAmendRecordsOnlyTheGeneratedDocumentAsReplaced() {
        PublicationIssue issue = anIssueInTwoLanguages();
        namePerLanguage(issue.getSeries());
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();
        files.upload(issue, "da", "doc-da.pdf", PdfFixtures.bytesWithHeader("by hand"), user());
        em.flush();
        String archive = IssueArchiveService.archiveFolderFor(issue.getPublicId());
        assertEquals(1, store.listTree(archive + "/da").size(), "the upload itself archived what it replaced");

        for (int amendment = 1; amendment <= 2; amendment++) {
            StubIssueRenderService.renders("amended " + amendment);
            IssuePublishService.AmendResult amended = publishService.amend(issue.getId(),
                    new IssuePublishService.AmendRequest(IssuePublishService.PublishRequest.ALL_WARNINGS, user(),
                            "a correction"));
            em.flush();

            assertEquals(1, amended.archivePaths().size(),
                    "the kept document is recorded as replaced: " + amended.archivePaths());
            assertTrue(amended.archivePaths().get(0).startsWith(archive + "/en/"), amended.archivePaths().get(0));
            assertEquals(1, store.listTree(archive + "/da").size(), "a copy of the kept document was archived");
            assertEquals(amendment, store.listTree(archive + "/en").size(), "the replaced document is archived");
            assertEquals(PdfFixtures.withHeader("by hand"),
                    RepoRows.readText(store, issue.getRepoPath() + "/doc-da.pdf"),
                    "the uploaded document was not kept");
            assertEquals("amended " + amendment, RepoRows.readText(store, issue.getRepoPath() + "/doc-en.pdf"));
        }
    }

    /** Clearing a published file would leave a dead link where a citation points. */
    @BindsRule({"D-5"})
    @Test
    @Transactional
    public void aPublishedFileCannotBeCleared() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();

        // While OPEN, clearing is fine.
        files.clear(issue, "da", user());
        em.flush();
        assertNull(issue.getDescs().get(0).getFilePath());
        assertFalse(issue.getDescs().get(0).isFileSourceSticky(),
                "clearing left the sticky flag set, so the language would never regenerate");

        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> files.clear(published, "da", user()));
        assertEquals("ISSUE_NOT_OPEN", e.code());
    }

    /**
     * A link is the document of an external publication, and it round-trips.
     *
     * Nothing could set one before this, so every EXTERNAL_LINK issue resolved to
     * nothing -- the link-shaped equivalent of an upload path that did not exist.
     */
    @Test
    @Transactional
    public void alinkIsStoredAndClearedPerLanguage() {
        PublicationIssue issue = anIssue();

        files.setLink(issue, "da", "https://example.test/skydeomraader.pdf", user());
        em.flush();
        assertEquals("https://example.test/skydeomraader.pdf", issue.getDescs().get(0).getLink());

        files.setLink(issue, "da", null, user());
        em.flush();
        assertNull(issue.getDescs().get(0).getLink(),
                "clearing left the old address in place, so the issue still points at it");
    }

    /**
     * A blank link is nothing, not an empty address.
     *
     * A desc holding "" reports itself as a LINK publication -- IssuePublicationMapping
     * types an issue by whether any desc has a link -- and the result is a
     * publication that claims to be external and resolves nowhere.
     */
    @Test
    @Transactional
    public void ablankLinkIsStoredAsNoLink() {
        PublicationIssue issue = anIssue();

        files.setLink(issue, "da", "   ", user());
        em.flush();

        assertNull(issue.getDescs().get(0).getLink());
    }

    /** Surrounding whitespace is not part of an address. */
    @Test
    @Transactional
    public void alinkIsTrimmed() {
        PublicationIssue issue = anIssue();

        files.setLink(issue, "da", "  https://example.test/a.pdf  ", user());
        em.flush();

        assertEquals("https://example.test/a.pdf", issue.getDescs().get(0).getLink());
    }

    /**
     * A published issue's link is editable, unlike its file being clearable.
     *
     * The asymmetry is deliberate. A wrong address on the public site has to be
     * correctable without retiring the issue, because retiring changes what the
     * record says happened -- and unlike clearing a file, replacing a link leaves
     * a working address rather than a dead one.
     */
    @Test
    @Transactional
    public void apublishedIssueMayHaveItsLinkCorrected() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        files.setLink(published, "da", "https://example.test/corrected.pdf", user());
        em.flush();

        assertEquals("https://example.test/corrected.pdf", published.getDescs().get(0).getLink());
    }

    /** A language the series is not configured for has no desc row to write to. */
    @Test
    @Transactional
    public void uploadingForAnUnconfiguredLanguageIsRefused() {
        PublicationIssue issue = anIssue();
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> files.upload(issue, "de", "x.pdf", PdfFixtures.bytesWithHeader("x"), user()));
        assertEquals("NO_SUCH_LANGUAGE", e.code());
    }
    /**
     * D-3: one file name per issue, across ALL its languages.
     *
     * Every language writes into the same repoPath, so two languages sharing a
     * name are two languages sharing a file: whichever uploads second overwrites
     * the first, and the issue then serves the Danish PDF to an English reader
     * with nothing anywhere recording that it happened.
     *
     * Left unimplemented until the invariant-binding pass -- the rule was pending on a task which
     * completed without it.
     */
    @BindsRule({"D-3"})
    @Test
    @Transactional
    public void twoLanguagesMayNotShareAFileName() {
        PublicationIssue issue = anIssueInTwoLanguages();

        files.upload(issue, "da", "shared.pdf", PdfFixtures.bytesWithHeader("dansk"), user());

        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> files.upload(issue, "en", "shared.pdf",
                                PdfFixtures.bytesWithHeader("english"), user()));
        assertEquals("FILE_NAME_NOT_DISTINCT", e.code());

        // A distinct name is fine, which is what makes the refusal about the
        // collision rather than about uploading twice.
        assertNotNull(files.upload(issue, "en", "distinct.pdf",
                PdfFixtures.bytesWithHeader("english"), user()));
    }

    /**
     * One file for every language stays one file, in whichever language the next upload is sent.
     *
     * A second document beside a released one would move one language's address and leave the other behind, so an
     * upload in a language without a file replaces the file the issue has, under the rules that file has.
     */
    @BindsRule({"D-6"})
    @Test
    @Transactional
    public void oneFileForEveryLanguageIsReplacedInWhicheverLanguageItIsUploaded() {
        PublicationIssue issue = anIssueInTwoLanguages();
        PublicationSeries s = issue.getSeries();
        s.setContentMode(ContentMode.UPLOADED_FILE);
        s.setLanguageSpecific(false);
        s.setReportId(null);
        s.setTimeRelation(null);
        s.setAliveAtCutoff(null);

        files.upload(issue, "en", "draft.pdf", PdfFixtures.bytesWithHeader("draft"), user());
        files.clear(issue, "da", user());
        assertTrue(issue.getDescs().stream().allMatch(d -> d.getFilePath() == null), "the one file is cleared");
        files.upload(issue, "en", "tables.pdf", PdfFixtures.bytesWithHeader("original"), user());
        issue.setIntervalFrom(null);
        issue.setIntervalFromSource(null);
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        String address = "/rest/repo/file/" + published.getRepoPath() + "/tables.pdf";
        IssueFileService.FileNameImmutableException refused = assertThrows(
                IssueFileService.FileNameImmutableException.class,
                () -> files.upload(published, "da", "other.pdf", PdfFixtures.bytesWithHeader("x"), user()));
        assertEquals("tables.pdf", refused.requiredFileName());

        PublicationIssueDesc replaced = files.upload(published, "da", "tables.pdf",
                PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals("en", replaced.getLang(), "the language that holds the file");
        assertNotNull(replaced.getReplacedAt());
        for (PublicationIssueDesc desc : published.getDescs()) {
            assertEquals(address, IssuePublicationMapping.linkOf(desc), "the address in " + desc.getLang());
        }
        assertEquals("en", newestDetail(published, AuditAction.FILE_REPLACED_MANUALLY).get("lang"));
    }

    /** Re-uploading the SAME language keeps its own name; D-3 is across languages. */
    @BindsRule({"D-3"})
    @Test
    @Transactional
    public void alanguageMayReuseItsOwnFileName() {
        PublicationIssue issue = anIssueInTwoLanguages();

        files.upload(issue, "da", "same.pdf", PdfFixtures.bytesWithHeader("first"), user());
        assertNotNull(files.upload(issue, "da", "same.pdf",
                PdfFixtures.bytesWithHeader("replacement"), user()),
                "replacing a language's own file is a replacement, not a collision");
    }

    /**
     * A REFUSED upload writes no bytes at all.
     *
     * The sharp half of D-3, and it is about ordering rather than about the rule.
     * The write used to run before the checks, so a collision overwrote the other
     * language's document and then answered with an error -- the caller was told
     * no and the file was gone. A transaction cannot undo that: the rollback
     * reverts the row and leaves the bytes.
     */
    @BindsRule({"D-3"})
    @Test
    @Transactional
    public void arefusedUploadLeavesTheOtherLanguagesBytesUntouched() throws Exception {
        PublicationIssue issue = anIssueInTwoLanguages();

        files.upload(issue, "da", "shared.pdf", PdfFixtures.bytesWithHeader("dansk"), user());
        em.flush();

        String written = issue.getRepoPath() + "/shared.pdf";
        assertEquals(PdfFixtures.withHeader("dansk"), RepoRows.readText(store, written));

        assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                () -> files.upload(issue, "en", "shared.pdf",
                        PdfFixtures.bytesWithHeader("english"), user()));

        assertEquals(PdfFixtures.withHeader("dansk"), RepoRows.readText(store, written),
                "the refused upload had already overwritten the Danish document. The guard has to "
                        + "run before the write, because nothing rolls a file back.");
    }

    /**
     * A published issue's correction goes to the SAME path, under the same name.
     *
     * The address is the citation. A stored citation is a URL into this file, and
     * an imported issue keeps the legacy layout -- revision segment and all -- so
     * a path re-derived from the repo root would write beside the cited document
     * rather than over it, leaving the download link and the citations pointing at
     * different bytes.
     */
    @Test
    @Transactional
    public void apublishedIssuesReplacementKeepsItsPath() throws Exception {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                        new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        PublicationIssueDesc da = published.getDescs().stream()
                .filter(d -> "da".equals(d.getLang())).findFirst().orElseThrow();
        String pathBefore = da.getFilePath();
        String nameBefore = da.getFileName();

        files.upload(published, "da", "first.pdf",
                PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals(pathBefore, da.getFilePath(), "the published address moved");
        assertEquals(nameBefore, da.getFileName(), "the published file name moved");
        assertEquals(PdfFixtures.withHeader("corrected"),
                RepoRows.readText(store, da.getFilePath()),
                "the correction was written somewhere other than the cited path");
    }

    /**
     * And a differently named replacement is refused rather than accepted quietly.
     *
     * Accepting it would leave the old bytes at the cited URL and the new ones at
     * an address nothing points at -- the worst of the three outcomes, because
     * both the upload and the download appear to work.
     */
    @Test
    @Transactional
    public void apublishedIssueRefusesAReplacementUnderANewName() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                        new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        IssueLifecycleService.TransitionRefusedException e =
                assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                        () -> files.upload(published, "da", "renamed.pdf",
                                PdfFixtures.bytesWithHeader("corrected"), user()));
        assertEquals("FILE_NAME_IMMUTABLE", e.code());
    }

    /**
     * The correction is audited as a REPLACEMENT, carrying the archive path.
     *
     * "FILE_UPLOADED" against a published issue tells a reader nothing about
     * whether a document appeared or a cited one was overwritten, and the archive
     * path on the entry is the only route back to what the public was reading
     * before.
     */
    @Test
    @Transactional
    public void replacingAPublishedFileIsAuditedAsAReplacement() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                        new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        files.upload(published, "da", "first.pdf",
                PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        // The trail comes back newest first, so the entry the upload just wrote is
        // the FIRST match rather than the last.
        IssueAuditEntry replacement = audit.forIssue(published).stream()
                .filter(a -> AuditAction.FILE_REPLACED_MANUALLY == a.getAction())
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "the replacement was not audited as one; the trail shows an upload, which "
                                + "reads as a document appearing rather than a cited one being "
                                + "overwritten"));
        assertNotNull(replacement.getArchivePath(),
                "the entry carries no archive path, so nothing can reach the superseded bytes");
        assertEquals("FILE_REPLACED_MANUALLY", replacement.toVo().getAction(),
                "the trail has to name the replacement as one on the wire too, not just in memory");
    }

    // ============================================== what a file event records

    /** The newest entry of the action on the issue, with its detail as a map. */
    private Map<String, Object> newestDetail(PublicationIssue issue, AuditAction action) {
        IssueAuditEntry entry = audit.forIssue(issue).stream()
                .filter(a -> action == a.getAction())
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + action + " entry on the issue"));
        assertTrue(entry.getDetail() instanceof Map, "the " + action + " entry carries no detail map");
        @SuppressWarnings("unchecked")
        Map<String, Object> detail = (Map<String, Object>) entry.getDetail();
        return detail;
    }

    private static String sha256(byte[] bytes) throws Exception {
        return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    /**
     * An upload records the data model's detail: the language, the file name, the size and a hash of the bytes. It
     * used to be written in the curation shape, with the language stored under messageUid.
     */
    @Test
    @Transactional
    public void aFileUploadRecordsItsLanguageFileNameSizeAndHash() throws Exception {
        PublicationIssue issue = anIssue();
        byte[] bytes = PdfFixtures.bytesWithHeader("the first document");
        files.upload(issue, "da", "first.pdf", bytes, user());
        em.flush();

        Map<String, Object> detail = newestDetail(issue, AuditAction.FILE_UPLOADED);
        assertFalse(detail.containsKey("messageUid"), "the language is stored as a message id: " + detail);
        assertEquals("da", detail.get("lang"), "the language: " + detail);
        assertEquals("first.pdf", detail.get("fileName"), "the file name: " + detail);
        assertEquals((long) bytes.length, ((Number) detail.get("size")).longValue(), "the size: " + detail);
        assertEquals(sha256(bytes), detail.get("hash"), "the hash of the bytes: " + detail);
        assertFalse(detail.containsKey("replacedSource"), "a first upload replaced nothing: " + detail);
    }

    /** A replacement of a released document also records the source of the file it replaced. */
    @Test
    @Transactional
    public void aReplacementRecordsTheSourceItReplaced() throws Exception {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                        new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        byte[] corrected = PdfFixtures.bytesWithHeader("the corrected document");
        files.upload(published, "da", "first.pdf", corrected, user());
        em.flush();

        Map<String, Object> detail = newestDetail(published, AuditAction.FILE_REPLACED_MANUALLY);
        assertFalse(detail.containsKey("messageUid"), "the language is stored as a message id: " + detail);
        assertEquals("da", detail.get("lang"), "the language: " + detail);
        assertEquals("first.pdf", detail.get("fileName"), "the file name: " + detail);
        assertEquals((long) corrected.length, ((Number) detail.get("size")).longValue(), "the size: " + detail);
        assertEquals(sha256(corrected), detail.get("hash"), "the hash of the new bytes: " + detail);
        assertEquals("UPLOADED", detail.get("replacedSource"), "the source of the replaced file: " + detail);
    }

    /** A clear records the language and the name of the file it cleared, read before the clear removes it. */
    @Test
    @Transactional
    public void aClearRecordsTheFileItCleared() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();
        files.clear(issue, "da", user());
        em.flush();

        Map<String, Object> detail = newestDetail(issue, AuditAction.FILE_CLEARED);
        assertFalse(detail.containsKey("messageUid"), "the language is stored as a message id: " + detail);
        assertEquals("da", detail.get("lang"), "the language: " + detail);
        assertEquals("first.pdf", detail.get("fileName"), "the cleared file's name: " + detail);
        assertFalse(detail.containsKey("size"), "a clear has no bytes to measure: " + detail);
        assertFalse(detail.containsKey("hash"), "a clear has no bytes to hash: " + detail);
    }

    /** A link set or cleared records the language and the link, not the language as a message id. */
    @Test
    @Transactional
    public void aLinkEventRecordsItsLanguageAndLink() {
        PublicationIssue issue = anIssue();
        files.setLink(issue, "da", "https://example.test/a.pdf", user());
        em.flush();
        Map<String, Object> set = newestDetail(issue, AuditAction.LINK_SET);
        assertFalse(set.containsKey("messageUid"), "the language is stored as a message id: " + set);
        assertEquals("da", set.get("lang"), "the language: " + set);
        assertEquals("https://example.test/a.pdf", set.get("link"), "the link: " + set);

        files.setLink(issue, "da", null, user());
        em.flush();
        Map<String, Object> cleared = newestDetail(issue, AuditAction.LINK_CLEARED);
        assertFalse(cleared.containsKey("messageUid"), "the language is stored as a message id: " + cleared);
        assertEquals("da", cleared.get("lang"), "the language: " + cleared);
        assertEquals("https://example.test/a.pdf", cleared.get("link"), "the link that went: " + cleared);
    }

    // ================================================ a document is a PDF

    /** What is uploaded is a PDF by its first bytes, whatever it is called; anything else is refused and not stored */
    @Test
    @Transactional
    public void anUploadThatIsNoPdfIsRefusedAndChangesNothing() throws Exception {
        PublicationIssue issue = anIssue();
        for (String content : List.of("", "PK\u0003\u0004 a Word document", "<html>an error page</html>")) {
            var refusal = assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                    () -> files.upload(issue, "da", "first.pdf", content.getBytes(StandardCharsets.UTF_8), user()));
            assertEquals("FILE_NOT_PDF", refusal.code());
        }
        assertNull(issue.getDescs().get(0).getFilePath());
        assertFalse(store.hasAny(issue.getRepoPath()), "nothing was stored");

        byte[] original = PdfFixtures.pdf("Original", 1);
        files.upload(issue, "da", "first.pdf", original, user());
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();

        var refusal = assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                () -> files.upload(issue, "da", "first.pdf", "corrected".getBytes(StandardCharsets.UTF_8), user()));
        assertEquals("FILE_NOT_PDF", refusal.code());
        assertArrayEquals(original, store.readAll(store.stat(issue.getRepoPath() + "/first.pdf").orElseThrow()),
                "the published document is untouched");
    }

    // ============================================ the last document given is the one served

    /** A file uploaded after a link replaces the link, and a link saved after a file is served instead of the file */
    @Test
    @Transactional
    public void theLastDocumentGivenIsTheOneServed() {
        PublicationIssue issue = anIssue();
        PublicationIssueDesc da = issue.getDescs().get(0);
        String address = "/rest/repo/file/" + issue.getRepoPath() + "/first.pdf";

        files.setLink(issue, "da", "https://example.test/a.pdf", user());
        files.upload(issue, "da", "first.pdf", PdfFixtures.pdf("Uploaded", 1), user());
        em.flush();
        assertEquals(address, IssuePublicationMapping.linkOf(da), "the file came last");
        assertNull(da.getLink());
        assertEquals("https://example.test/a.pdf", newestDetail(issue, AuditAction.LINK_CLEARED).get("link"),
                "the history says which link the file replaced");

        files.setLink(issue, "da", "https://example.test/b.pdf", user());
        em.flush();
        assertEquals("https://example.test/b.pdf", IssuePublicationMapping.linkOf(da), "the link came last");
    }

    /** One file for every language replaces the links of all of them, or some would go on answering with a link */
    @Test
    @Transactional
    public void oneFileForEveryLanguageReplacesEveryLanguagesLink() {
        PublicationIssue issue = anIssueInTwoLanguages();
        PublicationSeries s = issue.getSeries();
        s.setContentMode(ContentMode.UPLOADED_FILE);
        s.setLanguageSpecific(false);
        s.setReportId(null);
        s.setTimeRelation(null);
        s.setAliveAtCutoff(null);
        files.setLink(issue, "da", "https://example.test/da.pdf", user());
        files.setLink(issue, "en", "https://example.test/en.pdf", user());

        files.upload(issue, "en", "tables.pdf", PdfFixtures.pdf("Tables", 1), user());
        em.flush();

        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertEquals("/rest/repo/file/" + issue.getRepoPath() + "/tables.pdf",
                    IssuePublicationMapping.linkOf(desc), "the document in " + desc.getLang());
        }
    }

    /** A carried-over issue holds its own file's address as its link: replacing the file in place leaves it alone */
    @Test
    @Transactional
    public void aLinkToTheVeryFileBeingReplacedStays() {
        PublicationIssue issue = anIssue();
        files.upload(issue, "da", "first.pdf", PdfFixtures.pdf("Original", 1), user());
        String own = "/rest/repo/file/" + issue.getRepoPath() + "/first.pdf";
        files.setLink(issue, "da", own, user());
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();

        files.upload(issue, "da", "first.pdf", PdfFixtures.pdf("Corrected", 1), user());
        em.flush();

        assertEquals(own, issue.getDescs().get(0).getLink());
        assertFalse(audit.forIssue(issue).stream().anyMatch(a -> a.getAction() == AuditAction.LINK_CLEARED));
    }

    // ============================================== a file that several languages share

    private static final String OWN = "/rest/repo/file/";

    /** A Danish and English issue whose series has this type and this setting. */
    private PublicationIssue anIssueOf(ContentMode mode, boolean languageSpecific) {
        PublicationIssue issue = anIssueInTwoLanguages();
        configure(issue.getSeries(), mode, languageSpecific);
        return issue;
    }

    private void configure(PublicationSeries s, ContentMode mode, boolean languageSpecific) {
        s.setContentMode(mode);
        s.setLanguageSpecific(languageSpecific);
        em.flush();
    }

    /** The shape the previous system's publications have: every language names the one file, and links to it. */
    private String carryOver(PublicationIssue issue, IssueStatus status) {
        String path = issue.getRepoPath() + "/3/tables.pdf";
        store.write(path, PdfFixtures.bytesWithHeader("original"), java.time.Instant.now());
        for (PublicationIssueDesc desc : issue.getDescs()) {
            carry(desc, path);
        }
        issue.setStatus(status);
        em.flush();
        return path;
    }

    private static void carry(PublicationIssueDesc desc, String path) {
        desc.setFileName("tables.pdf");
        desc.setFilePath(path);
        desc.setLink(OWN + path);
    }

    private String refusedUpload(PublicationIssue issue, String lang, String fileName) {
        return assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                () -> files.upload(issue, lang, fileName, PdfFixtures.bytesWithHeader("x"), user())).code();
    }

    private long entries(PublicationIssue issue, AuditAction action) {
        return audit.forIssue(issue).stream().filter(a -> a.getAction() == action).count();
    }

    private void release(PublicationIssue issue) {
        if (issue.getSeries().getContentMode() == ContentMode.UPLOADED_FILE) {
            issue.getSeries().setTimeRelation(null);
            issue.getSeries().setAliveAtCutoff(null);
            issue.setIntervalFrom(null);
            issue.setIntervalFromSource(null);
        }
        em.flush();
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, new Date(1_700_000_000_000L)));
        em.flush();
    }

    /** An issue released with one uploaded file for every language, uploaded in Danish. */
    private PublicationIssue releasedWithOneFile() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, false);
        files.upload(issue, "da", "tables.pdf", PdfFixtures.bytesWithHeader("original"), user());
        release(issue);
        return issue;
    }

    /** One file for every language, uploaded to an issue released with links, is the document of each from then on */
    @Test
    @Transactional
    public void oneFileUploadedAfterTheReleaseIsFixedForEveryLanguage() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, false);
        files.setLink(issue, "da", "https://example.test/da.pdf", user());
        files.setLink(issue, "en", "https://example.test/en.pdf", user());
        release(issue);

        files.upload(issue, "en", "tables.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();

        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertNull(desc.getLink());
            assertEquals("tables.pdf", desc.getFileName());
            assertEquals(issue.getRepoPath() + "/tables.pdf", desc.getFilePath());
            assertTrue(desc.isFileSourceSticky());
        }
        assertEquals(FileSource.UPLOADED, issue.getDesc("en").getFileSource());
        assertNull(issue.getDesc("da").getFileSource(), "the file was uploaded in the other language");
    }

    /** A released file of every language stays one file, also when the series has a file per language from now on */
    @Test
    @Transactional
    public void aReleasedFileOfEveryLanguageIsReplacedForAllAfterTheSettingChanged() {
        PublicationIssue issue = releasedWithOneFile();
        configure(issue.getSeries(), ContentMode.UPLOADED_FILE, true);

        assertEquals("FILE_NAME_IMMUTABLE", refusedUpload(issue, "en", "other.pdf"));
        PublicationIssueDesc lead = files.upload(issue, "en", "tables.pdf",
                PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals("da", lead.getLang(), "the language the file is filed under");
        String path = issue.getRepoPath() + "/tables.pdf";
        assertEquals(PdfFixtures.withHeader("corrected"), RepoRows.readText(store, path));
        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertEquals(OWN + path, IssuePublicationMapping.linkOf(desc), "the address in " + desc.getLang());
        }
        assertEquals(1, entries(issue, AuditAction.FILE_REPLACED_MANUALLY));
    }

    /** A withdrawn publication's one file moves to its new name in every language */
    @Test
    @Transactional
    public void aWithdrawnFileOfEveryLanguageMovesForAll() {
        PublicationIssue issue = releasedWithOneFile();
        lifecycle.retire(issue, user(), "a new name is wanted");

        files.upload(issue, "en", "new.pdf", PdfFixtures.bytesWithHeader("new"), user());
        em.flush();

        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertEquals("new.pdf", desc.getFileName());
            assertEquals(issue.getRepoPath() + "/new.pdf", desc.getFilePath());
        }
        assertEquals(PdfFixtures.withHeader("original"),
                RepoRows.readText(store, issue.getRepoPath() + "/tables.pdf"), "the cited file stays");
    }

    /** A carried-over file of every language is replaced once, at its own address, under its own name alone */
    @Test
    @Transactional
    public void aCarriedOverFileOfEveryLanguageIsReplacedOnce() {
        for (ContentMode mode : List.of(ContentMode.UPLOADED_FILE, ContentMode.GENERATED_FROM_QUERY)) {
            PublicationIssue issue = anIssueOf(mode, false);
            String path = carryOver(issue, IssueStatus.PUBLISHED);

            assertEquals("FILE_NAME_IMMUTABLE", refusedUpload(issue, "en", "other.pdf"));
            files.upload(issue, "en", "tables.pdf", PdfFixtures.bytesWithHeader("corrected"), user());
            em.flush();

            assertEquals(PdfFixtures.withHeader("corrected"), RepoRows.readText(store, path));
            assertEquals(1, store.listTree(IssueArchiveService.archiveFolderFor(issue.getPublicId())).size(),
                    "one file was replaced");
            assertEquals(1, entries(issue, AuditAction.FILE_REPLACED_MANUALLY));
            assertEquals(0, entries(issue, AuditAction.LINK_CLEARED));
            for (PublicationIssueDesc desc : issue.getDescs()) {
                assertEquals(path, desc.getFilePath());
                assertEquals(OWN + path, desc.getLink(), "the link to its own file stays");
                assertTrue(desc.isFileSourceSticky());
            }

            // A link to another address, in the other language: replaced where the one file is every language's
            files.setLink(issue, "da", "https://example.test/da.pdf", user());
            files.upload(issue, "en", "tables.pdf", PdfFixtures.bytesWithHeader("again"), user());
            em.flush();
            assertEquals(mode == ContentMode.UPLOADED_FILE ? null : "https://example.test/da.pdf",
                    issue.getDesc("da").getLink(), "with the type " + mode);
        }
    }

    /** Under a new name the carried-over file moves for every language, and the links to the old one go */
    @Test
    @Transactional
    public void aCarriedOverFileMovesForEveryLanguage() {
        for (ContentMode mode : List.of(ContentMode.UPLOADED_FILE, ContentMode.GENERATED_FROM_QUERY)) {
            for (IssueStatus status : List.of(IssueStatus.OPEN, IssueStatus.RETIRED)) {
                PublicationIssue issue = anIssueOf(mode, false);
                carryOver(issue, status);

                files.upload(issue, "en", "new.pdf", PdfFixtures.bytesWithHeader("new"), user());
                em.flush();

                String path = issue.getRepoPath() + "/new.pdf";
                for (PublicationIssueDesc desc : issue.getDescs()) {
                    assertEquals("new.pdf", desc.getFileName(), mode + " " + status + " " + desc.getLang());
                    assertEquals(path, desc.getFilePath());
                    assertEquals(OWN + path, IssuePublicationMapping.linkOf(desc));
                }
                assertEquals(2, entries(issue, AuditAction.LINK_CLEARED));
            }
        }
    }

    /** A released file that languages share is one file, also in a publication with a file per language */
    @Test
    @Transactional
    public void aSharedReleasedFileIsReplacedForTheLanguagesThatShareIt() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
        String path = carryOver(issue, IssueStatus.PUBLISHED);

        files.upload(issue, "en", "tables.pdf", PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals(PdfFixtures.withHeader("corrected"), RepoRows.readText(store, path));
        assertEquals(1, store.listTree(IssueArchiveService.archiveFolderFor(issue.getPublicId())).size());
        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertEquals(OWN + path, IssuePublicationMapping.linkOf(desc));
        }
    }

    /** A link given to one language after the release is that language's document, and another's file leaves it alone */
    @Test
    @Transactional
    public void aReplacementForOneLanguageLeavesTheLinkOfAnother() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
        String path = carryOver(issue, IssueStatus.PUBLISHED);
        files.setLink(issue, "en", "https://example.test/en.pdf", user());

        files.upload(issue, "da", "tables.pdf", PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals("https://example.test/en.pdf", IssuePublicationMapping.linkOf(issue.getDesc("en")));
        assertEquals(PdfFixtures.withHeader("corrected"), RepoRows.readText(store, path));
    }

    /** A language that gets a file of its own takes a name no other language has, whichever of them it is */
    @Test
    @Transactional
    public void aSharedNameIsNotTakenWhenALanguageGetsItsOwnFile() {
        for (IssueStatus status : List.of(IssueStatus.OPEN, IssueStatus.RETIRED)) {
            PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
            String path = carryOver(issue, status);

            assertEquals("FILE_NAME_NOT_DISTINCT", refusedUpload(issue, "en", "tables.pdf"));
            assertEquals("FILE_NAME_NOT_DISTINCT", refusedUpload(issue, "da", "tables.pdf"));
            assertEquals(PdfFixtures.withHeader("original"), RepoRows.readText(store, path));

            files.upload(issue, "en", "english.pdf", PdfFixtures.bytesWithHeader("english"), user());
            em.flush();
            assertEquals(issue.getRepoPath() + "/english.pdf", issue.getDesc("en").getFilePath());
            assertEquals(path, issue.getDesc("da").getFilePath());
            assertEquals(OWN + path, issue.getDesc("da").getLink(), "the other language is left alone");
        }
    }

    /** The language that stays keeps the shared file, which is then filed under it */
    @Test
    @Transactional
    public void aLanguageKeepsTheSharedFileWhenTheOtherLeavesIt() {
        PublicationIssue issue = releasedWithOneFile();
        lifecycle.retire(issue, user(), "a file for each language is wanted");
        configure(issue.getSeries(), ContentMode.UPLOADED_FILE, true);

        files.upload(issue, "da", "dansk.pdf", PdfFixtures.bytesWithHeader("dansk"), user());
        em.flush();

        PublicationIssueDesc english = issue.getDesc("en");
        assertEquals("tables.pdf", english.getFileName());
        assertEquals(issue.getRepoPath() + "/tables.pdf", english.getFilePath());
        assertTrue(english.isFileSourceSticky());
        assertEquals(FileSource.UPLOADED, english.getFileSource());
        assertEquals(issue.getRepoPath() + "/dansk.pdf", issue.getDesc("da").getFilePath());
    }

    /** Two released files of one name, in two folders, are each replaced where they are */
    @Test
    @Transactional
    public void twoFilesOfOneNameInTwoFoldersAreEachReplaced() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
        String danish = carryOver(issue, IssueStatus.PUBLISHED);
        String english = issue.getRepoPath() + "/4/tables.pdf";
        store.write(english, PdfFixtures.bytesWithHeader("english"), java.time.Instant.now());
        carry(issue.getDesc("en"), english);
        em.flush();

        assertEquals("FILE_NAME_IMMUTABLE", refusedUpload(issue, "en", "other.pdf"));
        files.upload(issue, "en", "tables.pdf", PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals(PdfFixtures.withHeader("corrected"), RepoRows.readText(store, english));
        assertEquals(PdfFixtures.withHeader("original"), RepoRows.readText(store, danish));
    }

    /** Files at different addresses are never one file, whatever the setting says */
    @Test
    @Transactional
    public void twoReleasedFilesUnderOneFileForAllAreReplacedEachAlone() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
        files.upload(issue, "da", "dansk.pdf", PdfFixtures.bytesWithHeader("dansk"), user());
        files.upload(issue, "en", "english.pdf", PdfFixtures.bytesWithHeader("english"), user());
        release(issue);
        configure(issue.getSeries(), ContentMode.UPLOADED_FILE, false);

        PublicationIssueDesc replaced = files.upload(issue, "en", "english.pdf",
                PdfFixtures.bytesWithHeader("corrected"), user());
        em.flush();

        assertEquals("en", replaced.getLang());
        assertEquals(PdfFixtures.withHeader("corrected"),
                RepoRows.readText(store, issue.getRepoPath() + "/english.pdf"));
        assertEquals(PdfFixtures.withHeader("dansk"), RepoRows.readText(store, issue.getRepoPath() + "/dansk.pdf"));
        assertEquals(issue.getRepoPath() + "/dansk.pdf", issue.getDesc("da").getFilePath());
    }

    /** The one file of a carried-over draft is cleared in every language, with the links to it */
    @Test
    @Transactional
    public void clearingACarriedOverFileClearsItInEveryLanguage() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, false);
        carryOver(issue, IssueStatus.OPEN);

        files.clear(issue, "en", user());
        em.flush();

        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertNull(desc.getFilePath());
            assertNull(desc.getFileName());
            assertNull(IssuePublicationMapping.linkOf(desc), "the address in " + desc.getLang());
        }
        assertEquals(1, entries(issue, AuditAction.FILE_CLEARED));
        assertEquals(2, entries(issue, AuditAction.LINK_CLEARED));
    }

    /** With a file per language, a clear takes the file from its own language alone */
    @Test
    @Transactional
    public void clearingOneLanguageLeavesTheSharedFileWithTheOther() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
        String path = carryOver(issue, IssueStatus.OPEN);

        files.clear(issue, "da", user());
        em.flush();

        assertNull(IssuePublicationMapping.linkOf(issue.getDesc("da")));
        assertEquals(path, issue.getDesc("en").getFilePath());
        assertEquals(OWN + path, issue.getDesc("en").getLink());
    }

    /** A new file does not take the address of one another language still has, also where the names differ */
    @Test
    @Transactional
    public void aNewFileIsNotWrittenOverOneAnotherLanguageHas() {
        PublicationIssue issue = anIssueOf(ContentMode.UPLOADED_FILE, true);
        files.upload(issue, "da", "tables.pdf", PdfFixtures.bytesWithHeader("dansk"), user());
        issue.getDesc("da").setFileName("renamed.pdf");
        em.flush();

        assertEquals("FILE_NAME_NOT_DISTINCT", refusedUpload(issue, "en", "tables.pdf"));
        assertEquals(PdfFixtures.withHeader("dansk"), RepoRows.readText(store, issue.getRepoPath() + "/tables.pdf"));
    }

    /** A link is to the issue's own file only at this installation's address */
    @Test
    @Transactional
    public void aLinkToTheSamePathOnAnotherHostIsReplacedByTheFile() {
        PublicationIssue issue = anIssue();
        String elsewhere = "https://example.test" + OWN + issue.getRepoPath() + "/first.pdf";
        files.setLink(issue, "da", elsewhere, user());

        files.upload(issue, "da", "first.pdf", PdfFixtures.bytesWithHeader("original"), user());
        em.flush();

        assertEquals(OWN + issue.getRepoPath() + "/first.pdf", IssuePublicationMapping.linkOf(issue.getDesc("da")));
        assertEquals(elsewhere, newestDetail(issue, AuditAction.LINK_CLEARED).get("link"));
    }

    /** An amendment of an issue released with one uploaded file generates nothing beside it, whatever the type is now */
    @Test
    @Transactional
    public void anAmendLeavesTheOneFileOfEveryLanguageAlone() {
        PublicationIssue issue = releasedWithOneFile();
        namePerLanguage(issue.getSeries());
        configure(issue.getSeries(), ContentMode.GENERATED_FROM_QUERY, false);

        IssuePublishService.AmendResult amended = publishService.amend(issue.getId(),
                new IssuePublishService.AmendRequest(IssuePublishService.PublishRequest.ALL_WARNINGS, user(),
                        "a correction"));
        em.flush();

        assertTrue(amended.archivePaths().isEmpty(), "nothing was replaced: " + amended.archivePaths());
        String path = issue.getRepoPath() + "/tables.pdf";
        assertEquals(PdfFixtures.withHeader("original"), RepoRows.readText(store, path));
        for (PublicationIssueDesc desc : issue.getDescs()) {
            assertEquals(OWN + path, IssuePublicationMapping.linkOf(desc), "the document in " + desc.getLang());
        }
    }

    // ============================================== the languages of one release

    /**
     * Two languages, drawn side by side, and each one's bytes reach its own file.
     *
     * The languages of a document are not drawn one after the other: the requests
     * are built on the publishing thread, the documents are drawn at the same
     * time, and the bytes come back in a list the release then writes from.
     * Everything about that is invisible from the outside EXCEPT the one thing
     * that could go wrong -- a list that slipped out of step with the languages
     * would serve the Danish document to an English reader with nothing anywhere
     * recording that it happened.
     *
     * So the stub is asked for bytes that name their own language, and each
     * language's official file has to hold its own.
     */
    @Test
    @Transactional
    public void bothLanguagesOfOneReleaseGetTheirOwnDocument() throws Exception {
        PublicationIssue issue = anIssueInTwoLanguages();
        namePerLanguage(issue.getSeries());
        em.flush();

        StubIssueRenderService.rendersPerLanguage();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                        new Date(1_700_000_000_000L)));
        em.flush();

        PublicationIssue published = em.find(PublicationIssue.class, issue.getId());
        assertEquals(IssueStatus.PUBLISHED, published.getStatus());
        for (String lang : List.of("da", "en")) {
            PublicationIssueDesc desc = published.getDescs().stream()
                    .filter(d -> lang.equals(d.getLang())).findFirst().orElseThrow();
            assertEquals(FileSource.GENERATED, desc.getFileSource(),
                    "language " + lang + " was not generated");
            assertEquals("doc-" + lang + ".pdf", desc.getFileName(),
                    "language " + lang + " was written under another language's name");
            assertEquals(StubIssueRenderService.DEFAULT_BODY + ":" + lang,
                    RepoRows.readText(store, desc.getFilePath()),
                    "the file " + desc.getFileName() + " holds another language's document; the "
                            + "bytes the languages were drawn into came back out of step with them");
        }
    }

    /**
     * What each language's render is given: another thread, no transaction, and a
     * persistence context of its own.
     *
     * This is the whole safety argument of drawing the languages side by side,
     * and none of it can be read off the document. A worker that kept the
     * publish's TRANSACTION would be a second thread inside the session every
     * frozen member was read into. A worker that was handed the caller's
     * PERSISTENCE CONTEXT would land on that same session by the other route --
     * because without a transaction of its own that is the session the
     * persistence layer falls back to -- and two workers sharing one context
     * would be two threads in one session again. And a worker that cannot reach
     * a session at all cannot read a row: the report and the templates come out
     * of the database, and the first thing the render does is ask for them.
     *
     * So all three are asserted, from inside the render, where they are true.
     *
     * PORT: the identity compared was the CDI request context
     * ({@code Arc.container().requestContext().getStateIfActive()}), which Spring has no analogue
     * of. What the assertion was ever about is WHICH SESSION the render reads in, so the identity
     * on both sides is now the session itself -- {@code em.getDelegate()}, which resolves to the
     * session bound to the calling thread inside the release transaction and to a session of the
     * worker's own otherwise. StubIssueRenderService records the same thing on the render thread.
     */
    @Test
    @Transactional
    public void eachLanguageIsDrawnOnItsOwnThreadWithItsOwnPersistenceContext() {
        PublicationIssue issue = anIssueInTwoLanguages();
        namePerLanguage(issue.getSeries());
        em.flush();

        String caller = Thread.currentThread().getName();
        Object callersContext = em.getDelegate();

        StubIssueRenderService.readsTheDatabase();
        publishService.publish(issue.getId(),
                new IssuePublishService.PublishRequest(
                        IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                        new Date(1_700_000_000_000L)));
        em.flush();

        List<StubIssueRenderService.RenderThread> threads = StubIssueRenderService.threads();
        assertEquals(2, threads.size(), "both languages should have been rendered");
        for (StubIssueRenderService.RenderThread t : threads) {
            assertFalse(caller.equals(t.thread()),
                    "language " + t.lang() + " was drawn on the publishing thread, so the languages "
                            + "are still rendered one after the other");
            assertFalse(t.inTransaction(),
                    "language " + t.lang() + " was drawn inside the publish transaction; its reads "
                            + "would share the session the frozen members were read into");
            assertNotNull(t.requestContext(),
                    "language " + t.lang() + " was drawn with no session of its own, so the render "
                            + "cannot read the report row or the template rows at all");
            assertNotSame(callersContext, t.requestContext(),
                    "language " + t.lang() + " read in the publishing thread's own session -- the "
                            + "one every frozen member was read into");
            assertNull(t.databaseFailure(),
                    "language " + t.lang() + " could not read a row on the thread it was given: "
                            + t.databaseFailure());
        }
        assertNotEquals(threads.get(0).thread(), threads.get(1).thread(),
                "both languages were drawn on one thread, so nothing overlapped");
        assertNotSame(threads.get(0).requestContext(), threads.get(1).requestContext(),
                "the two languages recorded one session between them, so they shared it");
    }

    /**
     * One language that cannot be drawn fails the whole release, and writes nothing.
     *
     * A release is one transaction, but a written file is not part of it: the
     * rollback takes the rows back and leaves the bytes. So the point at which a
     * failing language must stop the release is BEFORE any language's document
     * reaches the repository -- otherwise a release that ended in an exception
     * still leaves a Danish PDF sitting under the issue's public path, and the
     * next attempt writes its second generation over a first nobody knows about.
     */
    @Test
    @Transactional
    public void arenderFailureInOneLanguageFailsTheReleaseAndLeavesNoFileBehind() throws Exception {
        PublicationIssue issue = anIssueInTwoLanguages();
        namePerLanguage(issue.getSeries());
        em.flush();

        StubIssueRenderService.fails("en");
        assertThrows(IssueRenderService.RenderFailedException.class,
                () -> publishService.publish(issue.getId(),
                        new IssuePublishService.PublishRequest(
                                IssuePublishService.PublishRequest.ALL_WARNINGS, null,
                                new Date(1_700_000_000_000L))));

        assertEquals(IssueStatus.OPEN, issue.getStatus(),
                "a release that could not draw one of its languages flipped the status anyway");
        assertEquals(List.of(), store.listTree(issue.getRepoPath()).stream()
                        .map(org.niord.core.repo.RepoFileInfo::name).sorted().toList(),
                "the language that rendered left its document behind before the other one failed; "
                        + "every language is rendered before the first row is written");
    }

}
