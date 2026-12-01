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

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.niord.core.web.NiordWebException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.annotation.security.PermitAll;

/**
 * The description of the public REST API ({@link ApiRestService}): its OpenAPI document and a Swagger UI page
 * that shows it.
 * <p>
 * The document is a file of this library, {@code public-api/openapi.json}, written by hand and served as it is;
 * nothing generates it while the application runs. {@code OpenApiDocumentTest} holds it to the handlers,
 * parameters and model classes of the public API.
 * <p>
 * Everything is served below {@code /rest/public/v1}, the one path the public site's host passes on to the
 * backend, so the document and the page are on every host the API is on. The page and its initializer are files
 * of this library; the rest of the page's files are those of the Swagger UI distribution, which the build unpacks
 * into {@code public-api/swagger-ui/} (see {@code niord/pom.xml}). A file is served only when its name is on
 * {@link #SWAGGER_UI_FILES}: the name in the request selects an entry, and never becomes part of a path.
 * <p>
 * Not part of {@link ApiRestService}, which opens a transaction for every request: nothing here reads the database.
 */
@RestController
@RequestMapping("/rest/public/v1")
@PermitAll
public class ApiDocumentationRestService {

    /** The class path folder of the document, the page and the page's files */
    static final String FOLDER = "/public-api/";

    private static final MediaType JSON_UTF8 = MediaType.parseMediaType("application/json;charset=UTF-8");
    private static final MediaType HTML_UTF8 = MediaType.parseMediaType("text/html;charset=UTF-8");
    private static final MediaType CSS_UTF8 = MediaType.parseMediaType("text/css;charset=UTF-8");
    private static final MediaType JAVASCRIPT_UTF8 = MediaType.parseMediaType("text/javascript;charset=UTF-8");

    /**
     * The files the Swagger UI page loads, each with the content type it is served with. The responses carry
     * {@code X-Content-Type-Options: nosniff}, so a browser takes a style sheet or a script only under its own type.
     */
    static final Map<String, MediaType> SWAGGER_UI_FILES;
    static {
        Map<String, MediaType> files = new LinkedHashMap<>();
        files.put("swagger-ui.css", CSS_UTF8);
        files.put("index.css", CSS_UTF8);
        files.put("swagger-ui-bundle.js", JAVASCRIPT_UTF8);
        files.put("swagger-initializer.js", JAVASCRIPT_UTF8);
        files.put("favicon-32x32.png", MediaType.IMAGE_PNG);
        files.put("favicon-16x16.png", MediaType.IMAGE_PNG);
        SWAGGER_UI_FILES = Map.copyOf(files);
    }

    /** The one file of {@link #SWAGGER_UI_FILES} that is this library's own and changes with it */
    private static final String INITIALIZER = "swagger-initializer.js";

    ApiDocumentationRestService() {
    }

    /**
     * Returns the OpenAPI document of the public API
     * @return the OpenAPI document of the public API
     */
    @GetMapping("/openapi.json")
    public ResponseEntity<byte[]> openApiDocument() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .contentType(JSON_UTF8)
                .body(read("openapi.json"));
    }

    /**
     * Returns the Swagger UI page, which shows the OpenAPI document of the public API
     * @return the Swagger UI page
     */
    @GetMapping("/swagger-ui")
    public ResponseEntity<byte[]> swaggerUiPage() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .contentType(HTML_UTF8)
                .body(read("swagger-ui.html"));
    }

    /**
     * Returns one of the files the Swagger UI page loads
     * @param file the name of the file
     * @return the file
     */
    @GetMapping("/swagger-ui/{file}")
    public ResponseEntity<byte[]> swaggerUiFile(@PathVariable("file") String file) {

        // The entry's own name is used from here on, never the request's
        String name = SWAGGER_UI_FILES.keySet().stream()
                .filter(known -> known.equals(file))
                .findFirst()
                .orElseThrow(() -> new NiordWebException("No such Swagger UI file", 404));

        // The answer names the file, as the schema files of ApiRestService do: without a Content-Disposition of its
        // own, Spring's guard against reflected file downloads adds one that names a script or style sheet "f.txt".
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.inline().filename(name).build());
        return ResponseEntity.ok()
                .headers(headers)
                // The distribution's files change only with a new version of the library
                .cacheControl(INITIALIZER.equals(name) ? CacheControl.noCache() : CacheControl.maxAge(1, TimeUnit.HOURS))
                .contentType(SWAGGER_UI_FILES.get(name))
                .body(read("swagger-ui/" + name));
    }

    /** Reads a file of {@link #FOLDER}; the name is always one this class wrote, never one a request gave */
    private static byte[] read(String name) {
        try (InputStream in = ApiDocumentationRestService.class.getResourceAsStream(FOLDER + name)) {
            if (in == null) {
                throw new NiordWebException("The file " + name + " is missing from this build", 404);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new NiordWebException("The file " + name + " could not be read", e);
        }
    }
}
