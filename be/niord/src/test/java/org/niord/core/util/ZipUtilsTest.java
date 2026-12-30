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
package org.niord.core.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ZipUtils#resolveEntry}: the containment rule every zip extraction applies to an entry name.
 */
class ZipUtilsTest {

    @Test
    void aNestedEntryResolvesInsideTheDestination(@TempDir Path tmp) throws Exception {
        Path destination = Files.createDirectories(tmp.resolve("extract"));

        Path target = ZipUtils.resolveEntry(destination, "messages/a/b/photo.jpg");

        assertEquals(destination.toAbsolutePath().normalize().resolve("messages/a/b/photo.jpg"), target);
    }

    @Test
    void anEntryThatReturnsThroughASubFolderStaysInsideAndIsAccepted(@TempDir Path tmp) throws Exception {
        Path destination = Files.createDirectories(tmp.resolve("extract"));

        Path target = ZipUtils.resolveEntry(destination, "a/../b.txt");

        assertEquals(destination.toAbsolutePath().normalize().resolve("b.txt"), target);
    }

    @Test
    void anEntryWithParentSegmentsThatLeavesTheDestinationIsRefused(@TempDir Path tmp) throws Exception {
        Path destination = Files.createDirectories(tmp.resolve("extract"));

        for (String name : new String[] { "../escaped.txt", "a/../../escaped.txt", "a/b/../../../escaped.txt" }) {
            IOException e = assertThrows(IOException.class, () -> ZipUtils.resolveEntry(destination, name),
                    "'" + name + "' must be refused");
            assertTrue(e.getMessage().contains(name), "the refusal names the entry");
        }
    }

    @Test
    void anAbsoluteEntryNameIsRefused(@TempDir Path tmp) throws Exception {
        Path destination = Files.createDirectories(tmp.resolve("extract"));
        // Absolute in the form of the platform the test runs on ("/..." or "C:\...")
        String absolute = tmp.resolve("outside.txt").toAbsolutePath().toString();

        assertThrows(IOException.class, () -> ZipUtils.resolveEntry(destination, absolute));
    }

    @Test
    void aDestinationThatNeedsNormalisingStillContainsItsEntries(@TempDir Path tmp) throws Exception {
        Files.createDirectories(tmp.resolve("extract"));
        Path destination = tmp.resolve("other").resolve("..").resolve("extract");

        assertEquals(tmp.toAbsolutePath().normalize().resolve("extract").resolve("x.json"),
                ZipUtils.resolveEntry(destination, "x.json"));
        assertThrows(IOException.class, () -> ZipUtils.resolveEntry(destination, "../other/x.json"));
    }

    // ------------------------------------------------------------------ what an archive may unpack to

    /** A zip archive of the given entries, written as a stream: each entry's size follows its bytes, so a reader of
     *  the stream finds none declared before them */
    private static byte[] archive(String... namesAndTexts) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < namesAndTexts.length; i += 2) {
                zip.putNextEntry(new ZipEntry(namesAndTexts[i]));
                zip.write(namesAndTexts[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /** Reads an archive to its end as the callers do */
    private static void unpack(byte[] archive, ZipUtils.ArchiveLimits limits) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            while (zip.getNextEntry() != null) {
                limits.countEntry();
                limits.skip(zip);
            }
        }
    }

    @Test
    void anArchiveAtItsLimitsIsReadWhole() throws Exception {
        unpack(archive("a", "12345", "b", "12345"), new ZipUtils.ArchiveLimits(2, 10, 5));
    }

    @Test
    void anArchiveWithMoreEntriesThanAllowedIsRefused() throws Exception {
        byte[] archive = archive("a", "1", "folder/", "", "b", "1");

        ZipUtils.ArchiveLimitException e = assertThrows(ZipUtils.ArchiveLimitException.class,
                () -> unpack(archive, new ZipUtils.ArchiveLimits(2, 10, 10)));

        assertEquals("the archive holds more than 2 files and folders", e.getMessage());
    }

    @Test
    void theBytesOfAllEntriesAreCountedAsTheyAreReadWhenNoSizeIsDeclared() throws Exception {
        byte[] archive = archive("a", "123456", "b", "123456");
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            assertEquals(-1, zip.getNextEntry().getSize(), "precondition: the stream declares no size");
        }

        ZipUtils.ArchiveLimitException e = assertThrows(ZipUtils.ArchiveLimitException.class,
                () -> unpack(archive, new ZipUtils.ArchiveLimits(10, 11, 11)));

        assertEquals("the archive unpacks to more than 11 bytes", e.getMessage());
    }

    @Test
    void theIndexHasALimitOfItsOwn() {
        ZipUtils.ArchiveLimits limits = new ZipUtils.ArchiveLimits(10, 100, 3L << 20);
        byte[] index = new byte[(3 << 20) + 1];

        // Within the archive's own limit first, so the one of the index is what refuses it
        ZipUtils.ArchiveLimits roomy = new ZipUtils.ArchiveLimits(10, 10L << 20, 3L << 20);
        ZipUtils.ArchiveLimitException e = assertThrows(ZipUtils.ArchiveLimitException.class,
                () -> roomy.countedIndex(new ByteArrayInputStream(index)).readAllBytes());
        assertEquals("the list of messages in the archive is larger than 3 MB", e.getMessage());

        assertThrows(ZipUtils.ArchiveLimitException.class,
                () -> limits.countedIndex(new ByteArrayInputStream(new byte[101])).readAllBytes(),
                "and its bytes count for the archive too");
    }

    @Test
    void closingAnEntryLeavesTheArchiveOpen() throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive("a", "1", "b", "2")))) {
            ZipUtils.ArchiveLimits limits = new ZipUtils.ArchiveLimits(10, 100, 100);
            zip.getNextEntry();
            limits.counted(zip).close();
            assertEquals("b", zip.getNextEntry().getName());
        }
    }

    @Test
    void theDeclaredNumbersRefuseAnArchiveBeforeItIsUnpacked(@TempDir Path tmp) throws Exception {
        Path file = Files.write(tmp.resolve("a.zip"), archive("index.json", "123456", "b", "1234"));
        try (ZipFile zip = new ZipFile(file.toFile())) {
            new ZipUtils.ArchiveLimits(2, 10, 6).checkDeclared(zip, "index.json");
            assertThrows(ZipUtils.ArchiveLimitException.class,
                    () -> new ZipUtils.ArchiveLimits(1, 10, 6).checkDeclared(zip, "index.json"));
            assertThrows(ZipUtils.ArchiveLimitException.class,
                    () -> new ZipUtils.ArchiveLimits(2, 9, 6).checkDeclared(zip, "index.json"));
            assertThrows(ZipUtils.ArchiveLimitException.class,
                    () -> new ZipUtils.ArchiveLimits(2, 10, 5).checkDeclared(zip, "index.json"));
        }
    }
}
