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

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

/**
 * The CORS headers of the running application ({@link PublicApiCorsConfig}): a page on another site may read the
 * public API, and nothing else.
 *
 * <p>The requests go through the servlet container, so they show what the filter's mapping lets through, which
 * {@code PublicApiCorsConfigTest} can only read from the registration.
 */
class PublicApiCorsITTest extends ITTest {

    private static final String OTHER_SITE = "https://charts.example.org";

    private static final String ALLOW_ORIGIN = "Access-Control-Allow-Origin";
    private static final String ALLOW_CREDENTIALS = "Access-Control-Allow-Credentials";
    private static final String ALLOW_METHODS = "Access-Control-Allow-Methods";

    @Test
    void theMessageListIsReadableFromAnotherSite() {
        given().header("Origin", OTHER_SITE)
                .when().get("/rest/public/v1/messages")
                .then().statusCode(200)
                .header(ALLOW_ORIGIN, is("*"))
                .header(ALLOW_CREDENTIALS, nullValue());
    }

    @Test
    void theOpenApiDocumentIsReadableFromAnotherSite() {
        given().header("Origin", OTHER_SITE)
                .when().get("/rest/public/v1/openapi.json")
                .then().statusCode(200)
                .header(ALLOW_ORIGIN, is("*"));
    }

    /** A script can only tell a missing message from a failed request when it may read the error answer too */
    @Test
    void anErrorAnswerIsReadableFromAnotherSite() {
        given().header("Origin", OTHER_SITE)
                .when().get("/rest/public/v1/message/no-such-message")
                .then().statusCode(404)
                .header(ALLOW_ORIGIN, is("*"));
    }

    @Test
    void aPreflightForTheMessageListIsAnswered() {
        given().header("Origin", OTHER_SITE)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "content-type")
                .when().options("/rest/public/v1/messages")
                .then().statusCode(200)
                .header(ALLOW_ORIGIN, is("*"))
                .header(ALLOW_METHODS, containsString("GET"))
                .header(ALLOW_CREDENTIALS, nullValue());
    }

    @Test
    void aRequestWithoutAnOriginGetsNoCorsHeader() {
        given()
                .when().get("/rest/public/v1/messages")
                .then().statusCode(200)
                .header(ALLOW_ORIGIN, nullValue());
    }

    /**
     * {@code /rest/settings/web} is anonymous too, and is not part of the public API: an answer from outside
     * {@code /rest/public/v1} carries no CORS header, so a browser does not hand it to a page on another site.
     */
    @Test
    void aPathOutsideThePublicApiGetsNoCorsHeader() {
        given().header("Origin", OTHER_SITE)
                .when().get("/rest/settings/web")
                .then().statusCode(200)
                .header(ALLOW_ORIGIN, nullValue());
    }

    @Test
    void aPreflightOutsideThePublicApiIsNotAllowed() {
        given().header("Origin", OTHER_SITE)
                .header("Access-Control-Request-Method", "GET")
                .when().options("/rest/settings/web")
                .then().header(ALLOW_ORIGIN, nullValue())
                .header(ALLOW_METHODS, nullValue());
    }
}
