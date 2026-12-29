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
package org.niord.core.repo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which path counts as an edit folder the server gives out: {@link RepoPaths#isEditFolder} */
class RepoPathsTest {

    private static final String UID = "12345678-1234-1234-1234-1234567890ab";

    @Test
    void anEditFolderIsTheTempRootAndAUuid() {
        assertTrue(RepoPaths.isEditFolder("temp/" + UID));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "temp", "temp/", "temp/named-by-hand", "temp/1-2-3-4-5", "temp/12345678-1234-1234-1234-1234567890AB",
            "temp/" + UID + "/", "temp/" + UID + "/1", "/temp/" + UID, "temp//" + UID, "messages/" + UID, UID})
    void anythingElseIsNot(String path) {
        assertFalse(RepoPaths.isEditFolder(path));
    }

    @Test
    void aDotSegmentIsFoundAsWrittenAndEncoded() {
        for (String path : new String[] { ".", "..", "a/../b", "a/./b", "a/..", "a\\..\\b", "a/%2e%2E/b", "a/.%2e",
                "a%2F..%2fb", "a%5C%2e%5cb" }) {
            assertTrue(RepoPaths.hasDotSegment(path), path);
        }
        for (String path : new String[] { null, "", "a/b.c", "a/..b/c", "a/.b", "a/b..", "a/...", "a/%252e%252e/b" }) {
            assertFalse(RepoPaths.hasDotSegment(path), path);
        }
    }
}
