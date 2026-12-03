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
package org.niord.core.script.pdf;

import com.itextpdf.text.Document;
import com.itextpdf.text.PageSize;
import com.itextpdf.text.Paragraph;
import com.itextpdf.text.Rectangle;
import com.itextpdf.text.pdf.PdfArray;
import com.itextpdf.text.pdf.PdfName;
import com.itextpdf.text.pdf.PdfNumber;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.PdfStamper;
import com.itextpdf.text.pdf.PdfWriter;
import com.itextpdf.text.pdf.parser.ImageRenderInfo;
import com.itextpdf.text.pdf.parser.PdfReaderContentParser;
import com.itextpdf.text.pdf.parser.RenderListener;
import com.itextpdf.text.pdf.parser.TextRenderInfo;
import com.itextpdf.text.pdf.parser.Vector;
import org.junit.jupiter.api.Test;
import org.niord.core.TestDataLabel;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The test-data mark ({@link TestDataPdfMark}) on the PDFs {@link HtmlToPdfRenderer} renders when asked to, and on a
 * PDF that is stamped. The tests read back, with iText's parser, every run of text each page draws and where it draws
 * it: the watermark is one run of {@link TestDataLabel#SHORT} per page, along the page's diagonal through its centre.
 */
class TestDataPdfMarkTest {

    /** A run of text a page draws: its text, and the start and end of its baseline, in the page's own coordinates */
    private record TextRun(String text, float x1, float y1, float x2, float y2) {
        float midX() {
            return (x1 + x2) / 2;
        }

        float midY() {
            return (y1 + y2) / 2;
        }
    }

    /** Returns the runs of text every page of the PDF draws, page by page */
    private static List<List<TextRun>> runsByPage(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            List<List<TextRun>> pages = new ArrayList<>();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                List<TextRun> runs = new ArrayList<>();
                new PdfReaderContentParser(reader).processContent(page, new RenderListener() {
                    @Override public void beginTextBlock() { }
                    @Override public void endTextBlock() { }
                    @Override public void renderImage(ImageRenderInfo info) { }
                    @Override public void renderText(TextRenderInfo info) {
                        Vector start = info.getBaseline().getStartPoint();
                        Vector end = info.getBaseline().getEndPoint();
                        runs.add(new TextRun(info.getText(), start.get(Vector.I1), start.get(Vector.I2),
                                end.get(Vector.I1), end.get(Vector.I2)));
                    }
                });
                pages.add(runs);
            }
            return pages;
        } finally {
            reader.close();
        }
    }

    private static List<TextRun> watermarks(List<TextRun> runs) {
        return runs.stream().filter(r -> r.text().equals(TestDataLabel.SHORT)).toList();
    }

    private static boolean isMarked(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return TestDataPdfMark.isMarked(reader);
        } finally {
            reader.close();
        }
    }

    /** The marker's value in the PDF's document information, and its number of pages */
    private static String[] markerAndPages(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return new String[] { reader.getInfo().get(TestDataPdfMark.MARKER_KEY),
                    Integer.toString(reader.getNumberOfPages()) };
        } finally {
            reader.close();
        }
    }

    private static byte[] render(String html, Boolean testDataMark) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.HtmlToPdfRendererBuilder builder = HtmlToPdfRenderer.newBuilder().html(html).pdf(out);
        if (testDataMark != null) {
            builder.testDataMark(testDataMark);
        }
        builder.build().render();
        return out.toByteArray();
    }

    /** A document of the given number of pages, each starting with "Page n" */
    private static String pages(int count) {
        StringBuilder html = new StringBuilder("<html><head><style>@page { size: A4 portrait; }</style></head><body>");
        for (int page = 1; page <= count; page++) {
            if (page > 1) {
                html.append("<div style=\"page-break-before: always\"></div>");
            }
            html.append("<p>Page ").append(page).append("</p>");
        }
        return html.append("</body></html>").toString();
    }

    /** Asserts that the run goes through the centre of the given area, rising along its diagonal */
    private static void assertAlongTheDiagonal(TextRun run, Rectangle area) {
        float centreX = area.getLeft() + area.getWidth() / 2;
        float centreY = area.getBottom() + area.getHeight() / 2;
        // The baseline lies half the capital height from the centre, across the diagonal
        assertTrue(Math.hypot(run.midX() - centreX, run.midY() - centreY) < 0.1 * Math.min(area.getWidth(), area.getHeight()),
                "centred on the page: " + run + " on " + area);
        double angle = Math.toDegrees(Math.atan2(run.y2() - run.y1(), run.x2() - run.x1()));
        assertEquals(Math.toDegrees(Math.atan2(area.getHeight(), area.getWidth())), angle, 1,
                "along the diagonal: " + run + " on " + area);
        assertTrue(Math.hypot(run.x2() - run.x1(), run.y2() - run.y1()) > 0.5 * Math.hypot(area.getWidth(), area.getHeight()),
                "large: " + run);
    }

    // ------------------------------------------------------------------ rendered PDFs

    @Test
    void everyPageOfAMarkedRenderCarriesOneWatermarkTheLastIncluded() throws Exception {
        for (int count : new int[] { 1, 2, 5 }) {
            byte[] pdf = render(pages(count), true);

            List<List<TextRun>> pages = runsByPage(pdf);
            assertEquals(count, pages.size());
            for (int page = 0; page < count; page++) {
                List<TextRun> runs = pages.get(page);
                assertEquals(1, watermarks(runs).size(), "page " + (page + 1) + " of " + count + ": " + runs);
                String text = String.join("", runs.stream().map(TextRun::text).toList()).replace(" ", "");
                assertTrue(text.contains("Page" + (page + 1)), "the page's own content is kept: " + runs);
            }
            assertTrue(isMarked(pdf), "the document carries the marker");
            // The page event counts the pages it marked and writes the count as the document closes
            assertEquals(Integer.toString(count), markerAndPages(pdf)[0], "the marker names the pages marked");
        }
    }

    @Test
    void theWatermarkCrossesEachPageAlongItsDiagonalWhateverItsSize() throws Exception {
        String html = "<html><head><style>@page { size: A4 landscape; } @page :first { size: A5 portrait; }</style>"
                + "</head><body><p>Small</p><div style=\"page-break-before: always\"></div><p>Wide</p></body></html>";

        byte[] pdf = render(html, true);

        List<List<TextRun>> pages = runsByPage(pdf);
        PdfReader reader = new PdfReader(pdf);
        try {
            assertEquals(2, reader.getNumberOfPages());
            assertTrue(reader.getPageSize(1).getWidth() < reader.getPageSize(1).getHeight(), "page 1 is portrait");
            assertTrue(reader.getPageSize(2).getWidth() > reader.getPageSize(2).getHeight(), "page 2 is landscape");
            for (int page = 1; page <= 2; page++) {
                List<TextRun> watermarks = watermarks(pages.get(page - 1));
                assertEquals(1, watermarks.size(), pages.get(page - 1).toString());
                assertAlongTheDiagonal(watermarks.getFirst(), reader.getPageSize(page));
            }
        } finally {
            reader.close();
        }
    }

    @Test
    void anEncryptedRenderIsMarkedToo() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .html(pages(2))
                .encrypt("pw")
                .testDataMark(true)
                .pdf(out)
                .build()
                .render();

        List<List<TextRun>> pages = runsByPage(out.toByteArray());
        assertEquals(2, pages.size());
        for (List<TextRun> runs : pages) {
            assertEquals(1, watermarks(runs).size(), runs.toString());
        }
        assertTrue(isMarked(out.toByteArray()));
        assertEquals("2", markerAndPages(out.toByteArray())[0], "the marker, encrypted with the document, names its pages");
    }

    @Test
    void aMarkerThatNamesAnotherPageCountDoesNotMarkThePdf() throws Exception {
        byte[] pdf = render(pages(3), true);
        String[] marked = markerAndPages(pdf);
        assertEquals(marked[1], marked[0]);

        // Pages added to the marked render, its document information kept, as a merge leaves it
        PdfReader reader = new PdfReader(pdf);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfStamper stamper = new PdfStamper(reader, out);
        stamper.insertPage(4, PageSize.A4);
        stamper.close();
        reader.close();

        assertEquals("3", markerAndPages(out.toByteArray())[0], "the marker is kept");
        assertFalse(isMarked(out.toByteArray()), "but names three pages of four");
    }

    @Test
    void anUnmarkedRenderCarriesNeitherTheWatermarkNorTheMarker() throws Exception {
        for (Boolean testDataMark : new Boolean[] { null, false }) {
            byte[] pdf = render(pages(3), testDataMark);

            for (List<TextRun> runs : runsByPage(pdf)) {
                assertTrue(runs.stream().noneMatch(r -> r.text().contains(TestDataLabel.SHORT)), runs.toString());
            }
            assertFalse(isMarked(pdf));
            assertFalse(new String(pdf, StandardCharsets.ISO_8859_1).contains(TestDataPdfMark.MARKER_KEY),
                    "the marker's key is nowhere in the file");
        }
    }

    // ------------------------------------------------------------------ stamped PDFs

    /** A PDF of two A4 pages made by iText itself, with a title, as a stored PDF would be */
    private static byte[] storedPdf() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4);
        PdfWriter.getInstance(document, out);
        document.addTitle("Stored notice");
        document.open();
        document.add(new Paragraph("First stored page"));
        document.newPage();
        document.add(new Paragraph("Second stored page"));
        document.close();
        return out.toByteArray();
    }

    private static byte[] stamp(PdfReader reader) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfStamper stamper = new PdfStamper(reader, out);
        new TestDataPdfMark().stamp(reader, stamper);
        stamper.close();
        reader.close();
        return out.toByteArray();
    }

    @Test
    void aStampedPdfCarriesTheWatermarkOnEveryPageTheBannerOnTheFirstAndTheMarker() throws Exception {
        PdfReader original = new PdfReader(storedPdf());
        assertFalse(TestDataPdfMark.isMarked(original), "a PDF that was never stamped is not marked");

        byte[] pdf = stamp(original);

        List<List<TextRun>> pages = runsByPage(pdf);
        assertEquals(2, pages.size());
        PdfReader reader = new PdfReader(pdf);
        try {
            assertTrue(TestDataPdfMark.isMarked(reader));
            assertEquals("2", reader.getInfo().get(TestDataPdfMark.MARKER_KEY), "the marker names the pages stamped");
            assertEquals("Stored notice", reader.getInfo().get("Title"), "the PDF's own document information is kept");
            for (int page = 1; page <= 2; page++) {
                List<TextRun> runs = pages.get(page - 1);
                assertEquals(1, watermarks(runs).size(), runs.toString());
                assertAlongTheDiagonal(watermarks(runs).getFirst(), reader.getPageSize(page));
            }
            TextRun banner = pages.get(0).stream().filter(r -> r.text().equals(TestDataLabel.LONG)).findFirst()
                    .orElseThrow(() -> new AssertionError("no banner on page 1: " + pages.get(0)));
            Rectangle page = reader.getPageSize(1);
            assertTrue(banner.y1() > page.getTop() - 72, "the banner is at the top of the page: " + banner);
            assertEquals(page.getWidth() / 2, banner.midX(), 1, "the banner is centred: " + banner);
            assertTrue(pages.get(1).stream().noneMatch(r -> r.text().equals(TestDataLabel.LONG)),
                    "the banner is on the first page only: " + pages.get(1));
            assertTrue(pages.get(0).stream().anyMatch(r -> r.text().contains("First stored page")));
        } finally {
            reader.close();
        }
    }

    @Test
    void onARotatedPageTheMarkStandsUprightInsideTheShownArea() throws Exception {
        PdfReader original = new PdfReader(storedPdf());
        // The first page is shown turned a quarter clockwise, and only a part of it is shown
        Rectangle crop = new Rectangle(40, 60, 520, 800);
        original.getPageN(1).put(PdfName.ROTATE, new PdfNumber(90));
        original.getPageN(1).put(PdfName.CROPBOX, new PdfArray(new float[] {
                crop.getLeft(), crop.getBottom(), crop.getRight(), crop.getTop() }));

        byte[] pdf = stamp(original);

        List<TextRun> runs = runsByPage(pdf).getFirst();
        TextRun banner = runs.stream().filter(r -> r.text().equals(TestDataLabel.LONG)).findFirst()
                .orElseThrow(() -> new AssertionError("no banner: " + runs));
        // Turned a quarter clockwise, a line that reads across the shown page runs up the page's own coordinates,
        // and the top of the shown page is the left-hand side of the crop box
        assertEquals(banner.x1(), banner.x2(), 0.5, "the banner reads across the shown page: " + banner);
        assertTrue(banner.y2() > banner.y1(), "the banner reads left to right on the shown page: " + banner);
        assertTrue(banner.x1() > crop.getLeft() && banner.x1() < crop.getLeft() + 72,
                "the banner is at the top of the shown page: " + banner);
        assertEquals(crop.getBottom() + crop.getHeight() / 2, banner.midY(), 1, "the banner is centred: " + banner);
        TextRun watermark = watermarks(runs).getFirst();
        for (TextRun run : List.of(banner, watermark)) {
            assertTrue(run.x1() > crop.getLeft() && run.x1() < crop.getRight()
                    && run.x2() > crop.getLeft() && run.x2() < crop.getRight()
                    && run.y1() > crop.getBottom() && run.y1() < crop.getTop()
                    && run.y2() > crop.getBottom() && run.y2() < crop.getTop(), "inside the shown area: " + run);
        }
        assertTrue(Math.hypot(watermark.midX() - (crop.getLeft() + crop.getWidth() / 2),
                watermark.midY() - (crop.getBottom() + crop.getHeight() / 2)) < 0.1 * crop.getWidth(),
                "the watermark is centred on the shown area: " + watermark);
    }
}
