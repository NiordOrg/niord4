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

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.filter.CorsFilter;

import java.time.Duration;
import java.util.List;

/**
 * Lets a script in a web page on any site read the public API: every answer below {@code /rest/public/v1} to a
 * request from another origin carries {@code Access-Control-Allow-Origin: *}, and a browser's preflight request
 * for such a call is answered here.
 *
 * <p>This is the only CORS configuration of the application. The public API needs no login and returns public
 * data only, the same to every caller, so nothing is given away by letting any origin read it. Every other path
 * is left as it was: no CORS header is sent there, so a browser keeps a page on another site from reading the
 * administration interface's answers. A country adds no CORS of its own ({@link CountryContractGuard} refuses it).
 *
 * <p>What is allowed is as narrow as the API: {@code GET} and {@code HEAD}, from any origin, with any request
 * header, and never with credentials ({@code Access-Control-Allow-Credentials} is not sent, so a browser sends
 * no cookie and no stored login with such a request).
 *
 * <p>The filter is Spring's {@link CorsFilter}, mapped by the servlet container to {@value #URL_PATTERN} alone, so
 * no request outside the public API reaches it. Its configuration is the same for every request it sees and is
 * given to it directly: no {@code CorsConfigurationSource} bean is declared, which Spring Security would otherwise
 * pick up for every path of its filter chain.
 *
 * <p>{@code HIGHEST_PRECEDENCE + 26} puts the filter behind {@code RequestIdFilter}, so a preflight answered here
 * has a request id, and ahead of the Spring Security filter chain (registered at {@code -100}), as a preflight
 * request carries no credentials and is answered without going further.
 *
 * <p>Not profile-gated: the public API is on every deployable.
 */
@Configuration
public class PublicApiCorsConfig {

    /** The servlet mapping of the public API: {@code /rest/public/v1} and every path below it */
    static final String URL_PATTERN = "/rest/public/v1/*";

    /** How long a browser may remember the answer to a preflight request */
    static final Duration PREFLIGHT_MAX_AGE = Duration.ofHours(1);

    @Bean
    public FilterRegistrationBean<CorsFilter> publicApiCorsFilter() {
        CorsConfiguration configuration = publicApiCors();
        FilterRegistrationBean<CorsFilter> reg = new FilterRegistrationBean<>(new CorsFilter(request -> configuration));
        reg.addUrlPatterns(URL_PATTERN);
        reg.setName("PublicApiCorsFilter");
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 26);
        return reg;
    }

    /** What a page on another site may do with the public API: read it, from anywhere, without credentials */
    static CorsConfiguration publicApiCors() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of(CorsConfiguration.ALL));
        configuration.setAllowedMethods(List.of("GET", "HEAD"));
        configuration.setAllowedHeaders(List.of(CorsConfiguration.ALL));
        configuration.setMaxAge(PREFLIGHT_MAX_AGE);
        return configuration;
    }
}
