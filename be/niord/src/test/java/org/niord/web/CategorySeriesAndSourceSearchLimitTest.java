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
import org.niord.core.category.Category;
import org.niord.core.category.CategorySearchParams;
import org.niord.core.category.CategoryService;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageSeriesService;
import org.niord.core.source.Source;
import org.niord.core.source.SourceService;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The category, message series and source searches answer at most 1000 rows, whatever {@code limit} asks for, and a
 * smaller limit is taken as it is. The list of all sources is no search: a caller may ask it for more; and the
 * look-up of sources by ID takes no limit. That the reads without a limit stay whole over a real database is
 * {@link CategorySeriesAndSourceFullListsITTest}'s part. Areas and charts: {@link AreaAndChartSearchLimitTest}.
 */
class CategorySeriesAndSourceSearchLimitTest {

    private final CategoryService categoryService = mock(CategoryService.class);

    private final MessageSeriesService seriesService = mock(MessageSeriesService.class);

    private final SourceService sourceService = mock(SourceService.class);

    private final UserService userService = mock(UserService.class);

    private final CategoryRestService categories =
            new CategoryRestService(mock(NiordApp.class), categoryService, userService);

    private final MessageSeriesRestService series = new MessageSeriesRestService(seriesService);

    private final SourceRestService sources = new SourceRestService(mock(NiordApp.class), sourceService, userService);

    private static List<Category> categoryRows(int count) {
        return IntStream.range(0, count).mapToObj(i -> {
            Category category = new Category();
            category.setId(i);
            return category;
        }).toList();
    }

    private static List<MessageSeries> seriesRows(int count) {
        return IntStream.range(0, count).mapToObj(i -> new MessageSeries("series-" + i)).toList();
    }

    private static List<Source> sourceRows(int count) {
        return IntStream.range(0, count).mapToObj(i -> {
            Source source = new Source();
            source.setId(i);
            return source;
        }).toList();
    }

    /** Both category searches: the open one, and the editors' one that takes AtoNs */
    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theCategorySearchesAskForAtMost1000Rows(int limit, int asked) {
        categories.searchCategories("en", "x", null, null, null, false, limit);
        categories.searchCategories("en", "x", null, null, null, false, limit, List.of());

        ArgumentCaptor<CategorySearchParams> params = ArgumentCaptor.forClass(CategorySearchParams.class);
        verify(categoryService, times(2)).searchCategories(params.capture());
        assertEquals(List.of(asked, asked),
                params.getAllValues().stream().map(CategorySearchParams::getMaxSize).toList());
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theMessageSeriesSearchAsksForAtMost1000Rows(int limit, int asked) {
        series.searchMessageSeries("x", "false", limit);
        verify(seriesService).searchMessageSeries("x", "false", asked);
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theSourceSearchAsksForAtMost1000Rows(int limit, int asked) {
        sources.searchSources("en", "x", false, limit);
        verify(sourceService).searchSources("en", "x", false, asked);
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theCategoryLookUpByIdAnswersAtMost1000Rows(int limit, int answered) {
        when(categoryService.getCategoryDetails(anyList())).thenReturn(categoryRows(1001));
        assertEquals(answered, categories.searchCategoryIds("1,2", "en", limit).size());
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "10, 10", "1000, 1000", "1001, 1000", "2147483647, 1000"})
    void theMessageSeriesLookUpByIdAnswersAtMost1000Rows(int limit, int answered) {
        when(seriesService.findByIds(any(String[].class))).thenReturn(seriesRows(1001));
        assertEquals(answered, series.getMessageSeries("a,b", limit).size());
    }

    @Test
    void theListOfAllSourcesAndTheSourceLookUpByIdAreNotCut() {
        when(userService.isCallerInRole(Roles.USER)).thenReturn(true);
        when(sourceService.getSources()).thenReturn(sourceRows(1001));
        when(sourceService.findByIds(anySet())).thenReturn(sourceRows(1001));

        assertEquals(1001, sources.getAllSources("en", 100000).size());
        assertEquals(1001, sources.searchSourcesById("1,2").size());
    }
}
