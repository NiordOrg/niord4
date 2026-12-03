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
package org.niord.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The words a non-production deployment puts on its public output, and the prefix and strip that every package uses
 */
class TestDataLabelTest {

    @Test
    void theWordsAreFixed() {
        assertEquals("[TEST DATA - NOT FOR NAVIGATION] ", TestDataLabel.TITLE_PREFIX);
        assertEquals("TEST DATA - NOT FOR NAVIGATION", TestDataLabel.LONG);
        assertEquals("TEST DATA", TestDataLabel.SHORT);
    }

    @Test
    void aTextGetsThePrefix() {
        assertEquals("[TEST DATA - NOT FOR NAVIGATION] Buoy off station",
                TestDataLabel.prefix("Buoy off station"));
        assertEquals("[TEST DATA - NOT FOR NAVIGATION]  leading space kept",
                TestDataLabel.prefix(" leading space kept"));
    }

    @Test
    void aNullOrBlankTextBecomesTheLabelWithoutTheTrailingSpace() {
        assertEquals("[TEST DATA - NOT FOR NAVIGATION]", TestDataLabel.prefix(null));
        assertEquals("[TEST DATA - NOT FOR NAVIGATION]", TestDataLabel.prefix(""));
        assertEquals("[TEST DATA - NOT FOR NAVIGATION]", TestDataLabel.prefix("   "));
    }

    @Test
    void anAlreadyLabelledTextIsReturnedAsItIs() {
        String labelled = TestDataLabel.prefix("Buoy off station");
        assertEquals(labelled, TestDataLabel.prefix(labelled));
        assertEquals("[TEST DATA - NOT FOR NAVIGATION]", TestDataLabel.prefix(TestDataLabel.prefix(null)));
        assertEquals("[TEST DATA - NOT FOR NAVIGATION]x", TestDataLabel.prefix("[TEST DATA - NOT FOR NAVIGATION]x"));
    }

    @Test
    void stripRemovesOneLeadingLabel() {
        assertEquals("Buoy off station", TestDataLabel.strip("[TEST DATA - NOT FOR NAVIGATION] Buoy off station"));
        assertEquals("", TestDataLabel.strip("[TEST DATA - NOT FOR NAVIGATION]"));
        assertEquals("[TEST DATA - NOT FOR NAVIGATION] twice",
                TestDataLabel.strip("[TEST DATA - NOT FOR NAVIGATION] [TEST DATA - NOT FOR NAVIGATION] twice"),
                "one label only");
        for (String text : new String[]{"Buoy off station", "", " [TEST DATA - NOT FOR NAVIGATION] not leading",
                "TEST DATA - NOT FOR NAVIGATION"}) {
            assertEquals(text, TestDataLabel.strip(text), "no leading label: '" + text + "'");
        }
        assertNull(TestDataLabel.strip(null));
    }

    @Test
    void stripUndoesPrefix() {
        for (String text : new String[]{"Buoy off station", "Lt. Fl(2) 6s"}) {
            assertEquals(text, TestDataLabel.strip(TestDataLabel.prefix(text)));
        }
    }
}
