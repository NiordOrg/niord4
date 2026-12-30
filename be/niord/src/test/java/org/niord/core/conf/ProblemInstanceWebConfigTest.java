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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.web.NiordWebException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Unit tests for {@link ProblemInstanceWebConfig}: a problem description names the path of the request in
 * {@code instance}, whichever way it was made. {@code ApiRestServiceITTest} pins the same on the public API of the
 * running application.
 *
 * <p>The controller and the advice below are inner classes, not static ones. Scans of {@code org.niord} take only
 * classes that stand on their own, and they read the test classes too: so the guards over every handler
 * ({@code RestControllerSecurityAnnotationTest}, also in a country build, and {@code EndpointTableCompletenessTest})
 * do not take the controller for one of the application, and no integration test's application registers either. The
 * context is handed the instances and uses them all the same.
 */
class ProblemInstanceWebConfigTest {

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(Mvc.class, ProblemInstanceWebConfig.class, RestExceptionStatusAdvice.class);
        context.addBeanFactoryPostProcessor(beans -> {
            beans.registerSingleton("springsProblems", new SpringsProblems());
            beans.registerSingleton("failing", new Failing());
        });
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void aThrownNiordWebExceptionNamesThePath() throws Exception {
        mvc.perform(get("/thrown?lang=en"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("refused"))
                .andExpect(jsonPath("$.instance").value("/thrown"));
    }

    @Test
    void theProblemOfNiordsOwnAdviceNamesThePath() throws Exception {
        mvc.perform(get("/advice"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.instance").value("/advice"));
    }

    @Test
    void aReturnedProblemNamesThePathAsItWasEncoded() throws Exception {
        mvc.perform(get(URI.create("/returned/a%20b")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.instance").value("/returned/a%20b"));
    }

    @Test
    void anInstanceTheApplicationSetIsKept() throws Exception {
        mvc.perform(get("/own"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.instance").value("urn:niord:own"));
    }

    @EnableWebMvc
    static class Mvc {
    }

    /** What {@code spring.mvc.problemdetails.enabled} registers in the application */
    @RestControllerAdvice
    class SpringsProblems extends ResponseEntityExceptionHandler {
    }

    @RestController
    class Failing {

        @GetMapping("/thrown")
        String thrown() {
            throw new NiordWebException("refused", 400);
        }

        @GetMapping("/advice")
        String advice() {
            throw new IllegalArgumentException("refused");
        }

        @GetMapping("/returned/{name}")
        ProblemDetail returned() {
            return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "refused");
        }

        @GetMapping("/own")
        ProblemDetail own() {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "refused");
            problem.setInstance(URI.create("urn:niord:own"));
            return problem;
        }
    }
}
