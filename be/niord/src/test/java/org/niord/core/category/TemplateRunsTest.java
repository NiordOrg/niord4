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
package org.niord.core.category;

import org.junit.jupiter.api.Test;
import org.niord.core.category.TemplateExecutionService.TemplateRun;
import org.niord.core.message.vo.SystemMessageVo;
import org.niord.model.message.CategoryVo;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit test for {@link TemplateExecutionService#templateRuns}: which templates run, with which parameters, and how
 * often a category is looked up.
 */
class TemplateRunsTest {

    private static Category template(int id) {
        Category category = new Category();
        category.setId(id);
        category.setType(CategoryType.TEMPLATE);
        return category;
    }

    @Test
    void eachCategoryIsLookedUpOnceAlsoWhenThereIsNoSuchCategory() {
        TemplateExecutionService service = new TemplateExecutionService();
        service.categoryService = mock(CategoryService.class);
        Category first = template(1);
        Category second = template(2);
        when(service.categoryService.getCategoryDetails(1)).thenReturn(first);
        when(service.categoryService.getCategoryDetails(2)).thenReturn(second);

        // 9 names no stored category
        SystemMessageVo message = new SystemMessageVo();
        message.setCategories(Stream.of(9, 1, 9, 9, 1, 2, 9).map(id -> {
            CategoryVo category = new CategoryVo();
            category.setId(id);
            return category;
        }).toList());
        Map<String, String> a = Map.of("name", "First");
        Map<String, String> b = Map.of("name", "Second");
        Map<String, String> c = Map.of("name", "Third");

        assertEquals(List.of(new TemplateRun(first, a), new TemplateRun(second, c)),
                service.templateRuns(null, message, List.of(a, b, c)));

        for (int id : new int[] {1, 2, 9}) {
            verify(service.categoryService, times(1)).getCategoryDetails(id);
        }
        verifyNoMoreInteractions(service.categoryService);
    }
}
