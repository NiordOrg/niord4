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
import org.niord.core.batch.BatchData;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.TestIds;
import org.niord.core.publication.series.batch.BatchPublicationSeriesImportWriter;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.core.repo.RepoStore;
import org.niord.core.user.User;
import org.niord.test.ITTest;
import org.niord.test.PdfFixtures;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An issue's documents when its publication changes afterwards: the settings, the type and the languages.
 *
 * The changes are made as the import of series definitions makes them, through its writer: that is the save of a
 * series this module can make without an endpoint.
 */
public class IssueDocumentsITTest extends ITTest {

    private static final Date STAMP = new Date(1_700_000_000_000L);

    @Autowired
    IssueFileService files;

    @Autowired
    IssueLifecycleService lifecycle;

    @Autowired
    IssuePublishService publishService;

    @Autowired
    PublicationSeriesService seriesService;

    @Autowired
    IssueLanguages languages;

    @Autowired
    IssueEditService edits;

    @Autowired
    IssueAuditService audit;

    @Autowired
    RepoStore store;

    @Autowired
    AutowireCapableBeanFactory beans;

    @PersistenceContext
    EntityManager em;

    // ------------------------------------------------------------------ fixtures

    private User user() {
        User u = new User();
        u.setUsername(TestIds.user());
        em.persist(u);
        return u;
    }

    private PublicationSeries series(SeriesKind kind, boolean languageSpecific) {
        PublicationCategory c = new PublicationCategory();
        c.setCategoryId(TestIds.category());
        em.persist(c);

        PublicationSeries s = new PublicationSeries();
        s.setSeriesId(TestIds.series());
        s.setKind(kind);
        s.setStatus(SeriesStatus.ACTIVE);
        s.setContentMode(ContentMode.UPLOADED_FILE);
        s.setLanguageSpecific(languageSpecific);
        s.setCadence(SeriesCadence.NONE);
        s.setReleaseMode(ReleaseMode.MANUAL_GATE);
        s.setNextIssueCreation(NextIssueCreation.MANUAL);
        s.setMessagePublication(MessagePublication.NONE);
        s.setNumberingScheme(NumberingScheme.ISO_WEEK_YEAR);
        s.setCategory(c);
        s.setDomain(TestOwnerDomain.of(em));
        for (String lang : List.of("da", "en")) {
            s.getLanguages().add(lang);
            s.createDesc(lang).setName("Tables " + lang);
        }
        em.persist(s);
        em.flush();
        return s;
    }

    private PublicationIssue issueOf(PublicationSeries s) {
        PublicationIssue issue = lifecycle.create(s, null, IntervalBoundSource.MANUAL, user());
        em.flush();
        return issue;
    }

    private void upload(PublicationIssue issue, String lang, String name) {
        files.upload(issue, lang, name, PdfFixtures.bytesWithHeader(name), user());
        em.flush();
    }

    private void publish(PublicationIssue issue) {
        publishService.publish(issue.getId(), new IssuePublishService.PublishRequest(
                IssuePublishService.PublishRequest.ALL_WARNINGS, null, STAMP));
        em.flush();
    }

    private PublicationIssue reread(PublicationIssue issue) {
        em.flush();
        em.clear();
        return em.find(PublicationIssue.class, issue.getId());
    }

    /** Saves a change of the series as an import of its definition does: read, detached, changed and written. */
    private void imported(PublicationSeries series, User actor, Consumer<PublicationSeries> change) {
        em.flush();
        em.clear();
        PublicationSeries read = seriesService.findBySeriesIdForUpdate(series.getSeriesId());
        em.clear();
        change.accept(read);

        BatchPublicationSeriesImportWriter writer = new BatchPublicationSeriesImportWriter();
        beans.autowireBean(writer);
        BatchData job = new BatchData();
        job.setUser(actor);
        ReflectionTestUtils.setField(writer, "job", job);
        ReflectionTestUtils.setField(writer, "log", Logger.getLogger("import-test"));
        writer.writeItems(List.of(read));
        em.flush();
        em.clear();
    }

    private static void addLanguage(PublicationSeries s, String lang) {
        s.getLanguages().add(lang);
        s.createDesc(lang).setName("Tables " + lang);
    }

    private static void dropLanguage(PublicationSeries s, String lang) {
        s.getLanguages().remove(lang);
        s.getDescs().removeIf(d -> lang.equals(d.getLang()));
    }

    private static List<String> languagesOf(PublicationIssue issue) {
        return issue.getDescs().stream().map(PublicationIssueDesc::getLang).sorted().toList();
    }

    private static String address(PublicationIssue issue, String name) {
        return "/rest/repo/file/" + issue.getRepoPath() + "/" + name;
    }

    private static String served(PublicationIssue issue, String lang) {
        return IssuePublicationMapping.linkOf(issue.getDesc(lang));
    }

    private List<IssueAuditEntry> entries(PublicationIssue issue, AuditAction action) {
        return audit.forIssue(issue).stream().filter(a -> a.getAction() == action).toList();
    }

    // ------------------------------------------------------------ the settings and the type

    /** Whatever a series is changed to, an issue it has released keeps the document of each language */
    @Test
    @Transactional
    public void aSettingChangedAfterAReleaseLeavesTheReleasedDocuments() {
        for (IssueStatus status : List.of(IssueStatus.PUBLISHED, IssueStatus.RETIRED)) {
            PublicationSeries s = series(SeriesKind.UNSCHEDULED, false);
            PublicationIssue issue = issueOf(s);
            upload(issue, "da", "tables.pdf");
            publish(issue);
            if (status == IssueStatus.RETIRED) {
                lifecycle.retire(issue, user(), "withdrawn for the test");
            }

            imported(s, null, read -> read.setLanguageSpecific(true));
            assertServedByOneFile(reread(issue), "a file per language");
            for (ContentMode mode : ContentMode.values()) {
                imported(s, null, read -> read.setContentMode(mode));
                assertServedByOneFile(reread(issue), "the type " + mode);
            }
        }
    }

    private void assertServedByOneFile(PublicationIssue issue, String change) {
        for (String lang : List.of("da", "en")) {
            assertEquals(address(issue, "tables.pdf"), served(issue, lang), change + ", the document in " + lang);
        }
    }

    /** The other way, and with generated files: an issue released with two documents goes on having two */
    @Test
    @Transactional
    public void anIssueReleasedWithAFilePerLanguageKeepsBoth() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, true);
        PublicationIssue issue = issueOf(s);
        upload(issue, "da", "dansk.pdf");
        upload(issue, "en", "english.pdf");
        publish(issue);

        imported(s, null, read -> read.setLanguageSpecific(false));

        PublicationIssue after = reread(issue);
        assertEquals(address(issue, "dansk.pdf"), served(after, "da"));
        assertEquals(address(issue, "english.pdf"), served(after, "en"));
    }

    // ------------------------------------------------------------------- the languages

    /** The open issue follows the languages of its series; one that is released keeps the languages it went out in */
    @Test
    @Transactional
    public void anOpenIssueFollowsItsSeriesLanguages() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, true);
        PublicationIssue released = issueOf(s);
        upload(released, "da", "dansk.pdf");
        upload(released, "en", "english.pdf");
        publish(released);
        PublicationIssue open = issueOf(s);
        upload(open, "da", "ny.pdf");
        upload(open, "en", "new.pdf");
        files.setLink(open, "en", "https://example.test/en.pdf", user());
        User importer = user();

        imported(s, importer, read -> {
            addLanguage(read, "fr");
            dropLanguage(read, "en");
        });

        PublicationIssue after = reread(open);
        assertEquals(List.of("da", "fr"), languagesOf(after));
        assertEquals("Tables fr", after.getDesc("fr").getName());
        assertFalse(PublishChecklistService.hasItsDocuments(after), "the new language has no document yet");
        assertEquals(address(open, "ny.pdf"), served(after, "da"));
        IssueAuditEntry file = entries(after, AuditAction.FILE_CLEARED).getFirst();
        assertEquals("new.pdf", ((Map<?, ?>) file.getDetail()).get("fileName"));
        assertEquals(importer.getId(), file.getUser().getId(), "the import's user");
        IssueAuditEntry link = entries(after, AuditAction.LINK_CLEARED).getFirst();
        assertEquals("https://example.test/en.pdf", ((Map<?, ?>) link.getDetail()).get("link"));

        PublicationIssue kept = reread(released);
        assertEquals(List.of("da", "en"), languagesOf(kept));
        assertEquals(address(kept, "english.pdf"), served(kept, "en"));
        assertTrue(entries(kept, AuditAction.FILE_CLEARED).isEmpty());
    }

    /** A new language's row is named from the issue's numbers, and the names of the others are left as they are */
    @Test
    @Transactional
    public void onlyTheNewLanguageIsNamed() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, true);
        PublicationIssue open = issueOf(s);
        open.setIntervalTo(STAMP);
        open.setWeek(46);
        open.setYear(2023);
        open.getDesc("da").setName("A name from before");
        em.flush();

        imported(s, null, read -> {
            addLanguage(read, "fr");
            read.getDescs().getLast().setNameSuggestionPattern("Semaine ${week}/${year}");
        });

        PublicationIssue after = reread(open);
        assertEquals("Semaine 46/2023", after.getDesc("fr").getName());
        assertEquals("A name from before", after.getDesc("da").getName());
    }

    /** A release sent from a page that does not show the new language is refused, as any page that is behind */
    @Test
    @Transactional
    public void anAddedLanguageMovesTheIssuesVersion() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, true);
        PublicationIssue open = reread(issueOf(s));
        int before = open.getVersion();

        imported(s, null, read -> addLanguage(read, "fr"));

        PublicationIssue after = reread(open);
        assertTrue(after.getVersion() > before, "the issue's version did not move");
        assertEquals(StaleVersionGuard.STALE_VERSION, assertThrows(StaleVersionGuard.StaleVersionException.class,
                () -> StaleVersionGuard.check(after, before)).code());
    }

    /** The shared file of an open issue stays with the languages that are left, and nothing was cleared */
    @Test
    @Transactional
    public void aLanguageTakenAwayLeavesASharedFileWithTheOthers() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, false);
        PublicationIssue open = issueOf(s);
        upload(open, "da", "tables.pdf");

        imported(s, null, read -> dropLanguage(read, "da"));

        PublicationIssue after = reread(open);
        assertEquals(List.of("en"), languagesOf(after));
        PublicationIssueDesc english = after.getDesc("en");
        assertEquals(address(open, "tables.pdf"), IssuePublicationMapping.linkOf(english));
        assertEquals("tables.pdf", english.getFileName());
        assertEquals(FileSource.UPLOADED, english.getFileSource(), "the file is filed under the language that stays");
        assertTrue(english.isFileSourceSticky());
        assertTrue(entries(after, AuditAction.FILE_CLEARED).isEmpty(), "the file did not go");
    }

    /** Also when the same save gives each language a file of its own: whose document it was is read before it */
    @Test
    @Transactional
    public void aFileOutlivesItsLanguageAlsoWhenTheSettingChanges() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, false);
        PublicationIssue open = issueOf(s);
        upload(open, "da", "tables.pdf");

        imported(s, null, read -> {
            dropLanguage(read, "da");
            read.setLanguageSpecific(true);
        });

        assertEquals(address(open, "tables.pdf"), served(reread(open), "en"));
    }

    /** A one-off has one issue, and it follows the publication's languages in every status */
    @Test
    @Transactional
    public void aReleasedOneOffFollowsItsLanguages() {
        for (boolean carriedOver : new boolean[]{false, true}) {
            PublicationSeries s = series(SeriesKind.ONE_OFF, false);
            PublicationIssue issue = issueOf(s);
            upload(issue, "da", "tables.pdf");
            if (carriedOver) {
                issue.setStatus(IssueStatus.PUBLISHED); // released before a release named the file in each language
            } else {
                publish(issue);
            }

            imported(s, null, read -> {
                dropLanguage(read, "da");
                addLanguage(read, "fr");
            });

            PublicationIssue after = reread(issue);
            assertEquals(List.of("en", "fr"), languagesOf(after));
            for (PublicationIssueDesc desc : after.getDescs()) {
                assertEquals("tables.pdf", desc.getFileName(), desc.getLang());
                assertEquals(address(issue, "tables.pdf"), IssuePublicationMapping.linkOf(desc), desc.getLang());
                assertTrue(desc.isFileSourceSticky());
            }
            assertEquals(1, after.getDescs().stream().filter(d -> d.getFileSource() == FileSource.UPLOADED).count(),
                    "the file is filed under one language");
            assertTrue(entries(after, AuditAction.FILE_CLEARED).isEmpty());
        }
    }

    /** One released before a release named the file in each language keeps it, whatever an import changes it to */
    @Test
    @Transactional
    public void aCarriedOverOneOffKeepsItsOneFileInEveryLanguage() {
        for (boolean perLanguage : new boolean[]{true, false}) {
            PublicationSeries s = series(SeriesKind.ONE_OFF, false);
            PublicationIssue issue = issueOf(s);
            upload(issue, "da", "tables.pdf");
            issue.setStatus(IssueStatus.PUBLISHED);
            assertFalse(IssueDocuments.hasFile(issue.getDesc("en")), "the Danish row alone names the file");
            int version = reread(issue).getVersion();

            imported(s, null, read -> read.setSortOrder(41));
            assertEquals(version, reread(issue).getVersion(), "nothing is written while the setting stays");

            imported(s, null, read -> {
                if (perLanguage) {
                    read.setLanguageSpecific(true);
                } else {
                    read.setContentMode(ContentMode.EXTERNAL_LINK);
                }
            });
            PublicationIssue after = reread(issue);
            assertServedByOneFile(after, perLanguage ? "a file per language" : "links");
            assertTrue(after.getVersion() > version);
        }
    }

    /** Where it came from and who replaced it follow the file, whichever of two languages that leave together had them */
    @Test
    @Transactional
    public void theOriginOfASharedFileOutlivesTwoLanguagesLeavingAtOnce() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, false);
        imported(s, null, read -> addLanguage(read, "fr"));
        PublicationIssue open = issueOf(seriesService.findBySeriesId(s.getSeriesId()));
        upload(open, "en", "tables.pdf");
        upload(open, "en", "tables-2.pdf");
        PublicationIssueDesc uploaded = open.getDesc("en");
        PublicationIssueDesc danish = open.getDesc("da");
        danish.setFileName(uploaded.getFileName());
        danish.setFilePath(uploaded.getFilePath());
        danish.setFileSourceSticky(true);
        // The row the file is filed under is read before the one the third language answers with
        java.util.Collections.swap(open.getDescs(), open.getDescs().indexOf(uploaded), 0);
        s = em.find(PublicationSeries.class, open.getSeries().getId());

        IssueLanguages.Before before = languages.before(s);
        assertEquals("da", before.documentOf(open, "fr").heldBy());
        dropLanguage(s, "da");
        dropLanguage(s, "en");
        assertTrue(languages.follow(before, s, null));

        PublicationIssueDesc french = open.getDesc("fr");
        assertEquals(address(open, "tables-2.pdf"), IssuePublicationMapping.linkOf(french));
        assertEquals(FileSource.UPLOADED, french.getFileSource());
        assertTrue(french.getReplacedBy() != null && french.getReplacedAt() != null, "who replaced it, and when");
    }

    /** One file for every language outlives a change of the only language */
    @Test
    @Transactional
    public void theOneFileOutlivesAChangeOfTheOnlyLanguage() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, false);
        imported(s, null, read -> dropLanguage(read, "en"));
        PublicationIssue open = issueOf(seriesService.findBySeriesId(s.getSeriesId()));
        upload(open, "da", "tables.pdf");

        imported(s, null, read -> {
            addLanguage(read, "en");
            dropLanguage(read, "da");
        });

        assertEquals(address(open, "tables.pdf"), served(reread(open), "en"));
    }

    /** What a save says nothing about is not touched: no list, the same list, a new status, another owner */
    @Test
    @Transactional
    public void aStatusChangeOrATransferTouchesNoIssueLanguage() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, true);
        PublicationIssue open = issueOf(s);
        open.getDescs().removeIf(d -> "en".equals(d.getLang()));
        open.createDesc("de").setName("Tabellen");
        open = reread(open);
        int version = open.getVersion();

        imported(s, null, read -> read.setLanguageSpecific(false));
        seriesService.transition(seriesService.findBySeriesId(s.getSeriesId()), SeriesStatus.RETIRED,
                "no longer published", user());
        PublicationSeries moved = seriesService.findBySeriesId(s.getSeriesId());
        SeriesOwnerTransfer.moveTo(moved, TestOwnerDomain.of(em, "test-other-owner-domain"));
        seriesService.update(moved);
        imported(s, null, read -> read.getLanguages().clear());

        PublicationIssue after = reread(open);
        assertEquals(List.of("da", "de"), languagesOf(after));
        assertEquals(version, after.getVersion());
    }

    /** The save of a one-off takes away every row its languages do not list, and says what each language had before */
    @Test
    @Transactional
    public void aRowThePublicationDoesNotListIsRemovedAndItsSharedFileStays() {
        PublicationSeries s = series(SeriesKind.ONE_OFF, false);
        PublicationIssue issue = issueOf(s);
        upload(issue, "da", "tables.pdf");
        s.getLanguages().remove("da");
        em.flush();
        int version = issue.getVersion();

        IssueLanguages.Before before = languages.before(s);
        assertEquals(ContentMode.UPLOADED_FILE, before.contentMode());
        assertFalse(before.languageSpecific());
        assertEquals(new IssueLanguages.Document(address(issue, "tables.pdf"), null, "da"),
                before.documentOf(issue, "en"));
        assertFalse(languages.follow(before, s, null), "this save changed no language");
        assertTrue(languages.removeUnlisted(before, issue, s, null));
        assertFalse(languages.removeUnlisted(before, issue, s, null), "there is nothing left to remove");
        assertFalse(languages.removeUnlisted(before, issue, new PublicationSeries(), null),
                "a draft without languages removes nothing");

        PublicationIssue after = reread(issue);
        assertEquals(List.of("en"), languagesOf(after));
        assertEquals(address(issue, "tables.pdf"), served(after, "en"));
        assertTrue(after.getVersion() > version);
    }

    // ------------------------------------------------------------------- the file names

    /** Languages that share a file may share its name, so a third language's file name can still be changed */
    @Test
    @Transactional
    public void aThirdLanguagesFileNameIsChangedBesideASharedFile() {
        PublicationSeries s = series(SeriesKind.UNSCHEDULED, false);
        PublicationIssue open = issueOf(s);
        open.createDesc("fr").setName("Tables fr");
        for (String lang : List.of("da", "en")) {
            PublicationIssueDesc desc = open.getDesc(lang);
            desc.setFileName("tables.pdf");
            desc.setFilePath(open.getRepoPath() + "/tables.pdf");
            desc.setFileSourceSticky(true);
        }
        em.flush();

        assertTrue(edits.applyFileNames(open, Map.of("fr", "tableaux.pdf"), user()));
        assertEquals("tableaux.pdf", open.getDesc("fr").getFileName());
        assertEquals("FILE_NAME_NOT_DISTINCT", assertThrows(IssueLifecycleService.TransitionRefusedException.class,
                () -> edits.applyFileNames(open, Map.of("fr", "tables.pdf"), user())).code());
    }
}
