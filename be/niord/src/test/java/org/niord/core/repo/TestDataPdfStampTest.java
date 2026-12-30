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

import java.time.Duration;
import com.itextpdf.text.Document;
import com.itextpdf.text.PageSize;
import com.itextpdf.text.Paragraph;
import com.itextpdf.text.Rectangle;
import com.itextpdf.text.pdf.PdfName;
import com.itextpdf.text.pdf.PdfNumber;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.PdfStamper;
import com.itextpdf.text.pdf.PdfWriter;
import com.itextpdf.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.niord.core.TestDataLabel;
import org.niord.core.script.pdf.TestDataPdfMark;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TestDataPdfStamp}: a stored PDF is handed out by a deployment that is not production as a copy in the cache
 * tree with the test-data mark, made once; one whose marker names its own page count is copied as it is; one that
 * cannot be opened or stamped is refused, and the refusal is remembered. The PDFs are made here with iText; the store
 * is a mock that counts its reads, and the cache tree lives in the test's folder.
 */
class TestDataPdfStampTest {

    @TempDir
    Path home;

    private RepoStore store;
    private RepoCache cache;
    private TestDataPdfStamp stamp;

    /** The rows the mocked store holds */
    private final Map<RepoFileInfo, byte[]> rows = new HashMap<>();

    @BeforeEach
    void stamp() throws Exception {
        store = mock(RepoStore.class);
        when(store.readAll(any(RepoFileInfo.class))).thenAnswer(invocation -> {
            byte[] bytes = rows.get(invocation.<RepoFileInfo>getArgument(0));
            if (bytes == null) {
                throw new java.io.IOException("no such row: " + invocation.getArgument(0));
            }
            return bytes;
        });
        cache = new RepoCache();
        ReflectionTestUtils.setField(cache, "home", home);
        stamp = new TestDataPdfStamp();
        stamp.store = store;
        stamp.cache = cache;
        stamp.fileTypes = new FileTypes();
        stamp.fileTypes.init();
    }

    // ------------------------------------------------------------------------------------------- //

    @Test
    void theFirstPageCarriesTheBannerAndEveryPageTheWatermark() throws Exception {
        byte[] pdf = pdf(PageSize.A4, PageSize.A4, PageSize.A4);
        RepoFileInfo file = row("messages/a/ab/uid/1/notice.pdf", pdf);

        Path copy = stamp.stamped(file).orElseThrow();
        assertTrue(copy.startsWith(cache.pathFor("messages/a/ab/uid/1")), "the copy is in the file's cache folder");

        PdfReader reader = new PdfReader(Files.readAllBytes(copy));
        assertEquals(3, reader.getNumberOfPages(), "no page added or lost");
        assertTrue(TestDataPdfMark.isMarked(reader), "the copy carries the marker");
        String first = PdfTextExtractor.getTextFromPage(reader, 1);
        assertTrue(first.contains(TestDataLabel.LONG), "the banner on page 1: " + first);
        assertTrue(first.contains("Page 1"), "the content is kept: " + first);
        for (int page = 2; page <= 3; page++) {
            String text = PdfTextExtractor.getTextFromPage(reader, page);
            assertTrue(text.contains(TestDataLabel.SHORT), "the watermark on page " + page + ": " + text);
            assertFalse(text.contains(TestDataLabel.LONG), "the banner is on page 1 only: " + text);
            assertTrue(text.contains("Page " + page), "the content is kept: " + text);
        }
        reader.close();
    }

    @Test
    void aLandscapePageAndARotatedPageAreMarkedToo() throws Exception {
        byte[] pdf = rotate(pdf(PageSize.A4.rotate(), PageSize.A4), 2, 90);
        Path copy = stamp.stamped(row("publications/x/notice.pdf", pdf)).orElseThrow();

        PdfReader reader = new PdfReader(Files.readAllBytes(copy));
        assertTrue(PdfTextExtractor.getTextFromPage(reader, 1).contains(TestDataLabel.LONG), "landscape page 1");
        assertEquals(90, reader.getPageRotation(2), "the page keeps its rotation");
        assertTrue(PdfTextExtractor.getTextFromPage(reader, 2).contains(TestDataLabel.SHORT), "rotated page 2");
        reader.close();
    }

    @Test
    void aPdfThatCarriesTheMarkerIsCopiedAsItIs() throws Exception {
        byte[] marked = markOnly(pdf(PageSize.A4));
        Path copy = stamp.stamped(row("messages/a/ab/uid/1/rendered.pdf", marked)).orElseThrow();

        assertArrayEquals(marked, Files.readAllBytes(copy), "nothing is stamped twice");
    }

    @Test
    void aPdfWhoseMarkerNamesAnotherPageCountIsStamped() throws Exception {
        // A marked one-page render with two pages added to it, the marker kept, as a merge leaves it
        byte[] merged = markOnly(pdf(PageSize.A4, PageSize.A4, PageSize.A4), 1);
        Path copy = stamp.stamped(row("messages/a/ab/uid/1/merged.pdf", merged)).orElseThrow();

        PdfReader reader = new PdfReader(Files.readAllBytes(copy));
        try {
            assertTrue(TestDataPdfMark.isMarked(reader), "the copy's marker names its three pages");
            assertEquals("3", reader.getInfo().get(TestDataPdfMark.MARKER_KEY));
            for (int page = 2; page <= 3; page++) {
                assertTrue(PdfTextExtractor.getTextFromPage(reader, page).contains(TestDataLabel.SHORT),
                        "the page added after the marking carries the watermark: page " + page);
            }
        } finally {
            reader.close();
        }
    }

    @Test
    void noTemporaryFileIsLeftWhetherTheStampingIsServedOrRefused() throws Exception {
        RepoFileInfo good = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));
        RepoFileInfo broken = row("messages/a/ab/uid/1/broken.pdf", "%PDF-1.4\nbroken\n".getBytes(StandardCharsets.UTF_8));

        stamp.stamped(good).orElseThrow();
        assertEquals(Optional.empty(), stamp.stamped(broken));

        assertEquals(List.of(), temporaryFiles(cache.pathFor("messages/a/ab/uid/1")));
    }

    // A file whose name does not say what it is (no extension, or one no file type knows) is a PDF by its first bytes;
    // a file of a known type is never read

    @Test
    void aFileWithoutAnExtensionThatHoldsAPdfLooksLikeAPdf() throws Exception {
        assertTrue(stamp.looksLikePdf(row("messages/a/ab/uid/1/notice", pdf(PageSize.A4))));
        assertTrue(stamp.looksLikePdf(row("messages/a/ab/uid/1/notice.bak", pdf(PageSize.A4))), "an unknown extension");
        byte[] late = ("x".repeat(900) + "%PDF-1.4\n").getBytes(StandardCharsets.US_ASCII);
        assertTrue(stamp.looksLikePdf(row("messages/a/ab/uid/1/late", late)), "the header within the first 1024 bytes");
    }

    @Test
    void aFileWithoutAnExtensionThatHoldsNoPdfDoesNotLookLikeOne() throws Exception {
        assertFalse(stamp.looksLikePdf(row("messages/a/ab/uid/1/readme", "plain text".getBytes(StandardCharsets.UTF_8))));
        byte[] tooLate = ("x".repeat(TestDataPdfStamp.PDF_HEADER_WINDOW) + "%PDF-1.4\n")
                .getBytes(StandardCharsets.US_ASCII);
        assertFalse(stamp.looksLikePdf(row("messages/a/ab/uid/1/later", tooLate)), "beyond the first 1024 bytes");
        assertFalse(stamp.looksLikePdf(row("messages/a/ab/uid/1/empty", new byte[0])));
    }

    @Test
    void aFileOfAKnownTypeIsNotRead() throws Exception {
        RepoFileInfo image = row("messages/a/ab/uid/1/chart.png", pdf(PageSize.A4));
        RepoFileInfo named = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));

        assertFalse(stamp.looksLikePdf(image), "an image is served as its name says");
        assertFalse(stamp.looksLikePdf(named), "a PDF by its name is the callers' to take");
        verify(store, times(0)).readAll(any(RepoFileInfo.class));
    }

    @Test
    void aDamagedFileIsRefusedAndTheRefusalIsRemembered() throws Exception {
        RepoFileInfo file = row("messages/a/ab/uid/1/broken.pdf", "%PDF-1.4\nnot really a pdf\n%%EOF\n"
                .getBytes(StandardCharsets.UTF_8));

        assertEquals(Optional.empty(), stamp.stamped(file));
        Path copy = cache.testDataCopyFor(file, TestDataPdfStamp.VERSION);
        assertFalse(Files.exists(copy), "nothing is served for it");
        assertTrue(Files.isRegularFile(TestDataPdfStamp.refusedMarker(copy)), "the refusal is remembered");

        assertEquals(Optional.empty(), stamp.stamped(file), "refused again");
        verify(store, times(1)).readAll(file);
    }

    @Test
    void anEncryptedFileIsRefused() throws Exception {
        byte[] plain = pdf(PageSize.A4);
        // An owner password only: every reader opens it, but a stamper is not allowed to change it
        assertEquals(Optional.empty(), stamp.stamped(row("messages/a/ab/uid/1/owner.pdf", encrypt(plain, null))));
        // A user password: it does not open at all
        assertEquals(Optional.empty(), stamp.stamped(row("messages/a/ab/uid/1/user.pdf", encrypt(plain, "secret"))));
    }

    @Test
    void aSecondRequestIsServedFromTheCacheWithoutStampingAgain() throws Exception {
        RepoFileInfo file = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));

        Path first = stamp.stamped(file).orElseThrow();
        long modified = Files.getLastModifiedTime(first).toMillis();
        Path second = stamp.stamped(file).orElseThrow();

        assertEquals(first, second);
        assertEquals(modified, Files.getLastModifiedTime(second).toMillis(), "the copy is not written again");
        verify(store, times(1)).readAll(file);
    }

    @Test
    void requestsAtOnceForOneFileStampItOnce() throws Exception {
        byte[] pdf = pdf(PageSize.A4, PageSize.A4);
        RepoFileInfo file = row("messages/a/ab/uid/1/notice.pdf", pdf);
        AtomicInteger reads = new AtomicInteger();
        when(store.readAll(file)).thenAnswer(invocation -> {
            reads.incrementAndGet();
            Thread.sleep(100);
            return pdf;
        });

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Optional<Path>>> answers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return stamp.stamped(file);
                }));
            }
            start.countDown();
            for (Future<Optional<Path>> answer : answers) {
                assertTrue(answer.get(30, TimeUnit.SECONDS).isPresent());
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, reads.get(), "one stamping for four requests");
    }

    @Test
    void newContentGetsANewCopyAndTheOldOneGoes() throws Exception {
        RepoFileInfo before = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));
        Path old = stamp.stamped(before).orElseThrow();

        RepoFileInfo after = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4, PageSize.A5));
        Path renewed = stamp.stamped(after).orElseThrow();

        assertNotEquals(old, renewed, "the copy is named by the content");
        assertFalse(Files.exists(old), "the copy of the earlier content is deleted");
        assertNotEquals(TestDataPdfStamp.etag(old), TestDataPdfStamp.etag(renewed));
    }

    @Test
    void theCopiesGoWithTheRowAsTheThumbnailsDo() throws Exception {
        RepoFileInfo pdf = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));
        RepoFileInfo broken = row("messages/a/ab/uid/1/broken.pdf", "x".getBytes(StandardCharsets.UTF_8));
        Path copy = stamp.stamped(pdf).orElseThrow();
        stamp.stamped(broken);
        Path refused = TestDataPdfStamp.refusedMarker(cache.testDataCopyFor(broken, TestDataPdfStamp.VERSION));

        assertEquals(List.of(copy), cache.thumbnailsOf(pdf.path()), "what a delete of the row removes");
        assertEquals(List.of(refused), cache.thumbnailsOf(broken.path()), "the refusal goes with its row too");

        ThumbnailService thumbnails = new ThumbnailService(null, store, cache);
        thumbnails.deleteThumbnails(pdf.path());
        assertFalse(Files.exists(copy));
        assertTrue(Files.exists(refused), "another file's verdict stays");
    }

    @Test
    void theEtagIsTheCopysOwnAndNeverTheRowsForm() throws Exception {
        RepoFileInfo file = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));
        String etag = TestDataPdfStamp.etag(stamp.stamped(file).orElseThrow());

        assertTrue(etag.matches("W/\"testdata_[0-9a-f]{16}_v" + TestDataPdfStamp.VERSION + "_[0-9a-f]{16}\""), etag);
        assertNotEquals(file.etag(), etag);
        assertFalse(etag.matches("W/\"\\d+_\\d+\""), "the row's form: " + etag);
    }

    @Test
    void aLongFileNameGivesAShortCopyName() {
        String name = "x".repeat(250) + ".pdf";
        RepoFileInfo file = new RepoFileInfo("messages/f/" + name, "messages/f", name, 10, null,
                Instant.EPOCH, Instant.ofEpochMilli(1234), null);

        String copyName = RepoCache.testDataCopyName(file, TestDataPdfStamp.VERSION);
        assertTrue(copyName.length() < 60, copyName);
        assertTrue(copyName.endsWith("_v" + TestDataPdfStamp.VERSION + "_u1234-10.pdf"),"a row without a hash is named by its time and size: "
                + copyName);
    }

    @Test
    void onlyAPdfNameIsAPdf() {
        assertTrue(TestDataPdfStamp.isPdf("notice.pdf"));
        assertTrue(TestDataPdfStamp.isPdf("NOTICE.PDF"));
        assertFalse(TestDataPdfStamp.isPdf("notice.pdf.txt"));
        assertFalse(TestDataPdfStamp.isPdf("chart.png"));
        assertFalse(TestDataPdfStamp.isPdf(null));
    }

    // ------------------------------------------------------------------------------------------- //

    /** A row of the mocked store holding the bytes, with their hash as the store computes it */
    private RepoFileInfo row(String path, byte[] bytes) throws Exception {
        String sha = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        int slash = path.lastIndexOf('/');
        RepoFileInfo file = new RepoFileInfo(path, path.substring(0, slash), path.substring(slash + 1), bytes.length,
                sha, Instant.EPOCH, Instant.now(), null);
        rows.put(file, bytes);
        return file;
    }

    /** A PDF of one page of each size, each saying its number */
    static byte[] pdf(Rectangle... sizes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(sizes[0]);
        PdfWriter.getInstance(document, out);
        document.open();
        for (int i = 0; i < sizes.length; i++) {
            if (i > 0) {
                document.setPageSize(sizes[i]);
                document.newPage();
            }
            document.add(new Paragraph("Page " + (i + 1)));
        }
        document.close();
        return out.toByteArray();
    }

    /** The PDF with one page turned by the degrees */
    private static byte[] rotate(byte[] pdf, int page, int degrees) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        reader.getPageN(page).put(PdfName.ROTATE, new PdfNumber(degrees));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PdfStamper(reader, out).close();
        reader.close();
        return out.toByteArray();
    }

    /** The PDF with the marker and nothing else, as a render of a deployment that is not production carries it */
    private static byte[] markOnly(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        int pages = reader.getNumberOfPages();
        reader.close();
        return markOnly(pdf, pages);
    }

    /** The PDF with nothing but a marker that names the given number of pages */
    private static byte[] markOnly(byte[] pdf, int pages) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfStamper stamper = new PdfStamper(reader, out);
        TestDataPdfMark.writeMarker(stamper, pages);
        stamper.close();
        reader.close();
        return out.toByteArray();
    }

    /** The temporary files left in the folder */
    private static List<Path> temporaryFiles(Path folder) throws Exception {
        try (var files = Files.list(folder)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".tmp")).toList();
        }
    }

    /** The PDF encrypted with an owner password, and the user password when one is given */
    private static byte[] encrypt(byte[] pdf, String userPassword) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfStamper stamper = new PdfStamper(reader, out);
        stamper.setEncryption(userPassword == null ? null : userPassword.getBytes(StandardCharsets.UTF_8),
                "owner".getBytes(StandardCharsets.UTF_8), PdfWriter.ALLOW_PRINTING, PdfWriter.ENCRYPTION_AES_128);
        stamper.close();
        reader.close();
        return out.toByteArray();
    }

    // ------------------------------------------------------------------------------------------- //
    // The wait for a turn

    @Test
    void aRequestWhoseTurnDoesNotComeIsToldToComeBackAndNothingIsRemembered() throws Exception {
        RepoFileInfo file = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));
        stamp.maxWait = Duration.ofMillis(50);
        stamp.stampings.acquire(TestDataPdfStamp.MAX_STAMPINGS);

        TestDataPdfStamp.StampingBusyException busy =
                assertThrows(TestDataPdfStamp.StampingBusyException.class, () -> stamp.stamped(file));

        assertEquals(503, busy.getStatusCode().value());
        assertEquals("10", busy.getHeaders().getFirst("Retry-After"));
        assertFalse(Files.exists(TestDataPdfStamp.refusedMarker(cache.testDataCopyFor(file, TestDataPdfStamp.VERSION))),
                "a busy server says nothing about the PDF");

        stamp.stampings.release(TestDataPdfStamp.MAX_STAMPINGS);
        assertTrue(stamp.stamped(file).isPresent(), "the next request makes the copy");
    }

    @Test
    void aRequestWaitsNoLongerForAnotherRequestOfTheSameFile() throws Exception {
        RepoFileInfo file = row("messages/a/ab/uid/1/notice.pdf", pdf(PageSize.A4));
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        doAnswer(call -> {
            reading.countDown();
            goOn.await();
            return rows.get(file);
        }).when(store).readAll(file);
        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            Future<Optional<Path>> first = other.submit(() -> stamp.stamped(file));
            try {
                reading.await();
                stamp.maxWait = Duration.ofMillis(50);
                assertThrows(TestDataPdfStamp.StampingBusyException.class, () -> stamp.stamped(file));
            } finally {
                goOn.countDown();
            }
            assertTrue(first.get().isPresent());
        }
    }
}
