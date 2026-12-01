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
package org.niord.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Unit tests for {@link LegacySwaggerRedirectFilter}: the two addresses the earlier Niord served its API
 * description at redirect to the OpenAPI document and the Swagger UI page of the public API, and nothing else
 * does.
 *
 * <p>Mock servlet plumbing only, no container.
 */
public class LegacySwaggerRedirectFilterTest {

    /** What a browser sends when it navigates */
    private static final String BROWSER_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8";

    private final LegacySwaggerRedirectFilter filter = new LegacySwaggerRedirectFilter();

    /** Runs the filter and returns where it redirected to, asserting that the request went no further */
    private String redirected(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertNull(chain.getRequest(), "a redirected request must not reach the rest of the chain");
        assertEquals(302, response.getStatus());
        return response.getHeader("Location");
    }

    /** Runs the filter and asserts that the request passed on to the chain untouched */
    private void passedOn(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertNotNull(chain.getRequest(), request.getMethod() + " " + request.getRequestURI() + " must pass on");
        assertEquals(200, response.getStatus(), "the filter must leave the response alone");
        assertNull(response.getHeader("Location"));
    }

    @Test
    public void redirectsTheOldDocumentAddressToTheDocument() throws Exception {
        assertEquals("/rest/public/v1/openapi.json", redirected(new MockHttpServletRequest("GET", "/swagger")));
        assertEquals("/rest/public/v1/openapi.json", redirected(new MockHttpServletRequest("HEAD", "/swagger")));
    }

    @Test
    public void redirectsTheOldPageAddressToThePage() throws Exception {
        assertEquals("/rest/public/v1/swagger-ui",
                redirected(new MockHttpServletRequest("GET", "/swagger/swagger-ui.html")));
        assertEquals("/rest/public/v1/swagger-ui",
                redirected(new MockHttpServletRequest("HEAD", "/swagger/swagger-ui.html")));
    }

    /** A browser's navigation is redirected like any other request: the web app's fallback never sees it */
    @Test
    public void redirectsABrowserNavigation() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger");
        request.addHeader("Accept", BROWSER_ACCEPT);

        assertEquals("/rest/public/v1/openapi.json", redirected(request));
    }

    @Test
    public void keepsTheContextPath() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/niord/swagger/swagger-ui.html");
        request.setContextPath("/niord");

        assertEquals("/niord/rest/public/v1/swagger-ui", redirected(request));
    }

    @Test
    public void passesEveryOtherPathOn() throws Exception {
        for (String path : new String[] {"/", "/swaggerx", "/swagger/", "/swagger/x", "/swagger/swagger-ui.html/",
                "/swagger/swagger-ui", "/x/swagger", "/rest/swagger", "/rest/public/v1/openapi.json",
                "/rest/public/v1/swagger-ui", "/Swagger"}) {
            passedOn(new MockHttpServletRequest("GET", path));
        }
    }

    @Test
    public void passesEveryOtherMethodOn() throws Exception {
        for (String method : new String[] {"POST", "PUT", "DELETE", "OPTIONS", "PATCH"}) {
            passedOn(new MockHttpServletRequest(method, "/swagger"));
            passedOn(new MockHttpServletRequest(method, "/swagger/swagger-ui.html"));
        }
    }
}
