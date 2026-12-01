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
import org.niord.web.LegacySwaggerRedirectFilter;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link LegacySwaggerRedirectWebConfig} — the registration of {@link LegacySwaggerRedirectFilter}.
 *
 * <p>The registration depends on no profile and not on whether the administration web app is served: the old
 * addresses redirect on every deployable. The runners below activate no profile and the Helm chart's {@code k8s}
 * profile, and load this configuration alone, without {@code WebAppConfig}.
 *
 * <p>Uses {@link ApplicationContextRunner}, as {@link AdminAppRedirectWebConfigTest} does.
 */
public class LegacySwaggerRedirectWebConfigTest {

    /** The order Spring Boot registers {@code springSecurityFilterChain} at, written out as in its sibling tests */
    private static final int SPRING_SECURITY_FILTER_ORDER = -100;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LegacySwaggerRedirectWebConfig.class);

    @Test
    public void registersTheRedirectFilterWithNoProfileActive() {
        runner.run(context -> assertTrue(context.containsBean("legacySwaggerRedirectFilter"),
                "a deployment started without a profile must still redirect the old addresses"));
    }

    @Test
    public void registersTheRedirectFilterUnderTheK8sProfile() {
        runner.withPropertyValues("spring.profiles.active=k8s")
                .run(context -> assertTrue(context.containsBean("legacySwaggerRedirectFilter"),
                        "the Helm chart runs the k8s profile, and the old addresses must redirect there too"));
    }

    /**
     * The filter covers every request and picks the two paths out itself. It runs behind {@code RequestIdFilter},
     * so a redirected request carries an id, and ahead of the Spring Security chain, and with that ahead of the
     * web app's fallback (registered behind security, see {@link WebAppConfig}), which would otherwise answer a
     * browser's {@code /swagger} with the app's index page.
     */
    @Test
    public void coversEveryRequestBetweenTheRequestIdFilterAndSpringSecurity() {
        int requestIdOrder = new CorrelationConfig().requestIdFilter().getOrder();
        runner.run(context -> {
            FilterRegistrationBean<?> reg =
                    context.getBean("legacySwaggerRedirectFilter", FilterRegistrationBean.class);
            assertTrue(reg.getOrder() > requestIdOrder,
                    "the request id must be on the thread first, found order " + reg.getOrder());
            assertTrue(reg.getOrder() < SPRING_SECURITY_FILTER_ORDER,
                    "the filter must run ahead of the security chain and the web app's filters behind it,"
                            + " found order " + reg.getOrder());
            assertInstanceOf(LegacySwaggerRedirectFilter.class, reg.getFilter());
            assertEquals(Set.of("/*"), new LinkedHashSet<>(reg.getUrlPatterns()),
                    "the filter must see the two old addresses");
        });
    }
}
