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
import org.niord.core.category.Category;
import org.niord.core.category.vo.SystemCategoryVo;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.vo.SystemMessageSeriesVo.NumberSequenceType;
import org.niord.core.source.Source;
import org.niord.core.user.Roles;
import org.niord.model.message.MainType;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * More categories, message series and sources than a search answers: the searches stop at 1000 rows, and the reads
 * that need all of them (the category tree and its export, the list of all message series, the look-up of sources by
 * ID) still give all of them. So does the list of all sources when it is asked for more than its default of 1000; the
 * Sources page and its export send no limit and get that default.
 * <p>
 * The rows are made in the test's own transaction and rolled back, so the endpoints are called as beans, on the
 * test's thread, and not over HTTP. Areas and charts: {@link AreaAndChartFullListsITTest}.
 */
@Transactional
class CategorySeriesAndSourceFullListsITTest extends ITTest {

    private static final int ROWS = 1001;

    private static final int MOST = 1000;

    @Autowired
    CategoryRestService categories;

    @Autowired
    MessageSeriesRestService series;

    @Autowired
    SourceRestService sources;

    @PersistenceContext
    EntityManager em;

    private final String name = "IT-limit-" + System.nanoTime();

    private final String parentName = "Parent of the many " + name;

    private final List<Integer> categoryIds = new ArrayList<>();

    private final List<String> seriesIds = new ArrayList<>();

    private final List<Integer> sourceIds = new ArrayList<>();

    @BeforeEach
    void makeMoreRowsThanASearchAnswers() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("it-editor", null, Roles.USER, Roles.EDITOR));

        Category parent = new Category();
        parent.checkCreateDesc("en").setName(parentName);
        em.persist(parent);
        parent.updateLineage();
        for (int i = 0; i < ROWS; i++) {
            Category category = new Category();
            category.checkCreateDesc("en").setName(name + " " + i);
            parent.addChild(category);
            em.persist(category);
            category.updateLineage();
            categoryIds.add(category.getId());

            MessageSeries messageSeries = new MessageSeries(name + "-" + i);
            messageSeries.setMainType(MainType.NW);
            messageSeries.setNumberSequenceType(NumberSequenceType.YEARLY);
            em.persist(messageSeries);
            seriesIds.add(messageSeries.getSeriesId());

            Source source = new Source();
            source.checkCreateDesc("en").setName(name + " " + i);
            em.persist(source);
            sourceIds.add(source.getId());
        }
        em.flush();
        em.clear();
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static String csv(List<Integer> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private int childrenOfTheParent(List<SystemCategoryVo> roots) {
        return roots.stream()
                .filter(c -> c.getDescs().stream().anyMatch(d -> parentName.equals(d.getName())))
                .findFirst().orElseThrow().getChildren().size();
    }

    @Test
    void aSearchAnswersAtMost1000Rows() {
        String children = name + " "; // the parent's name ends with the name and has no space after it
        assertEquals(MOST, categories.searchCategories("en", children, null, null, null, false, 5000).size());
        assertEquals(MOST,
                categories.searchCategories("en", children, null, null, null, false, 5000, List.of()).size());
        assertEquals(MOST, categories.searchCategoryIds(csv(categoryIds), "en", 5000).size());
        assertEquals(MOST, series.searchMessageSeries(name, "false", 5000).size());
        assertEquals(MOST, series.getMessageSeries(String.join(",", seriesIds), 5000).size());
        assertEquals(MOST, sources.searchSources("en", name, false, 5000).size());
    }

    @Test
    void theCategoryTreeAndItsExportHoldEveryRow() {
        assertEquals(ROWS, childrenOfTheParent(categories.getCategoryRoots("en", null)), "the category tree");
        assertEquals(ROWS, childrenOfTheParent(categories.getAll()), "the list of all categories");
        assertEquals(ROWS, childrenOfTheParent(categories.exportCategories()), "the categories export");
    }

    @Test
    void theListOfAllMessageSeriesHoldsEveryRow() {
        assertEquals(ROWS, series.getAllMessageSeries(false).stream()
                .filter(s -> s.getSeriesId().startsWith(name)).count());
    }

    @Test
    void theListOfAllSourcesAndTheSourceLookUpByIdHoldEveryRow() {
        assertEquals(ROWS, sources.getAllSources("en", 100000).stream()
                .filter(s -> sourceIds.contains(s.getId())).count(),
                "the list of all sources, asked for more than its default");
        assertEquals(ROWS, sources.searchSourcesById(csv(sourceIds)).size(), "the look-up of sources by ID");
    }
}
