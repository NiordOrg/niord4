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
import org.niord.core.area.Area;
import org.niord.core.area.AreaService;
import org.niord.core.batch.AbstractItemHandler;
import org.niord.core.category.Category;
import org.niord.core.category.CategoryService;
import org.niord.core.chart.Chart;
import org.niord.core.chart.ChartService;
import org.niord.core.message.Message;
import org.niord.core.message.MessageIdMarkup;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageSeriesService;
import org.niord.core.message.MessageService;
import org.niord.core.message.MessageShapeLimits;
import org.niord.core.message.vo.SystemMessageVo;
import org.niord.core.settings.Setting;
import org.niord.core.settings.SettingsService;
import org.niord.model.message.Status;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.ArrayList;
import java.util.List;

/**
 * Processes imported messages.
 * <p>
 * Messages are always imported with the status "DRAFT", whatever status the file gives, so that a person verifies and
 * publishes them. In a message series that numbers itself, the number and the short id of the file are left out: the
 * message gets its own when it is published. They may never be used to update existing messages.
 */
@Component
@org.springframework.context.annotation.Scope("prototype")
@Named("batchMessageImportProcessor")
public class BatchMessageImportProcessor extends AbstractItemHandler {

    private static final Setting DEFAULT_SERIES_ID = new Setting("batchMessageSeriesId")
            .type(Setting.Type.String)
            .description("Default message series ID to use for imported messages")
            .cached(true)
            .editable(true)
            .web(false);

    @Inject
    protected MessageService messageService;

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

    MessageSeries defaultMessageSeries;

    /** {@inheritDoc} **/
    @Override
    public Object processItem(Object item) throws Exception {

        SystemMessageVo messageVo = (SystemMessageVo) item;
        Message message = new Message(messageVo);

        // Process related message base data
        processMessage(message);

        return message;
    }

    /** Processes the message to ensure that related base data is created and valid */
    protected Message processMessage(Message message) throws Exception {
        try {
            Status fileStatus = message.getStatus();
            message.setStatus(Status.DRAFT);

            // The short id and the referenced message ids of the file hold no markup character
            String refusal = MessageIdMarkup.refusal(message, null);
            if (refusal != null) {
                throw new Exception(refusal);
            }

            // The geometry of the file is within the limits
            String shapeRefusal = MessageShapeLimits.refusal(message, null);
            if (shapeRefusal != null) {
                throw new Exception(shapeRefusal);
            }

            // Check that a message series is defined. The stored series says below how the message is numbered: the file
            // may give no more than its id
            MessageSeries storedSeries;
            if (message.getMessageSeries() == null) {
                storedSeries = resolveDefaultMessageSeries();
                message.setMessageSeries(storedSeries);
            } else {
                storedSeries = messageSeriesService.findBySeriesId(message.getMessageSeries().getSeriesId());
            }

            // The log names the message by the short id of the file, also when the draft does not keep it
            String fileShortId = message.getShortId();

            // A series that numbers itself gives the number and the short id at publication, so a draft has none, as
            // when it is saved in the editor
            if (storedSeries != null && storedSeries.isAutoNumbered()) {
                message.setNumber(null);
                message.setShortId(null);
            }

            if (message.getNumber() != null && StringUtils.isBlank(message.getShortId())) {
                messageSeriesService.updateMessageIdsFromMessageSeries(message, false);
            }

            // A message the file gives another status loses its publish dates too, once the short id is made from them:
            // with a date that has passed, Niord would publish it as soon as somebody verified it
            if (fileStatus != null && fileStatus != Status.DRAFT) {
                message.setPublishDateFrom(null);
                message.setPublishDateTo(null);
                getLog().warning("Message "
                        + StringUtils.firstNonBlank(fileShortId, message.getShortId(), message.getUid())
                        + " is imported as a draft without publish dates, not as " + fileStatus);
            }

            // Make sure areas are created
            List<Area> areas = new ArrayList<>();
            for (Area area : message.getAreas()) {
                area = areaService.importArea(area, true, false);
                if (area != null) {
                    areas.add(area);
                }
            }
            message.setAreas(areas);

            // Make sure categories are created
            List<Category> categories = new ArrayList<>();
            for (Category category : message.getCategories()) {
                category = categoryService.importCategory(category, true, false);
                if (category != null) {
                    categories.add(category);
                }
            }
            message.setCategories(categories);

            // Make sure charts are created
            List<Chart> charts = new ArrayList<>();
            for (Chart chart : message.getCharts()) {
                chart = chartService.importChart(chart, true, false);
                if (chart != null) {
                    charts.add(chart);
                }
            }
            message.setCharts(charts);

            getLog().info("Processed message " + message);
            return message;

        } catch (Exception e) {
            getLog().severe("Failed processing batch import message: " + e);
            throw e;
        }
    }

    /**
     * If the message series is not defined for the message, it may either have been defined
     * by the "seriesId" batch property, or the "batchMessageSeriesId" system setting
     * @return the resolved message series
     */
    private MessageSeries resolveDefaultMessageSeries() throws Exception {
        // Check if it has already been resolved
        if (defaultMessageSeries != null) {
            return defaultMessageSeries;
        }

        // Check if it is defined by batch job properties
        String seriesId = (String)job.getProperties().get("seriesId");
        if (StringUtils.isNotBlank(seriesId)) {
            defaultMessageSeries = messageSeriesService.findBySeriesId(seriesId);
        }

        // If not resolved from batch job properties, check if defined by system setting
        if (defaultMessageSeries == null) {
            seriesId = settingsService.getString(DEFAULT_SERIES_ID);
            if (StringUtils.isNotBlank(seriesId)) {
                defaultMessageSeries = messageSeriesService.findBySeriesId(seriesId);
            }
        }

        // If no message series has been resolved, bail out
        if (defaultMessageSeries == null) {
            throw new Exception("No default message series resolved");
        }

        return defaultMessageSeries;
    }
}
