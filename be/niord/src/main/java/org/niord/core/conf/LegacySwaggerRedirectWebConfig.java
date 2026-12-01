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

import org.niord.web.LegacySwaggerRedirectFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Registers {@link LegacySwaggerRedirectFilter}, which redirects a GET or HEAD for {@code /swagger} and
 * {@code /swagger/swagger-ui.html} to the OpenAPI document and the Swagger UI page of the public API.
 *
 * <p>Not profile-gated and not part of {@link WebAppConfig}, which exists only where the administration web app
 * is served: the two addresses redirect on every deployable, with or without the app.
 *
 * <p>{@code HIGHEST_PRECEDENCE + 25} puts the filter just behind {@code AdminAppRedirectFilter}
 * ({@code HIGHEST_PRECEDENCE + 20}, see {@link AdminAppRedirectWebConfig}) and so behind {@code RequestIdFilter},
 * and ahead of the Spring Security filter chain (registered at {@code -100}) and of the web app's filters
 * behind it, whose fallback would otherwise answer a browser's {@code /swagger} with the app's index page.
 *
 * <p>Registered directly, without {@link LazyFilter}: the filter injects nothing.
 */
@Configuration
public class LegacySwaggerRedirectWebConfig {

    @Bean
    public FilterRegistrationBean<LegacySwaggerRedirectFilter> legacySwaggerRedirectFilter() {
        FilterRegistrationBean<LegacySwaggerRedirectFilter> reg =
                new FilterRegistrationBean<>(new LegacySwaggerRedirectFilter());
        reg.addUrlPatterns("/*");
        reg.setName(LegacySwaggerRedirectFilter.class.getSimpleName());
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 25);
        return reg;
    }
}
