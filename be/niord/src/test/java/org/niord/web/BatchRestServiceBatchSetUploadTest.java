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

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.niord.core.batch.BatchService;
import org.niord.core.batch.BatchSetService;
import org.niord.core.util.ZipUtils;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The upload of several batch sets in one request: the room is checked for all of them, and one set of limits
 * counts what they unpack to together, so that a request never unpacks to more than one archive may.
 */
class BatchRestServiceBatchSetUploadTest {

    @Test
    void theArchivesOfOneRequestShareTheLimits() throws Exception {
        BatchService batchService = mock(BatchService.class);
        BatchSetService batchSetService = mock(BatchSetService.class);
        BatchRestService service = new BatchRestService(batchService, batchSetService, null, null, null, null);
        MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
        request.addFile(new MockMultipartFile("first", "first.zip", "application/zip", new byte[10]));
        request.addFile(new MockMultipartFile("second", "second.zip", "application/zip", new byte[20]));

        service.executeBatchSet(request);

        verify(batchService).checkRoomForUpload(30);
        ArgumentCaptor<ZipUtils.ArchiveLimits> limits = ArgumentCaptor.forClass(ZipUtils.ArchiveLimits.class);
        verify(batchSetService, times(2)).extractAndExecuteBatchSetArchive(any(), any(), limits.capture());
        assertSame(limits.getAllValues().get(0), limits.getAllValues().get(1));
    }
}
