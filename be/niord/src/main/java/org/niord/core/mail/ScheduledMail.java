/*
 * Copyright 2017 Danish Maritime Authority.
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.mail.vo.ScheduledMailVo;
import org.niord.core.model.BaseEntity;
import org.niord.core.util.GzipUtils;
import org.niord.core.util.TimeUtils;
import org.niord.model.DataFilter;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.NamedQueries;
import jakarta.persistence.NamedQuery;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotNull;

/**
 * Defines a scheduled mail placed in a mail queue. The mail is comprised of:
 * <ul>
 *    <li>The list of recipients and from address.</li>
 *    <li>The mail subject.</li>
 *    <li>The HTML contents.</li>
 * </ul>
 *
 * Furthermore, the scheduled mail has a send date, a status which defines if the mail is pending or sent, and an
 * <i>attempts</i> field for the number of attempts to send the mail.
 */
@Entity
@Table(indexes = {
        @Index(name = "scheduled_mail_send_date", columnList="sendDate"),
        @Index(name = "scheduled_mail_status", columnList="status")
})
@NamedQueries({
        @NamedQuery(name = "ScheduledMail.findPendingMails",
                query = "SELECT m FROM ScheduledMail m " + ScheduledMail.PENDING_IN_SEND_ORDER),
        // The ids alone, for the sender job: each mail's text is read by the thread that sends it
        @NamedQuery(name = "ScheduledMail.findPendingMailIds",
                query = "SELECT m.id FROM ScheduledMail m " + ScheduledMail.PENDING_IN_SEND_ORDER),
        // A pending mail is never deleted, however old: it may have been sent again and wait to be sent. In id order,
        // so the clean-up locks the rows in the order Send again locks them, and the two cannot deadlock
        @NamedQuery(name = "ScheduledMail.findExpiredMails",
                query = "SELECT m.id FROM ScheduledMail m where m.created <= :expiryDate and m.status <> 'PENDING' "
                        + "order by m.id"),
        @NamedQuery(name = "ScheduledMail.findBySender",
                query = "SELECT m FROM ScheduledMail m where m.sender = :sender and m.created >= :since "
                        + " order by m.created desc, m.id desc")
})
@SuppressWarnings("unused")
public class ScheduledMail extends BaseEntity<Integer> {

    /**
     * The due mails in the order they are sent. New mails go before the mails sent again, so a large Send again never
     * holds a new mail back. Among each of the two, the mails without a sender go first: those are the mailing lists'
     * and the system's own, and a warning to a list must not wait for a mail a person sent to many
     * ({@code MessageMailService} gives every mail a person sends a sender). Then the oldest due first; the id keeps
     * the order in which the mails of one request were made.
     */
    static final String PENDING_IN_SEND_ORDER = "where m.status = 'PENDING' and m.sendDate <= :date "
            + "order by case when m.sentAgainAt is null then 0 else 1 end, "
            + "case when m.sender is null then 0 else 1 end, m.sendDate asc, m.id asc";

    /** The most characters the columns of the sender, the subject, the last error and a recipient's address hold **/
    public static final int MAX_TEXT_LENGTH = 255;

    /** In case of an error, how many minutes should the system wait before attempting to send the mail again **/
    public static final int[] DELAYS = {1, 5, 15, 60};

    /**
     * PENDING: waits for the sender job. SENT: handed to the mail server for all of its own recipients. HELD: the
     * mail filter ({@code mailValidRecipients}) kept it from its recipients when the sender job handled it: the filter
     * was LOG, so nothing left the server, or a list of addresses that did not name every recipient, so their copies
     * went to the first listed address. ERROR: given up after the last attempt, or a record of a failure that is
     * never sent ({@link ScheduledMail#isRecord()}).
     *
     * <p>A system administrator can send a HELD, SENT or ERROR mail again, except a record: it becomes PENDING again
     * ({@link ScheduledMail#sendAgain(Date, String)}).
     */
    public enum Status { PENDING, SENT, HELD, ERROR }

    @Temporal(TemporalType.TIMESTAMP)
    Date created;

    /** The sendDate defines the date, after which the mail will be send out. */
    @Temporal(TemporalType.TIMESTAMP)
    Date sendDate;

    @OneToMany(cascade = CascadeType.ALL, mappedBy = "mail", orphanRemoval = true)
    List<ScheduledMailRecipient> recipients = new ArrayList<>();

    String sender;

    /** The user name of the person who sent the mail, or null for a mail no person sent, such as a mailing list's */
    String senderUsername;

    @NotNull
    String subject;

    /** The mail contents is stored in compressed form to preserve space **/
    // No @Lob: Hibernate maps @Lob to a PostgreSQL `oid` large object, which is never auto-unlinked —
    // every row removed by the daily deleteExpiredMails would orphan a pg_largeobject entry (PG6 in
    // docs/potential-errors.md). A plain byte[] maps to inline bytea, like ScriptResourceHistory.snapshot.
    @NotNull
    @Column
    byte[] contents;

    @NotNull
    @Enumerated(EnumType.STRING)
    Status status = Status.PENDING;

    int attempts = 0;

    String lastError;

    /** When a system administrator last sent the mail again, or null if never */
    @Temporal(TemporalType.TIMESTAMP)
    Date sentAgainAt;

    /** The user name of the system administrator who last sent the mail again, or null if never */
    String sentAgainBy;

    /** Set the created date **/
    @PrePersist
    protected void onCreate() {
        if (created == null) {
            created = new Date();
        }
        if (sendDate == null) {
            sendDate = created;
        }
    }

    public ScheduledMail() {
    }

    /** Converts this entity to a value object */
    public ScheduledMailVo toVo(DataFilter filter) {
        DataFilter compFilter = filter.forComponent(ScheduledMail.class);

        ScheduledMailVo mail = new ScheduledMailVo();
        mail.setId(this.getId());
        mail.setCreated(created);
        mail.setSendDate(sendDate);
        mail.setStatus(status);
        mail.setSender(sender);
        mail.setSenderUsername(senderUsername);
        mail.setSubject(subject);
        mail.setAttempts(attempts);
        mail.setLastError(lastError);
        mail.setSentAgainAt(sentAgainAt);
        mail.setSentAgainBy(sentAgainBy);
        if (!recipients.isEmpty()) {
            mail.setRecipients(recipients.stream()
                .map(ScheduledMailRecipient::toVo)
                .collect(Collectors.toList()));
        }
        if (compFilter.includeDetails()) {
            try {
                mail.setContents(getHtmlContents());
            } catch (IOException ignored) {
            }
        }
        return mail;
    }

    /**
     * Creates a template message for each recipient with same subject and contents as this mail
     * @return a template message for each recipient with same subject and contents as this mail
     */
    public List<ScheduledMail> splitByRecipient() {
        return recipients.stream()
                .map(r -> {
                    ScheduledMail m = new ScheduledMail();
                    m.addRecipient(new ScheduledMailRecipient(r.getRecipientType(), r.getAddress()));
                    m.setSendDate(sendDate);
                    m.setCreated(created);
                    m.setSender(sender);
                    m.setSenderUsername(senderUsername);
                    m.setSubject(subject);
                    m.setContents(contents);
                    return m;
                })
                .collect(Collectors.toList());
    }

    /**
     * When sending the mail has failed, call this method to register the error
     * and schedule when to make another attempt. An error text longer than its column is shortened, so that the
     * failure can always be saved
     * @param error the error message, or null
     */
    public void registerMailErrorAttempt(String error) {
        if (attempts < DELAYS.length) {
            sendDate = TimeUtils.add(new Date(), Calendar.MINUTE, DELAYS[attempts]);
        } else {
            status = Status.ERROR;
        }
        attempts++;
        lastError = shorten(error);
    }

    /**
     * Shortens a text to what its column holds ({@link #MAX_TEXT_LENGTH}), with "..." at its end to show it, and
     * never in the middle of a surrogate pair
     * @param text the text, or null
     * @return the text, shortened when it is too long
     */
    static String shorten(String text) {
        if (text == null || text.length() <= MAX_TEXT_LENGTH) {
            return text;
        }
        int end = MAX_TEXT_LENGTH - 3;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "...";
    }

    /**
     * When sending the mail has succeeded, call this method to register the success
     */
    public void registerMailSent() {
        status = Status.SENT;
        attempts++;
        lastError = null;
    }

    /**
     * When the mail filter ({@code mailValidRecipients}) kept the mail from its recipients as the sender job handled
     * it, call this method: the filter was LOG, so nothing left the server, or a list of addresses that redirected a
     * recipient to the first listed address. The mail waits as held until a system administrator sends it again
     */
    public void registerMailHeld() {
        status = Status.HELD;
        attempts++;
        lastError = null;
    }

    /**
     * Whether this row is a record of a failure, not a mail: status ERROR with no attempt. Only
     * {@code MailingListExecutionService.saveFailureRecord} ("Not sent: ...", "Delayed: ...") and
     * {@code PublicationFailureNotice} ("Not published: ...", when nobody can be told) make such a row, and it
     * is never sent, nor sent again. This is the one rule for it; the administration app's mail details
     * ({@code mail-details-dialog.ts}) tells a record by the same rule.
     *
     * @return whether this row is a record of a failure
     */
    public boolean isRecord() {
        return status == Status.ERROR && attempts == 0;
    }

    /**
     * Puts the mail back in the queue, as a system administrator's Send again: PENDING, due at once, with the full
     * ladder of retries again, and who did it and when. The mail itself (its creation time, sender, subject, contents
     * and recipients) is not touched: it is sent exactly as it was made, under the mail filter in force when it is
     * sent.
     *
     * @param now the time of the request, one for every mail of the request
     * @param username the user name of the system administrator
     */
    public void sendAgain(Date now, String username) {
        status = Status.PENDING;
        sendDate = now;
        attempts = 0;
        lastError = null;
        sentAgainAt = now;
        sentAgainBy = username;
    }

    /**
     * Returns a new HTML mail from this queued mail
     *
     * @param baseUri the base URI of the document
     * @param styleHandling whether to inline CSS styles or not
     * @param includePlainText whether to include a plain text version or not
     * @return the HTML mail
     */
    public Mail toMail(String baseUri, HtmlMail.StyleHandling styleHandling, boolean includePlainText) throws Exception {

        List<Mail.MailRecipient> mailRecipients = recipients.stream()
                .map(ScheduledMailRecipient::toMailRecipient)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        Mail mail = HtmlMail.fromHtml(getHtmlContents(), baseUri, styleHandling, includePlainText)
                .subject(subject)
                .recipients(mailRecipients);

        // TODO: Figure out how to handle sender/from addresses ... depends on SMTP service
        //mail.from(new InternetAddress(user.getEmail()))
        InternetAddress replyTo = replyTo(sender);
        if (replyTo != null) {
            mail.replyTo(replyTo);
        }

        return mail;
    }

    /**
     * The mail's Reply-To: the sender, when it holds an e-mail address. A sender without one (the bare name of a user
     * whose login has no e-mail address) or one that cannot be read as one address gives no Reply-To from the sender:
     * the Reply-To is a convenience, and the mail is made without it rather than not at all. The Mail Queue
     * ({@link MailService#sendScheduledMail(Integer)}) then sets the deployment's sender address as its Reply-To
     * ({@link MailService#defaultReplyTo}); a mailing-list mail, which has no sender, gets its first recipient.
     *
     * @param sender the sender of the mail, as stored
     * @return the Reply-To address, or null for none
     */
    static InternetAddress replyTo(String sender) {
        if (StringUtils.isBlank(sender) || !sender.contains("@")) {
            return null;
        }
        try {
            InternetAddress address = StoredMailAddress.parse(sender);
            return StringUtils.contains(address.getAddress(), '@') ? address : null;
        } catch (AddressException e) {
            return null;
        }
    }

    /** Adds a new recipient to the list **/
    public ScheduledMailRecipient addRecipient(ScheduledMailRecipient recipient) {
        recipient.setMail(this);
        recipients.add(recipient);
        return recipient;
    }

    /** Returns the uncompressed HTML contents of the email **/
    @Transient
    public String getHtmlContents() throws IOException {
        return GzipUtils.decompressString(contents);
    }

    /** Sets the uncompressed HTML contents of the email **/
    public void setHtmlContents(String htmlContents) throws IOException {
        this.contents = GzipUtils.compressString(htmlContents);
    }

    /*************************/
    /** Getters and Setters **/
    /*************************/

    public Date getCreated() {
        return created;
    }

    public void setCreated(Date created) {
        this.created = created;
    }

    public Date getSendDate() {
        return sendDate;
    }

    public void setSendDate(Date sendDate) {
        this.sendDate = sendDate;
    }

    public List<ScheduledMailRecipient> getRecipients() {
        return recipients;
    }

    public void setRecipients(List<ScheduledMailRecipient> recipients) {
        this.recipients = recipients;
    }

    public String getSender() {
        return sender;
    }

    public void setSender(String sender) {
        this.sender = sender;
    }

    public String getSenderUsername() {
        return senderUsername;
    }

    public void setSenderUsername(String senderUsername) {
        this.senderUsername = senderUsername;
    }

    public String getSubject() {
        return subject;
    }

    /** Sets the subject, shortened to what its column holds: a long title never stops a mail **/
    public void setSubject(String subject) {
        this.subject = shorten(subject);
    }

    public byte[] getContents() {
        return contents;
    }

    public void setContents(byte[] contents) {
        this.contents = contents;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    public Date getSentAgainAt() {
        return sentAgainAt;
    }

    public void setSentAgainAt(Date sentAgainAt) {
        this.sentAgainAt = sentAgainAt;
    }

    public String getSentAgainBy() {
        return sentAgainBy;
    }

    public void setSentAgainBy(String sentAgainBy) {
        this.sentAgainBy = sentAgainBy;
    }
}
