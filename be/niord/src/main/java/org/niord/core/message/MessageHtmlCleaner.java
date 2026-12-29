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

import org.apache.commons.lang3.StringUtils;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.jsoup.select.NodeFilter;
import org.niord.core.script.pdf.PrintedMembers;
import org.niord.core.util.SameOriginFetch;
import org.niord.model.message.AreaDescVo;
import org.niord.model.message.AreaVo;
import org.niord.model.message.AttachmentDescVo;
import org.niord.model.message.CategoryDescVo;
import org.niord.model.message.CategoryVo;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessagePartDescVo;
import org.niord.model.message.MessageVo;
import org.niord.model.message.ReferenceDescVo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Cleans the texts of a message before they go into a document: a mail or a printed report.
 * <p>
 * The templates print these texts unescaped, so only the markup of the product's own list may reach them:
 * {@link #ELEMENTS}, {@link #COMMON_ATTRIBUTES} and {@link #LINK_SCHEMES}, the same list as the frontends'
 * {@code fe/shared-html/message-html-elements.ts} ({@code MessageHtmlCleanerTest} fails when the two drift
 * apart), so a message looks the same in a mail, in print and on the screen. A cleaned text is balanced: whatever
 * its author left open, it affects nothing outside its own place in the document.
 * <p>
 * An element that is not on the list loses its tag and keeps its content. A text that cannot be cleaned, and one
 * that leaves a comment or a drawing open before some of its words, is printed as its words without markup, so the
 * words after the open start are not lost. Only the document is cleaned. The stored message keeps what its author
 * wrote, so pass a value object made for the document.
 */
public final class MessageHtmlCleaner {

    private static final Logger log = LoggerFactory.getLogger(MessageHtmlCleaner.class);

    /** What the document is, which decides only where an image may come from */
    public enum Outlet {

        /** A mail: images of the application's own origin */
        MAIL,

        /** A printed report: images of the application's own origin, and embedded PNG, JPEG and GIF pictures */
        PRINT
    }

    // ------------------------------------------------------------------------------------------- //
    // The list
    // ------------------------------------------------------------------------------------------- //

    /** The attributes any element of the list may carry, each with a value of its own rule ({@link #allowed}) */
    static final Set<String> COMMON_ATTRIBUTES = Set.of("class", "dir", "lang", "style", "title");

    /** The elements a message text may hold, each with the attributes it may carry beside the common ones */
    static final Map<String, Set<String>> ELEMENTS = elements();

    /** The schemes a link may have. A relative link is made absolute against the application's address */
    static final List<String> LINK_SCHEMES = List.of("http", "https", "mailto", "tel");

    /**
     * The classes a message text keeps, by the element that carries them. The names are the message-HTML class
     * vocabulary of the frontends, {@code MESSAGE_HTML_CLASSES} in {@code fe/shared-html/message-html-classes.ts}:
     * the rich-text editor's table, row and cell classes, the position lists and tables the geometry templates
     * write, and the no-wrap span. The style sheet {@code common.css} of the documents styles them.
     */
    static final Map<String, Set<String>> MESSAGE_CLASSES = Map.of(
            "table", Set.of("condensed", "no-border", "position-table", "positions"),
            "ul", Set.of("positions"),
            "tr", Set.of("underline"),
            "td", Set.of("pos-col", "pos-index", "underline"),
            "th", Set.of("pos-col", "pos-index", "underline"),
            "span", Set.of("no-wrap"));

    /** The elements that go with what they hold: none of it is a word of the message */
    private static final Set<String> REMOVED_WITH_CONTENT =
            Set.of("script", "style", "template", "svg", "math", "iframe", "object", "embed");

    /** Those of them that can hold another of their own kind. The content of the others is read up to the first end */
    private static final Set<String> NESTING = Set.of("template", "svg", "math", "object");

    /** Elements that separate their words from the text around them, beyond those the parser knows as blocks */
    private static final Set<String> MORE_BLOCKS = Set.of("legend", "option", "summary", "xmp");

    /** The list as jsoup enforces it. Built from nothing, so a new version of the library cannot widen it */
    private static final Safelist SAFELIST = safelist();

    // ------------------------------------------------------------------------------------------- //
    // The limits
    // ------------------------------------------------------------------------------------------- //

    /** The deepest nesting of elements that is still formatting; a deeper text is printed without markup */
    private static final int MAX_DEPTH = 50;

    /** The most columns or rows a cell or a column spans */
    private static final int MAX_SPAN = 100;

    /** The widest border, padding or spacing of a table, in pixels */
    private static final int MAX_BORDER = 50;

    /** The widest and highest a picture or a table may be, in CSS pixels, and in percent of its place */
    private static final int MAX_LENGTH_PIXELS = 2000;
    private static final int MAX_LENGTH_PERCENT = 100;

    /** The widest indent that is still an indent, in CSS pixels, as in {@code message-html-declarations.ts} */
    private static final int MAX_INDENT_PIXELS = 160;

    /** How often a text is read until the result stays as it is; one that never does is printed without markup */
    private static final int MAX_PASSES = 10;

    /** A width or height as the editor's size fields suggest it: a number with an optional unit */
    private static final Pattern CSS_LENGTH =
            Pattern.compile("\\s*(\\d+(?:\\.\\d*)?)\\s*(em|px|%|cm|mm|in|pt|pc)?\\s*", Pattern.CASE_INSENSITIVE);

    /** An indent: a number with one of the units a word processor writes */
    private static final Pattern INDENT = Pattern.compile("(\\d+(?:\\.\\d+)?)(px|rem|em|pt|cm)");

    /** How many CSS pixels a unit is worth */
    private static final Map<String, Double> PIXELS_PER_UNIT = Map.of(
            "px", 1d, "em", 16d, "rem", 16d, "in", 96d, "pt", 96d / 72, "pc", 16d, "cm", 96 / 2.54, "mm", 96 / 25.4);

    /** The values of an attribute that has a fixed set of them. Compared in lower case, but for a list's type */
    private static final Map<String, Set<String>> VALUES = Map.of(
            "align", Set.of("left", "right", "center", "justify"),
            "valign", Set.of("top", "middle", "bottom", "baseline"),
            "dir", Set.of("ltr", "rtl", "auto"),
            "scope", Set.of("row", "col", "rowgroup", "colgroup"));

    private static final Set<String> LIST_TYPES = Set.of("1", "a", "A", "i", "I", "disc", "circle", "square");

    private static final Pattern EMBEDDED_PICTURE =
            Pattern.compile("data:image/(?:png|jpe?g|gif)[;,].*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** The characters that could end or alter the attribute a value is printed into, or start a tag */
    private static final char[] MARKUP = { '"', '<', '>', '&' };

    private MessageHtmlCleaner() {
    }

    private static Map<String, Set<String>> elements() {
        Map<String, Set<String>> elements = new TreeMap<>();
        for (String name : ("br cite code del em i ins mark q s small span strike strong sub sup u b"
                + " blockquote dd div dl dt h1 h2 h3 h4 h5 h6 hr li p pre").split(" ")) {
            elements.put(name, Set.of());
        }
        elements.put("a", Set.of("href"));
        elements.put("img", Set.of("src", "alt", "width", "height"));
        elements.put("ol", Set.of("start", "type"));
        elements.put("ul", Set.of("type"));
        Map<String, List<String>> tables = Map.of(
                "caption", List.of(), "tbody", List.of(), "tfoot", List.of(), "thead", List.of(), "tr", List.of(),
                "col", List.of("span"), "colgroup", List.of("span"),
                "table", List.of("border", "cellpadding", "cellspacing"),
                "td", List.of("colspan", "rowspan", "nowrap"),
                "th", List.of("colspan", "rowspan", "nowrap", "scope"));
        tables.forEach((name, own) -> {
            Set<String> attributes = new TreeSet<>(own);
            attributes.addAll(List.of("width", "align", "valign"));
            elements.put(name, Collections.unmodifiableSet(attributes));
        });
        return Collections.unmodifiableMap(elements);
    }

    private static Safelist safelist() {
        Safelist safelist = new Safelist();
        ELEMENTS.forEach((name, own) -> {
            safelist.addTags(name);
            safelist.addAttributes(name, COMMON_ATTRIBUTES.toArray(String[]::new));
            if (!own.isEmpty()) {
                safelist.addAttributes(name, own.toArray(String[]::new));
            }
        });
        safelist.addProtocols("a", "href", LINK_SCHEMES.toArray(String[]::new));
        // Which embedded picture stays, and in which document, is decided by isAllowedImage
        safelist.addProtocols("img", "src", "http", "https", "data");
        return safelist;
    }

    /**
     * How a cleaned text is written. Characters are escaped the XHTML way, so a no-break space is written
     * {@code &#xa0;}: a template may upper-case the text (the SafetyNET mail does), and {@code &NBSP;} is not a
     * character reference.
     *
     * @return the output settings
     */
    public static Document.OutputSettings outputSettings() {
        return new Document.OutputSettings().prettyPrint(false).escapeMode(Entities.EscapeMode.xhtml);
    }

    // ------------------------------------------------------------------------------------------- //
    // A message
    // ------------------------------------------------------------------------------------------- //

    /**
     * Cleans, in place, the parts of a message that the templates print unescaped.
     * <p>
     * Of every language, the title, vicinity, publications and source, the subject and details of each part, the
     * description of each reference and the caption of each attachment are cleaned with {@link #cleanMessageText}.
     * The names of the areas and categories with their parents, and of the charts, become plain text, and so does
     * a short id or a referenced message id that holds a markup character. An attachment's path, width and height
     * go into the attributes of its image: a markup character in the path is written as its percent escape, and a
     * width or height that is not a plain CSS length within the limits is dropped.
     * <p>
     * Cleaning twice gives what cleaning once gives. Pass a value object made for the document, never one that is
     * stored or cached.
     *
     * @param message the message value object to clean
     * @param baseUri the application's base URI
     * @param outlet what the document is
     * @return the message, for chaining
     */
    public static <M extends MessageVo> M cleanMessage(M message, String baseUri, Outlet outlet) {
        if (message == null) {
            return null;
        }
        String uid = message.getId();
        forEach(message.getDescs(), (MessageDescVo desc) -> {
            desc.setTitle(clean(desc.getTitle(), baseUri, outlet, uid, "title"));
            desc.setVicinity(clean(desc.getVicinity(), baseUri, outlet, uid, "vicinity"));
            desc.setPublication(clean(desc.getPublication(), baseUri, outlet, uid, "publication"));
            desc.setInternalPublication(
                    clean(desc.getInternalPublication(), baseUri, outlet, uid, "internal publication"));
            desc.setSource(clean(desc.getSource(), baseUri, outlet, uid, "source"));
        });
        forEach(message.getParts(), part -> forEach(part.getDescs(), (MessagePartDescVo desc) -> {
            desc.setSubject(clean(desc.getSubject(), baseUri, outlet, uid, "subject"));
            desc.setDetails(clean(desc.getDetails(), baseUri, outlet, uid, "details"));
        }));
        forEach(message.getReferences(), ref -> {
            if (MessageIdMarkup.holdsMarkup(ref.getMessageId())) {
                ref.setMessageId(plainName(ref.getMessageId()));
            }
            forEach(ref.getDescs(), (ReferenceDescVo desc) -> desc.setDescription(
                    clean(desc.getDescription(), baseUri, outlet, uid, "reference description")));
        });
        forEach(message.getAttachments(), att -> {
            att.setPath(pathWithoutMarkup(att.getPath()));
            att.setWidth(cssLength(att.getWidth()));
            att.setHeight(cssLength(att.getHeight()));
            forEach(att.getDescs(), (AttachmentDescVo desc) -> desc.setCaption(
                    clean(desc.getCaption(), baseUri, outlet, uid, "attachment caption")));
        });

        if (MessageIdMarkup.holdsMarkup(message.getShortId())) {
            message.setShortId(plainName(message.getShortId()));
        }
        forEach(message.getAreas(), leaf -> {
            for (AreaVo area = leaf; area != null; area = area.getParent()) {
                forEach(area.getDescs(), (AreaDescVo desc) -> desc.setName(plainName(desc.getName())));
            }
        });
        forEach(message.getCategories(), leaf -> {
            for (CategoryVo category = leaf; category != null; category = category.getParent()) {
                forEach(category.getDescs(), (CategoryDescVo desc) -> desc.setName(plainName(desc.getName())));
            }
        });
        forEach(message.getCharts(), chart -> {
            chart.setChartNumber(plainName(chart.getChartNumber()));
            chart.setName(plainName(chart.getName()));
        });
        return message;
    }

    /**
     * Returns a name as text a template can print into an element or an attribute: without tags, and its markup
     * characters escaped. The result is the same when it is cleaned again, which an escape alone would not give:
     * two areas may share one parent. A name without a markup character is returned as it is.
     */
    private static String plainName(String name) {
        String text = PrintedMembers.withoutMarks(name);
        if (!StringUtils.containsAny(text, MARKUP)) {
            return text;
        }
        String clean;
        try {
            clean = Jsoup.clean(text, "", Safelist.none(), outputSettings());
        } catch (RuntimeException | StackOverflowError e) {
            clean = "";
        }
        return (StringUtils.isBlank(clean) ? plainText(text) : clean).replace("\"", "&quot;");
    }

    /**
     * Returns an attachment's path with the markup characters as percent escapes. The repository writes a path
     * encoded, so a path it wrote holds none of them; any other character is left as it is, since encoding the
     * whole path would encode an encoded one a second time.
     */
    private static String pathWithoutMarkup(String path) {
        return !StringUtils.containsAny(path, MARKUP) ? path
                : path.replace("\"", "%22").replace("<", "%3C").replace(">", "%3E").replace("&", "%26");
    }

    /** Applies the action to each element of a list that may be null */
    private static <T> void forEach(List<T> list, Consumer<T> action) {
        if (list != null) {
            list.forEach(action);
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // A text
    // ------------------------------------------------------------------------------------------- //

    /**
     * Cleans a text of a message.
     * <p>
     * The elements and attributes of the list stay. Any other element loses its tag and keeps its content, as a
     * {@code div} when it is a block, so that words do not run together; a script, a style, a drawing and an
     * embedded document go with their content. A class of {@link #MESSAGE_CLASSES} stays on the element it is
     * meant for. Of an inline style, an alignment and an indent stay ({@link #declarations}). A number above its
     * limit, or a value that is none of an attribute's values, drops the attribute. Relative links and image
     * sources are made absolute against the base URI; without one they cannot be resolved and are dropped.
     * <p>
     * An image stays when its source is on the origin of the base URI, and in print also when it is an embedded
     * PNG, JPEG or GIF picture. Any other image goes.
     * <p>
     * It never throws, and never returns nothing for a text that holds words: a text nested too deeply, one that
     * leaves a comment or an element that goes with its content open before some of its words, and one that cannot
     * be cleaned, come back as their words, escaped. Blank text is returned as it is.
     *
     * @param html the HTML of a message text
     * @param baseUri the application's base URI
     * @param outlet what the document is
     * @return the cleaned HTML
     */
    public static String cleanMessageText(String html, String baseUri, Outlet outlet) {
        return clean(html, baseUri, outlet, null, "text");
    }

    private static String clean(String html, String baseUri, Outlet outlet, String uid, String field) {
        if (StringUtils.isBlank(html)) {
            return html;
        }
        String text = PrintedMembers.withoutMarks(html);
        try {
            // Taking an element out, and an element in a place it cannot have, change how the result is read. So it
            // is read again until it stays as it is; a text that was clean before is read once
            String clean = text;
            String reason = "is nested too deeply";
            for (int i = 0; i < MAX_PASSES; i++) {
                Pass pass = pass(clean, baseUri, outlet);
                if (pass.unreadable() != null) {
                    reason = pass.unreadable();
                    break;
                }
                if (pass.html().equals(clean)) {
                    String words = pass.empty() ? plainText(text) : "";
                    return StringUtils.isBlank(words) ? clean : words;
                }
                clean = pass.html();
            }
            log.warn("The {} of message {} {} and is printed without its formatting", field, uid, reason);
            return plainText(text);
        } catch (RuntimeException | StackOverflowError e) {
            // Neither the text nor the exception's message, which may quote it
            log.warn("The {} of message {} could not be cleaned ({}) and is printed without its formatting",
                    field, uid, e.getClass().getName());
            return plainText(text);
        }
    }

    /**
     * What one reading of a text gave
     *
     * @param html the cleaned HTML
     * @param empty whether neither a word nor an image is left
     * @param unreadable why the text can only be printed as its words, or null when it was cleaned
     */
    private record Pass(String html, boolean empty, String unreadable) {

        static Pass unreadable(String reason) {
            return new Pass(null, false, reason);
        }
    }

    /** Reads a text as the content of a body, and notes where in the text each node starts and ends */
    private static Document parse(String html, String baseUri) {
        Document document = Document.createShell(baseUri);
        Parser.htmlParser().setTrackPosition(true).parseFragmentInput(html, document.body(), baseUri)
                .forEach(document.body()::appendChild);
        return document;
    }

    /** Reads and cleans a text once */
    private static Pass pass(String html, String baseUri, Outlet outlet) {
        Document dirty = parse(html, StringUtils.defaultString(baseUri));
        int[] deepest = { 0 };
        dirty.body().traverse((node, depth) -> {
            if (node instanceof Element) {
                deepest[0] = Math.max(deepest[0], depth);
            }
        });
        if (deepest[0] > MAX_DEPTH) {
            return Pass.unreadable("is nested too deeply");
        }
        if (leavesWordsInOpenMarkup(dirty.body(), html)) {
            return Pass.unreadable("leaves a comment or an element open that would take words along");
        }

        for (Element element : dirty.body().select("*")) {
            if (element == dirty.body()) {
                continue;
            }
            String name = element.normalName();
            if (REMOVED_WITH_CONTENT.contains(name)) {
                element.remove();
            } else if (!ELEMENTS.containsKey(name)) {
                takeOut(element);
            }
            if (ELEMENTS.containsKey(element.normalName())) {
                narrowAttributes(element);
                if ("img".equals(name) && !isAllowedImage(element, baseUri, outlet)) {
                    element.remove();
                }
            }
        }

        Document clean = new Cleaner(SAFELIST).clean(dirty);
        clean.outputSettings(outputSettings());
        // The parser takes a line break at the start of a pre as part of its tag, so one that is content is doubled
        for (Element pre : clean.body().select("pre")) {
            if (pre.childNodeSize() > 0 && pre.childNode(0) instanceof TextNode first
                    && first.getWholeText().startsWith("\n")) {
                first.text("\n" + first.getWholeText());
            }
        }
        boolean empty = StringUtils.isBlank(clean.body().text()) && clean.body().selectFirst("img") == null;
        // A mark written as a character reference is one only now; what is left around it is escaped
        return new Pass(PrintedMembers.withoutMarks(clean.body().html()), empty, null);
    }

    /**
     * Whether a comment, or an element that goes with its content, is never closed in the text and holds words. It
     * reaches further than its author meant, up to the end of the text or of the element around it.
     */
    private static boolean leavesWordsInOpenMarkup(Element body, String html) {
        String lower = lowerCase(html);
        boolean[] found = { false };
        body.filter((node, depth) -> {
            if (node instanceof Comment comment) {
                String source = html.substring(comment.sourceRange().startPos(), comment.sourceRange().endPos());
                // A declaration, such as those a word processor writes, is read as a comment and ends with its tag
                boolean closed = source.startsWith("<!--")
                        ? source.endsWith("-->") || source.endsWith("--!>") : source.endsWith(">");
                found[0] = !closed && StringUtils.isNotBlank(comment.getData());
            } else if (node instanceof Element element && REMOVED_WITH_CONTENT.contains(element.normalName())) {
                found[0] = element.endSourceRange().isImplicit()
                        && StringUtils.isNotBlank(element.wholeText() + element.data())
                        && endOf(element.normalName(), lower, element.sourceRange().endPos()) < 0;
                return found[0] ? NodeFilter.FilterResult.STOP : NodeFilter.FilterResult.SKIP_ENTIRELY;
            }
            return found[0] ? NodeFilter.FilterResult.STOP : NodeFilter.FilterResult.CONTINUE;
        });
        return found[0];
    }

    /** Takes an element that is not on the list out and leaves its content: in a div when it is a block */
    private static void takeOut(Element element) {
        // The content of some elements is read as data, not as text, and would go with the element
        for (DataNode data : element.dataNodes()) {
            data.replaceWith(new TextNode(data.getWholeData()));
        }
        if (element.isBlock() || MORE_BLOCKS.contains(element.normalName())) {
            element.tagName("div");
        } else {
            element.unwrap();
        }
    }

    /** Keeps the attributes of the list, each with an allowed value, and removes the rest */
    private static void narrowAttributes(Element element) {
        for (Attribute attribute : element.attributes().asList()) {
            String name = attribute.getKey();
            String value = allowed(element.normalName(), name.toLowerCase(Locale.ROOT),
                    PrintedMembers.withoutMarks(attribute.getValue()));
            if (value == null) {
                element.removeAttr(name);
            } else if (!value.equals(attribute.getValue())) {
                element.attr(name, value);
            }
        }
    }

    /** The value an attribute keeps on an element, or null when it goes */
    private static String allowed(String element, String attribute, String value) {
        if (!COMMON_ATTRIBUTES.contains(attribute) && !ELEMENTS.get(element).contains(attribute)) {
            return null;
        }
        return switch (attribute) {
            case "class" -> classes(element, value);
            case "style" -> declarations(value);
            case "width", "height" -> isCssLength(value) ? value : null;
            case "colspan", "rowspan", "span" -> isNumber(value, 1, MAX_SPAN) ? value : null;
            case "border", "cellpadding", "cellspacing" -> isNumber(value, 0, MAX_BORDER) ? value : null;
            case "start" -> value.trim().matches("-?\\d{1,9}") ? value : null;
            case "type" -> LIST_TYPES.contains(value.trim()) ? value : null;
            case "align", "valign", "dir", "scope" ->
                    VALUES.get(attribute).contains(value.trim().toLowerCase(Locale.ROOT)) ? value : null;
            // The scheme of a link is checked with the safelist, the source of an image by isAllowedImage
            default -> value;
        };
    }

    /** The classes of the vocabulary that are meant for the element, in the order they were written, or null */
    private static String classes(String element, String value) {
        Set<String> vocabulary = MESSAGE_CLASSES.getOrDefault(element, Set.of());
        String kept = Arrays.stream(value.trim().split("\\s+"))
                .distinct()
                .filter(vocabulary::contains)
                .collect(Collectors.joining(" "));
        return kept.isEmpty() ? null : kept;
    }

    /**
     * The declarations of an inline style a message keeps, rebuilt from the property name and a checked value, or
     * null when there is none: an alignment, and an indent no wider than {@link #MAX_INDENT_PIXELS}. The rules are
     * those of the frontends, {@code allowedDeclarations} in {@code fe/shared-html/message-html-declarations.ts}.
     */
    private static String declarations(String style) {
        List<String> kept = new ArrayList<>();
        for (String declaration : style.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String property = declaration.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = declaration.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
            boolean allowed = switch (property) {
                case "text-align" -> VALUES.get("align").contains(value);
                case "padding-left" -> {
                    Matcher indent = INDENT.matcher(value);
                    yield indent.matches() && pixels(indent.group(1), indent.group(2)) <= MAX_INDENT_PIXELS;
                }
                default -> false;
            };
            if (allowed) {
                kept.add(property + ": " + value);
            }
        }
        return kept.isEmpty() ? null : String.join("; ", kept);
    }

    private static boolean isAllowedImage(Element image, String baseUri, Outlet outlet) {
        String source = image.attr("src").trim();
        return !source.isEmpty() && SameOriginFetch.isSameOrigin(image.absUrl("src"), baseUri)
                || outlet == Outlet.PRINT && EMBEDDED_PICTURE.matcher(source).matches();
    }

    private static boolean isNumber(String value, int min, int max) {
        String digits = value.trim();
        if (!digits.matches("\\d{1,9}")) {
            return false;
        }
        int number = Integer.parseInt(digits);
        return number >= min && number <= max;
    }

    /** Returns a width or height when it is blank or an allowed CSS length, and null otherwise */
    private static String cssLength(String value) {
        return StringUtils.isBlank(value) || isCssLength(value) ? value : null;
    }

    /** Whether a value is a plain CSS length within the limits; a number without a unit is one of pixels */
    private static boolean isCssLength(String value) {
        Matcher length = CSS_LENGTH.matcher(value);
        if (!length.matches()) {
            return false;
        }
        String unit = StringUtils.defaultString(length.group(2), "px").toLowerCase(Locale.ROOT);
        return "%".equals(unit)
                ? Double.parseDouble(length.group(1)) <= MAX_LENGTH_PERCENT
                : pixels(length.group(1), unit) <= MAX_LENGTH_PIXELS;
    }

    private static double pixels(String number, String unit) {
        return Double.parseDouble(number) * PIXELS_PER_UNIT.get(unit);
    }

    // ------------------------------------------------------------------------------------------- //
    // The words alone
    // ------------------------------------------------------------------------------------------- //

    /** The start of a comment (group 0 alone), or the start tag of an element that goes with its content (group 1) */
    private static final Pattern REMOVED_START = Pattern.compile(
            "<!--|<(" + String.join("|", new TreeSet<>(REMOVED_WITH_CONTENT)) + ")(?=[\\s/>])[^<>]*+>?",
            Pattern.CASE_INSENSITIVE);

    /** A tag, a comment's start or another declaration */
    private static final Pattern TAG = Pattern.compile("</?[A-Za-z][^<>]*+>?|<![^<>]*+>|<!--");

    /**
     * The words of a text without its markup, escaped. The text is read as characters, not parsed, and once from
     * start to end, so it answers for every text. A comment, a script or a drawing goes with its content when it is
     * closed; one that is not closed would hold the words that follow, so there only its tag goes.
     */
    static String plainText(String html) {
        String lower = lowerCase(html);
        // Where the last end of each kind is, so a text with many starts and no end is not searched for each of them
        Map<String, Integer> lastEnds = new HashMap<>();
        StringBuilder words = new StringBuilder();
        int from = 0;
        Matcher start = REMOVED_START.matcher(html);
        while (start.find(from)) {
            words.append(html, from, start.start()).append(' ');
            String name = start.group(1) == null ? null : start.group(1).toLowerCase(Locale.ROOT);
            String end = name == null ? "-->" : "</" + name;
            int close = lastEnds.computeIfAbsent(end, lower::lastIndexOf) < start.end()
                    ? -1 : name == null ? lower.indexOf(end, start.end()) : endOf(name, lower, start.end());
            from = close < 0 ? start.end() : close + (name == null ? end.length() : 0);
        }
        words.append(html, from, html.length());
        String text = Parser.unescapeEntities(TAG.matcher(words).replaceAll(" "), false);
        return Entities.escape(PrintedMembers.withoutMarks(StringUtils.normalizeSpace(text)), outputSettings());
    }

    /**
     * Where the end tag of an element that goes with its content is, or -1 when the element is not closed. When
     * another of its kind starts first, the end tag is that one's. The search stops there too, so that many starts
     * are not each searched for to the end of the text.
     */
    private static int endOf(String name, String lower, int from) {
        int next = NESTING.contains(name) ? lower.indexOf("<" + name, from) : -1;
        return lower.indexOf("</" + name, from, next < 0 ? lower.length() : next);
    }

    /** The text with the letters of tag names in lower case and every character in its place */
    private static String lowerCase(String html) {
        return StringUtils.replaceChars(html, "ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz");
    }
}
