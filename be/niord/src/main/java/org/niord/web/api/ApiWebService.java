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
package org.niord.web.api;

import org.springframework.stereotype.Service;

import org.niord.core.message.Message;
import org.niord.model.DataFilter;
import org.niord.model.message.MainType;
import org.niord.model.message.MessageVo;

import jakarta.jws.WebMethod;
import jakarta.jws.WebService;
import org.niord.core.web.NiordWebException;
import java.util.List;
import java.util.Set;

/**
 * A public web service API for accessing Niord data.
 */
@WebService
@Service
@SuppressWarnings("unused")
public class ApiWebService extends AbstractApiService {

    @WebMethod
    public List<MessageVo> search(
            String language,
            Set<String> domainIds,
            Set<String> messageSeries,
            Set<String> publicationIds,
            Set<String> areaIds,
            Set<MainType> mainTypes,
            String wkt) throws Exception {

        DataFilter filter = Message.MESSAGE_DETAILS_FILTER.lang(language);

        // The titles carry the test-data label on a deployment that is not production, as in ApiRestService
        boolean labelTestData = app.isNonProduction();
        List<MessageVo> messages =
                searchMessages(language, domainIds, messageSeries, publicationIds, areaIds, mainTypes, wkt)
                        .map(m -> toVo(m, filter, labelTestData))
                        .getData();
        dropHiddenReferences(messages);
        return messages;
    }

    @WebMethod
    public MessageVo details(
            String language,
            String messageId) throws Exception {

        Message message = getMessage(messageId);

        if (message == null) {
            throw new NiordWebException("No message found with id: " + messageId, 404);
        } else {
            DataFilter filter = Message.MESSAGE_DETAILS_FILTER.lang(language);
            MessageVo result = toVo(message, filter, app.isNonProduction());
            dropHiddenReferences(List.of(result));
            return result;
        }
    }

    /** The value object of the message, labelled as test data when asked, by the public API's own function */
    private static MessageVo toVo(Message message, DataFilter filter, boolean labelTestData) {
        MessageVo vo = message.toVo(MessageVo.class, filter);
        return labelTestData ? ApiRestService.labelAsTestData(vo) : vo;
    }

}
