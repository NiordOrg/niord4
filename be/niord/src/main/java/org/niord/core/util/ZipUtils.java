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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Utility methods for extracting zip archives
 */
public class ZipUtils {

    /**
     * Don't instantiate this class
     */
    private ZipUtils() {
    }

    /**
     * Resolves the name of a zip entry inside the folder an archive is extracted to.
     * <p>
     * Every extraction of a zip archive goes through this. An entry name is data from the archive, and
     * neither {@link java.util.zip.ZipFile} nor {@link java.util.zip.ZipInputStream} constrains it: a name
     * with {@code ".."} segments or in absolute form would otherwise be written outside the folder. The name
     * is resolved against the folder and normalised, and the result must stay inside the folder. A name that
     * only passes through a sub-folder on its way back ({@code "a/../b.txt"}) stays inside and is accepted.
     *
     * @param destination the folder the archive is extracted to
     * @param entryName the name of the zip entry
     * @return the normalised, absolute path to write the entry to
     * @throws IOException when the entry would lie outside the folder, or its name is not a valid path
     */
    public static Path resolveEntry(Path destination, String entryName) throws IOException {
        Path root = destination.toAbsolutePath().normalize();
        Path target;
        try {
            target = root.resolve(entryName).normalize();
        } catch (InvalidPathException e) {
            throw new IOException("Illegal archive entry: " + entryName, e);
        }
        if (!target.startsWith(root)) {
            throw new IOException("Illegal archive entry: " + entryName);
        }
        return target;
    }

    /**
     * What an uploaded archive may unpack to, counted while it is unpacked: the number of its entries, the bytes of
     * all of them, and the bytes of its index, the JSON file that is read into memory. One object counts one archive,
     * or the archives of one upload together.
     * <p>
     * The bytes are counted as they are read ({@link #counted}): the sizes an archive declares are used only to refuse
     * it early ({@link #checkDeclared}), never as a proof that it is small. An entry that is not wanted is read
     * through {@link #skip} before the next one is asked for, since a {@link java.util.zip.ZipInputStream} unpacks the
     * rest of an entry by itself, uncounted, to find the next.
     */
    public static final class ArchiveLimits {

        /** An export holds at most 1,000 messages; this allows 20 files and folders for each */
        public static final int MAX_ENTRIES = 20_000;

        /** Four times the 50 MB an upload may have: PDFs and photos hardly shrink in an archive */
        public static final long MAX_BYTES = 200L << 20;

        /** 50 kB for each of 1,000 messages */
        public static final long MAX_INDEX_BYTES = 50L << 20;

        private final int maxEntries;
        private final long maxBytes;
        private final long maxIndexBytes;

        private int entries;
        private long bytes;

        /** The limits of an uploaded archive */
        public ArchiveLimits() {
            this(MAX_ENTRIES, MAX_BYTES, MAX_INDEX_BYTES);
        }

        /**
         * Limits of one's own
         *
         * @param maxEntries the most entries, folders included
         * @param maxBytes the most bytes all entries may unpack to
         * @param maxIndexBytes the most bytes the index may unpack to
         */
        public ArchiveLimits(int maxEntries, long maxBytes, long maxIndexBytes) {
            this.maxEntries = maxEntries;
            this.maxBytes = maxBytes;
            this.maxIndexBytes = maxIndexBytes;
        }

        /**
         * Refuses an archive by the number of entries and the sizes its own directory declares, before anything is
         * unpacked. An archive that passes is counted all the same.
         *
         * @param zip the archive
         * @param indexName the name of the index
         * @throws ArchiveLimitException when a declared number is above its limit
         */
        public void checkDeclared(ZipFile zip, String indexName) throws ArchiveLimitException {
            if (zip.size() > maxEntries) {
                throw tooManyEntries();
            }
            long declared = 0;
            for (ZipEntry entry : Collections.list(zip.entries())) {
                long size = Math.max(0, entry.getSize());
                if (indexName.equals(entry.getName()) && size > maxIndexBytes) {
                    throw indexTooLarge();
                }
                if (size > maxBytes - declared) {
                    throw tooManyBytes();
                }
                declared += size;
            }
        }

        /**
         * Counts one entry; to be called for each, folders included.
         *
         * @throws ArchiveLimitException when the archive has more entries than allowed
         */
        public void countEntry() throws ArchiveLimitException {
            if (++entries > maxEntries) {
                throw tooManyEntries();
            }
        }

        /**
         * An entry's bytes, counted as they are read; a read that passes the limit fails with an
         * {@link ArchiveLimitException}. Closing the stream leaves the archive's own stream open.
         *
         * @param entry the stream of the entry
         * @return the counted stream
         */
        public InputStream counted(InputStream entry) {
            return new EntryStream(entry, false);
        }

        /** As {@link #counted}, for the index, which has a limit of its own besides */
        public InputStream countedIndex(InputStream entry) {
            return new EntryStream(entry, true);
        }

        /** Reads an entry that is not wanted to its end, counted */
        public void skip(InputStream entry) throws IOException {
            counted(entry).transferTo(OutputStream.nullOutputStream());
        }

        private ArchiveLimitException tooManyEntries() {
            return new ArchiveLimitException("the archive holds more than " + maxEntries + " files and folders");
        }

        private ArchiveLimitException tooManyBytes() {
            return new ArchiveLimitException("the archive unpacks to more than " + size(maxBytes));
        }

        private ArchiveLimitException indexTooLarge() {
            return new ArchiveLimitException("the list of messages in the archive is larger than "
                    + size(maxIndexBytes));
        }

        private static String size(long bytes) {
            long mb = 1L << 20;
            return bytes >= mb && bytes % mb == 0 ? bytes / mb + " MB" : bytes + " bytes";
        }

        /** The bytes of one entry, added to the archive's */
        private final class EntryStream extends LimitedInputStream {

            private final boolean index;
            private long entryBytes;

            EntryStream(InputStream in, boolean index) {
                super(in, Long.MAX_VALUE);
                this.index = index;
            }

            @Override
            protected void count(long n) throws IOException {
                entryBytes += n;
                bytes += n;
                if (index && entryBytes > maxIndexBytes) {
                    throw indexTooLarge();
                }
                if (bytes > maxBytes) {
                    throw tooManyBytes();
                }
            }

            /** The entry's stream belongs to the caller: a zip stream goes on with the next entry */
            @Override
            public void close() {
                // Left open
            }
        }
    }

    /** An archive above a limit; the message says which, as the end of a sentence */
    public static class ArchiveLimitException extends IOException {
        ArchiveLimitException(String message) {
            super(message);
        }
    }
}
