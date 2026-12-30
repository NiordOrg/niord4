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
package org.niord.core.integration;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.niord.core.model.BaseEntity;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit test of the schedule {@link NiordIntegrationService} keeps when a run fails. No database. */
class NiordIntegrationServiceTest {

    @Test
    void aRunThatEndsInAMemoryErrorWaitsForItsNextHour() {
        NiordIntegration integration = new NiordIntegration();
        integration.setUrl("http://localhost:1");
        NiordIntegrationExecutionService execution = Mockito.mock(NiordIntegrationExecutionService.class);
        Mockito.doThrow(new OutOfMemoryError("made by the test")).when(execution)
                .processNiordIntegration(Mockito.any());
        NiordIntegrationService service = new NiordIntegrationService(execution) {
            @Override
            public NiordIntegration findById(Integer id) {
                return integration;
            }

            @Override
            public <E extends BaseEntity> E saveEntity(E entity) {
                return entity;
            }
        };

        service.processNiordIntegration(1);

        assertTrue(integration.getNextScheduledExecution()
                .after(new Date(System.currentTimeMillis() + 59 * 60 * 1000L)), "the next run is an hour away");
    }
}
