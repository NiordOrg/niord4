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

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.area.Area;
import org.niord.core.area.AreaType;
import org.niord.core.area.vo.SystemAreaVo;
import org.niord.core.chart.Chart;
import org.niord.core.geojson.JtsConverter;
import org.niord.core.schedule.FiringScheduleService;
import org.niord.core.user.Roles;
import org.niord.model.geojson.FeatureCollectionVo;
import org.niord.model.geojson.FeatureVo;
import org.niord.test.ITTest;
import org.niord.web.api.ApiRestService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * More areas and charts than a search answers: the four searches stop at 1000 rows, and the reads that need all of
 * them (the area tree, the areas export, the areas and charts a position lies in, the public API's sub-areas, the
 * firing schedule) still give all of them. So does the list of all charts when it is asked for more than its default
 * of 1000; the Charts page and its export send no limit and get that default.
 * <p>
 * The rows are made in the test's own transaction and rolled back, so the endpoints are called as beans, on the
 * test's thread, and not over HTTP.
 */
@Transactional
class AreaAndChartFullListsITTest extends ITTest {

    private static final int ROWS = 1001;

    private static final int MOST = 1000;

    @Autowired
    AreaRestService areas;

    @Autowired
    ChartRestService charts;

    @Autowired
    ApiRestService publicApi;

    @Autowired
    FiringScheduleService firingSchedule;

    @PersistenceContext
    EntityManager em;

    private final String name = "IT-limit-" + System.nanoTime();

    private Integer parentId;

    private final List<Integer> areaIds = new ArrayList<>();

    private final List<String> chartNumbers = new ArrayList<>();

    @BeforeEach
    void makeMoreRowsThanASearchAnswers() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("it-editor", null, Roles.USER, Roles.EDITOR));

        Area parent = new Area();
        parent.checkCreateDesc("en").setName("Parent of the many");
        em.persist(parent);
        parent.updateLineage();
        for (int i = 0; i < ROWS; i++) {
            Area area = new Area();
            area.setType(AreaType.FIRING_AREA);
            area.checkCreateDesc("en").setName(name + " " + i);
            area.setGeometry(JtsConverter.toJtsPoint(-60, -120));
            parent.addChild(area);
            em.persist(area);
            area.updateLineage();
            areaIds.add(area.getId());

            Chart chart = new Chart(name + "-" + i, null);
            chart.setName(name);
            chart.setGeometry(JtsConverter.toJtsPoint(-60, -120));
            em.persist(chart);
            chartNumbers.add(chart.getChartNumber());
        }
        parentId = parent.getId();
        em.flush();
        em.clear();
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static FeatureCollectionVo thePositionOfTheRows() {
        FeatureVo feature = new FeatureVo();
        feature.setGeometry(JtsConverter.fromJts(JtsConverter.toJtsPoint(-60, -120)));
        FeatureCollectionVo collection = new FeatureCollectionVo();
        collection.setFeatures(new FeatureVo[]{feature});
        return collection;
    }

    private int childrenOfTheParent(List<SystemAreaVo> roots) {
        return roots.stream().filter(a -> parentId.equals(a.getId())).findFirst().orElseThrow().getChildren().size();
    }

    @Test
    void aSearchAnswersAtMost1000Rows() {
        assertEquals(MOST, areas.searchAreas("en", name, null, false, false, false, 5000).size());
        assertEquals(MOST, areas.searchAreaIds(
                areaIds.stream().map(String::valueOf).collect(Collectors.joining(",")), "en", 5000).size());
        assertEquals(MOST, charts.searchCharts(name, false, 5000).size());
        assertEquals(MOST, charts.getCharts(String.join(",", chartNumbers), 5000).size());
    }

    @Test
    void theAreaTreeTheAreasExportAndTheListOfAllChartsHoldEveryRow() {
        assertEquals(ROWS, childrenOfTheParent(areas.getAreaRoots("en", null)), "the area tree");
        assertEquals(ROWS, childrenOfTheParent(areas.getAll()), "the areas export");
        assertEquals(ROWS, charts.getAllCharts(100000).stream()
                .filter(c -> c.getChartNumber().startsWith(name)).count(),
                "the list of all charts, asked for more than its default");
    }

    @Test
    void theAreasAndChartsOfAPositionAreAllFound() {
        assertEquals(ROWS, areas.computeIntersectingAreas("en", false, false, 2, thePositionOfTheRows()).stream()
                .filter(a -> areaIds.contains(a.getId())).count());
        assertEquals(ROWS, charts.computeIntersectingCharts(thePositionOfTheRows()).stream()
                .filter(c -> c.getChartNumber().startsWith(name)).count());
    }

    @Test
    void thePublicApiGivesEverySubArea() {
        assertEquals(ROWS, ((List<?>) publicApi.subAreas(String.valueOf(parentId), "en").getBody()).size());
    }

    @Test
    void theFiringScheduleListsEveryFiringArea() {
        assertEquals(ROWS, firingSchedule.searchFiringAreaPeriods(new Date(), name, Set.of(), false, "en").size());
    }
}
