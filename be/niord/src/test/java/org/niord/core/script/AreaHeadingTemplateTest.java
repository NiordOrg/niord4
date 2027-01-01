/*
 * Copyright 2026 Danish Emergency Management Agency.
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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.niord.core.NiordApp;
import org.niord.core.dictionary.DictionaryService;
import org.niord.core.domain.DomainService;
import org.niord.web.map.MapImageCredit;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.PropertyResourceBundle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The headings of a printed list sorted by area: a message without an area stands under the heading of the general
 * messages ({@code msg.area.general}), as on the administration app's list, wherever in the list it comes, and the
 * contents list has a line for that heading. In ascending order the search puts the messages without an area
 * last, so the heading comes after the areas' own.
 *
 * <p>Rendered through the real builder and the base product's templates, as {@link MessageAttachmentTemplateTest}
 * does, with the base product's English texts.
 */
class AreaHeadingTemplateTest {

    private static final String GENERAL = "General Messages";

    /** A heading of the document, with its anchor and its text, or a message's title */
    private static final Pattern HEADING_OR_TITLE =
            Pattern.compile("<h4 id=\"([^\"]*)\">(.*?)</h4>|(Notice [0-9]+)", Pattern.DOTALL);

    /** A line of the contents list: the anchor it points at, and its text */
    private static final Pattern CONTENTS_LINE =
            Pattern.compile("<li><a href='#([^']*)'>(.*?)</a></li>", Pattern.DOTALL);

    /** The list the search gives when it sorts by area, ascending: the messages without an area last */
    private static List<Map<String, Object>> sortedByArea() {
        return List.of(message(1, 10, "North Sea"), message(2, 10, "North Sea"), message(3, 20, "Baltic Sea"),
                message(4, null, null), message(5, null, null));
    }

    /** A temporary notice, which every report prints; without an area where the area's id is null */
    private static Map<String, Object> message(int number, Integer areaId, String areaName) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("id", "uid-" + number);
        message.put("mainType", "NM");
        message.put("type", "TEMPORARY_NOTICE");
        message.put("descs", List.of(Map.of("lang", "en", "title", "Notice " + number)));
        if (areaId != null) {
            message.put("areas", List.of(
                    Map.of("id", areaId, "descs", List.of(Map.of("lang", "en", "name", areaName)))));
        }
        return message;
    }

    private static PropertyResourceBundle englishTexts() throws IOException {
        Properties texts = new Properties();
        for (String dictionary : List.of("web", "message", "pdf")) {
            String file = "defaults/base/texts/en/" + dictionary + ".properties";
            try (InputStream in = AreaHeadingTemplateTest.class.getClassLoader().getResourceAsStream(file);
                 Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                texts.load(reader);
            }
        }
        StringWriter all = new StringWriter();
        texts.store(all, null);
        return new PropertyResourceBundle(new StringReader(all.toString())) {
            @Override
            public Locale getLocale() {
                return Locale.ENGLISH;
            }
        };
    }

    private static String render(String report, List<Map<String, Object>> messages, boolean areaHeadings)
            throws Exception {
        NiordApp app = mock(NiordApp.class);
        when(app.getLanguage(anyString())).thenAnswer(call -> call.getArgument(0));
        when(app.getDefaultLanguage()).thenReturn("en");
        when(app.getLocale(any())).thenReturn(Locale.ENGLISH);

        DictionaryService dictionaries = mock(DictionaryService.class);
        when(dictionaries.getDictionariesAsResourceBundle(any(), anyString())).thenReturn(englishTexts());

        ScriptResourceService resources = mock(ScriptResourceService.class);
        BootstrapTemplates.stub(resources, BootstrapTemplates.rows());

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("messages", messages);
        model.put("areaHeadings", areaHeadings);
        model.put("mapThumbnails", false);
        model.put("searchCriteria", "");
        model.put("week", "36");
        model.put("year", "2026");
        model.put("yearNumber", 2026);

        return new FmTemplateService(dictionaries, mock(DomainService.class), resources, app, new MapImageCredit())
                .newFmTemplateBuilder()
                .templatePath("templates/messages/" + report + ".ftl")
                .data(model)
                .dictionaryNames("web", "message", "pdf")
                .language("en")
                .process();
    }

    /** The headings (in brackets) and the messages of the document's list, in its order */
    private static List<String> list(String html) {
        List<String> list = new ArrayList<>();
        Matcher m = HEADING_OR_TITLE.matcher(html.substring(html.indexOf("<table class=\"message-table\">")));
        while (m.find()) {
            String entry = m.group(3) != null ? m.group(3) : "[" + text(m.group(2)) + "]";
            if (list.isEmpty() || !list.getLast().equals(entry)) {
                list.add(entry);
            }
        }
        return list;
    }

    /** The headings of the document's list, or the lines of its contents list, each as its anchor and its text */
    private static List<String> anchors(Pattern pattern, String html) {
        return pattern.matcher(html).results()
                .filter(m -> m.group(1) != null)
                .map(m -> m.group(1) + " " + text(m.group(2)))
                .toList();
    }

    private static String text(String html) {
        return html.replaceAll("<[^>]*>", "").replaceAll("\\s+", " ").strip();
    }

    /** FAILS on the templates that wrote the general heading only while no other heading had been written. */
    @ParameterizedTest
    @ValueSource(strings = { "message-list-pdf", "nm-report-pdf", "nm-tp-report-pdf", "nm-almanac-report-pdf",
            "nm-accumulated-report-pdf", "fa-list-pdf" })
    void aMessageWithoutAnAreaStandsUnderTheGeneralHeading(String report) throws Exception {
        assertEquals(List.of("[North Sea]", "Notice 1", "Notice 2", "[Baltic Sea]", "Notice 3",
                        "[" + GENERAL + "]", "Notice 4", "Notice 5"),
                list(render(report, sortedByArea(), true)));
    }

    /** FAILS on the templates whose contents list named the areas only. */
    @ParameterizedTest
    @ValueSource(strings = { "message-list-pdf", "nm-report-pdf" })
    void theContentsListLeadsToEveryHeading(String report) throws Exception {
        String html = render(report, sortedByArea(), true);

        List<String> contents = anchors(CONTENTS_LINE, html);
        assertEquals(List.of("North Sea", "Baltic Sea", GENERAL),
                contents.stream().map(line -> line.substring(line.indexOf(' ') + 1)).toList());
        assertEquals(anchors(HEADING_OR_TITLE, html), contents);
    }

    /** A list of general messages only has the heading once, and an area that follows them has its own */
    @ParameterizedTest
    @ValueSource(strings = { "message-list-pdf", "nm-report-pdf", "nm-tp-report-pdf" })
    void theGeneralHeadingComesOnceWhereTheListStartsWithIt(String report) throws Exception {
        assertEquals(List.of("[" + GENERAL + "]", "Notice 1", "Notice 2"),
                list(render(report, List.of(message(1, null, null), message(2, null, null)), true)));
        assertEquals(List.of("[" + GENERAL + "]", "Notice 1", "[North Sea]", "Notice 2"),
                list(render(report, List.of(message(1, null, null), message(2, 10, "North Sea")), true)));
    }

    /** A list that is not sorted by area has no headings */
    @ParameterizedTest
    @ValueSource(strings = { "message-list-pdf", "nm-report-pdf", "nm-tp-report-pdf" })
    void aListInAnotherOrderHasNoHeadings(String report) throws Exception {
        assertEquals(List.of("Notice 1", "Notice 2", "Notice 3", "Notice 4", "Notice 5"),
                list(render(report, sortedByArea(), false)));
    }

    /** The annex asks for no headings, whatever the list */
    @Test
    void theAnnexHasNoHeadings() throws Exception {
        assertEquals(List.of("Notice 1", "Notice 2", "Notice 3", "Notice 4", "Notice 5"),
                list(render("nm-annex-report-pdf", sortedByArea(), true)));
    }
}
