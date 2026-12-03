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

import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;
import org.niord.core.TestDataLabel;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The test-data label a non-production deployment puts on a mail as it leaves ({@link TestDataMailLabel}): the
 * subject's prefix, the block right after the HTML body's opening tag, the first line of a plain-text body. Labelling
 * twice labels once, so a mail object delivered again or retried carries one label.
 */
public class TestDataMailLabelTest {

    private static final String LABEL_BLOCK = TestDataMailLabel.HTML_BLOCK;

    private static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) {
            n++;
        }
        return n;
    }

    @Test
    public void theSubjectGetsThePrefix() {
        Mail mail = new Mail().subject("Navigational warning").htmlText("<html><body><p>x</p></body></html>");

        TestDataMailLabel.label(mail);

        assertEquals("[TEST DATA - NOT FOR NAVIGATION] Navigational warning", mail.getSubject());
    }

    @Test
    public void theBlockComesRightAfterTheBodyTag() {
        assertEquals("<html><head></head><body>" + LABEL_BLOCK + "<p>x</p></body></html>",
                TestDataMailLabel.labelHtml("<html><head></head><body><p>x</p></body></html>"));
    }

    @Test
    public void aBodyTagWithAttributesOrInCapitalsIsFound() {
        assertEquals("<HTML><BODY style=\"color:black;\" class=\"a\">" + LABEL_BLOCK + "<p>x</p></BODY></HTML>",
                TestDataMailLabel.labelHtml("<HTML><BODY style=\"color:black;\" class=\"a\"><p>x</p></BODY></HTML>"));
    }

    @Test
    public void anElementWhoseNameStartsWithBodyIsNotTheBody() {
        assertEquals("<html><bodyx>a</bodyx><body>" + LABEL_BLOCK + "b</body></html>",
                TestDataMailLabel.labelHtml("<html><bodyx>a</bodyx><body>b</body></html>"));
    }

    @Test
    public void aFragmentWithoutABodyTagStartsWithTheBlock() {
        assertEquals(LABEL_BLOCK + "<p>x</p>", TestDataMailLabel.labelHtml("<p>x</p>"));
    }

    @Test
    public void theBlockCarriesTheLongLabelWithItsOwnStyle() {
        assertTrue(LABEL_BLOCK.contains(">" + TestDataLabel.LONG + "</div>"), LABEL_BLOCK);
        assertTrue(LABEL_BLOCK.contains("style=\""), "mail clients drop style sheets: " + LABEL_BLOCK);
        assertTrue(LABEL_BLOCK.contains("font-weight:bold") && LABEL_BLOCK.contains("border:")
                && LABEL_BLOCK.contains("color:#c00000") && LABEL_BLOCK.contains("font-size:28px"), LABEL_BLOCK);
    }

    @Test
    public void aPlainTextPartStartsWithTheLongLabel() {
        Mail mail = new Mail().subject("s").plainText("Line one\nLine two").htmlText("<body><p>x</p></body>");

        TestDataMailLabel.label(mail);

        assertEquals(TestDataLabel.LONG + "\n\nLine one\nLine two", mail.getPlainText());
        assertEquals("<body>" + LABEL_BLOCK + "<p>x</p></body>", mail.getHtmlText());
    }

    @Test
    public void aMailWithoutAnHtmlBodyIsLabelledInItsPlainText() {
        Mail mail = new Mail().subject("s").plainText("body");

        TestDataMailLabel.label(mail);

        assertNull(mail.getHtmlText());
        assertEquals(TestDataLabel.LONG + "\n\nbody", mail.getPlainText());
    }

    @Test
    public void aMailWithNoBodyAtAllGetsTheLabelAsItsBody() {
        Mail mail = new Mail().subject("s");

        TestDataMailLabel.label(mail);

        assertNull(mail.getHtmlText());
        assertEquals(TestDataLabel.LONG, mail.getPlainText());
    }

    @Test
    public void anHtmlOnlyMailGetsNoPlainTextPart() {
        Mail mail = new Mail().subject("s").htmlText("<body>x</body>");

        TestDataMailLabel.label(mail);

        assertNull(mail.getPlainText(), "the mail keeps its shape: HTML only");
    }

    @Test
    public void aMailWithoutASubjectIsLeftForTheCompositionToRefuse() {
        Mail mail = new Mail().htmlText("<body>x</body>");

        TestDataMailLabel.label(mail);

        assertNull(mail.getSubject());
    }

    @Test
    public void labellingTwiceLabelsOnce() {
        Mail mail = new Mail().subject("Navigational warning")
                .plainText("body")
                .htmlText("<html><body><p>x</p></body></html>");

        TestDataMailLabel.label(mail);
        TestDataMailLabel.label(mail);

        assertEquals("[TEST DATA - NOT FOR NAVIGATION] Navigational warning", mail.getSubject());
        assertEquals(1, count(mail.getHtmlText(), TestDataLabel.LONG), mail.getHtmlText());
        assertEquals(1, count(mail.getPlainText(), TestDataLabel.LONG), mail.getPlainText());
    }

    @Test
    public void theMarkerAttributeInTheContentDoesNotStopTheBlock() {
        assertEquals("<html><body>" + LABEL_BLOCK + "<p>data-niord-test-data</p></body></html>",
                TestDataMailLabel.labelHtml("<html><body><p>data-niord-test-data</p></body></html>"));
        // A labelled mail quoted further down is content too
        assertEquals("<body>" + LABEL_BLOCK + "<p>Earlier:</p>" + LABEL_BLOCK + "</body>",
                TestDataMailLabel.labelHtml("<body><p>Earlier:</p>" + LABEL_BLOCK + "</body>"));
    }

    /** The body of a mail as every sender makes it: an {@link HtmlMail} from the queued HTML, styles inlined */
    @Test
    public void anHtmlMailIsLabelledInsideItsNormalisedBody() throws Exception {
        Mail mail = HtmlMail.fromHtml(
                        "<html><head><style>body { color: black }</style></head><body><p>Buoy missing</p></body></html>",
                        "http://localhost:8080", HtmlMail.StyleHandling.INLINE_STYLES, true)
                .subject("NW-015-17")
                .from(new InternetAddress("niord@example.org"))
                .recipient(Message.RecipientType.TO, new InternetAddress("to@example.org"));
        assertTrue(mail.getHtmlText().contains("<body style="), "precondition: the body carries the inlined style, "
                + mail.getHtmlText());

        TestDataMailLabel.label(mail);

        String html = mail.getHtmlText();
        int body = html.indexOf("<body");
        assertEquals(html.indexOf('>', body) + 1, html.indexOf(LABEL_BLOCK), "the block is the body's first child: "
                + html);
        assertTrue(html.indexOf(LABEL_BLOCK) < html.indexOf("Buoy missing"), html);
        assertTrue(mail.getPlainText().startsWith(TestDataLabel.LONG + "\n\n"), mail.getPlainText());

        MimeMessage message = mail.compose(Session.getInstance(new Properties()), null);
        assertEquals("[TEST DATA - NOT FOR NAVIGATION] NW-015-17", message.getSubject());
        MimeMultipart alternatives = (MimeMultipart) message.getContent();
        assertTrue(((String) alternatives.getBodyPart(0).getContent()).startsWith(TestDataLabel.LONG));
        assertTrue(((String) alternatives.getBodyPart(1).getContent()).contains(LABEL_BLOCK));
    }
}
