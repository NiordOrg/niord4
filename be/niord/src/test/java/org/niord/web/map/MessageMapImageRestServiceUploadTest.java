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
package org.niord.web.map;

import org.junit.jupiter.api.Test;
import org.niord.core.repo.RepoStore;
import org.niord.core.repo.RepositoryService;
import org.niord.core.web.NiordWebException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The upload of a custom message map image when its edit folder has no room for it: the upload is answered 413, and
 * the image is not stored. The picture above the limits is covered over HTTP by
 * {@link MessageMapImageRestServiceITTest}.
 */
class MessageMapImageRestServiceUploadTest {

    private static final String FOLDER = "temp/x";

    @Test
    void anImageThereIsNoRoomForIsRefusedAndNotStored() throws Exception {
        byte[] png = {1, 2, 3};
        RepositoryService repositoryService = mock(RepositoryService.class);
        when(repositoryService.validateTempRepoPath(FOLDER)).thenReturn(FOLDER);
        doThrow(new NiordWebException("There is no room for the upload", 413))
                .when(repositoryService).checkRoomForUpload(FOLDER, 1, png.length);
        MessageMapImageGenerator generator = mock(MessageMapImageGenerator.class);
        when(generator.scaleCustomThumbnail(any(), anyInt())).thenReturn(png);
        RepoStore store = mock(RepoStore.class);
        MessageMapImageRestService service =
                new MessageMapImageRestService(repositoryService, store, null, null, generator, null);
        MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
        request.addFile(new MockMultipartFile("file", "x.png", "image/png", new byte[10]));

        NiordWebException e = assertThrows(NiordWebException.class,
                () -> service.uploadMessageMapImage("/" + FOLDER, request));

        assertEquals(413, e.getStatusCode().value());
        verifyNoInteractions(store);
    }
}
