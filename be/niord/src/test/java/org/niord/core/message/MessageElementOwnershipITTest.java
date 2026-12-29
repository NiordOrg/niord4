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

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.niord.core.util.UidUtils;
import org.niord.core.web.NiordWebException;
import org.niord.model.message.MessagePartType;
import org.niord.model.message.ReferenceType;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The parts, attachments and references of a saved message are its own: an update accepts the id of one only when it
 * is the stored message's, named once, and refuses anything else with a 400 before a row is changed; a create gives
 * the new message rows of its own.
 *
 * <p>The REST value objects of the three carry no id, so the rule is tested at the service every save goes through.
 */
class MessageElementOwnershipITTest extends ITTest {

    @Autowired
    MessageService messageService;

    @Autowired
    MessageQueryService messageQueryService;

    @PersistenceContext
    EntityManager em;

    private final List<String> uids = new ArrayList<>();

    /** What the database holds of a message with one part, one attachment and one reference */
    private record State(int version, List<Integer> partIds, String subject, List<Integer> attachmentIds,
                         String fileName, List<Integer> referenceIds, String messageId) {
    }

    /** The ids a template gives its part, attachment and reference */
    private record Ids(Integer part, Integer attachment, Integer reference) {
    }

    private static final Ids NONE = new Ids(null, null, null);

    @AfterEach
    void removeMessages() {
        for (String uid : uids) {
            Tx.requiringNew().run(() -> {
                Message m = messageQueryService.findByUid(uid);
                if (m != null) {
                    em.createNamedQuery("MessageHistory.findByMessageId", MessageHistory.class)
                            .setParameter("messageId", m.getId()).getResultList().forEach(em::remove);
                    em.remove(m);
                }
            });
        }
        uids.clear();
    }

    @Test
    void anUpdateNamingAPartAttachmentOrReferenceOfAnotherMessageIsRefused() {
        String own = stored();
        String other = stored();
        State ownBefore = state(own);
        State otherBefore = state(other);
        Ids others = ids(otherBefore);

        for (Ids named : List.of(new Ids(others.part(), null, null), new Ids(null, others.attachment(), null),
                new Ids(null, null, others.reference()))) {
            assertRefused(template(own, named));
            assertEquals(ownBefore, state(own), "nothing of the refused save is stored: " + named);
            assertEquals(otherBefore, state(other), "the other message is unchanged: " + named);
        }
    }

    @Test
    void anUpdateNamingAPartAttachmentOrReferenceThatIsNotStoredIsRefused() {
        String own = stored();
        State before = state(own);
        Integer unknown = Integer.MAX_VALUE;

        for (Ids named : List.of(new Ids(unknown, null, null), new Ids(null, unknown, null),
                new Ids(null, null, unknown))) {
            assertRefused(template(own, named));
        }
        assertEquals(before, state(own));
    }

    @Test
    void anUpdateNamingAnOwnPartAttachmentOrReferenceTwiceIsRefused() {
        String own = stored();
        State before = state(own);

        List<BiConsumer<Message, Ids>> twice = List.of(
                (m, ids) -> m.addPart(part(ids.part())),
                (m, ids) -> m.addAttachment(attachment(ids.attachment())),
                (m, ids) -> m.addReference(reference(ids.reference())));
        for (BiConsumer<Message, Ids> again : twice) {
            Message template = template(own, ids(before));
            again.accept(template, ids(before));
            assertRefused(template);
        }
        assertEquals(before, state(own));
    }

    @Test
    void anUpdateWithTheOwnIdsChangesTheRowsAndKeepsThem() {
        String own = stored();
        State before = state(own);

        update(template(own, ids(before)));

        State after = state(own);
        assertEquals(ids(before), ids(after), "the same rows");
        assertEquals("changed", after.subject());
        assertEquals("changed.txt", after.fileName());
        assertEquals("changed-id", after.messageId());
    }

    @Test
    void anUpdateWithoutIdsReplacesTheRows() {
        String own = stored();
        State before = state(own);

        update(template(own, NONE));

        State after = state(own);
        assertEquals("changed", after.subject());
        assertEquals(1, after.partIds().size());
        assertNotEquals(before.partIds(), after.partIds());
    }

    @Test
    void aCreateGivesTheMessageRowsOfItsOwnWhateverIdsItNames() {
        String other = stored();
        State before = state(other);
        String uid = UidUtils.newUid();
        uids.add(uid);

        Tx.requiringNew().run(() -> messageService.createMessage(template(uid, ids(before))));

        State created = state(uid);
        assertEquals("changed", created.subject());
        assertFalse(before.partIds().contains(ids(created).part()));
        assertFalse(before.attachmentIds().contains(ids(created).attachment()));
        assertFalse(before.referenceIds().contains(ids(created).reference()));
        assertEquals(before, state(other), "the other message is unchanged");
    }

    @Test
    void aCreateWithAnIdNotInFullFormIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> messageService.createMessage(template("1-2-3-4-5", NONE)));
        assertEquals("The id of a new message must be a UUID in its full, lower-case form", e.getMessage());
    }

    // ------------------------------------------------------------------------------------------- //
    // Helpers
    // ------------------------------------------------------------------------------------------- //

    private void assertRefused(Message template) {
        NiordWebException e = assertThrows(NiordWebException.class, () -> messageService.updateMessage(template));
        assertEquals(400, e.getStatusCode().value());
    }

    private void update(Message template) {
        Tx.requiringNew().run(() -> messageService.updateMessage(template));
    }

    /** A committed draft with one part, one attachment and one reference */
    private String stored() {
        String uid = UidUtils.newUid();
        uids.add(uid);
        Tx.requiringNew().run(() -> {
            Message m = template(uid, NONE);
            m.getParts().getFirst().getDesc("en").setSubject("stored");
            m.getAttachments().getFirst().setFileName("stored.txt");
            m.getReferences().getFirst().setMessageId("stored-id");
            messageService.createMessage(m);
        });
        return uid;
    }

    private static Message template(String uid, Ids ids) {
        Message m = new Message();
        m.setUid(uid);
        m.setMessageSeries(new MessageSeries("dma-nw"));
        m.setType(Type.LOCAL_WARNING);
        m.setStatus(Status.DRAFT);
        m.createDesc("en").setTitle("IT-element message");
        m.addPart(part(ids.part()));
        m.addAttachment(attachment(ids.attachment()));
        m.addReference(reference(ids.reference()));
        return m;
    }

    private static MessagePart part(Integer id) {
        MessagePart part = new MessagePart(MessagePartType.DETAILS);
        part.setId(id);
        part.createDesc("en").setSubject("changed");
        return part;
    }

    private static Attachment attachment(Integer id) {
        Attachment attachment = new Attachment();
        attachment.setId(id);
        attachment.setFileName("changed.txt");
        return attachment;
    }

    private static Reference reference(Integer id) {
        Reference reference = new Reference();
        reference.setId(id);
        reference.setMessageId("changed-id");
        reference.setType(ReferenceType.REFERENCE);
        return reference;
    }

    private static Ids ids(State state) {
        return new Ids(state.partIds().getFirst(), state.attachmentIds().getFirst(), state.referenceIds().getFirst());
    }

    private State state(String uid) {
        return Tx.requiringNew().call(() -> {
            Message m = messageQueryService.findByUid(uid);
            return new State(m.getVersion(),
                    m.getParts().stream().map(MessagePart::getId).toList(),
                    m.getParts().getFirst().getDesc("en").getSubject(),
                    m.getAttachments().stream().map(Attachment::getId).toList(),
                    m.getAttachments().getFirst().getFileName(),
                    m.getReferences().stream().map(Reference::getId).toList(),
                    m.getReferences().getFirst().getMessageId());
        });
    }
}
