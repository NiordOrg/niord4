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
package org.niord.core.message;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.niord.core.message.MessagePostgresIndex.MAX_TEXT_BYTES;

/** Unit tests for {@link MessagePostgresIndex#startOf(String)}, the part of a long text that is indexed */
class MessagePostgresIndexTextTest {

    @Test
    void aTextWithinTheLimitIsKeptWhole() {
        String text = "x".repeat(MAX_TEXT_BYTES);
        assertSame(text, MessagePostgresIndex.startOf(text));
    }

    @Test
    void aLongerTextIsCutBetweenTwoWords() {
        String start = "x".repeat(MAX_TEXT_BYTES - 5);
        assertEquals(start, MessagePostgresIndex.startOf(start + " across the limit"));
        assertEquals(start + " word", MessagePostgresIndex.startOf(start + " word that ends at it"));
    }

    @Test
    void oneLongWordIsCutAtTheLimitButNotInsideACharacter() {
        assertEquals(MAX_TEXT_BYTES, MessagePostgresIndex.startOf("x".repeat(MAX_TEXT_BYTES + 1)).length());
        // U+1F6A2 is two chars: here the first of the two is the last within the limit
        String text = "x".repeat(MAX_TEXT_BYTES - 1) + "\uD83D\uDEA2";
        assertEquals("x".repeat(MAX_TEXT_BYTES - 1), MessagePostgresIndex.startOf(text));
    }

    @Test
    void theLimitCountsTheBytesOfTheLetters() {
        // Letters of two, three and four bytes in UTF-8
        for (String letter : new String[] {"\u00F8", "\u8239", "\uD83D\uDEA2"}) {
            int bytes = letter.getBytes(StandardCharsets.UTF_8).length;
            String most = letter.repeat(MAX_TEXT_BYTES / bytes);
            assertSame(most, MessagePostgresIndex.startOf(most));
            assertEquals(most, MessagePostgresIndex.startOf(most + letter));
            assertEquals(letter, MessagePostgresIndex.startOf(letter + " " + most));
        }
    }
}
