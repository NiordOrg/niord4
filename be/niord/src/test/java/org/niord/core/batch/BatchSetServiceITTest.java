/*
 * Copyright 2016 Danish Maritime Authority.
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
package org.niord.core.batch;

import org.niord.core.util.ZipUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecord;
import org.niord.core.mailinglist.MailingListService;
import org.niord.core.publication.series.ActorKind;
import org.niord.core.repo.RepositoryService;
import org.niord.test.ITTest;
import org.niord.test.Tx;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for {@link BatchSetService#extractAndExecuteBatchSetArchive(InputStream, StringBuilder)}:
 * the unzip-then-read-manifest logic that turns an uploaded batch-set zip archive into scheduled batch jobs.
 *
 * <p>This requires the {@code RepositoryService} (it unzips into a temp repo folder), so it runs as a
 * Quarkus integration test. Only the manifest-parsing paths are asserted: an <em>empty</em> manifest (which
 * schedules nothing), a <em>missing</em> manifest, an <em>invalid</em> manifest, and the allow-list
 * ({@link BatchSetService#BATCH_SET_JOBS}): a manifest naming another job is refused whole and schedules nothing, and
 * one of allowed jobs is scheduled. A manifest naming a file the archive does not hold is refused whole too. Two
 * archives run for real: a domain import of an empty list, and a mailing list import with nobody signed in, which is
 * awaited by the change record it leaves. The items of a refused set are never scheduled. An uploaded set is run by
 * {@code AdminDataImportRoundTripITTest}; see docs/untestable-code.md.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class BatchSetServiceITTest extends ITTest {

    @Autowired
    BatchSetService batchSetService;

    @Autowired
    RepositoryService repositoryService;

    @Autowired
    BatchService batchService;

    @Autowired
    MailingListService mailingListService;

    @PersistenceContext
    EntityManager em;

    /** The work folder a batch-set archive is unpacked into, below which an entry must land */
    private Path batchSetRoot() {
        return batchService.getBatchJobRoot().resolve("batch-set").resolve("execution");
    }

    /** Builds an in-memory zip archive with the given entries (name -> content). */
    private InputStream zip(java.util.Map<String, String> entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (java.util.Map.Entry<String, String> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return new ByteArrayInputStream(bos.toByteArray());
    }

    @Test
    void emptyManifestSchedulesNoBatchJobs() throws Exception {
        // A valid but empty batch-set.json ("[]") parses successfully and schedules nothing, so the
        // status log accumulates no "Scheduling batch job ..." lines.
        InputStream archive = zip(java.util.Map.of("batch-set.json", "[]"));
        StringBuilder txt = new StringBuilder();

        batchSetService.extractAndExecuteBatchSetArchive(archive, txt);

        assertFalse(txt.toString().contains("Scheduling batch job"),
                "an empty manifest must not schedule any batch jobs");
    }

    @Test
    void missingManifestThrowsDescriptiveException() throws Exception {
        // The archive contains some other file but no batch-set.json.
        InputStream archive = zip(java.util.Map.of("readme.txt", "not a manifest"));
        StringBuilder txt = new StringBuilder();

        Exception ex = assertThrows(Exception.class,
                () -> batchSetService.extractAndExecuteBatchSetArchive(archive, txt));
        assertEquals("Batch set did not contain a batch-set.json file", ex.getMessage());
    }

    @Test
    void aManifestThatIsNoJsonIsRefusedWithAPlainReason() throws Exception {
        // A broken object is no JSON either, though the reader meets an object before it meets the fault
        assertEquals("batch-set.json is not valid JSON (the fault is at line 1, column 2), so nothing was scheduled. "
                + "Correct the file and upload the archive again.", refusalOfManifest("{oops"));
        assertTrue(refusalOfManifest("[\n  {\"jobName\": oops}\n]")
                .startsWith("batch-set.json is not valid JSON (the fault is at line 2, column "));
        for (String manifest : java.util.List.of("this is not json", "[{\"jobName\": \"domain-import\"", "[")) {
            assertTrue(refusalOfManifest(manifest).startsWith("batch-set.json is not valid JSON"), manifest);
        }
        assertEquals("batch-set.json is empty, so nothing was scheduled.", refusalOfManifest(" "));
    }

    @Test
    void aManifestThatIsNoListOfJobsIsRefusedWithAPlainReason() throws Exception {
        for (String manifest : java.util.List.of("{\"a\": 1}", "\"domain-import\"", "null", "7")) {
            assertStartsWith("batch-set.json does not hold a list of jobs, so nothing was scheduled.",
                    refusalOfManifest(manifest));
        }
        // The second item, so the refusal shows that it counts them
        String first = "[{\"jobName\": \"domain-import\", \"fileName\": \"domains.json\", \"delay\": 600000}, ";
        assertStartsWith("Item 2 of batch-set.json is not a job a batch set can read, so nothing was scheduled.",
                refusalOfManifest(first + "\"domain-import\"]"));
        assertStartsWith("Item 2 of batch-set.json has the field 'delay' with a value that cannot be read, "
                        + "so nothing was scheduled.",
                refusalOfManifest(first + "{\"jobName\": \"chart-import\", \"delay\": \"soon\"}]"));
    }

    private static void assertStartsWith(String start, String text) {
        assertTrue(text.startsWith(start), "expected a text starting with <" + start + "> but was <" + text + ">");
    }

    /** Uploads a batch set with the given batch-set.json, which must be refused whole, and returns the reason */
    private String refusalOfManifest(String manifest) throws Exception {
        InputStream archive = zip(java.util.Map.of("batch-set.json", manifest, "domains.json", "[]"));
        StringBuilder txt = new StringBuilder();

        Exception e = assertThrows(IllegalArgumentException.class,
                () -> batchSetService.extractAndExecuteBatchSetArchive(archive, txt));

        assertEquals("", txt.toString(), "nothing is scheduled for " + manifest);
        for (String word : java.util.List.of("org.niord", "java.util", "JsonToken", "Source:")) {
            assertFalse(e.getMessage().contains(word), "the reason is for a person: " + e.getMessage());
        }
        return e.getMessage();
    }

    // ------------------------------------------------------------------------------------------- //
    // The allow-list: a batch set names only the jobs of BATCH_SET_JOBS
    //
    // The script-resource, dictionary and settings imports run from their own pages, with the preview, and
    // script-executor runs code; a batch set naming any of them is refused whole, before anything is scheduled.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aBatchSetNamingAJobOutsideTheAllowListIsRefusedWholeAndSchedulesNothing() throws Exception {
        for (String job : java.util.List.of("script-resource-import", "dictionary-import", "settings-import",
                "script-executor")) {
            String manifest = "[{\"jobName\": \"domain-import\", \"fileName\": \"domains.json\", \"delay\": 600000},"
                    + " {\"jobName\": \"" + job + "\", \"fileName\": \"data.json\", \"delay\": 600000}]";
            StringBuilder txt = new StringBuilder();

            Exception e = assertThrows(IllegalArgumentException.class, () -> batchSetService
                    .extractAndExecuteBatchSetArchive(zip(java.util.Map.of("batch-set.json", manifest,
                            "domains.json", "[]", "data.json", "[]")), txt));

            assertTrue(e.getMessage().contains("'" + job + "'"), "the refusal names the job: " + e.getMessage());
            assertTrue(e.getMessage().contains("nothing was scheduled"), e.getMessage());
            assertFalse(txt.toString().contains("Scheduling batch job"), "nothing is scheduled for " + job);
        }
    }

    @Test
    void aBatchSetWithANamelessItemIsRefusedWholeAndSchedulesNothing() throws Exception {
        for (String item : java.util.List.of("{\"fileName\": \"x.json\"}", "null")) {
            String manifest = "[{\"jobName\": \"domain-import\", \"fileName\": \"domains.json\", \"delay\": 600000},"
                    + " " + item + "]";
            StringBuilder txt = new StringBuilder();

            Exception e = assertThrows(IllegalArgumentException.class, () -> batchSetService
                    .extractAndExecuteBatchSetArchive(zip(java.util.Map.of("batch-set.json", manifest,
                            "domains.json", "[]", "x.json", "[]")), txt));

            assertTrue(e.getMessage() != null && e.getMessage().contains("names a job without a name"),
                    "the refusal says why: " + e.getMessage());
            assertTrue(e.getMessage().contains("nothing was scheduled"), e.getMessage());
            assertFalse(txt.toString().contains("Scheduling batch job"), "nothing is scheduled for " + item);
        }
    }

    @Test
    void aBatchSetWhoseItemCarriesTheBootstrapRunnersTokenIsRefusedWholeAndSchedulesNothing() throws Exception {
        // The token is the bootstrap runner's own (docs/code-data-config-plan.md §7.2): a batch set may not copy it
        // into a job, as an archive item may not (BootstrapArchive)
        String manifest = "[{\"jobName\": \"domain-import\", \"fileName\": \"domains.json\", \"delay\": 600000,"
                + " \"properties\": {\"bootstrapRun\": \"x/0\"}}]";
        StringBuilder txt = new StringBuilder();

        Exception e = assertThrows(IllegalArgumentException.class, () -> batchSetService
                .extractAndExecuteBatchSetArchive(zip(java.util.Map.of("batch-set.json", manifest,
                        "domains.json", "[]")), txt));

        assertTrue(e.getMessage().contains("'" + org.niord.core.bootstrap.BootstrapRun.PROPERTY + "'")
                && e.getMessage().contains("'domain-import'"), "the refusal names the property and the job: "
                + e.getMessage());
        assertTrue(e.getMessage().contains("nothing was scheduled"), e.getMessage());
        assertFalse(txt.toString().contains("Scheduling batch job"), "nothing is scheduled");
    }

    @Test
    void aBatchSetNamingAFileItDoesNotHoldIsRefusedWholeAndSchedulesNothing() throws Exception {
        // A missing file, a folder, a file outside the set and no file at all; the first item is fine
        for (String fileName : java.util.List.of("\"absent.json\"", "\"folder\"", "\"../outside.json\"", "\" \"", "null")) {
            String manifest = "[{\"jobName\": \"domain-import\", \"fileName\": \"domains.json\", \"delay\": 600000},"
                    + " {\"jobName\": \"param-type-import\", \"fileName\": " + fileName + ", \"delay\": 600000}]";
            StringBuilder txt = new StringBuilder();

            Exception e = assertThrows(IllegalArgumentException.class, () -> batchSetService
                    .extractAndExecuteBatchSetArchive(zip(java.util.Map.of("batch-set.json", manifest,
                            "domains.json", "[]", "folder/data.json", "[]")), txt));

            assertTrue(e.getMessage().contains("'param-type-import'"), "the refusal names the job: " + e.getMessage());
            if (fileName.endsWith(".json\"") || fileName.contains("folder")) {
                assertTrue(e.getMessage().contains(fileName.replace('"', '\'')),
                        "the refusal names the file: " + e.getMessage());
            }
            assertTrue(e.getMessage().contains("nothing was scheduled"), e.getMessage());
            assertEquals("", txt.toString(), "nothing is scheduled for " + fileName);
        }
    }

    @Test
    void aBatchSetOfAllowedJobsIsScheduled() throws Exception {
        // The file, in a folder of the archive, holds no domain, so the job that starts changes nothing
        String file = "it-batch-set-domains-" + System.nanoTime() + ".json";
        String manifest = "[{\"jobName\": \"domain-import\", \"fileName\": \"data/" + file + "\", \"delay\": 100}]";
        StringBuilder txt = new StringBuilder();

        batchSetService.extractAndExecuteBatchSetArchive(
                zip(java.util.Map.of("batch-set.json", manifest, "data/" + file, "[]")), txt);

        await().atMost(Duration.ofSeconds(60)).until(() -> em.createQuery(
                        "select count(b) from BatchData b where b.dataFileName = :file", Long.class)
                .setParameter("file", file).getSingleResult() == 1);
        assertTrue(txt.toString().contains("Scheduling batch job domain-import"), txt.toString());
        assertTrue(BatchSetService.BATCH_SET_JOBS.contains("domain-import"));
        for (String job : java.util.List.of("script-resource-import", "dictionary-import", "settings-import",
                "script-executor")) {
            assertFalse(BatchSetService.BATCH_SET_JOBS.contains(job), job + " is not in the allow-list");
        }
    }

    @Test
    void aBatchSetWithNoPersonBehindItRunsAndItsRecordsNameNobody() throws Exception {
        String listId = "it-batch-set-system-" + System.nanoTime();
        String file = listId + ".json";
        try {
            batchSetService.extractAndExecuteBatchSetArchive(zip(java.util.Map.of(
                    "batch-set.json", "[{\"jobName\": \"mailing-list-import\", \"fileName\": \"" + file + "\"}]",
                    file, "[{\"mailingListId\": \"" + listId + "\", \"active\": true,"
                            + " \"descs\": [{\"lang\": \"en\", \"name\": \"IT batch set\"}]}]")), new StringBuilder());

            await().atMost(Duration.ofSeconds(60)).until(() -> !records(listId).isEmpty());

            ChangeRecord record = records(listId).getFirst();
            assertEquals(ChangeAction.CREATED, record.getAction());
            assertEquals(ActorKind.IMPORT, record.getActorKind());
            assertNull(record.getUsername(), "no person is made up");
            BatchData job = em.createQuery("select b from BatchData b where b.dataFileName = :file", BatchData.class)
                    .setParameter("file", file).getSingleResult();
            assertNull(job.getUser());
        } finally {
            Tx.requiringNew().run(() -> {
                if (mailingListService.findByMailingListId(listId) != null) {
                    mailingListService.deleteMailingList(listId);
                }
            });
        }
    }

    private java.util.List<ChangeRecord> records(String mailingListId) {
        return em.createQuery("select c from ChangeRecord c where c.kind = :kind and c.objectKey = :key order by c.id",
                        ChangeRecord.class)
                .setParameter("kind", ChangeKind.MAILING_LIST).setParameter("key", mailingListId).getResultList();
    }

    // ------------------------------------------------------------------------------------------- //
    // Every entry is extracted inside the temporary folder
    //
    // The archive is extracted into a fresh folder below the repository's temp root; an entry that would
    // land anywhere else fails the extraction, before the manifest is read.
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anEntryWithParentSegmentsFailsTheExtractionAndWritesNothingOutside() throws Exception {
        String escapedName = "IT-escaped-" + System.nanoTime() + ".txt";
        // One level up from batch-set/execution/<uuid> is the execution folder itself
        Path escaped = batchSetRoot().resolve(escapedName);
        java.util.Map<String, String> entries = new java.util.LinkedHashMap<>();
        entries.put("batch-set.json", "[]");
        entries.put("../" + escapedName, "outside");
        StringBuilder txt = new StringBuilder();
        try {
            IOException e = assertThrows(IOException.class,
                    () -> batchSetService.extractAndExecuteBatchSetArchive(zip(entries), txt));

            assertTrue(e.getMessage().contains(escapedName), "the refusal names the entry");
            assertFalse(Files.exists(escaped), "nothing may be written outside the extraction folder");
            assertFalse(txt.toString().contains("Scheduling batch job"), "nothing is scheduled");
        } finally {
            Files.deleteIfExists(escaped);
        }
    }

    @Test
    void anAbsoluteEntryNameFailsTheExtractionAndWritesNothingOutside() throws Exception {
        // Absolute in the form of the platform the test runs on ("/..." or "C:\...")
        Path outside = batchSetRoot().resolve("IT-absolute-" + System.nanoTime() + ".txt")
                .toAbsolutePath();
        StringBuilder txt = new StringBuilder();
        try {
            assertThrows(IOException.class, () -> batchSetService.extractAndExecuteBatchSetArchive(
                    zip(java.util.Map.of(outside.toString(), "outside")), txt));

            assertFalse(Files.exists(outside), "an absolute entry must not be written where it points");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // What an archive may unpack to
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anArchiveAboveALimitIsRefusedLeavesNoFilesAndSchedulesNothing() throws Exception {
        String manifest = "[{\"jobName\": \"domain-import\", \"fileName\": \"domains.json\", \"delay\": 600000}]";
        java.util.Map<String, String> entries = new java.util.LinkedHashMap<>();
        entries.put("domains.json", "[]");
        entries.put("batch-set.json", manifest);
        for (ZipUtils.ArchiveLimits limits : java.util.List.of(
                new ZipUtils.ArchiveLimits(1, 1000, 1000), new ZipUtils.ArchiveLimits(2, manifest.length(), 1000))) {
            java.util.Set<Path> before = unpackedFolders();
            StringBuilder txt = new StringBuilder();

            assertThrows(ZipUtils.ArchiveLimitException.class,
                    () -> batchSetService.extractAndExecuteBatchSetArchive(zip(entries), txt, limits));

            assertEquals(before, unpackedFolders(), "the half-unpacked folder is gone");
            assertEquals("", txt.toString(), "nothing is scheduled");
        }
    }

    @Test
    void archivesUnpackedOnTheSameLimitsCountTogether() throws Exception {
        ZipUtils.ArchiveLimits limits = new ZipUtils.ArchiveLimits(3, 1000, 1000);
        java.util.Map<String, String> entries = java.util.Map.of("batch-set.json", "[]", "domains.json", "[]");
        batchSetService.extractAndExecuteBatchSetArchive(zip(entries), new StringBuilder(), limits);
        java.util.Set<Path> before = unpackedFolders();

        assertThrows(ZipUtils.ArchiveLimitException.class, () -> batchSetService
                .extractAndExecuteBatchSetArchive(zip(entries), new StringBuilder(), limits));

        assertEquals(before, unpackedFolders(), "the second archive leaves no files");
    }

    private java.util.Set<Path> unpackedFolders() throws IOException {
        Files.createDirectories(batchSetRoot());
        try (java.util.stream.Stream<Path> folders = Files.list(batchSetRoot())) {
            return folders.collect(java.util.stream.Collectors.toSet());
        }
    }
}
