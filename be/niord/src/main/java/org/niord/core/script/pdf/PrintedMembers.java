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

import org.apache.commons.lang3.StringUtils;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessagePartDescVo;
import org.niord.model.message.MessagePartVo;
import org.niord.model.message.MessageVo;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Tells which of a document's messages the finished document holds.
 * <p>
 * A document's template is a deployment's own row, so the check needs nothing from it. Before the template runs,
 * {@link #mark} puts a short mark in front of every title, subject and details text: the message's number in the list
 * between two private-use characters. They are plain characters, not markup, so a template that prints a title inside
 * an attribute works as before. {@link #readAndRemove} then looks for the marks in two places, in the HTML the
 * template wrote and in the text of the parsed document, which is what the PDF engine draws, and removes every one
 * of them before anything is laid out:
 * <ul>
 *     <li>a message whose mark is in the HTML and not in the document's text is <em>lost</em>: the template wrote it,
 *     and markup left open in the template hides it;</li>
 *     <li>a message whose mark is not in the HTML is <em>not printed</em>: the template left it out, which some
 *     reports do on purpose (the T&amp;P list prints the temporary and preliminary notices only).</li>
 * </ul>
 * A message without a title, a subject and details has nothing to mark and is in neither list.
 */
public final class PrintedMembers {

    /** The private-use characters around the number of a mark */
    static final char MARK_START = '\uEFA0';
    static final char MARK_END = '\uEFA1';

    private static final Pattern MARK = Pattern.compile(MARK_START + "(\\d+)" + MARK_END);

    /** A mark as an address holds it when the template encodes the text it prints there: the UTF-8 bytes escaped */
    private static final Pattern ENCODED_MARK = Pattern.compile("%EE%BE%A0\\d+%EE%BE%A1", Pattern.CASE_INSENSITIVE);

    /** Elements whose text the PDF engine does not draw as a part of the page */
    private static final Set<String> NOT_DRAWN = Set.of("title", "textarea", "select", "template");

    /**
     * A message of the document
     *
     * @param uid the message's uid
     * @param name what an administrator knows it by: its short id, else its title, else its uid
     */
    public record Member(String uid, String name) {
    }

    private final List<MessageVo> messages;
    private final List<Member> members = new ArrayList<>();
    private final BitSet marked = new BitSet();
    private List<Member> lost = List.of();
    private List<Member> notPrinted = List.of();

    private PrintedMembers(Collection<? extends MessageVo> messages) {
        this.messages = List.copyOf(messages);
        for (MessageVo message : this.messages) {
            members.add(new Member(message.getId(), nameOf(message)));
        }
    }

    /**
     * Marks the texts of the messages, in place.
     *
     * @param messages the messages of the document, each once, cleaned
     * @return the members to look for in the document
     */
    public static PrintedMembers mark(Collection<? extends MessageVo> messages) {
        PrintedMembers printed = new PrintedMembers(messages);
        for (int i = 0; i < printed.messages.size(); i++) {
            int index = i;
            changeTexts(printed.messages.get(i), text -> {
                String unmarked = withoutMarks(text);
                if (StringUtils.isBlank(unmarked)) {
                    return unmarked;
                }
                printed.marked.set(index);
                return MARK_START + Integer.toString(index) + MARK_END + unmarked;
            });
        }
        return printed;
    }

    /** Takes the marks out of the messages' texts again, so the caller's value objects are as they were */
    public void unmark() {
        messages.forEach(message -> changeTexts(message, PrintedMembers::withoutMarks));
    }

    /**
     * Compares the HTML the template wrote with the parsed document, and removes the marks from the document.
     *
     * @param html the HTML the template wrote
     * @param doc the document parsed from it, as it will be laid out
     */
    void readAndRemove(String html, Document doc) {
        BitSet written = new BitSet();
        read(html, written);

        BitSet drawn = new BitSet();
        doc.body().nodeStream(TextNode.class)
                .filter(text -> text.getWholeText().indexOf(MARK_START) >= 0 && isDrawn(text))
                .forEach(text -> read(text.getWholeText(), drawn));
        remove(doc);

        lost = membersWhere(index -> written.get(index) && !drawn.get(index));
        notPrinted = membersWhere(index -> marked.get(index) && !written.get(index));
    }

    /** Whether the PDF engine draws the text: not when it is in an element that is no part of the page */
    private static boolean isDrawn(TextNode text) {
        return text.parent() instanceof Element parent
                && Stream.concat(Stream.of(parent), parent.parents().stream())
                        .noneMatch(element -> NOT_DRAWN.contains(element.normalName()));
    }

    private static void read(String text, BitSet found) {
        Matcher mark = MARK.matcher(text);
        while (mark.find()) {
            // A longer number is none of ours
            if (mark.group(1).length() < 10) {
                found.set(Integer.parseInt(mark.group(1)));
            }
        }
    }

    private static void remove(Document doc) {
        doc.nodeStream(TextNode.class).filter(text -> hasMark(text.getWholeText())).toList()
                .forEach(text -> text.text(withoutMarks(text.getWholeText())));
        doc.nodeStream(DataNode.class).filter(data -> hasMark(data.getWholeData())).toList()
                .forEach(data -> data.setWholeData(withoutMarks(data.getWholeData())));
        doc.nodeStream(Comment.class).filter(comment -> hasMark(comment.getData())).toList()
                .forEach(comment -> comment.setData(withoutMarks(comment.getData())));
        doc.nodeStream(Element.class).forEach(element -> {
            for (Attribute attribute : element.attributes().asList()) {
                String value = ENCODED_MARK.matcher(withoutMarks(attribute.getValue())).replaceAll("");
                if (!value.equals(attribute.getValue())) {
                    element.attr(attribute.getKey(), value);
                }
            }
        });
    }

    private List<Member> membersWhere(IntPredicate condition) {
        return IntStream.range(0, members.size()).filter(condition)
                .mapToObj(members::get).toList();
    }

    /** The messages the template wrote and the document does not hold */
    public List<Member> lost() {
        return lost;
    }

    /** The messages the template did not write */
    public List<Member> notPrinted() {
        return notPrinted;
    }

    /**
     * Returns the text without marks and without the two characters of a mark. The cleaner calls it for every text
     * of a message, so a message cannot carry a mark of its own.
     *
     * @param text a text, or null
     * @return the text without marks, or null
     */
    public static String withoutMarks(String text) {
        if (!hasMark(text)) {
            return text;
        }
        return StringUtils.replaceChars(MARK.matcher(text).replaceAll(""), "" + MARK_START + MARK_END, "");
    }

    private static boolean hasMark(String text) {
        return StringUtils.containsAny(text, MARK_START, MARK_END);
    }

    /** Replaces the title, and the subject and details of each part, in every language */
    private static void changeTexts(MessageVo message, UnaryOperator<String> change) {
        if (message.getDescs() != null) {
            for (MessageDescVo desc : message.getDescs()) {
                desc.setTitle(change.apply(desc.getTitle()));
            }
        }
        if (message.getParts() != null) {
            for (MessagePartVo part : message.getParts()) {
                if (part.getDescs() != null) {
                    for (MessagePartDescVo desc : part.getDescs()) {
                        desc.setSubject(change.apply(desc.getSubject()));
                        desc.setDetails(change.apply(desc.getDetails()));
                    }
                }
            }
        }
    }

    private static String nameOf(MessageVo message) {
        Stream<String> titles = message.getDescs() == null ? Stream.empty()
                : message.getDescs().stream().map(MessageDescVo::getTitle);
        return Stream.concat(Stream.of(StringUtils.defaultString(message.getShortId())), titles)
                .filter(StringUtils::isNotBlank)
                .map(text -> Jsoup.parseBodyFragment(text).text())
                .filter(StringUtils::isNotBlank)
                .findFirst()
                .orElseGet(() -> Objects.toString(message.getId(), ""));
    }

    /** The names of the members, for a message to an administrator */
    static String names(List<Member> members) {
        return members.stream().map(Member::name).collect(Collectors.joining(", "));
    }

    /**
     * The document does not hold every message the template wrote, and the caller asked for a document that holds
     * them all. Thrown before anything is laid out.
     */
    public static final class MembersLostException extends Exception {

        private final transient List<Member> lost;

        MembersLostException(List<Member> lost) {
            super("the document does not hold every message the template wrote; missing: " + names(lost));
            this.lost = lost;
        }

        /** The messages that are missing from the document */
        public List<Member> lost() {
            return lost;
        }
    }
}
