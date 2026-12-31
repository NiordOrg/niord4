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

package org.niord.web;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.niord.core.batch.AbstractBatchableRestService;
import org.niord.core.domain.DomainService;
import org.niord.core.message.MessageExportService;
import org.niord.core.message.MessageSearchParams;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageTagService;
import org.niord.core.message.vo.SystemMessageVo;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;
import org.niord.core.util.ZipUtils;
import org.niord.core.web.NiordWebException;
import org.niord.model.IJsonSerializable;
import org.niord.model.search.PagedSearchResultVo;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * REST interface for exporting and importing message archives.
 */
@RestController
@RequestMapping("/rest/message-io")
@Transactional
@PermitAll
@SuppressWarnings("unused")
public class MessageExportRestService extends AbstractBatchableRestService {

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MessageExportRestService.class);

    private final MessageSearchRestService messageSearchRestService;

    private final MessageExportService messageExportService;

    private final DomainService domainService;

    private final MessageTagService messageTagService;

    private final UserService userService;

    /** The exports made at once, see {@link ExportPermit}. Sized by {@code niord.message-export.concurrency} */
    private final Semaphore exportPermits;

    MessageExportRestService(MessageSearchRestService messageSearchRestService, MessageExportService messageExportService,
                             DomainService domainService, MessageTagService messageTagService,
                             UserService userService,
                             @Value("${niord.message-export.concurrency}") int exportConcurrency) {
        this.messageSearchRestService = messageSearchRestService;
        this.messageExportService = messageExportService;
        this.domainService = domainService;
        this.messageTagService = messageTagService;
        this.userService = userService;
        if (exportConcurrency < 1) {
            throw new IllegalArgumentException(
                    "niord.message-export.concurrency must be at least 1, was " + exportConcurrency);
        }
        this.exportPermits = new Semaphore(exportConcurrency);
    }

    /**
     * Generates a ZIP archive for the message search result including attachments.
     * <p>
     * The export is opened as a link, which carries no token but a ticket asked for with the role, so the role is
     * checked here and not by an annotation.
     * <p>
     * An archive holds up to 1000 messages with their files, so only {@code niord.message-export.concurrency} are
     * made at once; a further caller is answered 503 with a {@code Retry-After}, before anything is looked up.
     */
    @GetMapping("/export.zip")
    @PermitAll // User role enforced programmatically
    public ResponseEntity<StreamingResponseBody> generateZipArchiveForSearch(HttpServletRequest request) throws Exception {

        // The role of the signed-in user, or of the ticket a link carries
        if (!userService.isCallerInRole(Roles.USER)) {
            throw new NiordWebException(403);
        }

        ExportPermit permit = new ExportPermit(exportPermits);
        try {
            permit.releaseUnlessStarted(request);
            return archiveOfSearch(request, permit);
        } catch (Exception e) {
            permit.release();
            throw e;
        }
    }

    /** Searches the messages of the request and answers their archive, written while the permit is held */
    private ResponseEntity<StreamingResponseBody> archiveOfSearch(HttpServletRequest request, ExportPermit permit)
            throws Exception {

        // Perform a search for at most 1000 messages. The administration app tells the person when a search holds
        // more (MESSAGE_EXPORT_LIMIT in message-export.service.ts): keep the two numbers equal
        MessageSearchParams params = MessageSearchParams.instantiate(domainService.currentDomain(), request);
        // The archive holds every language of the messages; the language asked for is that of the preview page's
        // labels
        String language = params.getLanguage();
        params.language(null)
                .maxSize(1000)
                .page(0);

        PagedSearchResultVo<SystemMessageVo> result = messageSearchRestService.searchSystemMessages(params);
        result.getData().forEach(m -> m.sort(params.getLanguage()));
        // The archive's messages.json keeps its form: the mark of a search answered while the free-text index was
        // being filled is for the editors' list, not a property of an archive another system may import
        result.setIndexIncomplete(null);

        try {
            StreamingResponseBody stream = os -> {
                if (!permit.start()) {
                    return;
                }
                try {
                    messageExportService.export(result, language, os);
                } finally {
                    permit.release();
                }
            };

            return ResponseEntity.ok()
                    .header("Content-Disposition", "attachment; filename=\"messages.zip\"")
                    .contentType(MediaType.parseMediaType("application/zip"))
                    .body(stream);

        } catch (Exception e) {
            log.error("Error generating ZIP archive for messages", e);
            throw e;
        }
    }

    /** The seconds a caller turned away for want of a permit is asked to wait */
    static final int EXPORT_RETRY_AFTER_SECONDS = 10;

    /** The 503 a caller gets while every permit is taken, with a {@code Retry-After} header */
    static final class ExportsBusyException extends NiordWebException {

        ExportsBusyException() {
            super("Too many message archives are being made, please try again shortly", 503);
        }

        @Override
        public HttpHeaders getHeaders() {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(EXPORT_RETRY_AFTER_SECONDS));
            return headers;
        }
    }

    /**
     * The permit of one export, held from the search until the last byte of the archive is written, and given back
     * exactly once. The archive is written on another thread after the handler has returned, so the writing gives the
     * permit back when it ends; when it never starts (the handler or its transaction fails, or the request ends
     * first), the permit is given back there instead.
     */
    private static final class ExportPermit {

        private enum State { TAKEN, WRITING, RELEASED }

        private final Semaphore permits;

        private final AtomicReference<State> state = new AtomicReference<>(State.TAKEN);

        /** Takes a permit, or answers 503 when none is free */
        ExportPermit(Semaphore permits) {
            if (!permits.tryAcquire()) {
                throw new ExportsBusyException();
            }
            this.permits = permits;
        }

        /** Marks that the archive is being written; false when the permit has been given back already */
        boolean start() {
            return state.compareAndSet(State.TAKEN, State.WRITING);
        }

        void release() {
            if (state.getAndSet(State.RELEASED) != State.RELEASED) {
                permits.release();
            }
        }

        private void releaseIfNotStarted() {
            if (state.compareAndSet(State.TAKEN, State.RELEASED)) {
                permits.release();
            }
        }

        /** Gives the permit back when the transaction rolls back, or the request ends, before the writing starts */
        void releaseUnlessStarted(HttpServletRequest request) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status != STATUS_COMMITTED) {
                            releaseIfNotStarted();
                        }
                    }
                });
            }
            WebAsyncUtils.getAsyncManager(request).registerCallableInterceptor(ExportPermit.class,
                    new CallableProcessingInterceptor() {
                        @Override
                        public <T> void afterCompletion(NativeWebRequest webRequest, Callable<T> task) {
                            releaseIfNotStarted();
                        }
                    });
        }
    }

    /**
     * Imports an uploaded messages zip archive
     *
     * @param request the multi-part form data request
     * @return a status
     */
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "text/plain")
    @RolesAllowed(Roles.ADMIN)
    public String importMessages(MultipartHttpServletRequest request) throws Exception {
        return executeBatchJobFromUploadedFile(request, "msg-archive-import");
    }

    /** The import reads a zip archive, which {@link #checkBatchJob} checks */
    @Override
    protected boolean takesJsonLists() {
        return false;
    }

    /** The choices of the import, as {@link #checkBatchJob} reads them */
    @Override
    protected Set<String> acceptedFormFields() {
        return Set.of("data");
    }

    /**
     * {@inheritDoc}
     *
     * @throws NiordWebException 400 when the file is not a message archive with a valid messages.json entry, is above
     *                           the limits of {@link ZipUtils.ArchiveLimits}, or
     *                           the form's "data" field does not name a message series, or names a tag that does not
     *                           exist or that the caller cannot see; 403 when it names a PUBLIC tag of another
     *                           domain, which the tag endpoints would not let the caller change either
     */
    @Override
    protected void checkBatchJob(String batchJobName, String filename, InputStream inputStream, Map<String, Object> params) throws Exception {

        // Check that the zip file contains a messages.json file, and unpacks to no more than an archive may
        boolean messageArchive;
        try {
            messageArchive = checkForMessagesFileInImportArchive(inputStream);
        } catch (ZipUtils.ArchiveLimitException e) {
            throw new NiordWebException("The file " + filename + " cannot be imported: " + e.getMessage(), 400);
        }
        if (!messageArchive) {
            throw new NiordWebException("The file " + filename + " is not a message archive: it has no valid"
                    + " messages.json entry", 400);
        }

        // Read and validate the parameters associated with the batch job
        ImportMessagesArchiveParams batchData;
        try {
            batchData = params.get("data") instanceof String data
                    ? JsonMapper.builderWithJackson2Defaults().build().readValue(data, ImportMessagesArchiveParams.class)
                    : null;
        } catch (JacksonException e) {
            batchData = null;
        }
        if (batchData == null) {
            throw new NiordWebException("Missing batch data with tag and message series", 400);
        }

        if (StringUtils.isBlank(batchData.getSeriesId())) {
            throw new NiordWebException("Missing message series for imported NMs", 400);
        }

        // The import adds its messages to the tag, so a tag the caller cannot find, or a PUBLIC tag of another
        // domain, is refused, as the tag endpoints refuse it
        if (StringUtils.isNotBlank(batchData.getTagId())) {
            messageTagService.requireTagForImport(userService.currentUser(), domainService.currentDomain(),
                    batchData.getTagId());
        }

        // Determine all valid message series for the current user
        Set<String> validMessageSeries = domainService.domainsWithUserRole(Roles.ADMIN).stream()
                .flatMap(d -> d.getMessageSeries().stream())
                .map(MessageSeries::getSeriesId)
                .collect(Collectors.toSet());

        // Update parameters
        params.remove("data");
        params.put("seriesId", batchData.getSeriesId());
        if (StringUtils.isNotBlank(batchData.getTagId())) {
            params.put("tagId", batchData.getTagId());
        }
        params.put("assignNewUids", batchData.getAssignNewUids() == null ? false : batchData.getAssignNewUids());
        params.put("preserveStatus", batchData.getPreserveStatus() == null ? false : batchData.getPreserveStatus());
        params.put("assignDefaultSeries", batchData.getAssignDefaultSeries() == null ? false : batchData.getAssignDefaultSeries());
        boolean createBaseData = Boolean.TRUE.equals(batchData.getCreateBaseData());
        params.put("createBaseData", createBaseData);
        // The categories are a system administrator's, here as on their own page. Decided now: the job that imports
        // the messages runs later, without a caller. A category that is not created is left out of its message
        params.put("createCategories", createBaseData && userService.isCallerInRole(Roles.SYSADMIN));
        params.put("validMessageSeries", validMessageSeries);
    }

    /**
     * Checks for a valid "messages.json" zip file entry. The archive is unpacked to its end, nothing of it is kept,
     * so that one above the limits is refused here and not by the job the upload would start.
     *
     * @throws ZipUtils.ArchiveLimitException when the archive is above a limit
     */
    private static boolean checkForMessagesFileInImportArchive(InputStream in) throws ZipUtils.ArchiveLimitException {
        ZipUtils.ArchiveLimits limits = new ZipUtils.ArchiveLimits();
        boolean valid = false;
        try (ZipInputStream zipFile = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zipFile.getNextEntry()) != null) {
                limits.countEntry();
                if (!valid && "messages.json".equals(entry.getName())) {
                    ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
                    PagedSearchResultVo<SystemMessageVo> messages = mapper.readValue(
                            limits.countedIndex(zipFile),
                            new TypeReference<PagedSearchResultVo<SystemMessageVo>>() {});
                    if (messages == null) {
                        return false;
                    }
                    valid = true;
                }
                limits.skip(zipFile);
            }
        } catch (Exception e) {
            // Also from within the JSON reader, which wraps what its stream throws
            ZipUtils.ArchiveLimitException limit =
                    ExceptionUtils.throwableOfType(e, ZipUtils.ArchiveLimitException.class);
            if (limit != null) {
                throw limit;
            }
            // Any other fault before the messages were read: no message archive. One after them is the job's to find
        }
        return valid;
    }

    /***************************
     * Helper classes
     ***************************/

    /** Defines the parameters used when starting an import a messages zip archive */
    public static class ImportMessagesArchiveParams implements IJsonSerializable {

        Boolean assignNewUids;
        Boolean preserveStatus;
        Boolean assignDefaultSeries;
        Boolean createBaseData;
        String seriesId;
        String tagId;

        public Boolean getAssignNewUids() {
            return assignNewUids;
        }

        public void setAssignNewUids(Boolean assignNewUids) {
            this.assignNewUids = assignNewUids;
        }

        public Boolean getPreserveStatus() {
            return preserveStatus;
        }

        public void setPreserveStatus(Boolean preserveStatus) {
            this.preserveStatus = preserveStatus;
        }

        public Boolean getAssignDefaultSeries() {
            return assignDefaultSeries;
        }

        public void setAssignDefaultSeries(Boolean assignDefaultSeries) {
            this.assignDefaultSeries = assignDefaultSeries;
        }

        public Boolean getCreateBaseData() {
            return createBaseData;
        }

        public void setCreateBaseData(Boolean createBaseData) {
            this.createBaseData = createBaseData;
        }

        public String getSeriesId() {
            return seriesId;
        }

        public void setSeriesId(String seriesId) {
            this.seriesId = seriesId;
        }

        public String getTagId() {
            return tagId;
        }

        public void setTagId(String tagId) {
            this.tagId = tagId;
        }
    }

}
