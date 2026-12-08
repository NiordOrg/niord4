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
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link PublicApiCorsConfig}: where the CORS filter of the public API is registered, and what it
 * answers a request from another origin.
 *
 * <p>Which paths reach the filter is the servlet container's mapping, which these tests read from the
 * registration; {@code PublicApiCorsITTest} sends real requests to the public API and to a path outside it.
 *
 * <p>Uses {@link ApplicationContextRunner}, as {@link LegacySwaggerRedirectWebConfigTest} does.
 */
public class PublicApiCorsConfigTest {

    /** The order Spring Boot registers {@code springSecurityFilterChain} at, written out as in its sibling tests */
    private static final int SPRING_SECURITY_FILTER_ORDER = -100;

    private static final String OTHER_SITE = "https://charts.example.org";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PublicApiCorsConfig.class);

    @Test
    public void registersTheFilterWithNoProfileActive() {
        runner.run(context -> assertTrue(context.containsBean("publicApiCorsFilter"),
                "a deployment started without a profile must still let other sites read the public API"));
    }

    @Test
    public void registersTheFilterUnderTheK8sProfile() {
        runner.withPropertyValues("spring.profiles.active=k8s")
                .run(context -> assertTrue(context.containsBean("publicApiCorsFilter"),
                        "the Helm chart runs the k8s profile, and the public API is read from other sites there"));
    }

    /**
     * The filter sees the public API and nothing else: the mapping is what keeps every other path without CORS
     * headers. It runs behind {@code RequestIdFilter}, so a preflight it answers has a request id, and ahead of the
     * Spring Security chain.
     */
    @Test
    public void coversThePublicApiAloneBetweenTheRequestIdFilterAndSpringSecurity() {
        int requestIdOrder = new CorrelationConfig().requestIdFilter().getOrder();
        runner.run(context -> {
            FilterRegistrationBean<?> reg = context.getBean("publicApiCorsFilter", FilterRegistrationBean.class);
            assertTrue(reg.getOrder() > requestIdOrder,
                    "the request id must be on the thread first, found order " + reg.getOrder());
            assertTrue(reg.getOrder() < SPRING_SECURITY_FILTER_ORDER,
                    "a preflight must be answered ahead of the security chain, found order " + reg.getOrder());
            assertInstanceOf(CorsFilter.class, reg.getFilter());
            assertEquals(Set.of("/rest/public/v1/*"), new LinkedHashSet<>(reg.getUrlPatterns()),
                    "the filter must be mapped to the public API and to nothing else");
        });
    }

    /**
     * No CORS bean is declared: Spring Security applies a {@code CorsConfigurationSource} bean to every path of its
     * filter chain, and a {@code CorsFilter} bean would be registered for every path by Spring Boot.
     */
    @Test
    public void declaresNoCorsBeanThatWouldReachOtherPaths() {
        runner.run(context -> {
            assertEquals(0, context.getBeanNamesForType(CorsConfigurationSource.class).length);
            assertEquals(0, context.getBeanNamesForType(CorsFilter.class).length);
        });
    }

    @Test
    public void aReadFromAnotherSiteIsAnsweredForAnyOrigin() throws Exception {
        for (String method : new String[] { "GET", "HEAD" }) {
            MockHttpServletRequest request = request(method);
            request.addHeader(HttpHeaders.ORIGIN, OTHER_SITE);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter().doFilter(request, response, chain);

            assertNotNull(chain.getRequest(), method + ": the request must go on to the API");
            assertEquals("*", response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN), method);
            assertNull(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS),
                    method + ": credentials are never allowed");
            assertTrue(response.getHeaders(HttpHeaders.VARY).contains(HttpHeaders.ORIGIN),
                    method + ": a cache must keep the answers with and without an origin apart");
        }
    }

    @Test
    public void aRequestWithoutAnOriginIsPassedOnUntouched() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request("GET"), response, chain);

        assertNotNull(chain.getRequest(), "the request must go on to the API");
        assertNull(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    /** A browser asks first when a call carries a header of its own; the filter answers and the API is not called */
    @Test
    public void aPreflightForAReadIsAnsweredWithoutReachingTheApi() throws Exception {
        MockHttpServletRequest request = request("OPTIONS");
        request.addHeader(HttpHeaders.ORIGIN, OTHER_SITE);
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type, x-requested-with");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, response, chain);

        assertNull(chain.getRequest(), "a preflight is answered by the filter");
        assertEquals(200, response.getStatus());
        assertEquals("*", response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        assertEquals("GET,HEAD", response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS));
        assertEquals("content-type, x-requested-with",
                response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS));
        assertEquals("3600", response.getHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE));
        assertNull(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }

    /** The API only reads, so a page on another site is not told it may write */
    @Test
    public void aPreflightForAWriteIsRefused() throws Exception {
        for (String method : new String[] { "POST", "PUT", "DELETE", "PATCH" }) {
            MockHttpServletRequest request = request("OPTIONS");
            request.addHeader(HttpHeaders.ORIGIN, OTHER_SITE);
            request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter().doFilter(request, response, chain);

            assertNull(chain.getRequest(), method + ": the API must not be called");
            assertEquals(403, response.getStatus(), method);
            assertNull(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN), method);
        }
    }

    @Test
    public void aWriteFromAnotherSiteIsRefused() throws Exception {
        MockHttpServletRequest request = request("POST");
        request.addHeader(HttpHeaders.ORIGIN, OTHER_SITE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, response, chain);

        assertNull(chain.getRequest(), "the API must not be called");
        assertEquals(403, response.getStatus());
        assertNull(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    private static CorsFilter filter() {
        return new PublicApiCorsConfig().publicApiCorsFilter().getFilter();
    }

    /** A request for the message list, as the system's own host receives it */
    private static MockHttpServletRequest request(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/rest/public/v1/messages");
        request.setScheme("https");
        request.setServerName("niord.example.org");
        request.setServerPort(443);
        return request;
    }
}
