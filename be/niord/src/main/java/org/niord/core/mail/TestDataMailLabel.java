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
package org.niord.core.mail;

import org.niord.core.TestDataLabel;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The test-data label a non-production deployment puts on every mail as it leaves ({@link MailService#deliver}): the
 * subject starts with {@link TestDataLabel#TITLE_PREFIX}, the HTML body starts with a block of its own carrying
 * {@link TestDataLabel#LONG}, and a plain-text body starts with that text on a line of its own. The mail object is
 * changed, never what is stored: a queued mail keeps its subject and contents as they were queued, and is labelled
 * afresh each time it is sent. Labelling a mail twice labels it once.
 */
final class TestDataMailLabel {

    /** The attribute that tells the block in a body already labelled */
    static final String MARKER_ATTRIBUTE = "data-niord-test-data";

    /**
     * The block the HTML body starts with. Inline styles only: mail clients drop style sheets, and the mail's own
     * styles were inlined before it is labelled.
     */
    static final String HTML_BLOCK = "<div " + MARKER_ATTRIBUTE + "=\"1\" style=\"border:4px solid #c00000;"
            + "color:#c00000;background-color:#ffffff;font-family:Arial,Helvetica,sans-serif;font-size:28px;"
            + "font-weight:bold;line-height:1.2;text-align:center;padding:12px 8px;margin:0 0 16px 0\">"
            + TestDataLabel.LONG + "</div>";

    /** The opening body tag, with or without attributes */
    private static final Pattern BODY_TAG = Pattern.compile("<body(?:\\s[^>]*)?>", Pattern.CASE_INSENSITIVE);

    private TestDataMailLabel() {
    }

    /**
     * Labels the mail's subject and bodies. A mail with neither an HTML nor a plain-text body gets the label as its
     * plain text; a mail without a subject is left without one, for the composition to refuse as before.
     *
     * @param mail the mail to label
     */
    static void label(Mail mail) {
        if (mail.getSubject() != null) {
            mail.setSubject(TestDataLabel.prefix(mail.getSubject()));
        }
        if (mail.getHtmlText() != null) {
            mail.setHtmlText(labelHtml(mail.getHtmlText()));
        }
        if (mail.getPlainText() != null || mail.getHtmlText() == null) {
            mail.setPlainText(labelPlainText(mail.getPlainText()));
        }
    }

    /**
     * Returns the HTML with {@link #HTML_BLOCK} right after the opening body tag, or in front of the text when it has
     * none. A text that already starts with the block (after its body tag) is returned as it is; the block or its
     * attribute anywhere else in the text, as in a quoted mail, labels nothing.
     *
     * @param html the HTML body
     * @return the labelled HTML body
     */
    static String labelHtml(String html) {
        Matcher body = BODY_TAG.matcher(html);
        int at = body.find() ? body.end() : 0;
        if (html.startsWith(HTML_BLOCK, at)) {
            return html;
        }
        return html.substring(0, at) + HTML_BLOCK + html.substring(at);
    }

    /**
     * Returns the plain text with {@link TestDataLabel#LONG} as its first line, or the label alone for no text. A text
     * that already starts with it is returned as it is.
     *
     * @param text the plain-text body, or null
     * @return the labelled plain-text body
     */
    static String labelPlainText(String text) {
        if (text == null || text.isEmpty()) {
            return TestDataLabel.LONG;
        }
        if (text.startsWith(TestDataLabel.LONG)) {
            return text;
        }
        return TestDataLabel.LONG + "\n\n" + text;
    }
}
