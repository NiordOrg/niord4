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
package org.niord.core.repo;

import com.itextpdf.text.DocumentException;
import com.itextpdf.text.exceptions.BadPasswordException;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.PdfStamper;
import jakarta.inject.Inject;
import org.apache.commons.io.FilenameUtils;
import org.niord.core.script.pdf.TestDataPdfMark;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.concurrent.Semaphore;

/**
 * The stored PDFs as a non-production deployment hands them out: with the test-data mark ({@link TestDataPdfMark}), the
 * watermark over every page, the banner on the first and the marker in the document information.
 * <p>
 * A test deployment's repository is a copy of production's, so its stored PDFs carry no mark. The mark is put on a copy
 * in the cache tree ({@link RepoCache#testDataCopyFor}), made on the first request and served from there, never on the
 * row. A PDF that already carries the marker, rendered by a deployment that was not production, is copied as it is. A
 * PDF that cannot be opened or stamped, being encrypted or damaged, is refused, and never handed out without the mark:
 * the refusal is remembered by an empty marker beside the copy's place ({@code <copy>.refused}), so the row is not read
 * and parsed again on every request, and it is logged once.
 * <p>
 * Two requests for one file stamp it once, and at most {@link #MAX_STAMPINGS} files are stamped at a time; a request
 * beyond those waits for one to finish. A copy goes with its row, as the thumbnails do
 * ({@link ThumbnailService#deleteThumbnails}), and a copy of the file's earlier content goes when the new one is made.
 * <p>
 * Only the callers ask whether the deployment is production ({@code NiordApp.isNonProduction()}); nothing here runs in
 * production.
 */
@Service
public class TestDataPdfStamp {

    /** The version of the stamp, part of a copy's name: raised when the mark changes, so every copy is made again */
    static final int VERSION = 1;

    /** The stampings that run at once */
    static final int MAX_STAMPINGS = 2;

    /** The locks of the files being stamped, chosen by the hash of the file's path */
    private static final int LOCK_STRIPES = 64;

    private static final Logger log = LoggerFactory.getLogger(TestDataPdfStamp.class);

    @Inject
    RepoStore store;

    @Inject
    RepoCache cache;

    private final Semaphore stampings = new Semaphore(MAX_STAMPINGS, true);

    private final Object[] locks = new Object[LOCK_STRIPES];

    public TestDataPdfStamp() {
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new Object();
        }
    }

    /** Whether a file of the name is served as a PDF: its extension is {@code pdf}, in any case */
    public static boolean isPdf(String fileName) {
        return fileName != null && "pdf".equalsIgnoreCase(FilenameUtils.getExtension(fileName));
    }

    /**
     * Returns the copy of a stored PDF with the test-data mark, a file in the cache tree, made on the first request.
     *
     * @param file the row of the stored PDF
     * @return the copy, or empty when the PDF cannot be stamped and is refused
     * @throws IOException when the row cannot be read (replaced or deleted since it was looked up) or the copy cannot be
     *         written; nothing is remembered then, and the next request tries again
     */
    public Optional<Path> stamped(RepoFileInfo file) throws IOException {
        Path copy = cache.testDataCopyFor(file, VERSION);
        Path refused = refusedMarker(copy);
        if (Files.isRegularFile(copy)) {
            return Optional.of(copy);
        }
        if (Files.isRegularFile(refused)) {
            return Optional.empty();
        }
        synchronized (locks[Math.floorMod(file.path().hashCode(), LOCK_STRIPES)]) {
            // Another request may have made it while this one waited
            if (Files.isRegularFile(copy)) {
                return Optional.of(copy);
            }
            if (Files.isRegularFile(refused)) {
                return Optional.empty();
            }
            try {
                stampings.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while waiting to stamp " + file.path());
            }
            try {
                return make(file, copy, refused);
            } finally {
                stampings.release();
            }
        }
    }

    /** Reads the row, stamps it, and writes the copy or the refusal; the copies of the file's other content go */
    private Optional<Path> make(RepoFileInfo file, Path copy, Path refused) throws IOException {
        byte[] stamped;
        try {
            stamped = stamp(store.readAll(file));
        } catch (RefusedPdfException e) {
            write(refused, new byte[0]);
            removeOtherCopies(file, copy, refused);
            log.warn("The stored PDF {} {}, so it cannot carry the test-data mark and this non-production deployment "
                    + "does not serve it", file.path(), e.getMessage());
            return Optional.empty();
        }
        write(copy, stamped);
        removeOtherCopies(file, copy, refused);
        return Optional.of(copy);
    }

    /**
     * Returns the PDF with the test-data mark: the watermark over every page, the banner on the first page and the
     * marker. A PDF that carries the marker already is returned as it is.
     *
     * @param pdf the PDF's bytes
     * @return the stamped PDF's bytes
     * @throws RefusedPdfException when the PDF cannot be opened or stamped: damaged, encrypted, without pages
     */
    static byte[] stamp(byte[] pdf) throws RefusedPdfException {
        PdfReader reader;
        try {
            reader = new PdfReader(pdf);
        } catch (BadPasswordException e) {
            throw new RefusedPdfException("is encrypted with a password");
        } catch (IOException | RuntimeException e) {
            throw new RefusedPdfException("cannot be read as a PDF (" + e.getMessage() + ")");
        }
        try {
            if (TestDataPdfMark.isMarked(reader)) {
                return pdf;
            }
            // A stamper refuses a document whose owner password it was not given; that refusal is never bypassed
            if (reader.isEncrypted() && !reader.isOpenedWithFullPermissions()) {
                throw new RefusedPdfException("is encrypted");
            }
            if (reader.getNumberOfPages() < 1) {
                throw new RefusedPdfException("has no pages");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(pdf.length + 64 * 1024);
            PdfStamper stamper = new PdfStamper(reader, out);
            new TestDataPdfMark().stamp(reader, stamper);
            stamper.close();
            return out.toByteArray();
        } catch (DocumentException | IOException | RuntimeException e) {
            throw new RefusedPdfException("cannot be stamped (" + e.getMessage() + ")");
        } finally {
            reader.close();
        }
    }

    /**
     * The weak ETag a copy is served with: the copy's own name, which names the row's content and the stamp's version
     * and so can never be the row's {@code W/"<updated>_<size>"}. A browser or a proxy that holds the row's tag
     * revalidates into the copy after the deployment stops being production, and back again.
     *
     * @param copy the copy
     * @return its ETag
     */
    public static String etag(Path copy) {
        return "W/\"" + FilenameUtils.removeExtension(copy.getFileName().toString()) + "\"";
    }

    /** The marker beside a copy's place that says its PDF was refused */
    static Path refusedMarker(Path copy) {
        return copy.resolveSibling(copy.getFileName() + ".refused");
    }

    /** Writes a file of the cache tree whole: into a temporary file beside it, then moved into place */
    private static void write(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".testdata-", ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Deletes the file's copies and refusals of other content or another stamp: the row was written again */
    private void removeOtherCopies(RepoFileInfo file, Path copy, Path refused) {
        for (Path other : cache.testDataCopiesOf(file.path())) {
            if (!other.equals(copy) && !other.equals(refused)) {
                try {
                    Files.deleteIfExists(other);
                } catch (IOException e) {
                    log.debug("Could not delete the test-data copy {}: {}", other, e.toString());
                }
            }
        }
    }

    /** The PDF itself cannot carry the mark, which a retry would only repeat; the message says why */
    static class RefusedPdfException extends Exception {
        RefusedPdfException(String message) {
            super(message);
        }
    }
}
