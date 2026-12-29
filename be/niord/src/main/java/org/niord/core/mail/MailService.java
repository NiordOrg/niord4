/*
 * Copyright 2016 Danish Maritime Authority.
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

import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import org.apache.commons.lang3.StringUtils;
import org.niord.core.NiordApp;
import org.niord.core.service.BaseService;
import org.niord.core.settings.SettingValueCheck;
import org.niord.core.settings.SettingsService;
import org.niord.core.settings.annotation.Setting;
import org.slf4j.Logger;

import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.persistence.LockModeType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Interface for sending emails
 */
@Service
@SuppressWarnings("unused")
public class MailService extends BaseService implements SettingValueCheck {

    private final Session mailSession;
    
        @Setting(value = "mailSender", defaultValue = "niord@e-navigation.net",
            description = "The sender e-mail address.")
    volatile String mailSender;

    static final String VALID_RECIPIENTS_KEY = "mailValidRecipients";

    /**
     * The field only declares the setting. {@link #sendMail(Mail)} reads it through {@link SettingsService} for
     * every mail, so a change on the Settings page applies to the next mail without a restart.
     */
        @Setting(value = "mailValidRecipients", defaultValue = "LOG",
            description = "Comma-separated list of valid mail recipients, or 'ALL' for all recipients, or 'LOG' for simulation")
    volatile String validRecipients;

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MailService.class);

    private final MailAttachmentCache mailAttachmentCache;

    private final NiordApp app;

    private final SettingsService settingsService;

    MailService(Session mailSession, MailAttachmentCache mailAttachmentCache, NiordApp app,
                SettingsService settingsService) {
        this.mailSession = mailSession;
        this.mailAttachmentCache = mailAttachmentCache;
        this.app = app;
        this.settingsService = settingsService;
    }

    /**
     * Refuses a mail filter that is none of what it can be: a mistyped word would otherwise read as a list of
     * addresses. An empty filter is saved, and sends nothing ({@link #deliver}).
     */
    @Override
    public String refusal(String key, Object value) {
        if (!VALID_RECIPIENTS_KEY.equals(key) || SettingsService.isBlank(value)
                || ValidMailRecipients.isValid(value.toString())) {
            return null;
        }
        return key + " takes ALL, LOG or a comma-separated list of e-mail addresses";
    }

    /**
     * Sends an email
     * @param content the HTML content
     * @param title the title of the email
     * @param recipients the list of recipients
     */
    public void sendMail(String content, String title, String... recipients) throws Exception {
        try {
            String baseUri = app.getBaseUri();
            // Read once: a save may change it at any time
            String mailSender = this.mailSender;

            Mail mail = HtmlMail.fromHtml(content, baseUri, HtmlMail.StyleHandling.INLINE_STYLES, true)
                    .sender(new InternetAddress(mailSender))
                    .from(new InternetAddress(mailSender))
                    .subject(title);

            for (String recipient : recipients) {
                mail.recipient(Message.RecipientType.TO, new InternetAddress(recipient));
            }

            sendMail(mail);

        } catch (Exception e) {
            log.error("error sending email: " + title, e);
            throw e;
        }
    }

    /**
     * Sends the given mail synchronously
     * @param mail the mail to send
     */
    public void sendMail(Mail mail) throws MessagingException {
        deliver(mail);
    }

    /**
     * Sends the given mail synchronously, under the mail filter ({@code mailValidRecipients}) as it is now. Every mail
     * leaves through here, so a non-production deployment labels it here ({@link TestDataMailLabel}); the filter is
     * the same either way.
     * @param mail the mail to send
     * @return true when the mail reached all of its own recipients: it was handed to the mail server and the filter
     *         redirected none of them. False when the filter kept it from its recipients: the filter is LOG, or a
     *         value it cannot use, which counts as LOG, so nothing left the server, or it is a list of addresses that does not name every recipient, so their
     *         copies went to the first listed address ({@link ValidMailRecipients#redirects})
     */
    boolean deliver(Mail mail) throws MessagingException {
        try {
            long t0 = System.currentTimeMillis();

            // Read once: a save may change it at any time
            String mailSender = this.mailSender;
            if (mail.getSender() == null) {
                mail.setSender(new InternetAddress(mailSender));
            }
            if (mail.getFrom() == null || mail.getFrom().isEmpty()) {
                mail.from(new InternetAddress(mailSender));
            }

            // A non-production deployment labels every mail as it leaves, whatever was queued and by whom
            if (app.isNonProduction()) {
                TestDataMailLabel.label(mail);
            }

            // Validate the mail recipients against the setting as it is now. An emptied setting names no valid
            // recipient, so nothing is sent
            String recipientsSetting = settingsService.getString(VALID_RECIPIENTS_KEY);
            if (StringUtils.isBlank(recipientsSetting)) {
                throw new MessagingException("No valid recipient: the setting " + VALID_RECIPIENTS_KEY + " is empty");
            }
            // Refused by a save, but a restored database or an environment variable can still give one
            boolean usable = ValidMailRecipients.isValid(recipientsSetting);
            if (!usable) {
                log.warn("The setting " + VALID_RECIPIENTS_KEY + " is neither ALL, LOG nor a list of e-mail "
                        + "addresses: the mail is held, as under LOG");
            }
            ValidMailRecipients recipientHandling = new ValidMailRecipients(recipientsSetting);
            List<Address> redirected = mail.filterRecipients(recipientHandling);

            // Check if any recipients are defined
            if (mail.getRecipients().isEmpty()) {
                throw new MessagingException("No valid recipient");
            }

            // Check if we only simulate sending emails
            boolean simulated = recipientHandling.simulate();
            if (simulated) {

                // Make the simulation realistic - sleep 0.5 - 1 seconds
                try {
                    Thread.sleep(500L + (long)(500.0 * Math.random()));
                } catch (InterruptedException ignored) {
                }

            } else {
                // Send the message
                log.debug("Composing mail");
                Message message = mail.compose(mailSession, mailAttachmentCache.getCache());
                log.debug("Sending...");
                Transport.send(message);

            }

            String recipients = mail.getRecipients().stream()
                    .filter(r -> r.getAddress() != null)
                    .map(r -> r.getAddress().toString())
                    .collect(Collectors.joining(", "));
            if (simulated) {
                log.info("Held, not sent (" + VALID_RECIPIENTS_KEY + " is " + (usable ? "LOG" : "not valid") + "): mail to " + recipients + " in "
                        + (System.currentTimeMillis() - t0) + " ms");
            } else if (!redirected.isEmpty()) {
                log.info("Held, sent only to listed addresses (" + VALID_RECIPIENTS_KEY + " redirected "
                        + redirected.stream().map(Address::toString).collect(Collectors.joining(", "))
                        + " to the first listed address): mail to " + recipients + " in "
                        + (System.currentTimeMillis() - t0) + " ms");
            } else {
                log.info("Sent email to " + recipients + " in " + (System.currentTimeMillis() - t0) + " ms");
            }
            return !simulated && redirected.isEmpty();

        } catch (MessagingException e) {
            log.error("Failed sending mail for " + mail.getFrom(), e);
            throw e;
        }
    }

    /**
     * Sends the scheduled mail with the given ID and updates the status of the scheduled mail entity
     * <p>
     * A failure to send is recorded on the mail. A failure to read or save the mail itself is thrown, so that the
     * caller can set the mail aside ({@link #setAside(Integer, String)}).
     * @param scheduledMailId the ID of the scheduled mail to send
     * @return the updated mail entity, or null if there is none with the ID
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ScheduledMail sendScheduledMail(Integer scheduledMailId) {
        // Claim the mail with a pessimistic write lock (SELECT ... FOR UPDATE). This turns the
        // "still pending" re-check below into a cluster-safe claim: when several schedulers race
        // (e.g. more than one application replica), the losers block until the winner commits the
        // status change and then re-read the latest committed row as SENT, so each mail is
        // delivered exactly once.
        ScheduledMail scheduledMail = em.find(ScheduledMail.class, scheduledMailId, LockModeType.PESSIMISTIC_WRITE);

        // Double-check that the scheduled mail is still pending
        if (scheduledMail != null && scheduledMail.getStatus() == ScheduledMail.Status.PENDING) {

            try {
                Mail mail = scheduledMail.toMail(app.getBaseUri(), HtmlMail.StyleHandling.INLINE_STYLES, false);

                defaultReplyTo(mail, scheduledMail.getSender(), mailSender);

                // Send the mail, and register that it was sent, or held: the mail filter kept it from its
                // recipients (LOG, or a list that redirected one of them)
                if (deliver(mail)) {
                    scheduledMail.registerMailSent();
                } else {
                    scheduledMail.registerMailHeld();
                }

            } catch (Exception e) {

                // Register that the mail failed being sent
                scheduledMail.registerMailErrorAttempt(e.getMessage());
                log.error("Error sending mail " + scheduledMailId + ", attempt " + scheduledMail.getAttempts(), e);
            }
            saveEntity(scheduledMail);
        }

        return scheduledMail;
    }

    /**
     * Records a failed attempt of a mail whose own transaction could not: {@link #sendScheduledMail(Integer)} ended in
     * an exception or an error and was rolled back. The mail is due again later, behind the others, and ends as failed
     * after its last attempt ({@link ScheduledMail#registerMailErrorAttempt(String)}). A mail that is gone or no longer
     * pending is left as it is.
     * <p>
     * To be called from another bean once the failed transaction is over, so that it runs in a new one.
     * @param scheduledMailId the ID of the scheduled mail
     * @param error the error to store with the mail
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void setAside(Integer scheduledMailId, String error) {
        ScheduledMail scheduledMail = em.find(ScheduledMail.class, scheduledMailId, LockModeType.PESSIMISTIC_WRITE);
        if (scheduledMail != null && scheduledMail.getStatus() == ScheduledMail.Status.PENDING) {
            scheduledMail.registerMailErrorAttempt(error);
            saveEntity(scheduledMail);
        }
    }

    /**
     * The Reply-To of a queued mail that its own sender gave none ({@link ScheduledMail#toMail}).
     * <ul>
     *     <li>A mail a person sent, whose stored sender holds no usable address (a staff member whose login has no
     *     e-mail address is stored by name): the deployment's sender address, the one the From address comes from
     *     ({@code mailSender}), as the owner decided on 2026-11-20. Its first recipient would answer the recipient
     *     itself. Such a mail is traced to its sender through the Mail Queue's record. Where the deployment's
     *     sender address is itself empty or not one usable address, the mail is sent without a Reply-To rather
     *     than not at all: the Reply-To is a convenience.</li>
     *     <li>A mail with no sender, a mailing-list mail: its first TO recipient, as before.</li>
     * </ul>
     * A mail that already has a Reply-To (a sender with an address) is left as it is.
     *
     * @param mail the mail made from the queued mail
     * @param storedSender the queued mail's sender, as stored
     * @param deploymentSender the deployment's sender address
     */
    static void defaultReplyTo(Mail mail, String storedSender, String deploymentSender) {
        if (!mail.getReplyTo().isEmpty()) {
            return;
        }
        if (StringUtils.isNotBlank(storedSender)) {
            InternetAddress deployment = ScheduledMail.replyTo(deploymentSender);
            if (deployment != null) {
                mail.replyTo(deployment);
            }
            return;
        }
        mail.getRecipients().stream()
                .filter(r -> r.getType() == Message.RecipientType.TO)
                .limit(1)
                .forEach(r -> mail.replyTo(r.getAddress()));
    }

}
