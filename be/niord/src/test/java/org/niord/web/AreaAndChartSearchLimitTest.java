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
package org.niord.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.niord.core.NiordApp;
import org.niord.core.area.Area;
import org.niord.core.area.AreaSearchParams;
import org.niord.core.area.AreaService;
import org.niord.core.chart.Chart;
import org.niord.core.chart.ChartMapper;
import org.niord.core.chart.ChartService;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The area and chart searches answer at most 1000 rows, whatever {@code limit} asks for, and a smaller limit is taken
 * as it is. The list of all charts is no search: a caller may ask it for more. That the reads without a limit stay
 * whole over a real database is {@link AreaAndChartFullListsITTest}'s part.
 */
class AreaAndChartSearchLimitTest {

    private final AreaService areaService = mock(AreaService.class);

    private final ChartService chartService = mock(ChartService.class);

    private final UserService userService = mock(UserService.class);

    private final AreaRestService areas = new AreaRestService(mock(NiordApp.class), areaService, userService);

    private final ChartRestService charts = new ChartRestService(chartService, mock(ChartMapper.class), userService);

    private static List<Area> areaRows(int count) {
        return IntStream.range(0, count).mapToObj(i -> {
            Area area = new Area();
            area.setId(i);
            return area;
        }).toList();
    }

    private static List<Chart> chartRows(int count) {
        return IntStream.range(0, count).mapToObj(i -> new Chart(String.valueOf(i), null)).toList();
    }

    /** A limit of 0 answers no area, and that is the default of the area search: it is not raised */
    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theSearchesByNameAskForAtMost1000Rows(int limit, int asked) {
        areas.searchAreas("en", "x", null, false, false, false, limit);
        ArgumentCaptor<AreaSearchParams> params = ArgumentCaptor.forClass(AreaSearchParams.class);
        verify(areaService).searchAreas(params.capture());
        assertEquals(asked, params.getValue().getMaxSize());

        charts.searchCharts("x", false, limit);
        verify(chartService).searchCharts("x", false, asked);
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theLookUpsByIdAnswerAtMost1000Rows(int limit, int answered) {
        when(areaService.getAreaDetails(anySet())).thenReturn(areaRows(1001));
        when(chartService.findByChartNumbers(any(String[].class))).thenReturn(chartRows(1001));

        assertEquals(answered, areas.searchAreaIds("1,2", "en", limit).size());
        assertEquals(answered, charts.getCharts("1,2", limit).size());
    }

    @Test
    void theListOfAllChartsAnswersAsManyAsItIsAskedFor() {
        when(userService.isCallerInRole(Roles.USER)).thenReturn(true);
        when(chartService.getCharts()).thenReturn(chartRows(1001));

        assertEquals(1001, charts.getAllCharts(100000).size());
    }
}
