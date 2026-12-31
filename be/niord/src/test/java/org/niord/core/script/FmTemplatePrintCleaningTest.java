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
import com.itextpdf.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.niord.core.NiordApp;
import org.niord.core.dictionary.DictionaryService;
import org.niord.core.domain.DomainService;
import org.niord.core.script.FmTemplateService.FmTemplateBuilder;
import org.niord.core.script.FmTemplateService.ProcessFormat;
import org.niord.core.script.pdf.PrintedMembers.MembersLostException;
import org.niord.model.message.AreaDescVo;
import org.niord.model.message.AreaVo;
import org.niord.model.message.MainType;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessagePartDescVo;
import org.niord.model.message.MessagePartType;
import org.niord.model.message.MessagePartVo;
import org.niord.model.message.MessageVo;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.web.map.MapImageCredit;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The messages of a printed report: each report of the base product prints every message it is given, whatever the
 * text of the message before it leaves open, and a PDF that misses a message its template wrote is told or refused.
 * The templates are the shipped ones, which print the texts as they are.
 */
class FmTemplatePrintCleaningTest {

    private static final String TEMPLATE = "templates/it/print-cleaning-test.ftl";

    private Map<String, ScriptResource> rows;
    private FmTemplateService templateService;

    /** The dictionary: the date formats the templates use, and the key itself for the rest */
    private static class Texts extends ResourceBundle {
        private static final Map<String, String> FORMATS = Map.of(
                "msg.time.date_format", "d MMMM yyyy",
                "msg.time.date_time_format", "d MMMM yyyy, 'hours' HH:mm");

        @Override
        protected Object handleGetObject(String key) {
            return FORMATS.getOrDefault(key, key);
        }

        @Override
        public Locale getLocale() {
            return Locale.ENGLISH;
        }

        @Override
        public Enumeration<String> getKeys() {
            return Collections.enumeration(FORMATS.keySet());
        }
    }

    @BeforeEach
    void setUp() {
        NiordApp app = mock(NiordApp.class);
        when(app.getLanguage(anyString())).thenReturn("en");
        when(app.getLanguages(anyString())).thenReturn(new String[] { "en" });
        when(app.getLocale(any())).thenReturn(Locale.ENGLISH);

        DictionaryService dictionaryService = mock(DictionaryService.class);
        when(dictionaryService.getDictionariesAsResourceBundle(any(), anyString())).thenReturn(new Texts());

        rows = BootstrapTemplates.rows();
        ScriptResourceService resources = mock(ScriptResourceService.class);
        BootstrapTemplates.stub(resources, rows);
        templateService = new FmTemplateService(dictionaryService, mock(DomainService.class), resources, app,
                new MapImageCredit());
    }

    private static MessageVo message(int number, String title, String details) {
        MessageDescVo desc = new MessageDescVo();
        desc.setLang("en");
        desc.setTitle(title);
        MessagePartDescVo partDesc = new MessagePartDescVo();
        partDesc.setLang("en");
        partDesc.setSubject(title);
        partDesc.setDetails(details);
        MessagePartVo part = new MessagePartVo();
        part.setType(MessagePartType.DETAILS);
        part.setDescs(new ArrayList<>(List.of(partDesc)));

        AreaDescVo areaDesc = new AreaDescVo();
        areaDesc.setLang("en");
        areaDesc.setName("Area" + number);
        AreaVo area = new AreaVo();
        area.setId(number);
        area.setDescs(new ArrayList<>(List.of(areaDesc)));

        MessageVo message = new MessageVo();
        message.setId("uid-" + number);
        message.setShortId("NM-00" + number + "-26");
        message.setMainType(MainType.NM);
        message.setType(Type.TEMPORARY_NOTICE);
        message.setStatus(Status.PUBLISHED);
        message.setAreas(new ArrayList<>(List.of(area)));
        message.setDescs(new ArrayList<>(List.of(desc)));
        message.setParts(new ArrayList<>(List.of(part)));
        return message;
    }

    /** Markup a text closes that it did not open, and markup it leaves open */
    private static final String OPEN = "</td></tr></table></div><svg><!-- <table><tr><td><textarea>";

    private static List<MessageVo> messages() {
        return messages("", OPEN);
    }

    /** Four messages; what the second has after its title and after its details is given */
    private static List<MessageVo> messages(String afterTitle, String afterDetails) {
        return List.of(
                message(1, "TitleOne", "<p>Details<b>One</b></p>"),
                message(2, "TitleTwo" + afterTitle, "<p>DetailsTwo</p>" + afterDetails),
                message(3, "TitleThree", "<p>DetailsThree</p>"),
                message(4, "TitleFour", "<p>DetailsFour</p>"));
    }

    private FmTemplateBuilder builder(String template, List<MessageVo> messages) {
        return templateService.newFmTemplateBuilder()
                .templatePath(template)
                .data("messages", messages)
                .data("areaHeadings", false)
                .data("searchCriteria", "")
                .data("pageSize", "A4")
                .data("pageOrientation", "portrait")
                .data("mapThumbnails", false)
                .data("frontPage", true)
                .data("week", "36")
                .data("year", "2026")
                .data("yearNumber", 2026)
                .data("edition", "1")
                .data("ISSN", "1234-5678")
                .timeZone("UTC")
                .dictionaryNames("web", "message", "pdf")
                .language("en");
    }

    private static String pdf(FmTemplateBuilder builder) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        builder.process(ProcessFormat.PDF, out);
        PdfReader reader = new PdfReader(out.toByteArray());
        try {
            StringBuilder text = new StringBuilder();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                text.append(PdfTextExtractor.getTextFromPage(reader, page)).append('\n');
            }
            return text.toString();
        } finally {
            reader.close();
        }
    }

    /** Each report of the base product prints the messages after one whose text leaves markup open */
    @ParameterizedTest
    @ValueSource(strings = { "message-list-pdf", "fa-list-pdf", "nm-report-pdf", "nm-almanac-report-pdf",
            "nm-annex-report-pdf", "nm-tp-report-pdf", "nm-accumulated-report-pdf" })
    void aReportPrintsEveryMessage(String report) throws Exception {
        for (List<MessageVo> messages : List.of(messages("", OPEN), messages(OPEN, ""))) {
            FmTemplateBuilder builder = builder("templates/messages/" + report + ".ftl", messages)
                    .refuseLostMessages(true);

            String text = pdf(builder);

            assertEquals(List.of(), builder.getNotPrinted());
            for (String name : List.of("One", "Two", "Three", "Four")) {
                assertTrue(text.contains("Title" + name), "Title" + name + " in:\n" + text);
                // The T&P list prints the titles alone
                assertTrue(report.equals("nm-tp-report-pdf") || text.contains("Details" + name),
                        "Details" + name + " in:\n" + text);
            }
            assertFalse(text.contains("\uEFA0"), "a mark is printed");
            assertEquals("TitleOne", messages.getFirst().getDescs().getFirst().getTitle(), "the marks are gone again");
        }
    }

    /** A code block of the editor keeps its lines and its columns in every report that prints the details */
    @ParameterizedTest
    @ValueSource(strings = { "message-list-pdf", "fa-list-pdf", "nm-report-pdf", "nm-almanac-report-pdf",
            "nm-annex-report-pdf", "nm-accumulated-report-pdf" })
    void aReportKeepsTheLinesOfACodeBlock(String report) throws Exception {
        String text = pdf(builder("templates/messages/" + report + ".ftl", List.of(message(1, "TitleOne",
                "<p>Before</p><pre><code>buoy A   5 m\nbuoy BB  7 m</code></pre>"))));

        assertTrue(text.lines().anyMatch(line -> line.strip().equals("buoy A   5 m")), text);
        assertTrue(text.lines().anyMatch(line -> line.strip().equals("buoy BB  7 m")), text);
    }

    /** The temporary and preliminary notices only: the others are named, and nothing is refused for them */
    @Test
    void aReportThatLeavesMessagesOutNamesThem() throws Exception {
        List<MessageVo> messages = messages();
        messages.get(2).setType(Type.PERMANENT_NOTICE);
        FmTemplateBuilder builder = builder("templates/messages/nm-tp-report-pdf.ftl", messages).refuseLostMessages(true);

        assertFalse(pdf(builder).contains("DetailsThree"));
        assertEquals(List.of("NM-003-26"), builder.getNotPrinted());
    }

    /** A template that leaves markup of its own open hides the messages that follow */
    @Test
    void aPdfThatMissesAMessageIsRefusedWhenAskedAndMadeOtherwise() throws Exception {
        rows.put(TEMPLATE, BootstrapTemplates.row(TEMPLATE, "<html><body><#list messages as msg>"
                + "<p>${msg.descs[0].title}</p><#if msg?index == 1><!-- the end </#if></#list></body></html>"));

        MembersLostException e = assertThrows(MembersLostException.class,
                () -> pdf(builder(TEMPLATE, messages()).refuseLostMessages(true)));
        assertEquals(List.of("uid-3", "uid-4"), e.lost().stream().map(member -> member.uid()).toList());
        assertTrue(e.getMessage().contains("NM-003-26, NM-004-26"), e.getMessage());

        String text = pdf(builder(TEMPLATE, messages()));
        assertTrue(text.contains("TitleTwo"), text);
        assertFalse(text.contains("TitleThree"), text);
    }

    /** The HTML of a report is cleaned too, and carries no marks; a message is found wherever the data holds it */
    @Test
    void theHtmlOfAReportIsCleanedWithoutMarks() throws Exception {
        rows.put(TEMPLATE, BootstrapTemplates.row(TEMPLATE,
                "${message.descs[0].title}|${groups.a[0].descs[0].title}|${message.descs[0].title}"));
        MessageVo single = message(1, "<b>One", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        builder(TEMPLATE, List.of()).data("message", single)
                .data("groups", Map.of("a", List.of(message(2, "<i>Two", ""), single)))
                .process(ProcessFormat.TEXT, out);

        assertEquals("<b>One</b>|<i>Two</i>|<b>One</b>", out.toString(StandardCharsets.UTF_8));
    }
}
