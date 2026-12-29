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
package org.niord.core.conf;

import org.junit.jupiter.api.Test;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The actuator rule of {@link SecurityConfig} on a management port of its own ({@code management.server.port}):
 * {@code health} answers, and every other endpoint is refused, as on the application's port
 * ({@link ActuatorEndpointAuthorizationITTest}). The class comment of {@link SecurityConfig} and the country contract
 * say so.
 */
@TestPropertySource(properties = {
        "management.server.port=0",
        "management.endpoints.web.exposure.include=health,env"})
class ActuatorManagementPortITTest extends ITTest {

    @Autowired
    Environment environment;

    @Test
    void theRuleHoldsOnAManagementPortOfItsOwn() {
        Integer management = environment.getProperty("local.management.port", Integer.class);
        assertNotNull(management);
        assertNotEquals(port, management);

        given().port(management).when().get("/rest/actuator/health").then().statusCode(200);
        given().port(management).when().get("/rest/actuator/env").then().statusCode(401);
        given().port(management).when().get("/rest/actuator").then().statusCode(401);
    }
}
