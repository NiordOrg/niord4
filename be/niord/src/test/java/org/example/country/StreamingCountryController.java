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
package org.example.country;

import jakarta.annotation.security.PermitAll;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;

/**
 * A country controller outside {@code org.niord} with two streamed answers: one done in half a second and one that
 * takes eight. Neither writes anything until it is done, as a PDF does not.
 */
@RestController
@PermitAll
public class StreamingCountryController {

    public static final String IN_TIME = "/rest/country/streamed/in-time";

    public static final String TOO_LATE = "/rest/country/streamed/too-late";

    @GetMapping(IN_TIME)
    public ResponseEntity<StreamingResponseBody> inTime() {
        return answerAfter(Duration.ofMillis(500));
    }

    @GetMapping(TOO_LATE)
    public ResponseEntity<StreamingResponseBody> tooLate() {
        return answerAfter(Duration.ofSeconds(8));
    }

    /**
     * The body works on when it is interrupted, as the rendering of a PDF does: Spring interrupts it when the
     * request is given up, and one that ended there could be answered 200, with what it had written.
     */
    private static ResponseEntity<StreamingResponseBody> answerAfter(Duration work) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(os -> {
            long end = System.nanoTime() + work.toNanos();
            while (System.nanoTime() < end) {
                LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
            }
            os.write("the document".getBytes(StandardCharsets.UTF_8));
        });
    }
}
