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

import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;

/**
 * Redirects the two addresses the earlier Niord served its API description at to where it is now: {@code /swagger}
 * to the OpenAPI document of the public API, and {@code /swagger/swagger-ui.html} to its Swagger UI page (both
 * served by {@link org.niord.web.api.ApiDocumentationRestService}).
 * <p>
 * Only a GET or HEAD for exactly one of the two paths is redirected, with {@code 302 Found} to a path on the same
 * host, so the redirect is right behind any proxy. Every other request passes on untouched.
 * <p>
 * A filter rather than a handler: on a deployable that serves the administration web app, a browser's request for
 * {@code /swagger} is a navigation that {@link WebAppFallbackFilter} forwards to the app's index page before any
 * handler sees it. This filter is registered ahead of it (see
 * {@link org.niord.core.conf.LegacySwaggerRedirectWebConfig}).
 */
public class LegacySwaggerRedirectFilter extends OncePerRequestFilter {

    /** The legacy paths, each with the path that answers in its place */
    static final Map<String, String> REDIRECTS = Map.of(
            "/swagger", "/rest/public/v1/openapi.json",
            "/swagger/swagger-ui.html", "/rest/public/v1/swagger-ui");

    /** {@inheritDoc} */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String target = redirectTarget(request);
        if (target != null) {
            response.setStatus(HttpServletResponse.SC_FOUND);
            response.setHeader(HttpHeaders.LOCATION, request.getContextPath() + target);
            return;
        }

        // Proceed with the request
        chain.doFilter(request, response);
    }

    /** Returns the path that answers in place of the requested one, or null if the request passes on */
    private static String redirectTarget(HttpServletRequest request) {
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            return null;
        }
        return REDIRECTS.get(StringUtils.removeStart(request.getRequestURI(), request.getContextPath()));
    }
}
