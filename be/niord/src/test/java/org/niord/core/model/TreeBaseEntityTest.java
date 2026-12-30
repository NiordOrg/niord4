/*
 * Copyright 2016 Danish Maritime Authority.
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
package org.niord.core.model;

import org.junit.jupiter.api.Test;
import org.niord.core.area.Area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The order of siblings in a tree: their sort order, and their ids where that is shared. */
class TreeBaseEntityTest {

    private static Area area(Integer id, double siblingSortOrder) {
        Area area = new Area();
        area.setId(id);
        area.setSiblingSortOrder(siblingSortOrder);
        return area;
    }

    @Test
    void theSortOrderComesBeforeTheId() {
        assertTrue(area(9, 1.0).compareTo(area(2, 2.0)) < 0);
        assertTrue(area(2, 2.0).compareTo(area(9, 1.0)) > 0);
    }

    @Test
    void siblingsThatShareASortOrderAreOrderedByTheirIds() {
        assertTrue(area(2, 0.0).compareTo(area(9, 0.0)) < 0);
        assertTrue(area(9, 0.0).compareTo(area(2, 0.0)) > 0);
        assertEquals(0, area(2, 0.0).compareTo(area(2, 0.0)));
    }

    @Test
    void anEntityNotYetSavedHasNoIdToOrderBy() {
        assertEquals(0, area(null, 0.0).compareTo(area(2, 0.0)));
        assertEquals(0, area(2, 0.0).compareTo(area(null, 0.0)));
        assertTrue(area(null, 1.0).compareTo(area(2, 2.0)) < 0);
    }
}
