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
package org.niord.core.script.pdf;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.itextpdf.text.pdf.BaseFont;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.parser.ExtRenderListener;
import com.itextpdf.text.pdf.parser.ImageRenderInfo;
import com.itextpdf.text.pdf.parser.Path;
import com.itextpdf.text.pdf.parser.PathConstructionRenderInfo;
import com.itextpdf.text.pdf.parser.PathPaintingRenderInfo;
import com.itextpdf.text.pdf.parser.PdfReaderContentParser;
import com.itextpdf.text.pdf.parser.PdfTextExtractor;
import com.itextpdf.text.pdf.parser.RenderListener;
import com.itextpdf.text.pdf.parser.TextRenderInfo;
import com.itextpdf.text.pdf.parser.Vector;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.niord.test.http.HttpStub;
import org.niord.test.http.HttpStub.StubResponse;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Framework-neutral Tier-1 unit tests for {@link HtmlToPdfRenderer}.
 * <p>
 * {@code HtmlToPdfRenderer} turns HTML into a real PDF using flying-saucer (the
 * {@code org.xhtmlrenderer.*} package) and openPDF, both of which are on the classpath. These tests
 * exercise the public builder API and {@link HtmlToPdfRenderer#render()} end-to-end against a
 * {@link ByteArrayOutputStream} (and a temp {@link File}) sink, then assert that the produced bytes are
 * a structurally valid PDF by checking for the {@code "%PDF"} magic-number header. They also cover the
 * builder validation contract ("No HTML defined" / "No PDF output defined"), SVG embedding, the
 * namespaced-tag clean-up path, the {@code html(InputStream)} classpath overload, and PDF encryption.
 * <p>
 * The renderer loads images and style sheets from the base URI's origin only ({@link SameOriginUserAgent}):
 * two {@link HttpStub}s on different ports play the backend's own origin and another host, and the tests
 * assert which of them was asked for what.
 * <p>
 * A document that shows a map image carries the map credit on every page, beside the footer that pdf.css
 * places; the tests read the text and where it is drawn back out of the PDF with iText's parser.
 * <p>
 * pdf.css names the embedded font of the backend first; the tests read the signs a PDF reader's own Helvetica lacks
 * out of the PDF, in each of the four cuts, and the one warning for the characters the embedded font lacks too.
 * <p>
 * Unlike the prior assertion-free {@code SvgReportTest} (which merely rendered a PDF to disk without ever
 * checking the result), every test here makes a strong assertion on the produced PDF bytes, so the tests
 * actually validate that real, non-empty PDF output was generated.
 * <p>
 * The renderer and its builder are plain library code with no Quarkus, database or DI dependency, so
 * these tests survive a later Quarkus-to-Spring migration unchanged.
 */
public class HtmlToPdfRendererTest {

    /** Asserts that the given bytes are a non-empty PDF, i.e. they start with the ASCII magic number "%PDF". */
    private void assertIsPdf(byte[] b) {
        Assertions.assertTrue(b.length > 0, "PDF output must be non-empty");
        Assertions.assertTrue(b.length >= 4, "PDF output must contain the 4-byte '%PDF' header");
        Assertions.assertEquals('%', b[0]);
        Assertions.assertEquals('P', b[1]);
        Assertions.assertEquals('D', b[2]);
        Assertions.assertEquals('F', b[3]);
    }

    @Test
    public void rendersSimpleHtmlToValidPdf() throws Exception {
        // A basic HTML document renders to bytes carrying the "%PDF" header.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .html("<html><body><h1>Hi</h1></body></html>")
                .pdf(out)
                .build()
                .render();
        assertIsPdf(out.toByteArray());
    }

    @Test
    public void rendersInlineSvgToValidPdfWithoutCrashing() throws Exception {
        // Embedding an inline SVG (with the required svg{display:inline-block} style) yields a valid, non-empty PDF.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String html = "<html><head><style>svg{display:inline-block;}</style></head><body>"
                + "<svg width=\"100\" height=\"100\" xmlns=\"http://www.w3.org/2000/svg\">"
                + "<circle cx=\"50\" cy=\"50\" r=\"40\" fill=\"yellow\"></circle></svg>"
                + "</body></html>";
        HtmlToPdfRenderer.newBuilder()
                .html(html)
                .pdf(out)
                .build()
                .render();
        byte[] bytes = out.toByteArray();
        Assertions.assertTrue(bytes.length > 0, "SVG PDF output must be non-empty");
        assertIsPdf(bytes);
    }

    @Test
    public void aDrawingThatCannotBeDrawnCostsItselfOnly() throws Exception {
        // A path the drawing library cannot read, and a drawing that would load another file: the text after stays.
        for (String content : List.of("<path d=\"not a path\"></path>",
                "<image width=\"9\" height=\"9\" xlink:href=\"missing.png\" xmlns:xlink=\"http://www.w3.org/1999/xlink\"></image>")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            HtmlToPdfRenderer.newBuilder()
                    .html("<html><head><style>svg{display:inline-block;}</style></head><body><p>before</p>"
                            + "<svg width=\"100\" height=\"100\" xmlns=\"http://www.w3.org/2000/svg\">" + content + "</svg>"
                            + "<p>after</p></body></html>")
                    .pdf(out)
                    .build()
                    .render();
            PdfReader reader = new PdfReader(out.toByteArray());
            try {
                String text = PdfTextExtractor.getTextFromPage(reader, 1);
                Assertions.assertTrue(text.contains("before") && text.contains("after"), text);
            } finally {
                reader.close();
            }
        }
    }

    @Test
    public void rendersHtmlFromInputStreamClasspathResourceToValidPdf() throws Exception {
        // The html(InputStream) overload reads a classpath resource (/svg.html) and renders it to a valid PDF.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .html(getClass().getResourceAsStream("/svg.html"))
                .pdf(out)
                .build()
                .render();
        assertIsPdf(out.toByteArray());
    }

    @Test
    public void stripsNamespacedTagsAndRendersValidPdf() throws Exception {
        // cleanUpHtml() removes namespaced tags like "<o:p>...</o:p>", so the document still renders to a valid PDF.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .html("<html><body><p>before<o:p>junk</o:p>after</p></body></html>")
                .pdf(out)
                .build()
                .render();
        assertIsPdf(out.toByteArray());
    }

    @Test
    public void encryptedPdfStillCarriesPdfHeaderAndIsNonEmpty() throws Exception {
        // encrypt("pw") produces an encrypted PDF that still starts with the "%PDF" header and is non-empty.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .html("<html><body>secret</body></html>")
                .encrypt("pw")
                .pdf(out)
                .build()
                .render();
        byte[] bytes = out.toByteArray();
        Assertions.assertTrue(bytes.length > 0, "Encrypted PDF output must be non-empty");
        assertIsPdf(bytes);
    }

    @Test
    public void pdfFileOverloadWritesValidPdfFile() throws Exception {
        // The pdf(File) overload writes the rendered PDF to disk: the file is non-empty and begins with "%PDF".
        File tmp = File.createTempFile("htmlpdf", ".pdf");
        tmp.deleteOnExit();
        HtmlToPdfRenderer.newBuilder()
                .html("<html><body><h1>File</h1></body></html>")
                .pdf(tmp)
                .build()
                .render();
        Assertions.assertTrue(tmp.length() > 0, "PDF file must be non-empty");
        byte[] header = new byte[4];
        try (FileInputStream in = new FileInputStream(tmp)) {
            int read = in.read(header);
            Assertions.assertEquals(4, read, "Expected to read 4 header bytes");
        }
        Assertions.assertEquals('%', header[0]);
        Assertions.assertEquals('P', header[1]);
        Assertions.assertEquals('D', header[2]);
        Assertions.assertEquals('F', header[3]);
    }

    // ------------------------------------------------------------------
    // Resources are loaded from the base URI's origin only
    // ------------------------------------------------------------------

    /** A 2x2 PNG, so an image the renderer does load decodes */
    private static byte[] png() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    /** Renders the HTML against the base URI and asserts that a PDF came out */
    private void render(String html, String baseUri) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .baseUri(baseUri)
                .html(html)
                .pdf(out)
                .build()
                .render();
        assertIsPdf(out.toByteArray());
    }

    @Test
    public void rootRelativeImagesAndStyleSheetsAreLoadedFromTheBaseUri() throws Exception {
        byte[] png = png();
        try (HttpStub own = HttpStub.start()) {
            own.respond(req -> req.path().endsWith(".css")
                    ? StubResponse.bytes("text/css", "p { color: red; }".getBytes(StandardCharsets.UTF_8))
                    : StubResponse.bytes("image/png", png));

            render("<html><head><link rel=\"stylesheet\" type=\"text/css\" href=\"/css/templates/pdf.css\"/></head>"
                    + "<body><img src=\"/img/company-logo.png\"/></body></html>", own.baseUrl());

            Assertions.assertNotNull(own.firstRequestForPath("/css/templates/pdf.css"), "the style sheet is loaded");
            Assertions.assertNotNull(own.firstRequestForPath("/img/company-logo.png"), "the image is loaded");
        }
    }

    @Test
    public void resourcesOnAnotherOriginAreNotLoadedAndThePdfStillRenders() throws Exception {
        byte[] png = png();
        try (HttpStub own = HttpStub.start(); HttpStub other = HttpStub.start()) {
            own.respondBytes("image/png", png);
            other.respondBytes("image/png", png);

            render("<html><head><link rel=\"stylesheet\" type=\"text/css\" href=\"" + other.baseUrl() + "/x.css\"/></head>"
                    + "<body><p>text</p><img src=\"" + other.baseUrl() + "/internal.png\"/>"
                    + "<img src=\"file:///etc/hosts\"/></body></html>", own.baseUrl());

            Assertions.assertEquals(0, other.requestCount(), "nothing is requested from another origin");
        }
    }

    @Test
    public void aRedirectToAnotherOriginIsNotFollowed() throws Exception {
        byte[] png = png();
        try (HttpStub own = HttpStub.start(); HttpStub other = HttpStub.start()) {
            own.respondWith(StubResponse.redirect(302, other.baseUrl() + "/internal.png"));
            other.respondBytes("image/png", png);

            render("<html><body><img src=\"/rest/message-map-image/1.png\"/></body></html>", own.baseUrl());

            Assertions.assertNotNull(own.firstRequestForPath("/rest/message-map-image/1.png"));
            Assertions.assertEquals(0, other.requestCount(), "the redirect off the origin is not followed");
        }
    }

    @Test
    public void aRedirectWithinTheOriginIsFollowed() throws Exception {
        byte[] png = png();
        try (HttpStub own = HttpStub.start()) {
            // The backend's own thumbnail endpoints redirect to file-type icons under /img
            own.respond(req -> req.path().startsWith("/rest/")
                    ? StubResponse.redirect(302, "/img/filetypes/pdf.png")
                    : StubResponse.bytes("image/png", png));

            render("<html><body><img src=\"/rest/repo/thumb/messages/1/a.pdf\"/></body></html>", own.baseUrl());

            Assertions.assertNotNull(own.firstRequestForPath("/img/filetypes/pdf.png"),
                    "the icon the redirect names is loaded");
        }
    }

    @Test
    public void anExternalImageInsideInlineSvgIsNotLoaded() throws Exception {
        try (HttpStub own = HttpStub.start(); HttpStub other = HttpStub.start()) {
            other.respondBytes("image/png", png());

            render("<html><head><style>svg{display:inline-block;}</style></head><body>"
                    + "<svg width=\"100\" height=\"100\" xmlns=\"http://www.w3.org/2000/svg\""
                    + " xmlns:xlink=\"http://www.w3.org/1999/xlink\">"
                    + "<image x=\"0\" y=\"0\" width=\"10\" height=\"10\" xlink:href=\"" + other.baseUrl() + "/svg.png\""
                    + " href=\"" + other.baseUrl() + "/svg.png\"></image></svg>"
                    + "</body></html>", own.baseUrl());

            Assertions.assertEquals(0, other.requestCount(), "the SVG renderer loads nothing from another origin");
        }
    }

    @Test
    public void withoutABaseUriNothingIsLoaded() throws Exception {
        try (HttpStub other = HttpStub.start()) {
            other.respondBytes("image/png", png());

            render("<html><body><img src=\"" + other.baseUrl() + "/x.png\"/><img src=\"relative.png\"/></body></html>", null);

            Assertions.assertEquals(0, other.requestCount());
        }
    }

    // ------------------------------------------------------------------
    // The embedded font of the printed documents, and the highlight
    // ------------------------------------------------------------------

    /** Signs a PDF reader's own Helvetica has not: >=, <=, the minus sign, prime, double prime, arrow, almost equal */
    private static final String SIGNS = "\u2265 \u2264 \u2212 \u2032 \u2033 \u2192 \u2248";

    /** The Danish letters, and signs that a reader's own Helvetica has too */
    private static final String LETTERS = "\u00e6\u00f8\u00e5 \u00c6\u00d8\u00c5 \u00b0 \u00bd \u00b1 \u00d7 \u20ac \u2013";

    /** Renders the body with the page style of a message report */
    private byte[] renderReport(String body) throws Exception {
        try (HttpStub own = ownOrigin()) {
            return renderWithMapCredit("<html>" + REPORT_HEAD + "<body>" + body + "</body></html>", own.baseUrl(), "");
        }
    }

    /** Renders the body as {@link #renderReport}, and returns the warnings the renderer logged */
    private List<String> warningsOf(String body) throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(HtmlToPdfRenderer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            renderReport(body);
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    public void theSignsOfAMessageArePrintedInEveryCut() throws Exception {
        String text = LETTERS + " " + SIGNS;
        byte[] pdf = renderReport("<p>normal " + text + "</p><p><b>bold " + text + "</b></p>"
                + "<p><i>italic " + text + "</i></p><p><b><i>both " + text + "</i></b></p>");

        String page = pageTexts(pdf).getFirst();
        for (String cut : List.of("normal", "bold", "italic", "both")) {
            Assertions.assertTrue(page.contains(cut + " " + text), cut + " " + text + " is not in:\n" + page);
        }

        PdfReader reader = new PdfReader(pdf);
        try {
            List<String> fonts = BaseFont.getDocumentFonts(reader).stream()
                    .map(font -> ((String) font[0]).replaceFirst("^[A-Z]{6}\\+", "")).sorted().toList();
            Assertions.assertEquals(List.of("LiberationSans", "LiberationSans-Bold", "LiberationSans-BoldItalic",
                    "LiberationSans-Italic"), fonts, "the text is set in the four cuts of the embedded font alone");
        } finally {
            reader.close();
        }
    }

    @Test
    public void theSignsOfATextMarkedAsCodeArePrinted() throws Exception {
        // The renderer's own style sheet sets these in the reader's Courier, which lacks the signs as Helvetica does
        for (String tag : List.of("pre", "code", "tt", "kbd", "samp")) {
            String text = tag + " " + LETTERS + " " + SIGNS;
            String page = pageTexts(renderReport("<" + tag + ">" + text + "</" + tag + ">")).getFirst();
            Assertions.assertTrue(page.contains(text), text + " is not in:\n" + page);
        }
    }

    @Test
    public void aCodeBlockKeepsItsLinesAndItsSpaces() throws Exception {
        List<TextRun> runs = firstPageRuns(renderReport(
                "<pre><code>buoy A   5 m\n  buoy BB  7 m\n\nlast</code></pre><p>after</p>"));

        TextRun first = run(runs, "buoy A   5 m");
        TextRun second = run(runs, "  buoy BB  7 m");
        Assertions.assertTrue(second.baseline() < first.baseline() - 5, "a line of its own: " + runs);
        Assertions.assertEquals(2 * (first.baseline() - second.baseline()),
                second.baseline() - run(runs, "last").baseline(), 0.5, "the empty line stays: " + runs);
    }

    @Test
    public void aLongLineOfACodeBlockGoesOnInTheNextLineInsideThePage() throws Exception {
        List<TextRun> runs = firstPageRuns(renderReport("<pre>" + "position ".repeat(60) + "end</pre>"));

        // A4 is 595 points wide, with a margin of 1 cm
        for (TextRun run : runs) {
            Assertions.assertTrue(run.right() < 595 - 28, "inside the margin: " + run);
        }
        Assertions.assertTrue(run(runs, "end").baseline() < runs.getFirst().baseline() - 5, runs.toString());
    }

    @Test
    public void aNonBreakingHyphenIsPrintedAsAHyphen() throws Exception {
        // The embedded font has no U+2011, and neither have the fonts of a PDF reader
        for (String font : List.of("", " style=\"font-family: Helvetica\"")) {
            String body = "<p" + font + ">NW\u2011123\u201126</p>";
            Assertions.assertTrue(pageTexts(renderReport(body)).getFirst().contains("NW-123-26"), body);
            Assertions.assertEquals(List.of(), warningsOf(body));
        }
    }

    @Test
    public void aLineDoesNotBreakAtANonBreakingHyphen() throws Exception {
        // The box holds "bbbb-" and a little more, never the whole of the second word
        String box = "<div style=\"width: 50px\">aaaa bbbb%scccc</div>";

        String broken = pageTexts(renderReport(box.formatted("-"))).getFirst();
        Assertions.assertTrue(broken.contains("bbbb-\ncccc"), "a plain hyphen ends the line: " + broken);
        String kept = pageTexts(renderReport(box.formatted("\u2011"))).getFirst();
        Assertions.assertTrue(kept.contains("bbbb-cccc"), "the word stays whole: " + kept);
    }

    @Test
    public void theLinesOfAPrintedTextKeepTheHeightOfHelvetica() throws Exception {
        // The embedded font's own line height is another, which would change where every printed document breaks
        List<TextRun> runs = firstPageRuns(renderReport("<div>first</div><div><b>second</b></div><div>third</div>"));

        float twoLines = run(runs, "first").baseline() - run(runs, "third").baseline();
        // 12px is 9pt; Helvetica's line is 1.156 of it
        Assertions.assertEquals(2 * 9 * 1.156, twoLines, 0.4, "the height of two lines");
    }

    @Test
    public void aStruckTextIsStruckThroughAndAnUnderlineIsBelowTheText() throws Exception {
        // 100px is 75pt; the letters without ascenders are about half of that tall
        for (String tag : List.of("s", "u")) {
            byte[] pdf = renderReport("<p style=\"font-size: 100px\"><" + tag + ">xxx</" + tag + "></p>");
            float baseline = run(firstPageRuns(pdf), "xxx").baseline();
            Bar bar = firstPageBars(pdf).getFirst();
            float bottom = bar.bottom() - baseline;
            float top = bar.top() - baseline;

            Assertions.assertTrue(top - bottom > 2 && top - bottom < 8, tag + " is a thin line: " + bottom + " to " + top);
            if ("s".equals(tag)) {
                Assertions.assertTrue(bottom > 10 && top < 30, "the line crosses the letters: " + bottom + " to " + top);
            } else {
                Assertions.assertTrue(bottom > -16 && top < 0, "the line is just below the letters: " + bottom + " to " + top);
            }
        }
    }

    /** The lower and upper edge of a filled shape on the page, in points from the bottom */
    private record Bar(float bottom, float top) {
    }

    /** Returns the filled shapes of the first page */
    private static List<Bar> firstPageBars(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            List<Bar> bars = new ArrayList<>();
            List<Float> heights = new ArrayList<>();
            new PdfReaderContentParser(reader).processContent(1, new ExtRenderListener() {
                @Override public void beginTextBlock() { }
                @Override public void endTextBlock() { }
                @Override public void renderImage(ImageRenderInfo info) { }
                @Override public void renderText(TextRenderInfo info) { }
                @Override public void clipPath(int rule) { }
                @Override public void modifyPath(PathConstructionRenderInfo info) {
                    List<Float> points = info.getSegmentData();
                    if (points != null && info.getOperation() != PathConstructionRenderInfo.RECT) {
                        for (int i = 0; i < points.size(); i += 2) {
                            heights.add(new Vector(points.get(i), points.get(i + 1), 1).cross(info.getCtm()).get(Vector.I2));
                        }
                    }
                }
                @Override public Path renderPath(PathPaintingRenderInfo info) {
                    if ((info.getOperation() & PathPaintingRenderInfo.FILL) != 0 && !heights.isEmpty()) {
                        bars.add(new Bar(Collections.min(heights), Collections.max(heights)));
                    }
                    heights.clear();
                    return null;
                }
            });
            return bars;
        } finally {
            reader.close();
        }
    }

    @Test
    public void theCharactersNoFontHasAreNamedInOneWarning() throws Exception {
        List<String> warnings = warningsOf("<p>\u4e2d and \u4e2d again, \u6587</p><p>\u4e2d \u2265 \u00e6</p>");

        Assertions.assertEquals(1, warnings.size(), "one line for the document: " + warnings);
        String warning = warnings.getFirst();
        Assertions.assertTrue(warning.contains("U+4E2D") && warning.contains("U+6587"), warning);
        Assertions.assertEquals(warning.indexOf("U+4E2D"), warning.lastIndexOf("U+4E2D"), "named once: " + warning);
        Assertions.assertFalse(warning.contains("U+2265") || warning.contains("U+00E6"), warning);
    }

    @Test
    public void aTextOfNothingButASignTheChosenFontLacksIsNamedWithTheFont() throws Exception {
        // A template may still name a font every PDF reader has, which is not embedded
        List<String> warnings = warningsOf("<p style=\"font-family: Helvetica\"><b>\u2265</b></p>");

        Assertions.assertEquals(List.of("The PDF leaves out characters its fonts do not have: "
                + "U+2265 GREATER-THAN OR EQUAL TO (Helvetica-Bold)"), warnings);
    }

    @Test
    public void aLongListOfCharactersNoFontHasIsCut() throws Exception {
        String many = "\u4e00\u4e01\u4e02\u4e03\u4e04\u4e05\u4e06\u4e07\u4e08\u4e09\u4e0a\u4e0b\u4e0c\u4e0d\u4e0e\u4e0f"
                + "\u4e10\u4e11\u4e12\u4e13\u4e14\u4e15";
        List<String> warnings = warningsOf("<p>" + many + "</p>");

        Assertions.assertEquals(1, warnings.size(), "one line for the document: " + warnings);
        Assertions.assertTrue(warnings.getFirst().endsWith("and 2 more"), warnings.getFirst());
        Assertions.assertFalse(warnings.getFirst().contains("U+4E14"), warnings.getFirst());
    }

    @Test
    public void aTextTheFontHasLogsNoWarning() throws Exception {
        Assertions.assertEquals(List.of(), warningsOf("<p>" + LETTERS + " " + SIGNS + "&nbsp;soft&shy;hyphen</p>"));
    }

    @Test
    public void aHighlightedTextIsHighlighted() throws Exception {
        Assertions.assertTrue(pageContent(renderReport("<p>a <mark>word</mark></p>")).contains("1 1 0 rg"),
                "the yellow background of the word is drawn");
        Assertions.assertFalse(pageContent(renderReport("<p>a word</p>")).contains("1 1 0 rg"));
    }

    @Test
    public void aHighlightLeavesTheLineAboveReadable() throws Exception {
        byte[] pdf = renderReport("<div>jgpq</div><div><mark>word</mark></div>");

        float above = run(firstPageRuns(pdf), "jgpq").baseline();
        // The letters of the line above reach a fifth of their size, 9pt, below their line
        Assertions.assertTrue(firstPageBars(pdf).getFirst().top() < above - 1.8,
                "the highlight ends at " + firstPageBars(pdf).getFirst().top() + ", the text above stands on " + above);
    }

    /** Returns the drawing instructions of the first page */
    private static String pageContent(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return new String(reader.getPageContent(1), StandardCharsets.ISO_8859_1);
        } finally {
            reader.close();
        }
    }

    // ------------------------------------------------------------------
    // The map credit in the page footer
    // ------------------------------------------------------------------

    private static final String MAP_IMAGE_ADDRESS = "/rest/message-map-image/";
    private static final String CREDIT = "© OpenStreetMap contributors";

    /** The page style of a message report: pdf.css, plus the page size a report template sets */
    private static final String REPORT_HEAD = "<head>"
            + "<link rel=\"stylesheet\" type=\"text/css\" href=\"/css/templates/pdf.css\"/>"
            + "<style type=\"text/css\">@page { size: A4 portrait; }</style>"
            + "</head>";

    /** A footer with a line of text, as the country footers have, placed by pdf.css in the bottom-centre box */
    private static final String FOOTER = "<div class=\"footer\"><div style=\"font-size: 8px\">Footer line</div></div>";

    /** A two-page report body whose second page shows the given image */
    private static String twoPagesShowing(String imageSrc) {
        return "<html>" + REPORT_HEAD + "<body>" + FOOTER
                + "<p>First page</p><div style=\"page-break-after: always\"></div>"
                + "<p>Second page</p><img src=\"" + imageSrc + "\" width=\"120\" height=\"120\"/>"
                + "</body></html>";
    }

    /** Serves pdf.css from the class path and a PNG for every other address */
    private static HttpStub ownOrigin() throws Exception {
        byte[] png = png();
        byte[] pdfCss;
        try (var in = HtmlToPdfRendererTest.class.getResourceAsStream("/META-INF/resources/css/templates/pdf.css")) {
            Assertions.assertNotNull(in, "pdf.css is on the class path");
            pdfCss = in.readAllBytes();
        }
        HttpStub own = HttpStub.start();
        own.respond(req -> req.path().endsWith(".css")
                ? StubResponse.bytes("text/css", pdfCss)
                : StubResponse.bytes("image/png", png));
        return own;
    }

    /** Renders the HTML with the given map credit and returns the PDF */
    private byte[] renderWithMapCredit(String html, String baseUri, String credit) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HtmlToPdfRenderer.newBuilder()
                .baseUri(baseUri)
                .html(html)
                .mapCredit(MAP_IMAGE_ADDRESS, credit)
                .pdf(out)
                .build()
                .render();
        assertIsPdf(out.toByteArray());
        return out.toByteArray();
    }

    /** Returns the text of every page of the PDF */
    private static List<String> pageTexts(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            List<String> pages = new ArrayList<>();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                pages.add(PdfTextExtractor.getTextFromPage(reader, page));
            }
            return pages;
        } finally {
            reader.close();
        }
    }

    /** Where a run of text is drawn on a page, in points from the bottom-left corner */
    private record TextRun(String text, float left, float right, float baseline) {
    }

    /** Returns the runs of text drawn on the first page of the PDF, and its width */
    private static List<TextRun> firstPageRuns(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            List<TextRun> runs = new ArrayList<>();
            new PdfReaderContentParser(reader).processContent(1, new RenderListener() {
                @Override public void beginTextBlock() { }
                @Override public void endTextBlock() { }
                @Override public void renderImage(ImageRenderInfo info) { }
                @Override public void renderText(TextRenderInfo info) {
                    runs.add(new TextRun(info.getText(),
                            info.getBaseline().getStartPoint().get(Vector.I1),
                            info.getBaseline().getEndPoint().get(Vector.I1),
                            info.getBaseline().getStartPoint().get(Vector.I2)));
                }
            });
            return runs;
        } finally {
            reader.close();
        }
    }

    private static TextRun run(List<TextRun> runs, String text) {
        return runs.stream().filter(r -> r.text().contains(text)).findFirst()
                .orElseThrow(() -> new AssertionError("no text '" + text + "' in " + runs));
    }

    @Test
    public void aPdfShowingAMapImageCarriesTheCreditOnEveryPage() throws Exception {
        try (HttpStub own = ownOrigin()) {
            byte[] pdf = renderWithMapCredit(twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png"), own.baseUrl(), CREDIT);

            Assertions.assertNotNull(own.firstRequestForPath(MAP_IMAGE_ADDRESS + "1.png"), "the map image is loaded");
            List<String> pages = pageTexts(pdf);
            Assertions.assertEquals(2, pages.size());
            for (String page : pages) {
                Assertions.assertTrue(page.contains(CREDIT), "every page carries the credit: " + page);
            }
        }
    }

    @Test
    public void theCreditIsSetInTheEmbeddedFont() throws Exception {
        try (HttpStub own = ownOrigin()) {
            byte[] pdf = renderWithMapCredit(twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png"), own.baseUrl(), CREDIT);
            PdfReader reader = new PdfReader(pdf);
            try {
                List<String> fonts = BaseFont.getDocumentFonts(reader).stream()
                        .map(font -> ((String) font[0]).replaceFirst("^[A-Z]{6}\\+", "")).distinct().toList();
                Assertions.assertEquals(List.of("LiberationSans"), fonts, "one font for the text and the credit");
            } finally {
                reader.close();
            }
        }
    }

    @Test
    public void aPdfWithoutAMapImageCarriesNoCredit() throws Exception {
        try (HttpStub own = ownOrigin()) {
            byte[] pdf = renderWithMapCredit(twoPagesShowing("/img/company-logo.png"), own.baseUrl(), CREDIT);

            Assertions.assertNotNull(own.firstRequestForPath("/img/company-logo.png"), "the other image is loaded");
            List<String> pages = pageTexts(pdf);
            Assertions.assertEquals(2, pages.size());
            for (String page : pages) {
                Assertions.assertFalse(page.contains("OpenStreetMap"), "no page carries a credit: " + page);
            }
        }
    }

    @Test
    public void withoutACreditTheMapImageIsRenderedAsItIs() throws Exception {
        try (HttpStub own = ownOrigin()) {
            String html = twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png");

            ByteArrayOutputStream unset = new ByteArrayOutputStream();
            HtmlToPdfRenderer.newBuilder().baseUri(own.baseUrl()).html(html).pdf(unset).build().render();
            byte[] blank = renderWithMapCredit(html, own.baseUrl(), " ");

            for (byte[] pdf : List.of(unset.toByteArray(), blank)) {
                for (String page : pageTexts(pdf)) {
                    Assertions.assertTrue(page.contains("Footer line"), page);
                    Assertions.assertFalse(page.contains("OpenStreetMap"), page);
                }
            }
        }
    }

    @Test
    public void theCreditStandsBesideTheFooterAndLeavesItInPlace() throws Exception {
        try (HttpStub own = ownOrigin()) {
            String html = twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png");

            List<TextRun> without = firstPageRuns(renderWithMapCredit(html, own.baseUrl(), null));
            List<TextRun> with = firstPageRuns(renderWithMapCredit(html, own.baseUrl(), CREDIT));

            // The footer is drawn where it is drawn without the credit (to within layout rounding)
            TextRun before = run(without, "Footer line");
            TextRun footer = run(with, "Footer line");
            Assertions.assertEquals(before.left(), footer.left(), 0.1, "the footer keeps its place: " + footer);
            Assertions.assertEquals(before.right(), footer.right(), 0.1, "the footer keeps its place: " + footer);
            Assertions.assertEquals(before.baseline(), footer.baseline(), 0.1, "the footer keeps its place: " + footer);
            // The credit is on the right of it, level with its first line rather than at the paper edge
            TextRun credit = run(with, "OpenStreetMap");
            Assertions.assertEquals(CREDIT, credit.text());
            Assertions.assertTrue(credit.left() > footer.right(), "the credit is right of the footer: " + credit);
            Assertions.assertEquals(footer.baseline(), credit.baseline(), 1, "the credit is level with the footer: " + credit);
            Assertions.assertTrue(credit.baseline() > 28, "the credit is at least 1 cm above the paper edge: " + credit);
        }
    }

    @Test
    public void aTemplateThatFillsTheBottomRightBoxGetsTheCreditOnTheLeft() throws Exception {
        try (HttpStub own = ownOrigin()) {
            String html = twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png").replace("</head>",
                    "<style type=\"text/css\">@page { @bottom-right { content: \"Printed by the template\"; } }</style></head>");

            List<TextRun> runs = firstPageRuns(renderWithMapCredit(html, own.baseUrl(), CREDIT));

            TextRun template = run(runs, "Printed by the template");
            TextRun credit = run(runs, "OpenStreetMap");
            Assertions.assertTrue(credit.right() < run(runs, "Footer line").left(), "the credit is left of the footer: " + credit);
            Assertions.assertTrue(template.left() > run(runs, "Footer line").right(), "the template keeps its box: " + template);
        }
    }

    @Test
    public void aTemplateThatFillsBothBoxesBesideTheFooterGetsTheCreditOnTheRight() throws Exception {
        try (HttpStub own = ownOrigin()) {
            String html = twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png").replace("</head>",
                    "<style type=\"text/css\">@page { @bottom-left { content: \"Left note\"; }"
                            + " @bottom-right { content: \"Right note\"; } }</style></head>");

            List<TextRun> runs = firstPageRuns(renderWithMapCredit(html, own.baseUrl(), CREDIT));

            // The credit is a condition of the map tiles' licence, so it takes the right box over the template
            Assertions.assertTrue(run(runs, "OpenStreetMap").left() > run(runs, "Footer line").right());
            Assertions.assertNotNull(run(runs, "Left note"));
            Assertions.assertTrue(runs.stream().noneMatch(r -> r.text().contains("Right note")), runs.toString());
        }
    }

    @Test
    public void aCornerBoxIsNotTheBoxBesideTheFooter() throws Exception {
        try (HttpStub own = ownOrigin()) {
            String html = twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png").replace("</head>",
                    "<style type=\"text/css\">@page { @bottom-right-corner { content: \"x\"; } }</style></head>");

            List<TextRun> runs = firstPageRuns(renderWithMapCredit(html, own.baseUrl(), CREDIT));

            Assertions.assertTrue(run(runs, "OpenStreetMap").left() > run(runs, "Footer line").right());
        }
    }

    @Test
    public void theCreditIsPrintedAsTextWhateverItContains() throws Exception {
        try (HttpStub own = ownOrigin()) {
            String credit = "Tiles \"A\" \\ B } </style> <b>C</b>";

            List<String> pages = pageTexts(renderWithMapCredit(twoPagesShowing(MAP_IMAGE_ADDRESS + "1.png"), own.baseUrl(), credit));

            for (String page : pages) {
                Assertions.assertTrue(page.contains(credit), "the credit is printed as written: " + page);
            }
        }
    }

    @Test
    public void buildWithoutHtmlThrowsIllegalArgumentException() {
        // build() with no HTML set rejects the configuration with IllegalArgumentException("No HTML defined").
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            HtmlToPdfRenderer.newBuilder()
                    .pdf(out)
                    .build();
            Assertions.fail("Expected IllegalArgumentException when no HTML is defined");
        } catch (IllegalArgumentException e) {
            Assertions.assertEquals("No HTML defined", e.getMessage());
        }
    }

    @Test
    public void buildWithoutPdfOutputThrowsIllegalArgumentException() {
        // build() with HTML but no PDF output rejects the configuration with IllegalArgumentException("No PDF output defined").
        try {
            HtmlToPdfRenderer.newBuilder()
                    .html("<html><body>x</body></html>")
                    .build();
            Assertions.fail("Expected IllegalArgumentException when no PDF output is defined");
        } catch (IllegalArgumentException e) {
            Assertions.assertEquals("No PDF output defined", e.getMessage());
        }
    }
}
