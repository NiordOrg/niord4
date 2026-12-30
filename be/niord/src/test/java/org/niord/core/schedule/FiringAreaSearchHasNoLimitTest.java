/*
 * Copyright 2026 Danish Emergency Management Agency.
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
package org.niord.core.schedule;

import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.niord.core.area.AreaSearchParams;
import org.niord.core.area.AreaService;
import org.niord.core.area.AreaType;
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainService;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageTxRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The firing schedule's own runs work on every firing area of the domain: they search without a size, so that the
 * upper limit of the area search over REST leaves no firing area out.
 */
class FiringAreaSearchHasNoLimitTest {

    private final AreaService areaService = mock(AreaService.class);

    private void assertAskedForEveryFiringArea() {
        ArgumentCaptor<AreaSearchParams> params = ArgumentCaptor.forClass(AreaSearchParams.class);
        verify(areaService).searchAreas(params.capture());
        assertEquals(AreaType.FIRING_AREA, params.getValue().getType());
        assertEquals(Integer.MAX_VALUE, params.getValue().getMaxSize());
    }

    @Test
    void theFiringAreaMessagesAreMadeForEveryFiringArea() {
        FiringScheduleService service = new FiringScheduleService(null, areaService, null, null,
                mock(DomainService.class), null, null, null);

        service.generateFiringAreaMessages(new MessageSeries(), null);

        assertAskedForEveryFiringArea();
    }

    @Test
    void theFiringExerciseRunTakesEveryFiringArea() throws Exception {
        Domain domain = new Domain();
        domain.setDomainId("firing");
        FiringSchedule schedule = new FiringSchedule();
        schedule.setId(1);
        schedule.setActive(true);
        schedule.setDomain(domain);
        FiringScheduleService schedules = mock(FiringScheduleService.class);
        when(schedules.getFiringSchedules()).thenReturn(List.of(schedule));
        when(schedules.findById(1)).thenReturn(schedule);
        MessageTxRunner txRunner = mock(MessageTxRunner.class);
        when(txRunner.call(any())).thenAnswer(call -> call.<MessageTxRunner.Work<?>>getArgument(0).call());
        EntityManager em = mock(EntityManager.class);
        when(em.unwrap(Session.class)).thenReturn(mock(Session.class));
        // The run ends at the search: what it does with the areas is the integration tests' part
        when(areaService.searchAreas(any())).thenThrow(new IllegalStateException("the search is all this test needs"));
        FiringExerciseService service = new FiringExerciseService(schedules, null, null, areaService, null, null, txRunner);
        ReflectionTestUtils.setField(service, "em", em);

        service.updateFiringExercises(null);

        assertAskedForEveryFiringArea();
    }
}
