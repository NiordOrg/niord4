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
package org.niord.web.api;

import org.junit.jupiter.api.Test;
import org.niord.core.NiordApp;
import org.niord.core.TestDataLabel;
import org.niord.core.message.Message;
import org.niord.core.message.MessageService;
import org.niord.core.message.MessageVisibility;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessageVo;
import org.niord.model.message.Status;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The public API's titles on a deployment that is not production: {@link ApiRestService#labelAsTestData} puts the
 * test-data label in front of the title of every description of the value object, and the SOAP twin,
 * {@link ApiWebService}, goes through it too, leaving the entity's own titles as they are.
 */
class ApiTestDataLabelTest {

    private static final String LABEL = TestDataLabel.TITLE_PREFIX;

    private static MessageDescVo desc(String lang, String title) {
        MessageDescVo desc = new MessageDescVo();
        desc.setLang(lang);
        desc.setTitle(title);
        return desc;
    }

    private static MessageVo message(MessageDescVo... descs) {
        MessageVo message = new MessageVo();
        message.setDescs(new ArrayList<>(List.of(descs)));
        return message;
    }

    @Test
    void everyLanguagesTitleGetsTheLabel() {
        MessageVo message = message(desc("en", "Sound. Buoy missing."), desc("da", "Sundet. Bøje mangler."));

        assertSame(message, ApiRestService.labelAsTestData(message));

        assertEquals(LABEL + "Sound. Buoy missing.", message.getDescs().get(0).getTitle());
        assertEquals(LABEL + "Sundet. Bøje mangler.", message.getDescs().get(1).getTitle());
        assertEquals("en", message.getDescs().get(0).getLang(), "only the title changes");
    }

    @Test
    void aMissingOrBlankTitleBecomesTheLabelAlone() {
        MessageVo message = message(desc("en", null), desc("da", "  "), desc("fo", ""));

        ApiRestService.labelAsTestData(message);

        String bare = LABEL.trim();
        assertEquals(List.of(bare, bare, bare), message.getDescs().stream().map(MessageDescVo::getTitle).toList());
    }

    @Test
    void aTitleThatAlreadyCarriesTheLabelIsLabelledOnce() {
        MessageVo message = message(desc("en", LABEL + "Sound. Buoy missing."));

        ApiRestService.labelAsTestData(ApiRestService.labelAsTestData(message));

        assertEquals(LABEL + "Sound. Buoy missing.", message.getDescs().getFirst().getTitle());
    }

    @Test
    void aMessageWithoutDescriptionsOrNoMessageIsLeftAsItIs() {
        MessageVo noDescs = new MessageVo();
        assertSame(noDescs, ApiRestService.labelAsTestData(noDescs));
        assertNull(noDescs.getDescs());

        MessageVo emptyDescs = message();
        ApiRestService.labelAsTestData(emptyDescs);
        assertEquals(List.of(), emptyDescs.getDescs());

        assertNull(ApiRestService.labelAsTestData(null));
    }

    // --- ApiWebService ------------------------------------------------------------------------------------------ //

    private static Message publishedEntity() {
        Message message = new Message();
        message.setStatus(Status.PUBLISHED);
        message.createDesc("en").setTitle("Sound. Buoy missing.");
        message.createDesc("da").setTitle("Sundet. Bøje mangler.");
        return message;
    }

    private static ApiWebService webService(Message message, boolean nonProduction) {
        ApiWebService service = new ApiWebService();
        service.messageService = mock(MessageService.class);
        when(service.messageService.resolveMessage("id")).thenReturn(message);
        service.messageVisibility = mock(MessageVisibility.class);
        service.app = mock(NiordApp.class);
        when(service.app.isNonProduction()).thenReturn(nonProduction);
        return service;
    }

    @Test
    void theWebServiceLabelsTheValueObjectAndNotTheEntity() throws Exception {
        Message entity = publishedEntity();

        MessageVo details = webService(entity, true).details(null, "id");

        assertEquals(List.of(LABEL + "Sound. Buoy missing.", LABEL + "Sundet. Bøje mangler."),
                details.getDescs().stream().map(MessageDescVo::getTitle).toList());
        assertEquals("Sound. Buoy missing.", entity.getDesc("en").getTitle(), "the entity's title is never changed");
        assertEquals("Sundet. Bøje mangler.", entity.getDesc("da").getTitle());
    }

    @Test
    void theWebServiceInProductionAnswersTheTitlesAsTheyAre() throws Exception {
        MessageVo details = webService(publishedEntity(), false).details(null, "id");

        assertEquals(List.of("Sound. Buoy missing.", "Sundet. Bøje mangler."),
                details.getDescs().stream().map(MessageDescVo::getTitle).toList());
    }
}
