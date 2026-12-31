/*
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
package org.niord.core.conf;

import org.junit.jupiter.api.Test;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A streamed answer (a signed-in caller's PDF, the message archive) may take five minutes: the value comes from
 * niord-base's core defaults ({@code spring.mvc.async.request-timeout}), so a deployable that sets nothing has it.
 * Without it Tomcat's own 30 seconds applied, and a long print was answered 503 while it was still being made.
 * What the limit does to an answer is {@link StreamedAnswerTimeoutITTest}'s.
 */
class StreamedAnswerTimeoutDefaultITTest extends ITTest {

    @Autowired
    @Qualifier("requestMappingHandlerAdapter")
    RequestMappingHandlerAdapter handlerAdapter;

    /** Read from the adapter that starts the asynchronous request, which has no getter for it */
    @Test
    void aStreamedAnswerMayTakeFiveMinutes() {
        assertEquals(Duration.ofMinutes(5).toMillis(),
                ReflectionTestUtils.getField(handlerAdapter, "asyncRequestTimeout"),
                "the core defaults must give a streamed answer five minutes");
    }
}
