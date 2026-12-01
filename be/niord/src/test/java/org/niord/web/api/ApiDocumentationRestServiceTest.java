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
package org.niord.web.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link ApiDocumentationRestService} over HTTP: the OpenAPI document of the public API, the Swagger UI page and
 * the files the page loads, each under its address and its content type, and nothing else.
 *
 * <p>The page must work on any host that passes {@code /rest/public/v1/} on to the backend, under a
 * Content-Security-Policy of {@code script-src 'self'}: every address in it is relative and resolves below
 * {@code /rest/public/v1/}, it holds no script of its own, and it loads only files the service serves.
 *
 * <p>The files of the Swagger UI distribution are unpacked by the build ({@code niord/pom.xml}), so this test
 * also fails when the build stops unpacking one the page needs.
 */
class ApiDocumentationRestServiceTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ApiDocumentationRestService()).build();

    @Test
    void theDocumentIsTheCheckedInFileAsJson() throws Exception {
        MvcResult result = mvc.perform(get("/rest/public/v1/openapi.json"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/json;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andReturn();

        byte[] file;
        try (var in = getClass().getResourceAsStream("/public-api/openapi.json")) {
            file = in.readAllBytes();
        }
        assertArrayEquals(file, result.getResponse().getContentAsByteArray(), "the document is served as it is");

        JsonNode document = JsonMapper.builderWithJackson2Defaults().build().readTree(file);
        assertEquals("3.0.3", document.path("openapi").asString());
        assertEquals("/rest/public/v1", document.path("servers").path(0).path("url").asString(),
                "the server URL has no host, so a call from the page goes to the host the page came from");
    }

    @Test
    void theDocumentAnswersWhateverTheClientAccepts() throws Exception {
        mvc.perform(get("/rest/public/v1/openapi.json").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk());
        mvc.perform(head("/rest/public/v1/openapi.json"))
                .andExpect(status().isOk());
    }

    @Test
    void thePageIsHtmlWithRelativeAddressesAndNoScriptOfItsOwn() throws Exception {
        String page = mvc.perform(get("/rest/public/v1/swagger-ui"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/html;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertTrue(page.contains("<div id=\"swagger-ui\">"), "the page holds the element Swagger UI draws in");

        // Every script comes from a file: an inline one would be refused under script-src 'self'
        Matcher script = Pattern.compile("<script\\b([^>]*)>(.*?)</script>", Pattern.DOTALL).matcher(page);
        int scripts = 0;
        while (script.find()) {
            scripts++;
            assertTrue(script.group(1).contains("src="), "a script of the page has no src: " + script.group());
            assertEquals("", script.group(2).strip(), "a script of the page has a body: " + script.group());
        }
        assertEquals(2, scripts, "the page loads the Swagger UI bundle and the initializer");
        assertFalse(Pattern.compile("\\son[a-z]+\\s*=").matcher(page).find(), "the page has no inline event handler");

        // Seen from /rest/public/v1/swagger-ui, "swagger-ui/<file>" is /rest/public/v1/swagger-ui/<file>
        Set<String> loaded = new TreeSet<>();
        Matcher address = Pattern.compile("(?:src|href)=\"([^\"]*)\"").matcher(page);
        while (address.find()) {
            assertTrue(address.group(1).startsWith("swagger-ui/"),
                    "an address of the page must be relative to /rest/public/v1/: " + address.group(1));
            loaded.add(address.group(1).substring("swagger-ui/".length()));
        }
        assertEquals(new TreeSet<>(ApiDocumentationRestService.SWAGGER_UI_FILES.keySet()), loaded,
                "the page loads exactly the files the service serves");
    }

    @Test
    void everyFileOfThePageIsServedUnderItsOwnType() throws Exception {
        for (var file : ApiDocumentationRestService.SWAGGER_UI_FILES.entrySet()) {
            String name = file.getKey();
            MvcResult result = mvc.perform(get("/rest/public/v1/swagger-ui/{file}", name))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", file.getValue().toString()))
                    .andExpect(header().string("Content-Disposition", "inline; filename=\"" + name + "\""))
                    .andReturn();
            assertTrue(result.getResponse().getContentAsByteArray().length > 100, name + " must have content");
        }
        assertEquals("text/css;charset=UTF-8",
                ApiDocumentationRestService.SWAGGER_UI_FILES.get("swagger-ui.css").toString());
        assertEquals("text/javascript;charset=UTF-8",
                ApiDocumentationRestService.SWAGGER_UI_FILES.get("swagger-ui-bundle.js").toString());
        assertEquals("image/png", ApiDocumentationRestService.SWAGGER_UI_FILES.get("favicon-32x32.png").toString());
    }

    @Test
    void theInitializerIsOursAndShowsTheDocumentOfTheSameHost() throws Exception {
        String initializer = mvc.perform(get("/rest/public/v1/swagger-ui/swagger-initializer.js"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertTrue(initializer.contains("url: \"openapi.json\""),
                "the document's address is relative to the page, /rest/public/v1/swagger-ui");
        assertTrue(initializer.contains("validatorUrl: null"), "no validator on another host is called");
        assertFalse(initializer.contains("://"), "the initializer names no host: " + initializer);
    }

    @Test
    void aDistributionFileMayBeKeptForAnHour() throws Exception {
        mvc.perform(get("/rest/public/v1/swagger-ui/swagger-ui-bundle.js"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600"));
    }

    @Test
    void anyOtherFileNameIsRefused() throws Exception {
        for (String name : new String[] {
                "index.html", "oauth2-redirect.html", "swagger-ui.js", "swagger-ui.css.map", "openapi.json",
                "swagger-ui.html", "SWAGGER-UI.CSS", "swagger-ui.css.", " swagger-ui.css"}) {
            MvcResult result = mvc.perform(get("/rest/public/v1/swagger-ui/{file}", name)).andReturn();
            assertEquals(404, result.getResponse().getStatus(), name + " must be refused");
            assertEquals(0, result.getResponse().getContentAsByteArray().length, name + " must serve no file");
        }
        // A name that reaches for another folder is no file name of the list either, however it is spelled
        for (String path : new String[] {"../openapi.json", "..%2Fopenapi.json", "%2e%2e/swagger-ui.html", "x/index.css"}) {
            MvcResult result = mvc.perform(get(java.net.URI.create("/rest/public/v1/swagger-ui/" + path))).andReturn();
            int status = result.getResponse().getStatus();
            assertTrue(status == 404 || status == 400, path + " must be refused, was " + status);
            assertEquals(0, result.getResponse().getContentAsByteArray().length, path + " must serve no file");
        }
    }
}
