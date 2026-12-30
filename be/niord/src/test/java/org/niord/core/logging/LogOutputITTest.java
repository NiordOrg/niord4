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
package org.niord.core.logging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.niord.core.repo.RepositoryService;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The console of the running application: a value of a request stays inside the line that quotes it.
 * <p>
 * The handler is called and not the address: the request firewall already refuses an encoded line break in a path.
 */
@ExtendWith(OutputCaptureExtension.class)
class LogOutputITTest extends ITTest {

    @Autowired
    RepositoryService repositoryService;

    private List<String> linesWith(CapturedOutput output, String text) {
        return output.getAll().lines().filter(line -> line.contains(text)).toList();
    }

    @Test
    void theNameOfAMissingFileStaysOnItsOwnLogLine(CapturedOutput output) throws Exception {
        repositoryService.streamFile("log-output-it/one\nlog-output-it/two",
                new MockHttpServletRequest(), new MockHttpServletResponse());

        List<String> lines = linesWith(output, "log-output-it");
        assertEquals(1, lines.size(), () -> "one request, one line: " + lines);
        assertTrue(lines.getFirst().endsWith("Failed streaming file: log-output-it/one\\nlog-output-it/two"),
                lines.getFirst());
        assertTrue(lines.getFirst().contains(" user="), "Boot's pattern, with the application's level pattern");
    }

    @Test
    void aLongNameIsCutInTheLog(CapturedOutput output) throws Exception {
        repositoryService.streamFile("log-output-cut/" + "x".repeat(1000),
                new MockHttpServletRequest(), new MockHttpServletResponse());

        String line = linesWith(output, "log-output-cut").getFirst();
        assertEquals(200, line.substring(line.indexOf("log-output-cut")).length());
    }
}
