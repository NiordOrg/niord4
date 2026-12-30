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
import org.niord.core.mail.ScheduledMail;
import org.niord.core.message.PublicationFailureNotice.FailedPublication;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The mail that tells the people who worked on a message that its timed publication failed. */
class PublicationFailureNoticeTest {

    @Test
    void theNameAndTheTitleArePrintedAsText() throws Exception {
        ScheduledMail mail = PublicationFailureNotice.mail(
                new FailedPublication("NW-1 <i>", "Buoy <b>A</b> & \"B\"", List.of("editor@example.org")));

        String html = mail.getHtmlContents();
        assertTrue(html.contains("NW-1 &lt;i&gt;"), html);
        assertTrue(html.contains("Buoy &lt;b&gt;A&lt;/b&gt; &amp; &quot;B&quot;"), html);
        assertEquals("Not published: message NW-1 <i>", mail.getSubject(), "the subject is plain text");
    }

    @Test
    void theMailWaitsInTheQueueForItsRecipients() throws Exception {
        ScheduledMail mail = PublicationFailureNotice.mail(
                new FailedPublication("NW-1", null, List.of("a@example.org", "b@example.org")));

        assertEquals(ScheduledMail.Status.PENDING, mail.getStatus());
        assertEquals(List.of("a@example.org", "b@example.org"),
                mail.getRecipients().stream().map(r -> r.getAddress()).toList());
        assertFalse(mail.isRecord());
    }

    @Test
    void withoutARecipientItIsARecordThatIsNeverSent() throws Exception {
        ScheduledMail mail = PublicationFailureNotice.mail(new FailedPublication("NW-1", "Title", List.of()));

        assertTrue(mail.isRecord());
        assertEquals(PublicationFailureNotice.NO_RECIPIENT, mail.getLastError());
    }

    @Test
    void aLongOrBrokenNameFitsTheSubject() throws Exception {
        ScheduledMail mail = PublicationFailureNotice.mail(
                new FailedPublication("N\n" + "W".repeat(300), null, List.of()));

        assertEquals(ScheduledMail.MAX_TEXT_LENGTH, mail.getSubject().length());
        assertFalse(mail.getSubject().contains("\n"));
    }
}
