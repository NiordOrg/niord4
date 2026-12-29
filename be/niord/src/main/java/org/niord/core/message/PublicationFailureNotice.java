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
import org.niord.core.mail.IMailable;
import org.niord.core.mail.ScheduledMail;
import org.niord.core.mail.ScheduledMailRecipient;
import org.niord.core.mail.ScheduledMailRecipient.RecipientType;
import org.niord.core.service.BaseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Tells the people who worked on a message that its timed publication failed and that it is a draft again.
 * <p>
 * {@link ScheduledMessageService} sets such a message back to DRAFT, with nobody at the screen. The mail goes to the
 * users who created the message and who last changed it, through the Mail Queue as every other mail, so the mail
 * filter and the test-data label of a system that is not production apply. It does not hold the cause: that is in the
 * server log.
 * <p>
 * A message is {@link #read} before it is set back to DRAFT, since that change is the system's own and takes the place
 * of the last person's, and the mail is {@link #queue queued} after it. Each runs in a transaction of its own.
 */
@Service
public class PublicationFailureNotice extends BaseService {

    /** The last error of the record that is left in the Mail Queue when nobody can be told */
    static final String NO_RECIPIENT =
            "The users who created and last changed the message have no e-mail address";

    private final MessageQueryService messageQueryService;

    PublicationFailureNotice(MessageQueryService messageQueryService) {
        this.messageQueryService = messageQueryService;
    }

    /**
     * What the mail says and who gets it.
     *
     * @param name       the message's short id, or its UID when it has none
     * @param title      the message's first title that is not blank, or null
     * @param recipients the addresses of the users to tell, each once; empty when none has one
     */
    record FailedPublication(String name, String title, List<String> recipients) {
    }

    /**
     * Reads what the mail needs of the stored message, before the message is set back to DRAFT.
     *
     * @param uid the UID of the message
     * @return what the mail needs
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    FailedPublication read(String uid) {
        Message message = messageQueryService.findByUid(uid);
        String title = message.getDescs().stream()
                .map(MessageDesc::getTitle)
                .filter(StringUtils::isNotBlank)
                .findFirst()
                .orElse(null);
        List<String> recipients = Stream.of(message.getCreatedBy(), message.getLastUpdatedBy())
                .filter(Objects::nonNull)
                // A user without an e-mail address would give the bare name
                .filter(user -> StringUtils.isNotBlank(user.getEmail()))
                .map(IMailable::computeInternetAddress)
                .distinct()
                .toList();
        return new FailedPublication(StringUtils.defaultIfBlank(message.getShortId(), uid), title, recipients);
    }

    /**
     * Queues the mail, once the message is a draft again. When nobody can be told, the mail is saved in status ERROR
     * instead: a record in the Mail Queue, never sent ({@link ScheduledMail#isRecord()}).
     *
     * @param failed the message, as {@link #read} gave it
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    void queue(FailedPublication failed) throws IOException {
        saveEntity(mail(failed));
    }

    /** The mail about the message, or the record of it when it has no recipient */
    static ScheduledMail mail(FailedPublication failed) throws IOException {
        ScheduledMail mail = new ScheduledMail();
        mail.setSubject(StringUtils.abbreviate(
                "Not published: message " + StringUtils.normalizeSpace(failed.name()), ScheduledMail.MAX_TEXT_LENGTH));
        mail.setHtmlContents("<html><body>"
                + "<p>The message " + HtmlUtils.htmlEscape(failed.name())
                + (failed.title() == null ? "" : ", \"" + HtmlUtils.htmlEscape(failed.title()) + "\",")
                + " was due for publication, but Niord could not publish it. It is not public.</p>"
                + "<p>The message is a draft again. Check it, then verify it and publish it again. If it still cannot"
                + " be published, ask a system administrator to look in the server log.</p>"
                + "</body></html>");
        failed.recipients().forEach(address ->
                mail.addRecipient(new ScheduledMailRecipient(RecipientType.TO, address)));
        if (failed.recipients().isEmpty()) {
            mail.setStatus(ScheduledMail.Status.ERROR);
            mail.setLastError(NO_RECIPIENT);
        }
        return mail;
    }
}
