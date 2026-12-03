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
package org.niord.core.script;

import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.parser.ImageRenderInfo;
import com.itextpdf.text.pdf.parser.PdfReaderContentParser;
import com.itextpdf.text.pdf.parser.RenderListener;
import com.itextpdf.text.pdf.parser.TextRenderInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.NiordApp;
import org.niord.core.TestDataLabel;
import org.niord.core.dictionary.DictionaryService;
import org.niord.core.domain.DomainService;
import org.niord.core.script.FmTemplateService.ProcessFormat;
import org.niord.core.script.pdf.TestDataPdfMark;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessageVo;
import org.niord.model.message.Type;
import org.niord.test.http.HttpStub;
import org.niord.test.http.HttpStub.StubResponse;
import org.niord.web.map.MapImageCredit;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The test-data mark on the documents made from a template on a deployment that is not production
 * ({@link NiordApp#isNonProduction()}): the banner at the top of the document, which
 * {@link FmTemplateService#withTopNotice(String, String, boolean)} puts there together with the top notice, and in a
 * PDF the watermark on every page and the marker. In production the document is the template's output as it is.
 *
 * <p>The templates are the base product's, read from the bootstrap folder, and the style sheets are the backend's
 * own, served by a stub of the backend's origin, so a report's pages are laid out as a deployment lays them out.
 */
class FmTemplateTestDataMarkTest {

    private static final String TEMPLATE = "templates/it/test-data-mark-test.ftl";

    private NiordApp app;
    private Map<String, ScriptResource> rows;
    private FmTemplateService templateService;
    private HttpStub own;

    /** The dictionary: the date formats the report templates use, and the key itself for the rest */
    private static class Texts extends ResourceBundle {
        private static final Map<String, String> FORMATS = Map.of(
                "msg.time.date_format", "d MMMM yyyy",
                "msg.time.date_time_format", "d MMMM yyyy, 'hours' HH:mm");

        @Override
        protected Object handleGetObject(String key) {
            return FORMATS.getOrDefault(key, key);
        }

        @Override
        public Enumeration<String> getKeys() {
            return Collections.enumeration(FORMATS.keySet());
        }

        /** A text with arguments is formatted in the bundle's language */
        @Override
        public Locale getLocale() {
            return Locale.ENGLISH;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        own = HttpStub.start();
        byte[] png = png();
        own.respond(req -> {
            if (req.path().endsWith(".css")) {
                try (InputStream in = getClass().getResourceAsStream("/META-INF/resources" + req.path())) {
                    return in == null ? StubResponse.status(404) : StubResponse.bytes("text/css", in.readAllBytes());
                } catch (Exception e) {
                    return StubResponse.status(500);
                }
            }
            return StubResponse.bytes("image/png", png);
        });

        app = mock(NiordApp.class);
        when(app.getLanguage(anyString())).thenReturn("en");
        when(app.getLanguages(anyString())).thenReturn(new String[] { "en" });
        when(app.getLocale(any())).thenReturn(Locale.ENGLISH);
        when(app.getBaseUri()).thenReturn(own.baseUrl());

        DictionaryService dictionaryService = mock(DictionaryService.class);
        when(dictionaryService.getDictionariesAsResourceBundle(any(), anyString())).thenReturn(new Texts());

        ScriptResourceService resources = mock(ScriptResourceService.class);
        rows = BootstrapTemplates.rows();
        BootstrapTemplates.stub(resources, rows);

        templateService = new FmTemplateService(dictionaryService, mock(DomainService.class), resources, app,
                new MapImageCredit());
    }

    @AfterEach
    void tearDown() {
        own.close();
    }

    private static byte[] png() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    private void nonProduction(boolean nonProduction) {
        when(app.isNonProduction()).thenReturn(nonProduction);
    }

    private void template(String content) {
        rows.put(TEMPLATE, BootstrapTemplates.row(TEMPLATE, content));
    }

    private byte[] process(ProcessFormat format) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        templateService.newFmTemplateBuilder()
                .templatePath(TEMPLATE)
                .topNotice(null)
                .process(format, out);
        return out.toByteArray();
    }

    /** A run of text a page draws, and the size of its font */
    private record TextRun(String text, float fontSize) {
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
                        // The height of a capital, from the baseline to the ascent line, stands for the font size
                        runs.add(new TextRun(info.getText(), info.getAscentLine().getStartPoint()
                                .subtract(info.getBaseline().getStartPoint()).length()));
                    }
                });
                pages.add(runs);
            }
            return pages;
        } finally {
            reader.close();
        }
    }

    /** Returns the text of the runs, without spaces: a line may be drawn as one run or as several */
    private static String text(List<TextRun> runs) {
        StringBuilder text = new StringBuilder();
        runs.forEach(r -> text.append(r.text()));
        return text.toString().replace(" ", "");
    }

    private static final String BANNER_TEXT = TestDataLabel.LONG.replace(" ", "");

    /** Returns the titles of the report fixture's messages that the page shows, in order */
    private static List<String> titles(List<TextRun> page) {
        return Pattern.compile("Buoy\\d+offstation").matcher(text(page)).results().map(MatchResult::group).toList();
    }

    private static boolean isMarked(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return TestDataPdfMark.isMarked(reader);
        } finally {
            reader.close();
        }
    }

    // ------------------------------------------------------------------ the banner in the HTML

    @Test
    void theBannerFollowsTheOpeningBodyTagAheadOfTheTopNotice() {
        String html = "<html><head><style>/* <body> */</style></head><body class=\"x\"><h1>List</h1></body></html>";

        String result = FmTemplateService.withTopNotice(html, "Messages may be missing.", true);

        assertTrue(result.startsWith("<html><head><style>/* <body> */</style></head><body class=\"x\">"
                + FmTemplateService.TEST_DATA_BANNER + "<p class=\"top-notice\""), result);
        assertTrue(result.endsWith(">Messages may be missing.</p><h1>List</h1></body></html>"), result);
        assertTrue(FmTemplateService.TEST_DATA_BANNER.contains(">" + TestDataLabel.LONG + "</div>"));
        assertTrue(FmTemplateService.TEST_DATA_BANNER.contains("font-size: 28pt"));
    }

    @Test
    void theBannerComesWithoutATopNotice() {
        assertEquals("<body>" + FmTemplateService.TEST_DATA_BANNER + "<h1>List</h1></body>",
                FmTemplateService.withTopNotice("<body><h1>List</h1></body>", null, true));
        assertEquals(FmTemplateService.TEST_DATA_BANNER + "<div>Report</div>",
                FmTemplateService.withTopNotice("<div>Report</div>", " ", true));
    }

    @Test
    void inProductionTheDocumentIsLeftAsItIs() {
        String html = "<body><h1>List</h1></body>";

        assertSame(html, FmTemplateService.withTopNotice(html, null, false));
        assertSame(html, FmTemplateService.withTopNotice(html, "", false));
        assertFalse(FmTemplateService.withTopNotice(html, "Notice", false).contains("test-data-banner"));
    }

    // ------------------------------------------------------------------ the documents made from a template

    @Test
    void aNonProductionPdfStartsWithTheBannerAndCarriesTheWatermarkOnEveryPage() throws Exception {
        nonProduction(true);
        template("<html><body><p>Buoy off station</p><div style=\"page-break-before: always\"></div>"
                + "<p>Second page</p><div style=\"page-break-before: always\"></div><p>Third page</p></body></html>");

        byte[] pdf = process(ProcessFormat.PDF);

        List<List<TextRun>> pages = runsByPage(pdf);
        assertEquals(3, pages.size());
        TextRun banner = pages.getFirst().stream().filter(r -> r.text().contains("NAVIGATION")).findFirst()
                .orElseThrow(() -> new AssertionError("no banner on page 1: " + pages.getFirst()));
        assertTrue(banner.fontSize() > 18, "the banner is very large: " + banner);
        String first = text(pages.getFirst());
        assertTrue(first.contains(BANNER_TEXT), first);
        assertTrue(first.indexOf(BANNER_TEXT) < first.indexOf("Buoyoffstation"), "the banner comes first: " + first);
        for (List<TextRun> page : pages) {
            assertEquals(1, page.stream().filter(r -> r.text().equals(TestDataLabel.SHORT)).count(), page.toString());
        }
        for (List<TextRun> page : pages.subList(1, 3)) {
            assertFalse(text(page).contains("NAVIGATION"), "the banner is on the first page only: " + page);
        }
        assertTrue(isMarked(pdf));
    }

    @Test
    void aProductionPdfCarriesNoMarkAndNoMarker() throws Exception {
        nonProduction(false);
        template("<html><body><p>Buoy off station</p><div style=\"page-break-before: always\"></div>"
                + "<p>Second page</p></body></html>");

        byte[] pdf = process(ProcessFormat.PDF);

        List<List<TextRun>> pages = runsByPage(pdf);
        assertEquals(2, pages.size());
        for (List<TextRun> page : pages) {
            assertFalse(text(page).contains("TESTDATA"), page.toString());
        }
        assertFalse(isMarked(pdf));
        assertFalse(new String(pdf, StandardCharsets.ISO_8859_1).contains(TestDataPdfMark.MARKER_KEY));
    }

    @Test
    void theDebugHtmlCarriesTheBannerOnlyOutsideProduction() throws Exception {
        template("<html><body><p>Buoy off station</p></body></html>");

        nonProduction(false);
        assertEquals("<html><body><p>Buoy off station</p></body></html>",
                new String(process(ProcessFormat.TEXT), StandardCharsets.UTF_8));

        nonProduction(true);
        assertEquals("<html><body>" + FmTemplateService.TEST_DATA_BANNER + "<p>Buoy off station</p></body></html>",
                new String(process(ProcessFormat.TEXT), StandardCharsets.UTF_8));
    }

    @Test
    void theTextOfAMailOrAFieldIsNeverMarked() throws Exception {
        nonProduction(true);
        template("<html><body><p>Buoy off station</p></body></html>");

        String text = templateService.newFmTemplateBuilder().templatePath(TEMPLATE).process();

        assertEquals("<html><body><p>Buoy off station</p></body></html>", text);
    }

    // ------------------------------------------------------------------ the base product's reports

    /** A week of messages, enough to fill a table of contents, with every value a report template reads */
    private static Map<String, Object> reportData(String template) {
        List<MessageVo> messages = new ArrayList<>();
        if (!template.contains("almanac")) {
            for (int i = 1; i <= 12; i++) {
                MessageDescVo desc = new MessageDescVo();
                desc.setLang("en");
                desc.setTitle("Buoy " + i + " off station");
                MessageVo message = new MessageVo();
                message.setId("m" + i);
                message.setNumber(100 + i);
                message.setType(i % 4 == 0 ? Type.MISCELLANEOUS_NOTICE : Type.TEMPORARY_NOTICE);
                message.setDescs(new ArrayList<>(List.of(desc)));
                messages.add(message);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messages", messages);
        data.put("areaHeadings", false);
        data.put("searchCriteria", "");
        data.put("pageSize", "A4");
        data.put("pageOrientation", "portrait");
        data.put("mapThumbnails", false);
        data.put("week", "36");
        data.put("weeks", "36");
        data.put("weekTo", "");
        data.put("year", "2025");
        data.put("yearNumber", 2025);
        data.put("edition", "1");
        data.put("ISSN", "0000-0000");
        return data;
    }

    /** Renders the report template with the given data and returns its pages */
    private List<List<TextRun>> report(String template, Map<String, Object> data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        templateService.newFmTemplateBuilder()
                .templatePath("/templates/messages/" + template)
                .data(data)
                .timeZone("UTC")
                .dictionaryNames("web", "message", "pdf")
                .language("en")
                .process(ProcessFormat.PDF, out);
        return runsByPage(out.toByteArray());
    }

    /**
     * The banner takes room at the top of the first page, and a report's front page is laid out by its template: the
     * banner must not push the front page's content onto a page of its own. Each report has as many pages with the
     * banner as without it, and shows its messages on the same pages.
     */
    @Test
    void theBannerLeavesTheReportsPagesAsTheyAre() throws Exception {
        for (String template : List.of("message-list-pdf.ftl", "nm-report-pdf.ftl", "nm-tp-report-pdf.ftl",
                "nm-annex-report-pdf.ftl", "fa-list-pdf.ftl", "nm-almanac-report-pdf.ftl")) {
            for (boolean frontPage : template.equals("message-list-pdf.ftl") ? List.of(true, false) : List.of(true)) {
                Map<String, Object> data = reportData(template);
                data.put("frontPage", frontPage);

                nonProduction(false);
                List<List<TextRun>> production = report(template, new LinkedHashMap<>(data));
                nonProduction(true);
                List<List<TextRun>> test = report(template, new LinkedHashMap<>(data));

                String name = template + (frontPage ? "" : " without a front page");
                assertEquals(production.size(), test.size(), name + " has as many pages with the banner as without it");
                assertTrue(text(test.getFirst()).contains(BANNER_TEXT), name + ": " + text(test.getFirst()));
                for (int page = 0; page < test.size(); page++) {
                    assertEquals(titles(production.get(page)), titles(test.get(page)),
                            name + ", page " + (page + 1) + " shows the same messages as without the banner");
                    assertEquals(1, test.get(page).stream().filter(r -> r.text().equals(TestDataLabel.SHORT)).count(),
                            name + ", page " + (page + 1) + " carries the watermark");
                }
            }
        }
        assertNotNull(own.firstRequestForPath("/css/templates/pdf.css"), "the reports are laid out with pdf.css");
    }
}
