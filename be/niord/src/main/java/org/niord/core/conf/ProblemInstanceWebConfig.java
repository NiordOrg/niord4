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

import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpRequest;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.ErrorResponse;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.net.URI;
import java.util.List;

/**
 * Fills in the field {@code instance} of every problem description (RFC 9457) with the path of the request, as Spring
 * did itself until Spring Framework 7.1. The field is part of what the public API promises: the OpenAPI document and
 * the public API guide both show it. An {@code instance} the application has set is left as it is.
 */
@Configuration
public class ProblemInstanceWebConfig implements WebMvcConfigurer {

    /** {@inheritDoc} */
    @Override
    public void addErrorResponseInterceptors(List<ErrorResponse.Interceptor> interceptors) {
        interceptors.add(new RequestPathInstance());
    }

    /** Sets the path of the request as the instance of a problem description that has none */
    static class RequestPathInstance implements ErrorResponse.Interceptor {

        /** Does nothing: the path is known only to the variant with the request, which is the one Spring calls */
        @Override
        public void handleError(ProblemDetail detail, ErrorResponse errorResponse) {
        }

        /** {@inheritDoc} */
        @Override
        public void handleError(ProblemDetail detail, ErrorResponse errorResponse, HttpRequest request) {
            if (detail.getInstance() == null && request instanceof ServletServerHttpRequest servletRequest) {
                detail.setInstance(URI.create(servletRequest.getServletRequest().getRequestURI()));
            }
        }
    }
}
