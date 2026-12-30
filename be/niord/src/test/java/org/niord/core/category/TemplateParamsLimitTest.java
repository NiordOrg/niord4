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
import org.niord.core.web.NiordWebException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link TemplateExecutionService#refuseTooLongParams(Object)}: the longest text and the most text in
 * the parameters of a template execution.
 */
class TemplateParamsLimitTest {

    private static final String LONGEST = "x".repeat(TemplateExecutionService.MAX_PARAM_LENGTH);

    private static void assertRefused(Object params, String sentence) {
        NiordWebException e = assertThrows(NiordWebException.class,
                () -> TemplateExecutionService.refuseTooLongParams(params));
        assertEquals(400, e.getStatusCode().value());
        assertTrue(e.getReason().contains(sentence), e.getReason());
    }

    @Test
    void ordinaryParametersPass() {
        assertDoesNotThrow(() -> TemplateExecutionService.refuseTooLongParams(null));
        assertDoesNotThrow(() -> TemplateExecutionService.refuseTooLongParams(new ArrayList<>()));
        assertDoesNotThrow(() -> TemplateExecutionService.refuseTooLongParams(
                Arrays.asList(null, Map.of("name", LONGEST, "number", 12, "on", true))));
    }

    @Test
    void aTextOrAKeyAboveTheLimitIsRefusedWhereverItStands() {
        String tooLong = LONGEST + "x";
        assertRefused(List.of(Map.of("name", tooLong)), "at most 5000 characters");
        assertRefused(List.of(Map.of(tooLong, "name")), "at most 5000 characters");
        assertRefused(List.of(Map.of("markings", List.of(Map.of("name", List.of("ok", tooLong))))),
                "at most 5000 characters");
        assertRefused(new Object[] {"ok", new String[] {tooLong}}, "at most 5000 characters");
    }

    @Test
    void theTextsTogetherHaveALimitToo() {
        int most = TemplateExecutionService.MAX_PARAMS_LENGTH / TemplateExecutionService.MAX_PARAM_LENGTH;
        assertDoesNotThrow(() -> TemplateExecutionService.refuseTooLongParams(Collections.nCopies(most, LONGEST)));

        List<String> tooMuch = new ArrayList<>(Collections.nCopies(most, LONGEST));
        tooMuch.add("x");
        assertRefused(tooMuch, "at most 200000 characters together");
    }
}
