package org.niord.core.mail;

import jakarta.mail.MessagingException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.niord.core.mail.ScheduledMail.Status;
import org.niord.core.mail.ScheduledMailRecipient.RecipientType;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

/**
 * A mail that cannot be sent makes room for the next: whatever stops it, the attempt is recorded, the mail is due
 * again later, and the other mails of the same run go out. The delivery to the mail server is the one thing made to
 * fail, by the mail's subject.
 *
 * <p>The spy gives this class an application context of its own; {@link DirtiesContext} closes it after the class. The
 * mails are committed, since each is sent in a transaction of its own, and removed after each test.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ScheduledMailSetAsideITTest extends ITTest {

    private static final int MINUTE = 60_000;

    @MockitoSpyBean
    MailService mailService;

    @Autowired
    ScheduledMailService scheduledMailService;

    @PersistenceContext
    EntityManager em;

    private final List<Integer> mailIds = new ArrayList<>();

    @AfterEach
    void removeTheMails() {
        Tx.requiringNew().run(() -> mailIds.forEach(id -> em.remove(em.find(ScheduledMail.class, id))));
        mailIds.clear();
    }

    /** Commits a mail due since the given number of minutes, with the attempts it has had */
    private Integer queue(String subject, int minutesAgo, int attempts) {
        Integer id = Tx.requiringNew().call(() -> {
            ScheduledMail mail = new ScheduledMail();
            mail.setSubject(subject);
            mail.setHtmlContents("<p>x</p>");
            mail.setSendDate(new Date(System.currentTimeMillis() - minutesAgo * (long) MINUTE));
            mail.setAttempts(attempts);
            mail.addRecipient(new ScheduledMailRecipient(RecipientType.TO, "set-aside@example.com"));
            em.persist(mail);
            em.flush();
            return mail.getId();
        });
        mailIds.add(id);
        return id;
    }

    private ScheduledMail stored(Integer id) {
        return Tx.requiringNew().call(() -> em.find(ScheduledMail.class, id));
    }

    private void failTheDeliveryOf(String subject, Throwable failure) throws MessagingException {
        doThrow(failure).when(mailService).deliver(argThat(mail -> mail != null && subject.equals(mail.getSubject())));
    }

    /** The mail waits, with one attempt more and due in the given number of minutes */
    private static void assertWaits(ScheduledMail mail, int attempts, int minutes) {
        assertEquals(Status.PENDING, mail.getStatus());
        assertEquals(attempts, mail.getAttempts());
        long wait = mail.getSendDate().getTime() - System.currentTimeMillis();
        assertTrue(wait > (minutes - 1) * (long) MINUTE && wait <= minutes * (long) MINUTE, "due in " + wait + " ms");
    }

    @Test
    void anAnswerOfTheMailServerLongerThanItsColumnIsRecordedAsOneAttempt() throws Exception {
        String subject = "IT-MAIL-long-answer-" + System.nanoTime();
        Integer id = queue(subject, 10, 0);
        failTheDeliveryOf(subject, new MessagingException("550 " + "x".repeat(1000)));

        scheduledMailService.sendPendingMails();

        ScheduledMail mail = stored(id);
        assertWaits(mail, 1, 1);
        assertEquals("550 " + "x".repeat(248) + "...", mail.getLastError());
    }

    @Test
    void aMailWhoseSendingEndsInAnErrorIsSetAsideAndTheNextGoesOut() throws Exception {
        String subject = "IT-MAIL-error-" + System.nanoTime();
        Integer failing = queue(subject, 20, 1);
        Integer next = queue("IT-MAIL-next-" + System.nanoTime(), 10, 0);
        failTheDeliveryOf(subject, new OutOfMemoryError("thrown by the test"));

        scheduledMailService.sendPendingMails();

        ScheduledMail mail = stored(failing);
        assertWaits(mail, 2, 5);
        assertEquals("The mail could not be sent: OutOfMemoryError", mail.getLastError());
        assertEquals(Status.HELD, stored(next).getStatus(), "the next mail is handled in the same run (held, under LOG)");

        assertTrue(!scheduledMailService.getPendingMailIds(1000).contains(failing), "and the failed one is not due");
    }

    @Test
    void aMailSetAsideAfterItsLastAttemptEndsAsFailed() throws Exception {
        String subject = "IT-MAIL-last-attempt-" + System.nanoTime();
        Integer id = queue(subject, 10, ScheduledMail.DELAYS.length);
        failTheDeliveryOf(subject, new OutOfMemoryError("thrown by the test"));

        scheduledMailService.sendPendingMails();

        ScheduledMail mail = stored(id);
        assertEquals(Status.ERROR, mail.getStatus());
        assertEquals(ScheduledMail.DELAYS.length + 1, mail.getAttempts());
    }

    @Test
    void aMailThatNoLongerWaitsIsNotTouched() {
        Integer id = queue("IT-MAIL-sent-" + System.nanoTime(), 10, 0);
        Tx.requiringNew().run(() -> em.find(ScheduledMail.class, id).registerMailSent());

        mailService.setAside(id, "not to be stored");
        mailService.setAside(-1, "no such mail");

        ScheduledMail mail = stored(id);
        assertEquals(Status.SENT, mail.getStatus());
        assertEquals(1, mail.getAttempts());
        assertEquals(null, mail.getLastError());
    }
}
