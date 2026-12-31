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
import org.niord.core.web.NiordWebException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The stored PDFs as a non-production deployment hands them out: with the test-data mark ({@link TestDataPdfMark}), the
 * watermark over every page, the banner on the first and the marker in the document information.
 * <p>
 * A test deployment's repository is a copy of production's, so its stored PDFs carry no mark. The mark is put on a copy
 * in the cache tree ({@link RepoCache#testDataCopyFor}), made on the first request and served from there, never on the
 * row. A PDF that already carries the marker for as many pages as it has ({@link TestDataPdfMark#isMarked}), rendered
 * by a deployment that was not production, is copied as it is. A stored PDF is known by its name, or, where the name
 * does not say what the file is, by its first bytes ({@link #looksLikePdf}). A
 * PDF that cannot be opened or stamped, being encrypted or damaged or needing more memory than there is, is refused, and never handed out without the mark:
 * the refusal is remembered by an empty marker beside the copy's place ({@code <copy>.refused}), so the row is not read
 * and parsed again on every request, and it is logged once.
 * <p>
 * Two requests for one file stamp it once, and at most {@link #MAX_STAMPINGS} files are stamped at a time; a request
 * beyond those waits for one to finish, {@link #MAX_WAIT} at most, and is then told to come back
 * ({@link StampingBusyException}). A copy goes with its row, as the thumbnails do
 * ({@link ThumbnailService#deleteThumbnails}), and a copy of the file's earlier content goes when the new one is made.
 * <p>
 * Only the callers ask whether the deployment is production ({@code NiordApp.isNonProduction()}); nothing here runs in
 * production.
 */
@Service
public class TestDataPdfStamp {

    /** The version of the stamp, part of a copy's name: raised when the mark changes, so every copy is made again */
    static final int VERSION = 2;

    /** The stampings that run at once */
    static final int MAX_STAMPINGS = 2;

    /** The longest a request waits for its turn, well under the time a proxy waits for an answer */
    static final Duration MAX_WAIT = Duration.ofSeconds(20);

    /** The locks of the files being stamped, chosen by the hash of the file's path */
    private static final int LOCK_STRIPES = 64;

    /** The start of a PDF's header, and the bytes at the start of a file it may lie anywhere in */
    private static final byte[] PDF_HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    static final int PDF_HEADER_WINDOW = 1024;

    private static final Logger log = LoggerFactory.getLogger(TestDataPdfStamp.class);

    @Inject
    RepoStore store;

    @Inject
    RepoCache cache;

    @Inject
    FileTypes fileTypes;

    /** The wait for a turn; package-private so a test can shorten it */
    Duration maxWait = MAX_WAIT;

    /** The places of the stampings that run; package-private so a test can take them */
    final Semaphore stampings = new Semaphore(MAX_STAMPINGS, true);

    private final ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];

    public TestDataPdfStamp() {
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock(true);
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
     * @throws StampingBusyException when the request's turn did not come in time; nothing is remembered then either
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
        // The file's lock and a place among the stampings are waited for within one and the same time
        long deadline = System.nanoTime() + maxWait.toNanos();
        ReentrantLock lock = locks[Math.floorMod(file.path().hashCode(), LOCK_STRIPES)];
        try {
            if (!lock.tryLock(maxWait.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new StampingBusyException();
            }
            try {
                // Another request may have made it while this one waited
                if (Files.isRegularFile(copy)) {
                    return Optional.of(copy);
                }
                if (Files.isRegularFile(refused)) {
                    return Optional.empty();
                }
                if (!stampings.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    throw new StampingBusyException();
                }
                try {
                    return make(file, copy, refused);
                } finally {
                    stampings.release();
                }
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting to stamp " + file.path());
        }
    }

    /**
     * Returns whether a stored file whose name does not say what it is holds a PDF: its name has no extension, or one
     * {@link FileTypes} does not know, and its first {@value #PDF_HEADER_WINDOW} bytes hold {@code %PDF-}, where a PDF
     * reader looks for the header. Only such a file is read; a file of a known type (a PDF by its name, an image, an
     * Office document) is not, and the answer is false.
     *
     * @param file the row of the stored file
     * @return whether the file is a PDF that its name does not show
     * @throws IOException when the row cannot be read (replaced or deleted since it was looked up)
     */
    public boolean looksLikePdf(RepoFileInfo file) throws IOException {
        if (fileTypes.getContentType(Paths.get(file.name())) != null) {
            return false;
        }
        return hasPdfHeader(store.readAll(file));
    }

    /**
     * Returns whether the bytes are a PDF by their content: the first {@value #PDF_HEADER_WINDOW} of them hold
     * {@code %PDF-}, where a PDF reader looks for the header. What follows the header is not read.
     *
     * @param bytes the content of a file
     * @return whether it starts as a PDF does
     */
    public static boolean hasPdfHeader(byte[] bytes) {
        int end = Math.min(bytes.length, PDF_HEADER_WINDOW) - PDF_HEADER.length;
        for (int i = 0; i <= end; i++) {
            if (Arrays.equals(bytes, i, i + PDF_HEADER.length, PDF_HEADER, 0, PDF_HEADER.length)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads the row, stamps it straight into a temporary file beside the copy's place, and moves that into place, or
     * writes the refusal; the copies of the file's other content go. The temporary file is closed and removed on
     * every way out.
     */
    private Optional<Path> make(RepoFileInfo file, Path copy, Path refused) throws IOException {
        byte[] pdf = store.readAll(file);
        Files.createDirectories(copy.getParent());
        Path tmp = Files.createTempFile(copy.getParent(), ".testdata-", ".tmp");
        try {
            CopyOutput output = new CopyOutput(Files.newOutputStream(tmp));
            try (OutputStream out = new BufferedOutputStream(output)) {
                stamp(pdf, out);
            } catch (RefusedPdfException e) {
                // A write the disk refused is no fault of the PDF, and is not remembered
                if (output.failure != null) {
                    throw output.failure;
                }
                write(refused, new byte[0]);
                removeOtherCopies(file, copy, refused);
                log.warn("The stored PDF {} {}, so it cannot carry the test-data mark and this non-production "
                        + "deployment does not serve it", file.path(), e.getMessage());
                return Optional.empty();
            }
            moveIntoPlace(tmp, copy);
        } finally {
            Files.deleteIfExists(tmp);
        }
        removeOtherCopies(file, copy, refused);
        return Optional.of(copy);
    }

    /**
     * Writes the PDF with the test-data mark: the watermark over every page, the banner on the first page and the
     * marker. A PDF that carries the marker already, for as many pages as it has, is written as it is.
     *
     * @param pdf the PDF's bytes
     * @param out where the stamped PDF is written
     * @throws RefusedPdfException when the PDF cannot be opened or stamped (damaged, encrypted, without pages), or
     *         the output fails
     */
    static void stamp(byte[] pdf, OutputStream out) throws RefusedPdfException {
        PdfReader reader;
        try {
            reader = new PdfReader(pdf);
        } catch (BadPasswordException e) {
            throw new RefusedPdfException("is encrypted with a password");
        } catch (IOException | RuntimeException e) {
            throw new RefusedPdfException("cannot be read as a PDF (" + e.getMessage() + ")");
        } catch (OutOfMemoryError e) {
            throw new RefusedPdfException("needs more memory to be read than the server has");
        }
        try {
            if (TestDataPdfMark.isMarked(reader)) {
                out.write(pdf);
                return;
            }
            // A stamper refuses a document whose owner password it was not given; that refusal is never bypassed
            if (reader.isEncrypted() && !reader.isOpenedWithFullPermissions()) {
                throw new RefusedPdfException("is encrypted");
            }
            if (reader.getNumberOfPages() < 1) {
                throw new RefusedPdfException("has no pages");
            }
            PdfStamper stamper = new PdfStamper(reader, out);
            new TestDataPdfMark().stamp(reader, stamper);
            stamper.close();
        } catch (DocumentException | IOException | RuntimeException e) {
            throw new RefusedPdfException("cannot be stamped (" + e.getMessage() + ")");
        } catch (OutOfMemoryError e) {
            throw new RefusedPdfException("needs more memory to be stamped than the server has");
        } finally {
            reader.close();
        }
    }

    /**
     * The weak ETag a copy is served with: the copy's own name, which names the row's content and the stamp's version
     * and so can never be the row's {@code W/"<updated>_<size>"}. A browser or a proxy that holds the row's tag
     * revalidates into the copy once its cached answer has expired ({@code repoCacheTimeout} minutes, the
     * {@code Expires} both answers carry) after the deployment stops being production, and back again.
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
            moveIntoPlace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Moves a written temporary file onto its place in the cache tree, at once where the volume can */
    private static void moveIntoPlace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The file a copy is stamped into; it keeps a write that failed, which is the disk's and no fault of the PDF */
    private static final class CopyOutput extends FilterOutputStream {

        private IOException failure;

        CopyOutput(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            try {
                out.write(b);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            try {
                out.write(b, off, len);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } catch (IOException e) {
                failure = e;
                throw e;
            }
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

    /**
     * The 503 of a request whose turn to stamp did not come in time: the server is busy with other PDFs, which says
     * nothing about this one, so the caller may ask again after the {@code Retry-After} it carries.
     */
    public static class StampingBusyException extends NiordWebException {

        static final int RETRY_AFTER_SECONDS = 10;

        StampingBusyException() {
            super("The server is marking other documents as test data, please try again shortly", 503);
        }

        @Override
        public HttpHeaders getHeaders() {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER_SECONDS));
            return headers;
        }
    }

    /** The PDF itself cannot carry the mark, which a retry would only repeat; the message says why */
    static class RefusedPdfException extends Exception {
        RefusedPdfException(String message) {
            super(message);
        }
    }
}
