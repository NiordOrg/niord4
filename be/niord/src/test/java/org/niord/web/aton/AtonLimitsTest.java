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
package org.niord.web.aton;

import org.junit.jupiter.api.Test;
import org.niord.core.aton.AtonDefaultsService;
import org.niord.core.aton.AtonService;
import org.niord.core.aton.vo.AtonNodeVo;
import org.niord.core.aton.vo.AtonTagVo;
import org.niord.core.web.NiordWebException;
import org.niord.web.aton.AtonRestService.AtonNodeTypeParam;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * An AtoN sent to be drawn or merged may hold only so many tags, of the lengths OpenStreetMap allows, and may be
 * merged with only so many node types at once. More is refused with 400.
 */
class AtonLimitsTest {

    private final AtonDefaultsService defaults = mock(AtonDefaultsService.class);

    private static AtonNodeVo aton(int tags, String key, String value) {
        AtonNodeVo aton = new AtonNodeVo();
        AtonTagVo[] list = new AtonTagVo[tags];
        for (int i = 0; i < tags; i++) {
            list[i] = new AtonTagVo(key, value);
        }
        aton.setTags(list);
        return aton;
    }

    private static void refused(AtonNodeVo aton) {
        assertEquals(400, assertThrows(NiordWebException.class, () -> AtonRestService.checkTags(aton))
                .getStatusCode().value());
    }

    @Test
    void theTagsAreLimitedInNumberAndLength() {
        String longest = "x".repeat(AtonRestService.MAX_TAG_LENGTH);
        assertDoesNotThrow(() -> AtonRestService.checkTags(aton(AtonRestService.MAX_TAGS, longest, longest)));
        assertDoesNotThrow(() -> AtonRestService.checkTags(aton(1, null, null)));
        assertDoesNotThrow(() -> AtonRestService.checkTags(new AtonNodeVo()));

        refused(aton(AtonRestService.MAX_TAGS + 1, "k", "v"));
        refused(aton(1, longest + "x", "v"));
        refused(aton(1, "k", longest + "x"));
    }

    @Test
    void anIconIsNotDrawnForAnAtonAboveTheLimits() {
        AtonIconRestService icons = new AtonIconRestService();
        NiordWebException e = assertThrows(NiordWebException.class,
                () -> icons.createSvgForAton(100, 100, 0.4, aton(AtonRestService.MAX_TAGS + 1, "k", "v")));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void aMergeTakesOnlySoManyNodeTypesAndTags() {
        AtonRestService service = new AtonRestService(mock(AtonService.class), defaults);

        AtonNodeTypeParam manyTypes = new AtonNodeTypeParam();
        manyTypes.setAton(aton(1, "k", "v"));
        manyTypes.setNodeTypeNames(Collections.nCopies(AtonRestService.MAX_NODE_TYPES + 1, "buoy"));
        assertEquals(400, assertThrows(NiordWebException.class, () -> service.mergeAtonWithNodeTypes(manyTypes))
                .getStatusCode().value());

        AtonNodeTypeParam manyTags = new AtonNodeTypeParam();
        manyTags.setAton(aton(AtonRestService.MAX_TAGS + 1, "k", "v"));
        manyTags.setNodeTypeNames(Collections.singletonList("buoy"));
        assertEquals(400, assertThrows(NiordWebException.class, () -> service.mergeAtonWithNodeTypes(manyTags))
                .getStatusCode().value());

        verify(defaults, never()).mergeAtonWithNodeTypes(any(), any());
    }
}
