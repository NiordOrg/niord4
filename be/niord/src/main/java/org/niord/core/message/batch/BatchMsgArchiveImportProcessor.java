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

import org.springframework.stereotype.Component;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.area.AreaService;
import org.niord.core.batch.AbstractItemHandler;
import org.niord.core.category.CategoryService;
import org.niord.core.chart.ChartService;
import org.niord.core.geojson.FeatureService;
import org.niord.core.message.Message;
import org.niord.core.message.MessageBaseDataResolver;
import org.niord.core.message.MessageIdMarkup;
import org.niord.core.message.MessageKind;
import org.niord.core.message.MessagePublishGate;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageSeriesService;
import org.niord.core.message.MessageQueryService;
import org.niord.core.message.MessageShapeLimits;
import org.niord.core.message.batch.BatchMsgArchiveImportReader.ExtractedArchiveMessageVo;
import org.niord.core.message.vo.SystemMessageSeriesVo;
import org.niord.core.promulgation.PromulgationManager;
import org.niord.core.settings.SettingsService;
import org.niord.model.message.Status;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.logging.Level;
import java.util.stream.Collectors;

/**
 * Processes imported messages.
 * <p>
 * Unless the "preserveStatus" batch property is set, messages are always imported with the
 * status "DRAFT". With it, a message that arrives as VERIFIED or PUBLISHED and does not pass the publish checks
 * ({@link MessagePublishGate}) is imported as a draft, which a person can put right. A message Niord made itself, such
 * as a cancellation warning, cannot be edited: a mandatory promulgation that is off does not take its status away.
 * In a message series that numbers itself, a message imported as DRAFT or VERIFIED leaves the number and the short id
 * of the archive out: it gets its own when it is published. A published, cancelled or expired message keeps both.
 * Also, messages may never be used to update existing messages.
 */
@Component
@org.springframework.context.annotation.Scope("prototype")
@Named("batchMsgArchiveImportProcessor")
public class BatchMsgArchiveImportProcessor extends AbstractItemHandler {

    @Inject
    protected MessageQueryService messageQueryService;

    @Inject
    MessageSeriesService messageSeriesService;

    @Inject
    SettingsService settingsService;

    @Inject
    AreaService areaService;

    @Inject
    CategoryService categoryService;

    @Inject
    ChartService chartService;

    @Inject
    FeatureService featureService;

    @Inject
    PromulgationManager promulgationManager;

    @Inject
    MessagePublishGate publishGate;

    MessageSeries defaultMessageSeries;

    /** {@inheritDoc} **/
    @Override
    public Object processItem(Object item) throws Exception {

        ExtractedArchiveMessageVo messageVo = (ExtractedArchiveMessageVo) item;

        // When the message archive was exported, links embedded in the message description field were
        // rewritten to point to the zip archive folder. Rewrite back to the Niord repository structure
        String repoPath = messageVo.getMessage().getRepoPath();
        messageVo.getMessage().rewriteRepoPath("\"" + repoPath, "\"/rest/repo/file/" + repoPath);

        // Reset copied promulgations
        promulgationManager.onImportMessage(messageVo.getMessage());

        // Process related message base data
        Message message = new Message(messageVo.getMessage());
        message = processMessage(message);
        if (message == null) {
           getLog().log(Level.WARNING, "Skipping existing message " + messageVo.getMessage().getId());
            return null;
        }

        return new ExtractedArchiveMessage(message, messageVo.getEditRepoPath());
    }

    /** Processes the message to ensure that related base data is created and valid */
    protected Message processMessage(Message message) throws Exception {
        String origUid = message.getUid();
        try {

            message.setId(null);
            message.setVersion(0);
            message.setCreated(null);
            message.setUpdated(null);

            // Check if we should assign a new UID
            boolean assignNewUids = Boolean.TRUE.equals(job.getProperties().get("assignNewUids"));
            if (assignNewUids) {
                message.setLegacyId(message.getUid());
                message.assignNewUid();
            }

            // Check that an existing message with the message UID does not exist
            Message original = messageQueryService.findByUid(message.getUid());
            if (original != null) {
                return null;
            }

            // Update the message series according to the properties
            MessageSeries messageSeries = null;
            if (message.getMessageSeries() != null) {
                messageSeries = resolveValidMessageSeries(message.getMessageSeries().getSeriesId());
            }

            // Check if we need to assign the default message series
            boolean assignDefaultSeries = Boolean.TRUE.equals(job.getProperties().get("assignDefaultSeries"));
            if (messageSeries == null || assignDefaultSeries) {
                messageSeries = resolveDefaultMessageSeries();
            }

            // If no message series has been resolve, bail out
            if (messageSeries != null) {
                message.setMessageSeries(messageSeries);
                // Ensure that the main type and type adheres to the message series
                message.setMainType(messageSeries.getMainType());
                if (message.getType() != null && message.getType().getMainType() != message.getMainType()) {
                    message.setType(message.getMainType().anyType());
                }
            } else {
                throw new Exception("No valid message series resolved for message " + message.getUid());
            }

            // A promulgation type that is not active for the message series is left out, and the job log says so
            List<String> leftOutTypes = promulgationManager.removeInactivePromulgations(message);
            if (!leftOutTypes.isEmpty()) {
                getLog().warning("Message " + origUid + ": the promulgations " + String.join(", ", leftOutTypes)
                        + " are not active for the message series " + messageSeries.getSeriesId() + " and are left out");
            }

            // Status handling
            boolean preserveStatus = Boolean.TRUE.equals(job.getProperties().get("preserveStatus"));
            if (preserveStatus) {
                // A message is stored as verified or published only when a person could verify or publish it. Asked
                // before the publish-from date is filled in below
                MessagePublishGate.Refusal refused = publishGate.checkImported(message, message.getStatus());
                List<MessagePublishGate.Reason> reasons = refused == null
                        ? new ArrayList<>() : new ArrayList<>(refused.reasons());
                if (message.getKind() != null && message.getKind() != MessageKind.WARNING) {
                    // Nobody can edit such a message, so nobody could tick the promulgation of the draft
                    reasons.removeIf(reason -> {
                        boolean promulgationOff =
                                reason.code() == MessagePublishGate.Code.MANDATORY_PROMULGATION_OFF;
                        if (promulgationOff) {
                            getLog().warning("Message " + origUid + ": " + reason.describe());
                        }
                        return promulgationOff;
                    });
                }
                if (!reasons.isEmpty()) {
                    preserveStatus = false;
                    getLog().warning("Message " + origUid + " is imported as a draft, not as " + message.getStatus()
                            + ": " + reasons.stream().map(MessagePublishGate.Reason::describe)
                                    .collect(Collectors.joining("; ")));
                }
            }
            if (!preserveStatus) {
                // Force "DRAFT" status
                message.setStatus(Status.DRAFT);

                // Reset various fields and flags
                if (messageSeries.getNumberSequenceType() != SystemMessageSeriesVo.NumberSequenceType.MANUAL) {
                    message.setShortId(null);
                }
                message.setPublishDateFrom(null);
                message.setPublishDateTo(null);

            } else if (message.getStatus().isPublic()) {
                if (message.getPublishDateFrom() == null) {
                    // Published, cancelled and expired message should have a published from-date
                    message.setPublishDateFrom(new Date());
                }
                if (message.getStatus() != Status.PUBLISHED && message.getPublishDateTo() == null) {
                    // Cancelled and expired message should have a published to-date
                    message.setPublishDateTo(new Date());
                }
            }

            // A series that numbers itself gives the number and the short id at publication, so a message that is not
            // public yet has none, as when it is saved in the editor
            if (message.getStatus().isDraft() && messageSeries.isAutoNumbered()) {
                message.setNumber(null);
                message.setShortId(null);
            }

            // The year of the publish date in the zone of the series' domain; the save keeps it
            if (message.getPublishDateFrom() != null) {
                message.checkUpdateYear(messageSeriesService.seriesZone(messageSeries));
            }

            // The short id the archive keeps, and its referenced message ids, hold no markup character
            String refusal = MessageIdMarkup.refusal(message, null);
            if (refusal != null) {
                throw new Exception(refusal);
            }

            // The geometry of the archive is within the limits
            String shapeRefusal = MessageShapeLimits.refusal(message, null);
            if (shapeRefusal != null) {
                throw new Exception(shapeRefusal);
            }

            // Check if we should create base data such as areas, categories and charts
            boolean createBaseData = Boolean.TRUE.equals(job.getProperties().get("createBaseData"));
            // Set by the request that started the job, when a system administrator sent it: the job has no caller
            boolean createCategories = createBaseData
                    && Boolean.TRUE.equals(job.getProperties().get("createCategories"));

            // Make sure areas, categories and charts are resolved and/or created. One this Niord does not have (and
            // does not create) is left out of the message, and the job log says so
            List<String> leftOut = new MessageBaseDataResolver(areaService, categoryService, chartService)
                    .resolve(message, createBaseData, createCategories);
            for (String reference : leftOut) {
                getLog().warning("Message " + origUid + ": the " + reference + " is not in this Niord and is left out");
            }

            // Reset all geometry IDs
            message.getParts().stream()
                    .filter(p -> p.getGeometry() != null)
                    .forEach(p -> {
                        p.getGeometry().setUid(null);
                        featureService.assignNewFeatureUids(p.getGeometry());
                    });

            // Reset all attachment IDs
            message.getAttachments().forEach(att -> att.setId(null));

            getLog().info("Processed message " + origUid);
            return message;
        } catch (Exception e) {
            getLog().severe("Failed processing batch import message " + origUid + ": " + e);
            throw e;
        }
    }

    /**
     * Resolves and caches the default message series as defined by the "seriesId" batch property
     * @return the resolved default message series
     */
    private MessageSeries resolveDefaultMessageSeries() throws Exception {
        // Check if it has already been resolved
        if (defaultMessageSeries != null) {
            return defaultMessageSeries;
        }

        // Check if it is defined by batch job properties
        String seriesId = (String)job.getProperties().get("seriesId");
        defaultMessageSeries = resolveValidMessageSeries(seriesId);

        return defaultMessageSeries;
    }

    /**
     * Resolves the given message series, if it is valid. Otherwise, returns null
     *
     * @param seriesId the message series to resolve
     * @return the resolved valid message series
     */
    @SuppressWarnings("unchecked")
    private MessageSeries resolveValidMessageSeries(String seriesId) {

        if (StringUtils.isBlank(seriesId)) {
            return null;
        }

        // Get list of valid message series for the user executing the batch job
        // This list was resolved in the MessageRestService.checkBatchJob() method.
        Collection<String> validMessageSeries = (Collection<String>)job.getProperties().get("validMessageSeries");

        // Validate that the series id is indeed valid
        if (!validMessageSeries.contains(seriesId)) {
            return null;
        }

        return messageSeriesService.findBySeriesId(seriesId);
    }

    /** Encapsulates a Message and the path to the temp repo where the archive was extracted */
    public static class ExtractedArchiveMessage {
        Message message;
        String editRepoPath;

        public ExtractedArchiveMessage(Message message, String editRepoPath) {
            this.message = message;
            this.editRepoPath = editRepoPath;
        }

        public Message getMessage() {
            return message;
        }

        public String getEditRepoPath() {
            return editRepoPath;
        }
    }

}
