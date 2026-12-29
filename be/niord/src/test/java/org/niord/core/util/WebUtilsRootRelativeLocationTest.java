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
package org.niord.core.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link WebUtils#rootRelativeLocation(String)}: the address of a redirect is the context path and
 * the path, names no host, and is refused when it is not a plain path from the application's root.
 */
class WebUtilsRootRelativeLocationTest {

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/rest/repo/thumb/a.txt");

    @BeforeEach
    void bindRequest() {
        request.setScheme("https");
        request.setServerName("other.example.org");
        request.setServerPort(8443);
        request.addHeader("X-Forwarded-Host", "other.example.org");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void unbindRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void theRedirectNamesNoHost() {
        assertEquals("/img/aton/aton.png", WebUtils.rootRelativeLocation("/img/aton/aton.png").toString());
    }

    @Test
    void theContextPathComesFirst() {
        request.setContextPath("/niord");

        assertEquals("/niord/img/aton/aton.png", WebUtils.rootRelativeLocation("/img/aton/aton.png").toString());
    }

    @Test
    void anEncodedPathIsKeptAsItIs() {
        String path = "/rest/repo/file/" + WebUtils.encodeURI("messages/a/50% kort æ;1?.png");

        assertEquals("/rest/repo/file/messages/a/50%25%20kort%20%C3%A6%3B1%3F.png",
                WebUtils.rootRelativeLocation(path).toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "img/a.png", "../img/a.png", "/../img/a.png", "/rest/../img/a.png", "/./img/a.png",
            "/img//a.png", "//other.example.org/a.png", "///a.png", "/\\a.png", "https://other.example.org/a.png"})
    void aPathThatIsNotAPlainPathFromTheRootIsRefused(String path) {
        assertThrows(IllegalArgumentException.class, () -> WebUtils.rootRelativeLocation(path));
    }

    @Test
    void aContextPathThatReadsAsAHostIsRefused() {
        request.setContextPath("//other.example.org");

        assertThrows(IllegalArgumentException.class, () -> WebUtils.rootRelativeLocation("/img/a.png"));
    }
}
