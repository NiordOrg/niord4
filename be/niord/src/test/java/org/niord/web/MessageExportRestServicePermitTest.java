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
package org.niord.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.domain.DomainService;
import org.niord.core.message.MessageExportService;
import org.niord.core.message.MessageTagService;
import org.niord.core.message.vo.SystemMessageVo;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;
import org.niord.core.web.NiordWebException;
import org.niord.model.search.PagedSearchResultVo;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Only so many message archives are made at once ({@code niord.message-export.concurrency}): a further caller is
 * answered 503 with a {@code Retry-After}, and an archive that is written, fails or is never written makes room for
 * the next one. The export is a user's.
 */
class MessageExportRestServicePermitTest {

    private final MessageSearchRestService search = mock(MessageSearchRestService.class);

    private final MessageExportService export = mock(MessageExportService.class);

    private final UserService userService = mock(UserService.class);

    private final MessageExportRestService service = service(1);

    private MessageExportRestService service(int concurrency) {
        return new MessageExportRestService(search, export, mock(DomainService.class), mock(MessageTagService.class),
                userService, concurrency);
    }

    @BeforeEach
    void aUserAndAnEmptyResult() throws Exception {
        PagedSearchResultVo<SystemMessageVo> result = new PagedSearchResultVo<>();
        result.setData(new ArrayList<>());
        when(search.searchSystemMessages(any())).thenReturn(result);
        when(userService.isCallerInRole(Roles.USER)).thenReturn(true);
    }

    private StreamingResponseBody ask() throws Exception {
        StreamingResponseBody body = service.generateZipArchiveForSearch(
                new MockHttpServletRequest("GET", "/rest/message-io/export.zip")).getBody();
        assertNotNull(body);
        return body;
    }

    private void busy() {
        NiordWebException e = assertThrows(NiordWebException.class, this::ask);
        assertEquals(503, e.getStatusCode().value());
        assertEquals("10", e.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
    }

    @Test
    void aFurtherExportIsTurnedAwayUntilTheArchiveIsWritten() throws Exception {
        StreamingResponseBody first = ask();
        busy();

        first.writeTo(new ByteArrayOutputStream());
        StreamingResponseBody second = ask();
        busy();

        // Written twice, an archive gives one place back
        first.writeTo(new ByteArrayOutputStream());
        busy();
        second.writeTo(new ByteArrayOutputStream());
        ask();
    }

    @Test
    void anArchiveThatFailsMakesRoomForTheNext() throws Exception {
        doThrow(new UncheckedIOException(new IOException("connection closed"))).when(export).export(any(), any(), any());
        StreamingResponseBody body = ask();
        assertThrows(UncheckedIOException.class, () -> body.writeTo(new ByteArrayOutputStream()));
        ask();
    }

    @Test
    void aSearchThatFailsMakesRoomForTheNext() throws Exception {
        PagedSearchResultVo<SystemMessageVo> result = new PagedSearchResultVo<>();
        result.setData(new ArrayList<>());
        when(search.searchSystemMessages(any())).thenThrow(new NiordWebException("bad search", 400)).thenReturn(result);
        assertEquals(400, assertThrows(NiordWebException.class, this::ask).getStatusCode().value());
        ask();
    }

    @Test
    void aCallerWithoutTheUserRoleIsRefusedBeforeTheSearch() {
        when(userService.isCallerInRole(Roles.USER)).thenReturn(false);
        assertEquals(403, assertThrows(NiordWebException.class, this::ask).getStatusCode().value());
        verifyNoInteractions(search);
    }

    @Test
    void atLeastOneExportIsAllowed() {
        assertThrows(IllegalArgumentException.class, () -> service(0));
    }
}
