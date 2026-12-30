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

import org.junit.jupiter.api.Test;
import org.niord.test.ITTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartRequest;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The caller's sign-in and role are checked before an upload's body is taken in: the ticket is read from the address
 * alone ({@link TicketServletFilter}), and the parts are resolved when the handler asks for them
 * ({@code spring.servlet.multipart.resolve-lazily} in {@code niord-core-defaults.yml}).
 *
 * <p>Each test sends the head of a request, which announces the body, and holds the body back. An answer that comes
 * then was given without the body; a handler that takes the upload waits for it.
 */
class UploadBodyAfterRoleCheckITTest extends ITTest {

    private static final int ANSWER_TIMEOUT_MS = 20_000;
    private static final int STILL_WAITING_MS = 1_500;
    private static final String BOUNDARY = "it-upload-boundary";
    private static final long OVER_THE_LIMIT = 60L * 1024 * 1024;

    private static final byte[] BODY = ("--" + BOUNDARY + "\r\n"
            + "Content-Disposition: form-data; name=\"file\"; filename=\"it-upload.txt\"\r\n"
            + "Content-Type: text/plain\r\n\r\n"
            + "it-content\r\n"
            + "--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mapping;

    @Test
    void anUploadWithoutASignInIsRefusedBeforeItsBodyIsTakenIn() throws IOException {
        assertEveryUploadIsRefusedWithoutItsBody(401, null);
    }

    @Test
    void anUploadFromACallerWithoutTheRoleIsRefusedBeforeItsBodyIsTakenIn() throws IOException {
        assertEveryUploadIsRefusedWithoutItsBody(403, accessToken("user"));
    }

    /**
     * Each upload address answers the head alone. One that does not binds something Spring looks for in the body, as a
     * {@code @RequestParam} is: read it from the address in the handler, as
     * {@code PublicationIssueRestService.uploadFile} reads its version.
     */
    private void assertEveryUploadIsRefusedWithoutItsBody(int status, String token) throws IOException {
        List<String> failures = new ArrayList<>();
        for (String path : uploadAddresses()) {
            try (Socket socket = sendHead(path, token, BODY.length)) {
                int answered = readStatus(socket);
                if (answered != status) {
                    failures.add(path + " answered " + answered);
                }
            } catch (SocketTimeoutException e) {
                failures.add(path + " waited for the body");
            }
        }
        assertEquals(List.of(), failures, "every upload answers " + status + " to its head alone");
    }

    /** The address of every handler that takes a multipart body, its path variables filled in */
    private Set<String> uploadAddresses() {
        Set<String> addresses = new TreeSet<>();
        mapping.getHandlerMethods().forEach((info, handler) -> {
            boolean upload = info.getConsumesCondition().getConsumableMediaTypes()
                    .contains(MediaType.MULTIPART_FORM_DATA)
                    || Arrays.stream(handler.getMethod().getParameterTypes())
                    .anyMatch(MultipartRequest.class::isAssignableFrom);
            if (upload) {
                info.getPatternValues().forEach(p -> addresses.add(p.replaceAll("\\{[^}]*}", "it-upload")));
            }
        });
        assertTrue(addresses.containsAll(List.of("/rest/publication-issues/issue/it-upload/file/it-upload",
                "/rest/repo/upload-temp/it-upload", "/rest/areas/upload-areas")), "the uploads found: " + addresses);
        return addresses;
    }

    @Test
    void anUploadFromACallerWithTheRoleIsTakenIn() throws IOException {
        String path = uploadPath();
        try (Socket socket = sendHead(path, accessToken("editor"), BODY.length)) {
            // The handler asks for the parts, so the answer waits for the body: what the refusals above did not do.
            socket.setSoTimeout(STILL_WAITING_MS);
            assertThrows(SocketTimeoutException.class, () -> socket.getInputStream().read());

            socket.getOutputStream().write(BODY);
            socket.getOutputStream().flush();
            socket.setSoTimeout(ANSWER_TIMEOUT_MS);
            assertEquals(200, readStatus(socket));
        }

        String file = path.substring("/rest/repo/upload-temp/".length()) + "/it-upload.txt";
        assertEquals("it-content", given().auth().oauth2(accessToken("editor"))
                .get("/rest/repo/file/" + file).asString());
        given().auth().oauth2(accessToken("editor")).delete("/rest/repo/file/" + file).then().statusCode(200);
    }

    @Test
    void anUploadOverTheLimitIsStillAnsweredAsTooLarge() throws IOException {
        // A repository upload asks Spring for its files, an import reads the form's fields first.
        for (String path : new String[] {uploadPath(), "/rest/areas/upload-areas"}) {
            try (Socket socket = sendHead(path, accessToken(), OVER_THE_LIMIT)) {
                assertEquals(413, readStatus(socket), path);
            }
        }
    }

    /** The address of an upload into a new temporary folder, for editors */
    private static String uploadPath() {
        String folder = given().auth().oauth2(accessToken("editor")).get("/rest/repo/new-temp-dir")
                .then().statusCode(200).extract().path("path");
        return "/rest/repo/upload-temp/" + folder;
    }

    /** Sends the request line and the headers of a multipart upload, and none of its body */
    private Socket sendHead(String path, String token, long contentLength) throws IOException {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setSoTimeout(ANSWER_TIMEOUT_MS);
        String head = "POST " + path + " HTTP/1.1\r\n"
                + "Host: localhost:" + port + "\r\n"
                + "Connection: close\r\n"
                + (token == null ? "" : "Authorization: Bearer " + token + "\r\n")
                + "Content-Type: multipart/form-data; boundary=" + BOUNDARY + "\r\n"
                + "Content-Length: " + contentLength + "\r\n\r\n";
        socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return socket;
    }

    /** Reads the status of the answer's first line; a {@link SocketTimeoutException} when no answer comes */
    private static int readStatus(Socket socket) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = socket.getInputStream().read()) != -1 && b != '\n') {
            line.write(b);
        }
        String statusLine = line.toString(StandardCharsets.US_ASCII).trim();
        assertTrue(statusLine.startsWith("HTTP/1.1 "), "an HTTP answer, but got: " + statusLine);
        return Integer.parseInt(statusLine.split(" ")[1]);
    }
}
