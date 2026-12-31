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

import io.restassured.response.Response;
import org.example.country.StreamingCountryController;
import org.junit.jupiter.api.Test;
import org.niord.test.ITTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code spring.mvc.async.request-timeout} decides how long a streamed answer may take, over the real servlet
 * container and in the whole application: a deployment's own value wins over niord-base's five minutes
 * ({@link StreamedAnswerTimeoutDefaultITTest}), here two seconds. The handlers of
 * {@link StreamingCountryController} answer as the PDF and the archive endpoints do, with a
 * {@code StreamingResponseBody}, and write nothing until they are done, as a PDF does.
 */
@Import(StreamingCountryController.class)
@TestPropertySource(properties = "spring.mvc.async.request-timeout=2s")
class StreamedAnswerTimeoutITTest extends ITTest {

    @Test
    void anAnswerWithinTheLimitArrivesWhole() {
        Response response = given().port(port).get(StreamingCountryController.IN_TIME);
        assertEquals(200, response.statusCode());
        assertEquals("the document", response.asString());
    }

    @Test
    void anAnswerNotBegunWithinTheLimitIsRefused() {
        assertEquals(503, given().port(port).get(StreamingCountryController.TOO_LATE).statusCode(),
                "the deployment's two seconds must end the request, not the default five minutes");
    }
}
