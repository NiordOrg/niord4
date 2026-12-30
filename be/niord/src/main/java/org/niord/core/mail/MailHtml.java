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

import org.apache.commons.lang3.StringUtils;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import org.niord.core.message.MessageHtmlCleaner;
import org.niord.core.message.MessageHtmlCleaner.Outlet;
import org.niord.model.message.MessageVo;

/**
 * Cleans the HTML that users write before it goes into a mail: the text of a comment, and the texts of a
 * message in a mailing-list mail, the mail dialog's mail and a comment mail.
 * <p>
 * The mail templates print these texts unescaped, so only harmless markup may reach them. A comment has an
 * allow-list of its own here, {@link #COMMENT_SAFELIST}. The texts of a message are cleaned by the cleaner every
 * document shares, {@link MessageHtmlCleaner}, which keeps a message's own formatting. Neither keeps a script, an
 * event handler or a resource from another origin. The templates' own markup (layout, style sheets, attachment
 * images) is trusted and left alone. Only the mail is cleaned: the stored comment and the stored message keep what
 * their authors wrote.
 */
public final class MailHtml {

    /**
     * The markup a comment keeps in a mail: formatting (paragraphs, line breaks, bold and italic, lists,
     * headings, tables, links with an http, https, ftp or mailto address), and no scripts, event handlers,
     * styles, classes or images.
     */
    private static final Safelist COMMENT_SAFELIST = Safelist.relaxed().removeTags("img");

    private MailHtml() {
    }

    /**
     * Cleans the HTML of a comment for a mail with {@link #COMMENT_SAFELIST}.
     * <p>
     * Relative links are made absolute against the application's base URI: a repository file is linked
     * root-relative, the mail is read elsewhere, and the allow-list keeps a link only with an allowed protocol.
     * Without a base URI a relative link cannot be resolved and is dropped. Blank HTML is returned as it is.
     *
     * @param html the HTML a user wrote
     * @param baseUri the application's base URI
     * @return the cleaned HTML
     */
    public static String cleanComment(String html, String baseUri) {
        if (StringUtils.isBlank(html)) {
            return html;
        }
        return Jsoup.clean(html, StringUtils.defaultString(baseUri), COMMENT_SAFELIST,
                MessageHtmlCleaner.outputSettings());
    }

    /**
     * Cleans a text of a message for a mail: {@link MessageHtmlCleaner#cleanMessageText} for {@link Outlet#MAIL}.
     *
     * @param html the HTML of a message text
     * @param baseUri the application's base URI
     * @return the cleaned HTML
     */
    public static String cleanMessageText(String html, String baseUri) {
        return MessageHtmlCleaner.cleanMessageText(html, baseUri, Outlet.MAIL);
    }

    /**
     * Cleans, in place, the parts of a message that the mail templates print unescaped:
     * {@link MessageHtmlCleaner#cleanMessage} for {@link Outlet#MAIL}. Pass a value object made for the mail, never
     * one that is stored or cached.
     *
     * @param message the message value object to clean
     * @param baseUri the application's base URI
     * @return the message, for chaining
     */
    public static <M extends MessageVo> M cleanMessage(M message, String baseUri) {
        return MessageHtmlCleaner.cleanMessage(message, baseUri, Outlet.MAIL);
    }
}
