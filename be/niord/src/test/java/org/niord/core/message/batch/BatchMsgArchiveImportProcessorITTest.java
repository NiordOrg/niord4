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
package org.niord.core.message.batch;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.niord.core.area.AreaService;
import org.niord.core.batch.BatchData;
import org.niord.core.category.CategoryService;
import org.niord.core.chart.ChartService;
import org.niord.core.geojson.Feature;
import org.niord.core.geojson.FeatureCollection;
import org.niord.core.geojson.FeatureService;
import org.niord.core.message.Attachment;
import org.niord.core.message.Message;
import org.niord.core.message.MessageKind;
import org.niord.core.message.MessagePart;
import org.niord.core.message.MessagePublishGate;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageQueryService;
import org.niord.core.message.MessageSeriesService;
import org.niord.core.message.MessageService;
import org.niord.core.message.Reference;
import org.niord.core.message.vo.SystemMessageSeriesVo.NumberSequenceType;
import org.niord.core.promulgation.NavtexMessagePromulgation;
import org.niord.core.promulgation.PromulgationManager;
import org.niord.core.promulgation.PromulgationType;
import org.niord.core.settings.SettingsService;
import org.niord.model.message.MainType;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.test.ITTest;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for {@link BatchMsgArchiveImportProcessor#processMessage(Message)}, the core
 * normalisation step of the message-archive import batch job, run against the seeded MySQL container
 * of the {@link ITTest} infrastructure.
 *
 * <p>{@code processMessage} cannot be exercised through the full JSR-352 batch runtime in a unit-like
 * test (it needs a {@code JobContext}, a persisted {@link BatchData} row and a job listener), so the
 * behaviour under test is reached by a {@link TestableProcessor} subclass that exposes the injected
 * collaborators and the protected {@code job} field, and overrides {@code getLog()} with a quiet
 * logger so no batch-job log file is created. The real Niord beans are CDI-injected and wired into the
 * processor, so the message-series/area/category/chart resolution and feature/attachment handling all
 * run against real seed data.
 *
 * <p>Each test builds its own detached import {@link Message} (with a unique uid) and a fresh
 * {@link BatchData} carrying the batch properties the processor reads. {@code processMessage} mutates
 * and returns the in-memory message without persisting it, so the assertions inspect the returned
 * object directly; the one test that needs a pre-existing row ({@link #skipsExistingUid()}) persists a
 * minimal blocker message and reloads via {@code em.flush()} to prove the row really hit the database.
 * All tests are wrapped in {@link TestTransaction} so any writes are rolled back, keeping the shared
 * seed database pristine and the tests independent and repeatable.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class BatchMsgArchiveImportProcessorITTest extends ITTest {

    @Autowired
    MessageQueryService messageQueryService;

    @Autowired
    MessageSeriesService messageSeriesService;

    @Autowired
    SettingsService settingsService;

    @Autowired
    AreaService areaService;

    @Autowired
    CategoryService categoryService;

    @Autowired
    ChartService chartService;

    @Autowired
    FeatureService featureService;

    @Autowired
    PromulgationManager promulgationManager;

    @Autowired
    MessagePublishGate publishGate;

    @Autowired
    MessageService messageService;

    @PersistenceContext
    EntityManager em;

    // ------------------------------------------------------------------------------------------- //
    // Test harness
    // ------------------------------------------------------------------------------------------- //

    /**
     * Test-only subclass that exposes the package-private/protected injected fields and the protected
     * {@code job} field for wiring, and replaces the batch-folder logger with a quiet, parent-less
     * logger so no log file is opened during the test.
     */
    static class TestableProcessor extends BatchMsgArchiveImportProcessor {
        /** The warnings of the job log, as text */
        final List<String> warnings = new ArrayList<>();
        @Override protected java.util.logging.Logger getLog() {
            return new java.util.logging.Logger("it-proc-arch-log", null) {
                @Override public void warning(String msg) { warnings.add(msg); }
            };
        }
        void wire(MessageQueryService ms, MessageSeriesService mss, SettingsService ss, AreaService as, CategoryService cs,
                  ChartService chs, FeatureService fs, PromulgationManager pm, MessagePublishGate pg, BatchData j) {
            this.messageQueryService=ms; this.messageSeriesService=mss; this.settingsService=ss; this.areaService=as;
            this.categoryService=cs; this.chartService=chs; this.featureService=fs; this.promulgationManager=pm; this.publishGate=pg; this.job=j;
        }
    }

    /** Builds a wired processor backed by the injected beans and the given batch job. */
    private TestableProcessor processor(BatchData job) {
        TestableProcessor p = new TestableProcessor();
        p.wire(messageQueryService, messageSeriesService, settingsService, areaService, categoryService,
                chartService, featureService, promulgationManager, publishGate, job);
        return p;
    }

    /**
     * Builds a {@link BatchData} carrying every property {@code processMessage} reads. The four
     * boolean flags are read as {@link Boolean} and unboxed, so all of them must be present, plus the
     * default {@code seriesId} and the {@code validMessageSeries} allow-list.
     */
    private BatchData job(boolean assignNewUids, boolean assignDefaultSeries, boolean preserveStatus,
                          boolean createBaseData, String seriesId, Collection<String> validSeries) {
        BatchData j = new BatchData();
        Map<String, Object> p = j.getProperties();
        p.put("assignNewUids", assignNewUids);
        p.put("assignDefaultSeries", assignDefaultSeries);
        p.put("preserveStatus", preserveStatus);
        p.put("createBaseData", createBaseData);
        p.put("seriesId", seriesId);
        p.put("validMessageSeries", validSeries);
        return j;
    }

    /** Builds a detached import message of the given type/status on the {@code dma-nw} series. */
    private Message importMessage(String uid, Type type, Status status) {
        Message m = new Message();
        m.setUid(uid);
        m.setMessageSeries(new MessageSeries("dma-nw"));
        m.setMainType(MainType.NW);
        m.setType(type);
        m.setStatus(status);
        return m;
    }

    /** Persists a minimal blocker message row directly so a uid clash can be exercised. */
    private void persistMinimalMessage(String uid) {
        Message blocker = new Message();
        blocker.setUid(uid);
        blocker.setRepoPath("messages/" + uid);
        blocker.setMainType(MainType.NW);
        blocker.setType(Type.LOCAL_WARNING);
        blocker.setStatus(Status.DRAFT);
        em.persist(blocker);
        em.flush();
    }

    // ------------------------------------------------------------------------------------------- //
    // Status / publish-info normalisation
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void forcesDraftAndStripsPublishInfoWhenNotPreservingStatus() throws Exception {
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        m.setShortId("NW-123-26");
        m.setPublishDateFrom(new Date());
        m.setPublishDateTo(new Date());

        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));
        Message out = processor(job).processMessage(m);

        assertEquals(Status.DRAFT, out.getStatus(),
                "without preserveStatus the import must be forced back to DRAFT");
        assertNull(out.getPublishDateFrom(), "DRAFT import must clear the publish-from date");
        assertNull(out.getPublishDateTo(), "DRAFT import must clear the publish-to date");
        assertNull(out.getShortId(), "a non-MANUAL series must clear the carried short ID");
        assertEquals("dma-nw", out.getMessageSeries().getSeriesId(),
                "the detached series must be replaced by the resolved seeded series");
        assertNull(out.getId(), "processMessage must null the id so the message is treated as new");
    }

    @Test
    @Transactional
    void preserveStatusStampsPublishFromForPublicStatus() throws Exception {
        Message m = publishable();
        m.setPublishDateFrom(null);

        BatchData job = job(false, false, true, false, "dma-nw", Set.of("dma-nw"));
        Message out = processor(job).processMessage(m);

        assertEquals(Status.PUBLISHED, out.getStatus(),
                "preserveStatus must keep the original PUBLISHED status");
        assertNotNull(out.getPublishDateFrom(),
                "a public status with no publish-from date must be stamped with one");
        // PUBLISHED messages keep an open-ended validity, so no publish-to date is stamped.
        assertNull(out.getPublishDateTo(),
                "a PUBLISHED (vs cancelled/expired) message must not be stamped with a publish-to date");
    }

    // ------------------------------------------------------------------------------------------- //
    // The number and the short id of the archive
    // ------------------------------------------------------------------------------------------- //

    /** A message of dma-nw, a series that numbers itself, that lacks nothing and carries a number and a short id */
    private Message numbered(Status status) {
        Message m = publishable();
        m.setStatus(status);
        m.setNumber(123);
        m.setShortId("NW-123-19");
        m.setPublishDateFrom(Date.from(Instant.parse("2019-06-15T12:00:00Z")));
        return m;
    }

    /** Imports the message into its own series, with or without "preserve status" */
    private Message imported(Message m, boolean preserveStatus) throws Exception {
        String seriesId = m.getMessageSeries().getSeriesId();
        return processor(job(false, false, preserveStatus, false, seriesId, Set.of(seriesId))).processMessage(m);
    }

    @Test
    @Transactional
    void aMessageImportedAsADraftHasNoNumberAndNoShortId() throws Exception {
        Message untitled = numbered(Status.PUBLISHED);
        untitled.getDesc("en").setTitle(" ");
        for (Message out : List.of(
                imported(numbered(Status.PUBLISHED), false),
                imported(numbered(Status.DRAFT), true),
                imported(untitled, true))) {
            assertEquals(Status.DRAFT, out.getStatus());
            assertNull(out.getNumber());
            assertNull(out.getShortId());
        }
    }

    @Test
    @Transactional
    void aMessageImportedAsVerifiedHasNoNumberAndNoShortId() throws Exception {
        Message out = imported(numbered(Status.VERIFIED), true);

        assertEquals(Status.VERIFIED, out.getStatus());
        assertNull(out.getNumber());
        assertNull(out.getShortId());
        assertNotNull(out.getPublishDateFrom(), "the publish date of a verified message stays");
    }

    @Test
    @Transactional
    void aMessageImportedAsPublicKeepsNumberAndShortId() throws Exception {
        for (Status status : new Status[] { Status.PUBLISHED, Status.CANCELLED, Status.EXPIRED }) {
            Message out = imported(numbered(status), true);

            assertEquals(status, out.getStatus());
            assertEquals(123, out.getNumber(), status.name());
            assertEquals("NW-123-19", out.getShortId(), status.name());
        }
    }

    @Test
    @Transactional
    void aMessageOfASeriesNumberedByHandKeepsNumberAndShortId() throws Exception {
        MessageSeries byHand = new MessageSeries("it-arch-num-" + UUID.randomUUID().toString().substring(0, 8));
        byHand.setMainType(MainType.NW);
        byHand.setNumberSequenceType(NumberSequenceType.MANUAL);
        byHand = messageSeriesService.createMessageSeries(byHand);
        for (boolean preserveStatus : new boolean[] { false, true }) {
            Message m = numbered(Status.VERIFIED);
            m.setMessageSeries(new MessageSeries(byHand.getSeriesId()));

            Message out = imported(m, preserveStatus);

            assertEquals(preserveStatus ? Status.VERIFIED : Status.DRAFT, out.getStatus());
            assertEquals(123, out.getNumber());
            assertEquals("NW-123-19", out.getShortId());
        }
    }

    @Test
    @Transactional
    void aVerifiedMessageOfTheArchiveGetsTheNextNumberOfTheSeriesWhenItIsPublished() throws Exception {
        MessageSeries series = new MessageSeries("it-arch-num-" + UUID.randomUUID().toString().substring(0, 8));
        series.setMainType(MainType.NW);
        series.setNumberSequenceType(NumberSequenceType.CONTINUOUS);
        series.setShortFormat("ARC-${number-3-digits}-${year-2-digits}");
        messageSeriesService.createMessageSeries(series);
        messageSeriesService.setNextMessageNumber(series.getSeriesId(), 2019, 12);
        Message m = numbered(Status.VERIFIED);
        m.setMessageSeries(new MessageSeries(series.getSeriesId()));

        String uid = messageService.createMessage(imported(m, true)).getUid();
        em.flush();
        Message published = messageService.updateStatus(uid, Status.PUBLISHED);

        assertEquals(12, published.getNumber());
        assertEquals("ARC-012-19", published.getShortId());
    }

    // ------------------------------------------------------------------------------------------- //
    // The publish checks of a message that would keep its status
    // ------------------------------------------------------------------------------------------- //

    /** A published import message on dma-nw that lacks nothing */
    private Message publishable() {
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        m.createDesc("en").setTitle("IT archive import");
        return m;
    }

    /** Imports the message with "preserve status"; it arrives as a draft, and the job log says why */
    private void assertBecomesDraft(Message m, String reason) throws Exception {
        String uid = m.getUid();
        Status from = m.getStatus();
        TestableProcessor processor = processor(job(false, false, true, false, "dma-nw", Set.of("dma-nw")));

        Message out = processor.processMessage(m);

        assertEquals(Status.DRAFT, out.getStatus());
        assertNull(out.getPublishDateFrom(), "a draft of an import has no publish dates");
        assertNull(out.getPublishDateTo());
        assertEquals(1, processor.warnings.size(), processor.warnings.toString());
        assertTrue(processor.warnings.get(0).startsWith("Message " + uid + " is imported as a draft, not as " + from),
                processor.warnings.toString());
        assertTrue(processor.warnings.get(0).contains(reason), processor.warnings.toString());
    }

    @Test
    @Transactional
    void aPublishedMessageWithoutATitleBecomesADraft() throws Exception {
        Message m = publishable();
        m.getDesc("en").setTitle(" ");
        m.setPublishDateFrom(new Date(0L));

        assertBecomesDraft(m, "it has no title");
    }

    @Test
    @Transactional
    void aVerifiedMessageWithoutATitleBecomesADraft() throws Exception {
        assertBecomesDraft(importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.VERIFIED),
                "it has no title");
    }

    @Test
    @Transactional
    void aPublishedMessageWithAPublishFromDateAheadBecomesADraft() throws Exception {
        Message m = publishable();
        m.setPublishDateFrom(new Date(System.currentTimeMillis() + 3_600_000L));

        assertBecomesDraft(m, "it is scheduled for publication at");
    }

    @Test
    @Transactional
    void aPublishedMessageWithAMandatoryPromulgationOffBecomesADraft() throws Exception {
        PromulgationType navtex = em.createNamedQuery("PromulgationType.findByTypeId", PromulgationType.class)
                .setParameter("typeId", "navtex").getSingleResult();
        navtex.setRequirement(PromulgationType.Requirement.MANDATORY);

        assertBecomesDraft(publishable(), "its mandatory promulgation NAVTEX is not ticked");

        Message ticked = publishable();
        NavtexMessagePromulgation promulgation = new NavtexMessagePromulgation();
        promulgation.setType(navtex);
        promulgation.setPromulgate(true);
        ticked.addPromulgation(promulgation);
        BatchData job = job(false, false, true, false, "dma-nw", Set.of("dma-nw"));
        assertEquals(Status.PUBLISHED, processor(job).processMessage(ticked).getStatus());
    }

    /**
     * Niord publishes a cancellation warning itself, without promulgations, and nobody can edit it: a mandatory
     * promulgation that is off is in the job log, and the message keeps its status. It still needs a title.
     */
    @Test
    @Transactional
    void aPublishedCancellationWarningKeepsItsStatusWithAMandatoryPromulgationOff() throws Exception {
        em.createNamedQuery("PromulgationType.findByTypeId", PromulgationType.class)
                .setParameter("typeId", "navtex").getSingleResult()
                .setRequirement(PromulgationType.Requirement.MANDATORY);
        Message m = publishable();
        m.setKind(MessageKind.CANCELLATION);
        TestableProcessor processor = processor(job(false, false, true, false, "dma-nw", Set.of("dma-nw")));

        Message out = processor.processMessage(m);

        assertEquals(Status.PUBLISHED, out.getStatus());
        assertNotNull(out.getPublishDateFrom());
        assertEquals(List.of("Message " + m.getUid() + ": its mandatory promulgation NAVTEX is not ticked"),
                processor.warnings);

        Message untitled = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        untitled.setKind(MessageKind.CANCELLATION);
        assertEquals(Status.DRAFT, processor(job(false, false, true, false, "dma-nw", Set.of("dma-nw")))
                .processMessage(untitled).getStatus());
    }

    // ------------------------------------------------------------------------------------------- //
    // UID handling
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void skipsExistingUid() throws Exception {
        String uid = UUID.randomUUID().toString();
        persistMinimalMessage(uid);

        // A fresh import message carrying the SAME uid must be skipped because a row already exists.
        Message importMsg = importMessage(uid, Type.LOCAL_WARNING, Status.PUBLISHED);
        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));

        Message out = processor(job).processMessage(importMsg);
        assertNull(out, "an import whose uid already exists in the database must be skipped (null)");
    }

    @Test
    @Transactional
    void assignsNewUidWhenRequested() throws Exception {
        String origUid = UUID.randomUUID().toString();
        Message m = importMessage(origUid, Type.LOCAL_WARNING, Status.PUBLISHED);

        BatchData job = job(true, false, false, false, "dma-nw", Set.of("dma-nw"));
        Message out = processor(job).processMessage(m);

        assertNotEquals(origUid, out.getUid(),
                "assignNewUids must replace the imported uid with a freshly generated one");
        assertEquals(origUid, out.getLegacyId(),
                "the original uid must be preserved as the legacy id");
    }

    // ------------------------------------------------------------------------------------------- //
    // Message-series resolution & validation
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void throwsWhenNoValidSeries() {
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);

        // The carried series id is dma-nw, the default seriesId job property is dma-nw, but the
        // valid-series allow-list is EMPTY, so neither the carried nor the default series resolves.
        BatchData job = job(false, false, false, false, "dma-nw", Set.of());

        Exception ex = assertThrows(Exception.class, () -> processor(job).processMessage(m));
        assertTrue(ex.getMessage().contains("No valid message series"),
                "an unresolvable series must fail with a 'No valid message series' error: " + ex.getMessage());
    }

    @Test
    @Transactional
    void adjustsTypeToSeriesMainType() throws Exception {
        // dma-nw is an NW series, but the imported message carries an NM type. The processor must
        // realign the main type to the series (NW) and replace the now-inconsistent type with an NW type.
        Message m = importMessage(UUID.randomUUID().toString(), Type.PERMANENT_NOTICE, Status.PUBLISHED);
        m.setMainType(MainType.NM); // mirror an inconsistent NM import on an NW series

        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));
        Message out = processor(job).processMessage(m);

        assertEquals(MainType.NW, out.getMainType(),
                "the main type must be realigned to the resolved NW series");
        assertEquals(MainType.NW, out.getType().getMainType(),
                "an NM type on an NW series must be replaced by an NW-compatible type");
    }

    // ------------------------------------------------------------------------------------------- //
    // Attachment id reset
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void resetsAttachmentIds() throws Exception {
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        Attachment att = new Attachment();
        att.setId(5);
        m.getAttachments().add(att);

        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));
        Message out = processor(job).processMessage(m);

        assertEquals(1, out.getAttachments().size(), "the attachment must be carried through unchanged in count");
        assertNull(out.getAttachments().get(0).getId(),
                "the imported attachment id must be reset so it is persisted as a new row");
    }

    // ------------------------------------------------------------------------------------------- //
    // Missing boolean job properties (MSGSVC3)
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void defaultsMissingBooleanPropertiesToFalseWithoutNpe() throws Exception {
        String uid = UUID.randomUUID().toString();
        Message m = importMessage(uid, Type.LOCAL_WARNING, Status.PUBLISHED);
        m.setPublishDateFrom(new Date());

        // Build a job that OMITS all four boolean flags (assignNewUids / assignDefaultSeries /
        // preserveStatus / createBaseData) — do not use the job(...) helper, which always supplies them.
        // Before the MSGSVC3 fix each absent flag auto-unboxed a null Boolean and threw a
        // NullPointerException at the first read; now an absent flag defaults to false.
        BatchData job = new BatchData();
        job.getProperties().put("seriesId", "dma-nw");
        job.getProperties().put("validMessageSeries", Set.of("dma-nw"));

        Message out = processor(job).processMessage(m);

        assertNotNull(out, "a job missing the boolean flags must still process the message, not NPE");
        // absent preserveStatus -> false -> status forced back to DRAFT and publish info stripped.
        assertEquals(Status.DRAFT, out.getStatus(),
                "an absent preserveStatus flag must default to false (force DRAFT)");
        assertNull(out.getPublishDateFrom(), "force-DRAFT must clear the publish-from date");
        // absent assignNewUids -> false -> the imported uid is left unchanged and no legacy id is captured.
        assertEquals(uid, out.getUid(), "an absent assignNewUids flag must default to false (uid unchanged)");
        assertNull(out.getLegacyId(), "without assignNewUids no legacy id must be captured");
    }

    // ------------------------------------------------------------------------------------------- //
    // Message ids from the archive
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void refusesAKeptShortIdWithAMarkupCharacter() {
        Message m = publishable();
        m.setShortId("NW-001-26<b>");

        // preserveStatus keeps the archive's short id, so it is checked
        BatchData job = job(false, false, true, false, "dma-nw", Set.of("dma-nw"));
        Exception ex = assertThrows(Exception.class, () -> processor(job).processMessage(m));
        assertEquals("A message short id cannot contain <, >, \" or &", ex.getMessage());
    }

    @Test
    @Transactional
    void aShortIdTheImportDropsIsNotChecked() throws Exception {
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        m.setShortId("NW-001-26<b>");

        // Without preserveStatus a non-MANUAL series drops the archive's short id before the check
        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));
        Message out = processor(job).processMessage(m);

        assertNull(out.getShortId(), "the dropped short id must not reach the database");
    }

    @Test
    @Transactional
    void refusesAReferencedMessageIdWithAMarkupCharacter() {
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        Reference reference = new Reference();
        reference.setMessageId("NW-002-26&amp;");
        m.addReference(reference);

        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));
        Exception ex = assertThrows(Exception.class, () -> processor(job).processMessage(m));
        assertEquals("A referenced message id cannot contain <, >, \" or &", ex.getMessage());
    }

    // ------------------------------------------------------------------------------------------- //
    // The geometry from the archive
    // ------------------------------------------------------------------------------------------- //

    @Test
    @Transactional
    void refusesGeometryWithAPropertyNamedLikeTheShape() {
        Feature feature = new Feature();
        feature.getProperties().put("geometry", "x");
        FeatureCollection geometry = new FeatureCollection();
        geometry.addFeature(feature);
        MessagePart part = new MessagePart();
        part.setGeometry(geometry);
        Message m = importMessage(UUID.randomUUID().toString(), Type.LOCAL_WARNING, Status.PUBLISHED);
        m.addPart(part);

        BatchData job = job(false, false, false, false, "dma-nw", Set.of("dma-nw"));
        Exception ex = assertThrows(Exception.class, () -> processor(job).processMessage(m));
        assertEquals("A feature of a message cannot have a property named \"geometry\"", ex.getMessage());
    }
}
