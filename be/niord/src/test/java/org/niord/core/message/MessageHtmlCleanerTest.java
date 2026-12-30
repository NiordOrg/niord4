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
package org.niord.core.message;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.niord.core.message.MessageHtmlCleaner.Outlet;
import org.niord.model.message.AreaDescVo;
import org.niord.model.message.AreaVo;
import org.niord.model.message.AttachmentVo;
import org.niord.model.message.CategoryDescVo;
import org.niord.model.message.CategoryVo;
import org.niord.model.message.ChartVo;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessageVo;
import org.niord.model.message.ReferenceVo;
import org.niord.test.CountryBuildGroup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link MessageHtmlCleaner}: the one list of elements and attributes a message's texts keep in a mail and in a
 * printed report. What the rich-text editor and the templates write comes through as it was written; anything else
 * goes and its words stay. What a mail does with images, links and classes is tested in {@code MailHtmlTest} too.
 */
@CountryBuildGroup
class MessageHtmlCleanerTest {

    private static final String BASE_URI = "https://niord.example.com";

    /** The frontends' copies of the lists, relative to the repository root */
    private static final String MESSAGE_HTML_CLASSES_TS = "fe/shared-html/message-html-classes.ts";
    private static final String MESSAGE_HTML_ELEMENTS_TS = "fe/shared-html/message-html-elements.ts";

    private static String print(String html) {
        return MessageHtmlCleaner.cleanMessageText(html, BASE_URI, Outlet.PRINT);
    }

    private static String mail(String html) {
        return MessageHtmlCleaner.cleanMessageText(html, BASE_URI, Outlet.MAIL);
    }

    /** The words of a text: its tags gone, and white space as one space */
    private static String words(String html) {
        return html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------------------------------------- //
    // What stays as it was written
    // ------------------------------------------------------------------------------------------- //

    /** Each kind of formatting the rich-text editor writes, and the position lists of the templates */
    @ParameterizedTest
    @ValueSource(strings = {
            "Skagen Havn. Entrance obstructed.",
            "<p>A <strong>bold</strong>, <em>italic</em>, <u>underlined</u> and <s>struck</s> word<br>and a line</p>",
            "<p><mark>Highlighted</mark>, <code>code</code>, H<sub>2</sub>O, 5 m<sup>2</sup></p>",
            "<h1>1</h1><h2>2</h2><h3>3</h3><h4>4</h4><h5>5</h5><h6>6</h6>",
            "<ul><li><p>first</p></li><li><p>second</p><ol start=\"3\" type=\"a\"><li><p>nested</p></li></ol></li></ul>",
            "<blockquote><p>A quotation</p></blockquote><hr><pre>\n\nlines\n  of code</pre>",
            "<p style=\"text-align: right\">right</p><h2 style=\"text-align: center\">centre</h2>",
            "<p style=\"padding-left: 40px\">in</p><p style=\"padding-left: 2em; text-align: justify\">further in</p>",
            "<table class=\"condensed no-border\"><tbody><tr class=\"underline\">"
                    + "<th colspan=\"2\" rowspan=\"1\"><p>Period</p></th></tr>"
                    + "<tr><td colspan=\"1\" rowspan=\"1\" class=\"underline\" style=\"text-align: right\"><p>1</p></td>"
                    + "<td><p>2</p></td></tr></tbody></table>",
            "<table width=\"100%\" border=\"1\" cellpadding=\"3\" cellspacing=\"0\" align=\"center\"><caption>Tides</caption>"
                    + "<colgroup><col span=\"2\" width=\"5cm\"></colgroup><thead><tr><th scope=\"col\">h</th></tr></thead>"
                    + "<tbody><tr><td nowrap valign=\"top\">c</td></tr></tbody></table>",
            "<p><span class=\"no-wrap\">Skagen Havn</span> <span lang=\"fr\" dir=\"ltr\" title=\"t\">quai</span></p>",
            "<ul class=\"positions\"><li>55° 42.0'N - 012° 36.0'E</li></ul>",
            "<table class=\"position-table\"><tbody><tr><td class=\"pos-index\">1)</td>"
                    + "<td class=\"pos-col\">55° 42.0'N</td></tr></tbody></table>",
            "<p><a href=\"https://example.com/x?a=1&amp;b=2\" title=\"t\">web</a> <a href=\"mailto:a@example.com\">mail</a>"
                    + " <a href=\"tel:+4512345678\">phone</a></p>",
            "<p><img src=\"https://niord.example.com/rest/repo/file/messages/a/ab/uid/1/chart.png\" alt=\"Chart\""
                    + " title=\"t\" width=\"200\" height=\"5cm\"></p>",
            "<dl><dt>term</dt><dd>meaning</dd></dl><p><del>old</del><ins>new</ins> <small>small</small>"
                    + " <q>q</q> <cite>c</cite> <b>b</b> <i>i</i> <strike>x</strike></p>",
    })
    void whatTheEditorAndTheTemplatesWriteComesThroughUnchanged(String html) {
        assertEquals(html, print(html));
        assertEquals(html, mail(html));
    }

    /** The mail's list is the print's: a link of another scheme keeps its text, an address of the application stays */
    @Test
    void aLinkKeepsAnAllowedSchemeOnly() {
        for (Outlet outlet : Outlet.values()) {
            assertEquals("<a>archive</a>", MessageHtmlCleaner.cleanMessageText(
                    "<a href=\"ftp://example.com/x\">archive</a>", BASE_URI, outlet));
            assertEquals("<a href=\"" + BASE_URI + "/rest/repo/file/a.pdf\">file</a>",
                    MessageHtmlCleaner.cleanMessageText("<a href=\"/rest/repo/file/a.pdf\">file</a>", BASE_URI, outlet));
        }
        assertEquals("<a href=\"https://example.com/\">x</a>",
                print("<a href=\"https://example.com/\" target=\"_blank\" rel=\"noopener\">x</a>"),
                "a target and a relation mean something on a screen only");
    }

    /** An embedded picture is a part of a printed warning. A mail holds the application's own images only. */
    @Test
    void anEmbeddedPictureStaysInPrint() {
        for (String type : List.of("png", "jpeg", "jpg", "gif", "PNG")) {
            String picture = "<img src=\"data:image/" + type + ";base64,iVBORw0KGgo=\" alt=\"Plan\">";
            assertEquals("<p>a" + picture + "</p>", print("<p>a" + picture + "</p>"));
            assertEquals(picture, MessageHtmlCleaner.cleanMessageText(picture, null, Outlet.PRINT));
            assertEquals("<p>a</p>", mail("<p>a" + picture + "</p>"));
        }
        for (String source : List.of("data:image/svg+xml;base64,AAAA", "data:text/html,x",
                "https://other.example.org/x.png", "https://niord.example.com:8443/x.png", "")) {
            assertEquals("<p>a</p>", print("<p>a<img src=\"" + source + "\"></p>"), source);
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // What goes
    // ------------------------------------------------------------------------------------------- //

    /** An element that is not on the list goes, its words stay, and a block still separates them */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "a<font color=\"red\">b</font>c | abc",
            "<p>a<o:p>b</o:p>c</p> | <p>abc</p>",
            "<section>a</section><article>b</article> | <div>a</div><div>b</div>",
            "<dialog open>a</dialog>b | <div>a</div>b",
            "<center>a</center>b | <div>a</div>b",
            "<figure><figcaption>a</figcaption></figure>b | <div><div>a</div></div>b",
            "<details><summary>a</summary>b</details> | <div><div>a</div>b</div>",
            "<button>a</button> <label>b</label> | a b",
            "<textarea>a</textarea> | a",
            "<xmp>a</xmp>b | <div>a</div>b",
            "<p>a<!-- a note -->b</p> | <p>ab</p>",
    })
    void anElementThatIsNotOnTheListLeavesItsWords(String html, String expected) {
        assertEquals(expected, print(html));
    }

    /** A drawing, a style sheet and an embedded document hold no words of the message, and go whole */
    @Test
    void aDrawingAStyleSheetAndAnEmbeddedDocumentGoWithTheirContent() {
        assertEquals("<p>before</p><p>after</p>", print("<p>before</p>"
                + "<svg width=\"9\" height=\"9\"><text>drawn</text></svg><style>p { color: red }</style>"
                + "<math><mi>x</mi></math><iframe>frame</iframe><object>object</object><template><p>t</p></template>"
                + "<p>after</p>"));
    }

    @Test
    void anAttributeThatIsNotOnTheListGoes() {
        assertEquals("<p>a</p>", print("<p id=\"x\" hidden data-latitude=\"55\" onclick=\"x()\" contenteditable>a</p>"));
        assertEquals("<a href=\"https://example.com/\">a</a>",
                print("<a href=\"https://example.com/\" publication=\"p1\" name=\"n\">a</a>"));
        assertEquals("<table><tbody><tr><td>a</td></tr></tbody></table>",
                print("<table bgcolor=\"red\" background=\"x.png\" height=\"9\"><tr><td height=\"9\">a</td></tr></table>"));
    }

    /** The two declarations the screens keep, within the same limits, in the order they were written */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "font-family: Verdana; font-size: 8pt; color: black | ''",
            "TEXT-ALIGN : Right ; color: red | text-align: right",
            "text-align: start | ''",
            "padding-left: 160px | padding-left: 160px",
            "padding-left: 161px | ''",
            "padding-left: 10rem | padding-left: 10rem",
            "padding-left: 120pt | padding-left: 120pt",
            "padding-left: 5cm | ''",
            "padding-left: -4px | ''",
            "padding-left: calc(1px) | ''",
            "padding-left: 1cm; position: fixed; text-align: center | padding-left: 1cm; text-align: center",
    })
    void aStyleKeepsAnAlignmentAndAnIndent(String style, String expected) {
        assertEquals(expected.isEmpty() ? "<p>a</p>" : "<p style=\"" + expected + "\">a</p>",
                print("<p style=\"" + style + "\">a</p>"));
    }

    /** A number above its limit, or no number, costs the attribute and never the element */
    @ParameterizedTest
    @CsvSource({
            "colspan, 100, true", "colspan, 101, false", "colspan, 0, false", "colspan, x, false",
            "rowspan, 100, true", "rowspan, 99999999999999, false",
            "width, 2000px, true", "width, 2001, false", "width, 100%, true", "width, 101%, false",
            "width, 50cm, true", "width, 53cm, false", "width, *, false", "width, 99999999999999999999, false",
            "align, center, true", "align, 'center; float: left', false",
            "valign, middle, true", "valign, 'top; position: fixed', false",
            "dir, rtl, true", "dir, up, false",
    })
    void aCellKeepsAValueWithinItsLimits(String attribute, String value, boolean kept) {
        String cell = " " + attribute + "=\"" + value + "\"";
        assertEquals("<table><tbody><tr><td" + (kept ? cell : "") + ">a</td></tr></tbody></table>",
                print("<table><tbody><tr><td" + cell + ">a</td></tr></tbody></table>"));
    }

    @ParameterizedTest
    @CsvSource({"border, 50, true", "border, 51, false", "cellpadding, 0, true", "cellpadding, 1000, false",
            "cellspacing, 5, true", "cellspacing, -1, false"})
    void aTableKeepsABorderWithinItsLimits(String attribute, String value, boolean kept) {
        String table = " " + attribute + "=\"" + value + "\"";
        assertEquals("<table" + (kept ? table : "") + "><tbody><tr><td>a</td></tr></tbody></table>",
                print("<table" + table + "><tbody><tr><td>a</td></tr></tbody></table>"));
    }

    // ------------------------------------------------------------------------------------------- //
    // The words are never lost
    // ------------------------------------------------------------------------------------------- //

    /** What a text leaves open is closed in the text's own place */
    @Test
    void aTextThatLeavesMarkupOpenIsClosed() {
        assertEquals("<b>Buoy <i>off station</i></b>", print("<b>Buoy <i>off station"));
        assertEquals("<table><tbody><tr><td>Buoy</td></tr></tbody></table>", print("<table><tr><td>Buoy"));
        assertEquals("Buoy", print("Buoy</div></td></table></body>"));
        assertEquals("Depth &lt; 5 m &amp; falling", print("Depth < 5 m & falling"));
    }

    /** Markup that is never closed would hold every word that follows. Then the words are printed without it. */
    @ParameterizedTest
    @ValueSource(strings = {"<!-- Buoy off station", "<svg>Buoy off station", "<iframe>Buoy off station",
            "<style>Buoy <b>off</b> station", "<object><p>Buoy</p>off station"})
    void aTextWhoseWordsWouldAllGoIsPrintedAsItsWords(String html) {
        assertEquals("Buoy off station", print(html));
    }

    /** So it is when some words stand before the open start: those after it are words of the message too */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<p>Buoy one</p><!-- <p>Buoy two</p> | Buoy one Buoy two",
            "Buoy <svg> off station 3 miles | Buoy off station 3 miles",
            "<p>Buoy <SVG> off</p><p><b>station</b></p> | Buoy off station",
            "<p>Buoy</p><style>off station | Buoy off station",
            "<p>Buoy</p><iframe src=\"x\">off <b>station</b> | Buoy off station",
            "<b>Buoy <object>off</b> station | Buoy off station",
            "<p>Buoy</p><template><p>off station</p> | Buoy off station",
            "Buoy <math>off station | Buoy off station",
            "Buoy <svg> off <svg><text>x</text></svg> station | Buoy off station",
            "Buoy <!-- a note --> off <!-- station | Buoy off station",
            "Buoy <? off station | Buoy &lt;? off station",
    })
    void theWordsAfterMarkupThatIsNeverClosedStay(String html, String expected) {
        assertEquals(expected, print(html));
        assertEquals(expected, mail(html));
    }

    /** What is closed, or holds no words, costs nothing but itself, and the text keeps its formatting */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "<b>Buoy</b><!-- a note --> off | <b>Buoy</b> off",
            "<b>Buoy</b><!----> off | <b>Buoy</b> off",
            "<b>Buoy</b><!-- a note --!> off | <b>Buoy</b> off",
            "<b>Buoy</b><?xml:namespace prefix = o /> off | <b>Buoy</b> off",
            "<b>Buoy</b><![if x]> off<![endif]> | <b>Buoy</b> off",
            "<b>Buoy</b><svg/> off | <b>Buoy</b> off",
            "<b>Buoy</b><svg><svg>x</svg>y</svg> off | <b>Buoy</b> off",
            "<b>Buoy</b><embed src=\"x\"> off | <b>Buoy</b> off",
            "<b>Buoy</b><style>p { color: red }</style > off | <b>Buoy</b> off",
            "<p>Buoy<svg>x</p><p>off</p></svg> | <p>Buoy</p><p>off</p>",
            "<b>Buoy</b> off<svg> | <b>Buoy</b> off",
            "<b>Buoy</b> off<!-- | <b>Buoy</b> off",
    })
    void aTextWhoseWordsAllStayKeepsItsFormatting(String html, String expected) {
        assertEquals(expected, print(html));
    }

    @Test
    void aTextWithoutWordsStaysWithoutWords() {
        assertEquals("", print("<style>p { color: red }</style>"));
        assertEquals("", print("<!-- a note -->"));
        assertEquals("<p></p>", print("<p></p>"));
        assertEquals("<p>&#xa0;</p>", print("<p>&nbsp;</p>"));
        assertNull(print(null));
        assertEquals("", print(""));
        assertEquals(" ", print(" "));
    }

    /** Fifty levels are formatting; more are printed as the words alone, whatever the nesting */
    @Test
    void aTextNestedTooDeeplyIsPrintedAsItsWords() {
        String deep = "<div>".repeat(50) + "Depth &lt; 5 m" + "</div>".repeat(50);
        assertEquals(deep, print(deep));

        for (int depth : new int[] { 51, 600, 50_000 }) {
            assertEquals("Buoy &amp; light Depth &lt; 5 m", print("Buoy &amp; <b>light</b>"
                    + "<div>".repeat(depth) + "Depth &lt; 5 m" + "</div>".repeat(depth)));
        }
    }

    /** The words alone are read once from start to end, so a long text costs its length and no more */
    @Test
    void theWordsOfALongTextAreReadOnce() {
        String text = MessageHtmlCleaner.plainText("<svg><!--".repeat(100_000) + "Buoy");

        assertEquals("Buoy", text);
        assertEquals("Buoy", MessageHtmlCleaner.plainText("Buoy" + "<svg>".repeat(200_000) + "</svg>"));
        assertEquals("a b c", MessageHtmlCleaner.plainText("a<STYLE>x</STYLE>b<!-- y --><p>c"));
    }

    /** The characters that mark a printed message in a document cannot come from the message itself */
    @Test
    void theMarkCharactersOfAPrintedMessageGo() {
        assertEquals("<p title=\"t\">Buoy 1</p>",
                print("<p title=\"\uEFA00\uEFA1t\">\uEFA03\uEFA1Buoy &#xEFA0;&#xEFA1;1\uEFA0</p>"));
    }

    // ------------------------------------------------------------------------------------------- //
    // Cleaning twice
    // ------------------------------------------------------------------------------------------- //

    /** Texts put together of formatting, foreign elements and open tags: cleaned again, each stays as it is */
    @ParameterizedTest
    @EnumSource(Outlet.class)
    void cleaningTwiceGivesWhatCleaningOnceGives(Outlet outlet) {
        List<String> pieces = List.of("<p>", "</p>", "<b>", "</b>", "<div>", "</div>", "<ul><li>", "</li></ul>",
                "<table>", "<tr>", "<td colspan=2>", "</td>", "</table>", "<a href=\"/x\">", "</a>", "<h1>", "</h1>",
                "<section>", "</section>", "<video>", "</video>", "<font>", "</font>", "<details><summary>", "</summary>",
                "<o:p>", "</o:p>", "<button>", "</button>", "<select><option>", "</select>", "<pre>\n\n", "</pre>",
                "<svg><p>", "<svg>", "</svg>", "<!-- ", "<style>", "</style>", "<img src=\"/a.png\">", "<!-- c -->", "<caption>", "<form>", "</form>",
                "<blockquote>", "</blockquote>", "<dl><dt>", "<dd>", "<hr>", "<span class=\"no-wrap\">", "</span>",
                "word ", "&amp;lt;b&gt; ", "& ", "< 5 m ", "\n", "&nbsp;");
        Random random = new Random(20261229);
        for (int i = 0; i < 20_000; i++) {
            StringBuilder text = new StringBuilder();
            for (int n = random.nextInt(14); n >= 0; n--) {
                text.append(pieces.get(random.nextInt(pieces.size())));
            }
            String once = MessageHtmlCleaner.cleanMessageText(text.toString(), BASE_URI, outlet);
            assertEquals(once, MessageHtmlCleaner.cleanMessageText(once, BASE_URI, outlet), text.toString());
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // The names and ids of a message
    // ------------------------------------------------------------------------------------------- //

    private static AreaVo area(String name, AreaVo parent) {
        AreaDescVo desc = new AreaDescVo();
        desc.setLang("en");
        desc.setName(name);
        AreaVo area = new AreaVo();
        area.setDescs(new ArrayList<>(List.of(desc)));
        area.setParent(parent);
        return area;
    }

    private static String nameOf(AreaVo area) {
        return area.getDescs().getFirst().getName();
    }

    /** The names are plain text; a parent that two areas share is escaped once */
    @Test
    void theNamesOfAreasCategoriesAndChartsBecomePlainText() {
        AreaVo country = area("Smith & Co <b>Land</b>", null);
        AreaVo first = area("Kattegat", country);
        AreaVo second = area("The \"Sound\"", country);
        AreaVo unnamed = area(null, null);

        CategoryDescVo categoryDesc = new CategoryDescVo();
        categoryDesc.setLang("en");
        categoryDesc.setName("<i>Buoys</i> & lights");
        CategoryVo parentCategory = new CategoryVo();
        parentCategory.setDescs(new ArrayList<>(List.of(categoryDesc)));
        CategoryVo category = new CategoryVo();
        category.setParent(parentCategory);

        ChartVo chart = new ChartVo();
        chart.setChartNumber("101<br>");
        chart.setName("Skagen <u>Havn</u>");

        MessageVo message = new MessageVo();
        message.setAreas(new ArrayList<>(List.of(first, second, unnamed)));
        message.setCategories(new ArrayList<>(List.of(category)));
        message.setCharts(new ArrayList<>(List.of(chart, new ChartVo())));

        for (int i = 0; i < 2; i++) {
            MessageHtmlCleaner.cleanMessage(message, BASE_URI, Outlet.PRINT);

            assertEquals("Smith &amp; Co Land", nameOf(country));
            assertEquals("Kattegat", nameOf(first));
            assertEquals("The &quot;Sound&quot;", nameOf(second));
            assertNull(nameOf(unnamed));
            assertEquals("Buoys &amp; lights", categoryDesc.getName());
            assertEquals("101", chart.getChartNumber());
            assertEquals("Skagen Havn", chart.getName());
        }
    }

    /** An id in use has no markup character and is left alone; an older one that has becomes plain text */
    @Test
    void aShortIdAndAReferenceBecomePlainText() {
        for (Map.Entry<String, String> id : Map.of("NM-001-24", "NM-001-24", "A/12 2024", "A/12 2024",
                "A&B \"1\"", "A&amp;B &quot;1&quot;", "<b>NW</b>-1", "NW-1").entrySet()) {
            ReferenceVo reference = new ReferenceVo();
            reference.setMessageId(id.getKey());
            MessageVo message = new MessageVo();
            message.setShortId(id.getKey());
            message.setReferences(new ArrayList<>(List.of(reference)));

            for (int i = 0; i < 2; i++) {
                MessageHtmlCleaner.cleanMessage(message, BASE_URI, Outlet.MAIL);
                assertEquals(id.getValue(), message.getShortId());
                assertEquals(id.getValue(), reference.getMessageId());
            }
        }
    }

    /** The size of an attachment has the limits of a picture in the text */
    @Test
    void anAttachmentsSizeIsWithinTheLimits() {
        AttachmentVo large = new AttachmentVo();
        large.setWidth("99999cm");
        large.setHeight("100%");
        MessageVo message = new MessageVo();
        message.setAttachments(new ArrayList<>(List.of(large)));

        MessageHtmlCleaner.cleanMessage(message, BASE_URI, Outlet.PRINT);

        assertNull(large.getWidth());
        assertEquals("100%", large.getHeight());
    }

    /** One text that cannot keep its markup costs only its own formatting */
    @Test
    void theOtherTextsOfAMessageKeepTheirFormatting() {
        MessageDescVo desc = new MessageDescVo();
        desc.setLang("en");
        desc.setTitle("<b>".repeat(60) + "Buoy");
        desc.setVicinity("<b>Skagen</b>");
        MessageVo message = new MessageVo();
        message.setDescs(new ArrayList<>(List.of(desc)));

        MessageHtmlCleaner.cleanMessage(message, BASE_URI, Outlet.PRINT);

        assertEquals("Buoy", words(desc.getTitle()));
        assertFalse(desc.getTitle().contains("<"), desc.getTitle());
        assertEquals("<b>Skagen</b>", desc.getVicinity());
    }

    // ------------------------------------------------------------------------------------------- //
    // The lists here and in the frontends
    // ------------------------------------------------------------------------------------------- //

    /**
     * The class names a message text keeps are the frontends' message-HTML class vocabulary,
     * {@code MESSAGE_HTML_CLASSES} in {@code fe/shared-html/message-html-classes.ts}. Change both together.
     */
    @Test
    void theMessageClassesAreTheFrontendsVocabulary() throws IOException {
        Set<String> frontend = names(constant(MESSAGE_HTML_CLASSES_TS, "MESSAGE_HTML_CLASSES", "new Set\\(\\[", "]\\)"));
        Set<String> backend = new TreeSet<>();
        MessageHtmlCleaner.MESSAGE_CLASSES.values().forEach(backend::addAll);

        assertFalse(frontend.isEmpty(), "no class names read from " + MESSAGE_HTML_CLASSES_TS);
        assertEquals(frontend, backend,
                "MessageHtmlCleaner.MESSAGE_CLASSES and " + MESSAGE_HTML_CLASSES_TS + " have drifted apart");
    }

    /**
     * The elements, their attributes and the link schemes are those of {@code fe/shared-html/message-html-elements.ts}.
     * A link's target and relation are the frontends' alone. Change both together.
     */
    @Test
    void theElementsAreTheFrontendsList() throws IOException {
        Map<String, Set<String>> frontend = new TreeMap<>();
        Matcher element = Pattern.compile("(?m)^\\s*(\\w+): \\[(.*?)],$")
                .matcher(constant(MESSAGE_HTML_ELEMENTS_TS, "MESSAGE_HTML_ELEMENTS", "\\{", "\\n};"));
        while (element.find()) {
            frontend.put(element.group(1), names(element.group(2)));
        }
        Map<String, Set<String>> backend = new TreeMap<>();
        MessageHtmlCleaner.ELEMENTS.forEach((name, attributes) -> backend.put(name, new TreeSet<>(attributes)));
        backend.get("a").addAll(List.of("target", "rel"));

        assertEquals(backend, frontend,
                "MessageHtmlCleaner.ELEMENTS and " + MESSAGE_HTML_ELEMENTS_TS + " have drifted apart");
        assertEquals(new TreeSet<>(MessageHtmlCleaner.COMMON_ATTRIBUTES),
                names(constant(MESSAGE_HTML_ELEMENTS_TS, "MESSAGE_HTML_COMMON_ATTRIBUTES", "\\[", "];")));
        assertEquals(new TreeSet<>(MessageHtmlCleaner.LINK_SCHEMES),
                names(constant(MESSAGE_HTML_ELEMENTS_TS, "MESSAGE_LINK_SCHEMES", "\\[", "];")));
    }

    /** What stands between the start and the end of a constant's value in a file of the frontend */
    private static String constant(String file, String name, String start, String end) throws IOException {
        // The frontend's lists are in the base product's repository only. This class also runs in every country build
        // (the country build group), from niord-base's test-jar and in a country repository's tree, where the check
        // does not apply.
        assumeTrue(insideBaseProduct(), "the frontend's list is checked in the base product's own build");
        Matcher value = Pattern.compile("export const " + name + "\\b[^=]*=\\s*" + start + "(.*?)" + end, Pattern.DOTALL)
                .matcher(Files.readString(repositoryFile(file)));
        assertTrue(value.find(), "no " + name + " in " + file);
        return value.group(1);
    }

    /** The quoted names of a list */
    private static Set<String> names(String list) {
        Set<String> names = new TreeSet<>();
        Matcher name = Pattern.compile("'([^']*)'").matcher(list);
        while (name.find()) {
            names.add(name.group(1));
        }
        return names;
    }

    /** Whether the working directory is in the base product's tree: be/niord/pom.xml is at or above it */
    private static boolean insideBaseProduct() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("be/niord/pom.xml"))) {
                return true;
            }
        }
        return false;
    }

    /** Finds a file of the repository from the working directory (the module's directory under Maven) upwards */
    private static Path repositoryFile(String path) {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path file = dir.resolve(path);
            if (Files.isRegularFile(file)) {
                return file;
            }
        }
        return fail(path + " not found in " + Path.of("").toAbsolutePath() + " or above it");
    }
}
