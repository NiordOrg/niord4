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

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessagePartDescVo;
import org.niord.model.message.MessagePartVo;
import org.niord.model.message.MessageVo;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PrintedMembers}: a document is compared with the messages it was made for, by marks that are gone again
 * before the document is laid out.
 */
class PrintedMembersTest {

    private static MessageVo message(String uid, String shortId, String title) {
        MessageDescVo desc = new MessageDescVo();
        desc.setLang("en");
        desc.setTitle(title);
        MessageVo message = new MessageVo();
        message.setId(uid);
        message.setShortId(shortId);
        message.setDescs(new ArrayList<>(List.of(desc)));
        return message;
    }

    private static String title(MessageVo message) {
        return message.getDescs().getFirst().getTitle();
    }

    private static List<String> names(List<PrintedMembers.Member> members) {
        return members.stream().map(PrintedMembers.Member::name).toList();
    }

    private static Document read(PrintedMembers members, String html) {
        Document doc = Jsoup.parse(html);
        members.readAndRemove(html, doc);
        assertFalse(doc.outerHtml().contains(String.valueOf(PrintedMembers.MARK_START)), doc.outerHtml());
        assertFalse(doc.outerHtml().contains(String.valueOf(PrintedMembers.MARK_END)), doc.outerHtml());
        return doc;
    }

    @Test
    void aDocumentThatHoldsEveryMessageMissesNone() {
        MessageVo a = message("u1", "NM-1", "Buoy");
        MessageVo b = message("u2", "NM-2", "<b>Light</b>");
        PrintedMembers members = PrintedMembers.mark(List.of(a, b));

        Document doc = read(members, "<html><body><p>" + title(a) + "</p><p>" + title(b) + "</p></body></html>");

        assertEquals(List.of(), members.lost());
        assertEquals(List.of(), members.notPrinted());
        assertEquals("<p>Buoy</p><p><b>Light</b></p>", doc.body().html().replace("\n", ""));
    }

    /** A message the template wrote and the document does not hold is lost; one it did not write is not printed */
    @Test
    void aLostMessageAndOneThatIsNotPrintedAreToldApart() {
        MessageVo a = message("u1", "NM-1", "Buoy");
        MessageVo b = message("u2", "NM-2", "Light");
        MessageVo c = message("u3", "NM-3", "Wreck");
        PrintedMembers members = PrintedMembers.mark(List.of(a, b, c));

        read(members, "<html><body><p>" + title(a) + "</p><svg><!-- <p>" + title(b) + "</p>");

        assertEquals(List.of(new PrintedMembers.Member("u2", "NM-2")), members.lost());
        assertEquals(List.of(new PrintedMembers.Member("u3", "NM-3")), members.notPrinted());
    }

    /** Text the PDF engine does not draw is not in the document */
    @Test
    void aMessageInAnElementThatIsNotDrawnIsLost() {
        for (String element : List.of("textarea", "template", "select><option", "title")) {
            MessageVo a = message("u1", "NM-1", "Buoy");
            PrintedMembers members = PrintedMembers.mark(List.of(a));
            read(members, "<html><body><p>x</p><" + element + ">" + title(a));
            assertEquals(List.of("NM-1"), names(members.lost()), element);
        }
    }

    /** A title printed in a heading, in an attribute, in the head and in an address leaves no mark anywhere */
    @Test
    void theMarksGoFromEveryPlace() {
        MessageVo a = message("u1", "NM-1", "Buoy");
        PrintedMembers members = PrintedMembers.mark(List.of(a));

        Document doc = read(members, "<html><head><title>" + title(a) + "</title><style>/*" + title(a)
                + "*/</style></head><body><p title=\"" + title(a) + "\">" + title(a) + "</p><a href=\"/x?t="
                + URLEncoder.encode(title(a), StandardCharsets.UTF_8) + "\">x</a></body></html>");

        assertEquals("Buoy", doc.title());
        assertEquals("Buoy", doc.selectFirst("p").attr("title"));
        assertEquals("Buoy", doc.selectFirst("p").text());
        assertEquals("/x?t=Buoy", doc.selectFirst("a").attr("href"));
        assertEquals("/*Buoy*/", doc.selectFirst("style").data());
        assertEquals(List.of(), members.lost());
    }

    /** One text of a message is enough to hold it: a report that prints the subject and no title prints the message */
    @Test
    void aMessageIsHeldByAnyOfItsTexts() {
        MessagePartDescVo partDesc = new MessagePartDescVo();
        partDesc.setLang("en");
        partDesc.setSubject("Subject");
        partDesc.setDetails("<p>Details</p>");
        MessagePartVo part = new MessagePartVo();
        part.setDescs(new ArrayList<>(List.of(partDesc)));
        MessageVo a = message("u1", "NM-1", "Buoy");
        a.setParts(new ArrayList<>(List.of(part)));

        PrintedMembers members = PrintedMembers.mark(List.of(a));
        read(members, "<html><body>" + partDesc.getDetails() + "</body></html>");
        assertEquals(List.of(), members.lost());
        assertEquals(List.of(), members.notPrinted());

        members.unmark();
        assertEquals("Buoy", title(a));
        assertEquals("Subject", partDesc.getSubject());
        assertEquals("<p>Details</p>", partDesc.getDetails());
    }

    /** A message with none of the three texts has nothing to look for, and is in neither list */
    @Test
    void aMessageWithoutTextsIsNotJudged() {
        MessageVo blank = message("u1", "NM-1", " ");
        MessageVo none = new MessageVo();
        none.setId("u2");
        PrintedMembers members = PrintedMembers.mark(List.of(blank, none));

        read(members, "<html><body></body></html>");

        assertEquals(" ", title(blank));
        assertEquals(List.of(), members.lost());
        assertEquals(List.of(), members.notPrinted());
    }

    @Test
    void aMessageIsNamedByItsShortIdElseItsTitleElseItsUid() {
        PrintedMembers members = PrintedMembers.mark(List.of(message("u1", "NM-1", "Buoy"),
                message("u2", null, "<b>Light</b> &amp; buoy")));
        read(members, "<html><body></body></html>");
        assertEquals(List.of("NM-1", "Light & buoy"), names(members.notPrinted()));
    }

    @Test
    void theMarkCharactersOfATextGo() {
        assertNull(PrintedMembers.withoutMarks(null));
        assertEquals("Buoy", PrintedMembers.withoutMarks("Buoy"));
        assertEquals("Buoy 12", PrintedMembers.withoutMarks("\uEFA07\uEFA1Buoy \uEFA112\uEFA0"));

        MessageVo a = message("u1", "NM-1", "\uEFA05\uEFA1Buoy");
        PrintedMembers.mark(List.of(a)).unmark();
        assertEquals("Buoy", title(a));
        assertTrue(PrintedMembers.withoutMarks("").isEmpty());
    }
}
