/*
 * Copyright 2024 Danish Maritime Authority.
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
package org.niord.web.wms;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.niord.core.settings.SettingsService;
import org.niord.core.user.CurrentUserContext;
import org.niord.core.user.Roles;
import org.niord.test.http.HttpStub;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the {@link WmsProxyServlet} {@code wmsProtected} security gate (WEB4).
 *
 * <p>The gate reads the {@code wmsProtected} field on every request, and a save on the Settings page refreshes the
 * field at once; the tests set the field ({@link #protect}). The setting has a {@code "true"} default. If it ever resolves to
 * {@code null} (explicit null override / misconfiguration), the auto-unbox in the original
 * {@code if (wmsProtected && ...)} would throw a {@code NullPointerException} — HTTP 500 — and, worse, a
 * security gate would fail by <em>crashing</em> rather than defaulting to the safe (protected) value. The
 * hardened guard treats {@code null} as protected while leaving the shipped {@code true}/{@code false} behaviour
 * unchanged; only {@code false}, as a boolean or as a text in any case, opens the tiles. These tests pin the cases at
 * the top of {@code doGet}, using Mockito servlet doubles (no container), and that a request reads no setting through
 * {@link SettingsService}.
 *
 * <p>They also pin the query sent to the WMS provider ({@link WmsProxyServlet#buildUpstreamQuery}): only
 * the tile parameters are forwarded, every value is encoded, and the token and configured layers cannot be
 * replaced or cut off. And, with a logback {@link ListAppender} on the servlet's logger and an
 * {@link HttpStub} as a failing provider, that the WMS token never reaches a log line.
 *
 * <p>The last group pins the tile cache from the servlet's side, with a {@link WmsTileCache} on a temporary folder
 * and an {@link HttpStub} as the provider: a user's tile is fetched once and then answered from the cache; an
 * anonymous caller never gets a cached tile, whether the proxy is protected or not; and with the cache off, or for
 * a request that is no tile, the servlet answers as it did before the cache existed: a tile kept a day and the blank
 * image, for no provider, a failed fetch or an answer that is no image, kept five minutes in every cache header. And
 * a request keeps the provider, token and layers it read at its start, though a save sets the fields while it runs.
 */
class WmsProxyServletTest {

    private HttpServletRequest anonymousRequest() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getUserPrincipal()).thenReturn(null);
        return req;
    }

    private HttpServletResponse responseWithWriter() throws Exception {
        return new Answer().response;
    }

    @Test
    void nullProtectedFlagFailsSafeAndForbidsAnonymous() throws Exception {
        WmsProxyServlet servlet = new WmsProxyServlet();
        protect(servlet, null); // misconfiguration / explicit null override

        HttpServletRequest req = anonymousRequest();
        HttpServletResponse resp = responseWithWriter();

        // Before the fix this NPE'd on the auto-unbox (HTTP 500); now null means PROTECTED.
        assertDoesNotThrow(() -> servlet.doGet(req, resp),
                "a null wmsProtected flag must not NPE the auto-unbox");
        verify(resp).setStatus(HttpServletResponse.SC_FORBIDDEN);
        // The gate returns before proxying, so the request is never inspected for WMS parameters.
        verify(req, never()).getParameterMap();
    }

    @Test
    void trueProtectedFlagForbidsAnonymous() throws Exception {
        WmsProxyServlet servlet = new WmsProxyServlet();
        protect(servlet, Boolean.TRUE); // the shipped default

        HttpServletRequest req = anonymousRequest();
        HttpServletResponse resp = responseWithWriter();

        servlet.doGet(req, resp);
        verify(resp).setStatus(HttpServletResponse.SC_FORBIDDEN);
    }

    @Test
    void falseProtectedFlagDoesNotForbidAnonymous() throws Exception {
        WmsProxyServlet servlet = new WmsProxyServlet();
        protect(servlet, Boolean.FALSE); // gate explicitly disabled

        HttpServletRequest req = anonymousRequest();
        Answer answer = new Answer();

        // The gate does not fire; with a blank wmsProvider the servlet answers the blank image and
        // never issues the 403 the protected branch would.
        servlet.doGet(req, answer.response);
        verify(answer.response, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        assertTheBlankImage(answer);
        // A blank means no tile just now: a browser keeps it five minutes, not the day a tile gets
        assertKeptFiveMinutes(answer.response);
    }

    @Test
    void aFailedFetchWithoutTheCacheIsAnsweredWithTheBlankImage() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondStatus(500);
            WmsProxyServlet servlet = new WmsProxyServlet();
            protect(servlet, Boolean.FALSE);
            servlet.wmsProvider = provider.baseUrl() + "/wms";
            HttpServletRequest req = anonymousRequest(params("BBOX", "1,2,3,4", "WIDTH", "256", "HEIGHT", "256"));

            Answer answer = new Answer();
            servlet.doGet(req, answer.response);

            assertEquals(1, provider.requestCount(), "the provider was asked");
            assertTheBlankImage(answer);
            assertKeptFiveMinutes(answer.response);
        }
    }

    @Test
    void anAnswerThatIsNoImageWithoutTheCacheIsAnsweredWithTheBlankImageKeptFiveMinutes() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("text/xml",
                    "<ServiceExceptionReport/>".getBytes(StandardCharsets.UTF_8));
            WmsProxyServlet servlet = new WmsProxyServlet();
            protect(servlet, Boolean.FALSE);
            servlet.wmsProvider = provider.baseUrl() + "/wms";
            HttpServletRequest req = anonymousRequest(params("BBOX", "1,2,3,4", "WIDTH", "256", "HEIGHT", "256"));

            Answer answer = new Answer();
            servlet.doGet(req, answer.response);

            assertEquals(1, provider.requestCount(), "the provider was asked");
            assertTheBlankImage(answer);
            assertKeptFiveMinutes(answer.response);
        }
    }

    @Test
    void aTileWithoutTheCacheIsKeptADay() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = new WmsProxyServlet();
            protect(servlet, Boolean.FALSE);
            servlet.wmsProvider = provider.baseUrl() + "/wms";
            HttpServletRequest req = anonymousRequest(params("BBOX", "1,2,3,4", "WIDTH", "256", "HEIGHT", "256"));

            Answer answer = new Answer();
            servlet.doGet(req, answer.response);

            assertEquals(256, ImageIO.read(new ByteArrayInputStream(answer.body.toByteArray())).getWidth());
            assertKeptADay(answer.response);
        }
    }

    /**
     * The blank image of the path without the tile cache: one {@code Cache-Control} of five minutes, and an
     * {@code Expires} five minutes after its {@code Last-Modified}, so no header says a day.
     */
    private static void assertKeptFiveMinutes(HttpServletResponse response) {
        verify(response).setHeader("Cache-Control", "max-age=" + WmsProxyServlet.RETRY_TIMEOUT);
        verify(response, never()).addHeader(eq("Cache-Control"), anyString());
        assertExpiresAfter(response, 300);
    }

    /** A tile of the path without the tile cache: one {@code Cache-Control} of a day, and {@code Expires} to match */
    private static void assertKeptADay(HttpServletResponse response) {
        verify(response).addHeader("Cache-Control", "max-age=86400");
        verify(response, never()).setHeader(eq("Cache-Control"), anyString());
        assertExpiresAfter(response, 86400);
    }

    /** {@code Last-Modified} and {@code Expires} are each set once, the given number of seconds apart */
    private static void assertExpiresAfter(HttpServletResponse response, int seconds) {
        ArgumentCaptor<Long> lastModified = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> expires = ArgumentCaptor.forClass(Long.class);
        verify(response).setDateHeader(eq("Last-Modified"), lastModified.capture());
        verify(response).setDateHeader(eq("Expires"), expires.capture());
        assertEquals(seconds * 1000L, expires.getValue() - lastModified.getValue());
    }

    /** The bytes of the blank picture, as the application serves it at /img/blank.png */
    private static byte[] blankPicture() throws IOException {
        try (var in = WmsProxyServletTest.class.getClassLoader()
                .getResourceAsStream("META-INF/resources/img/blank.png")) {
            assertTrue(in != null, "the blank picture is on the class path");
            return in.readAllBytes();
        }
    }

    /**
     * The answer is "no tile" given directly: status 200, a PNG and the blank picture's bytes, and no redirect, so
     * no Location header that could name another origin behind a proxy.
     */
    private static void assertTheBlankImage(Answer answer) throws IOException {
        verify(answer.response, never()).sendRedirect(anyString());
        verify(answer.response, never()).setHeader(eq("Location"), anyString());
        verify(answer.response, never()).addHeader(eq("Location"), anyString());
        verify(answer.response).setStatus(HttpServletResponse.SC_OK);
        verify(answer.response).setContentType("image/png");
        assertArrayEquals(blankPicture(), answer.body.toByteArray(), "the body is the blank picture");
    }

    /** Gives the servlet's {@code wmsProtected} field the given value, as the injection or a refresh does */
    private static void protect(WmsProxyServlet servlet, Boolean value) {
        servlet.wmsProtected = value;
    }

    /**
     * The gate reads the field on every request, so the refresh after a save applies to the next request; and a
     * request reads no setting through the settings service, which would open a transaction for every tile
     */
    @Test
    void theFieldIsReadOnEveryRequestAndNoSettingIsReadThroughTheService() throws Exception {
        WmsProxyServlet servlet = new WmsProxyServlet();

        protect(servlet, Boolean.TRUE);
        HttpServletResponse protectedAnswer = responseWithWriter();
        servlet.doGet(anonymousRequest(), protectedAnswer);
        protect(servlet, Boolean.FALSE);
        HttpServletResponse openAnswer = responseWithWriter();
        servlet.doGet(anonymousRequest(), openAnswer);
        protect(servlet, Boolean.TRUE);
        HttpServletResponse protectedAgain = responseWithWriter();
        servlet.doGet(anonymousRequest(), protectedAgain);

        verify(protectedAnswer).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(openAnswer, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(protectedAgain).setStatus(HttpServletResponse.SC_FORBIDDEN);
        assertTrue(java.util.Arrays.stream(WmsProxyServlet.class.getDeclaredFields())
                        .noneMatch(f -> SettingsService.class.isAssignableFrom(f.getType())),
                "the servlet has no settings service to read a setting through");
    }

    @Test
    void onlyFalseOpensTheTiles() {
        assertFalse(WmsProxyServlet.isProtected(Boolean.FALSE));
        for (String off : new String[] { "false", "FALSE", "False", " false " }) {
            assertFalse(WmsProxyServlet.isProtected(off), "'" + off + "'");
        }
        // A row stored as the text "true" (SETTINGS-8), a missing value and anything unclear protect
        for (Object on : new Object[] { Boolean.TRUE, "true", "TRUE", null, "", "no", "off", "0", 0 }) {
            assertTrue(WmsProxyServlet.isProtected(on), "'" + on + "'");
        }
    }

    // ------------------------------------------------------------------ the upstream query

    /** Request parameters in the order given, as the servlet container hands them over */
    private static Map<String, String[]> params(String... keyValues) {
        Map<String, String[]> params = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            params.put(keyValues[i], new String[] { keyValues[i + 1] });
        }
        return params;
    }

    /** The upstream query as the provider decodes it: name -> values, in order */
    private static Map<String, List<String>> decoded(String query) {
        Map<String, List<String>> decoded = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            String[] nameValue = pair.split("=", 2);
            decoded.computeIfAbsent(URLDecoder.decode(nameValue[0], StandardCharsets.UTF_8), k -> new ArrayList<>())
                    .add(nameValue.length > 1 ? URLDecoder.decode(nameValue[1], StandardCharsets.UTF_8) : "");
        }
        return decoded;
    }

    @Test
    void theTileParametersAreForwardedEncodedUnderTheirUpperCaseNames() {
        String query = WmsProxyServlet.buildUpstreamQuery(params(
                "service", "WMS", "VERSION", "1.3.0", "REQUEST", "GetMap", "FORMAT", "image/png",
                "TRANSPARENT", "TRUE", "STYLES", "", "WIDTH", "256", "HEIGHT", "256",
                "CRS", "EPSG:3857", "BBOX", "1,2,3,4", "LAYERS", "cells,roads"), null, null);

        // The list separators and punctuation of the WMS values go out as a map sends them
        assertEquals("SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&FORMAT=image/png&TRANSPARENT=TRUE&STYLES="
                + "&WIDTH=256&HEIGHT=256&CRS=EPSG:3857&BBOX=1,2,3,4&LAYERS=cells,roads", query);
    }

    @Test
    void whatStructuresAQueryIsEncodedInAValue() {
        assertEquals("a%26b%3Dc%23d%2Be%25f+g%3Fh", WmsProxyServlet.encodeValue("a&b=c#d+e%f g?h"));
        // A literal escape in a value is encoded, not taken for one of the kept characters
        assertEquals("%252C%253A%252F", WmsProxyServlet.encodeValue("%2C%3A%2F"));
        assertEquals("1,2:3/4", WmsProxyServlet.encodeValue("1,2:3/4"));
    }

    @Test
    void anEncodedSeparatorStaysInsideItsValue() {
        // Decoded by the container, these values would add a LAYERS parameter and cut the token off
        String query = WmsProxyServlet.buildUpstreamQuery(params(
                "BBOX", "1,2,3,4&LAYERS=hidden", "FORMAT", "image/png#", "WIDTH", "256=1"), "tok", "layerA");

        Map<String, List<String>> upstream = decoded(query);
        assertEquals(List.of("1,2,3,4&LAYERS=hidden"), upstream.get("BBOX"));
        assertEquals(List.of("image/png#"), upstream.get("FORMAT"));
        assertEquals(List.of("256=1"), upstream.get("WIDTH"));
        assertEquals(List.of("layerA"), upstream.get("LAYERS"), "one LAYERS, the configured one");
        assertEquals(List.of("tok"), upstream.get("TOKEN"), "the token is not cut off");
        assertFalse(query.contains("#"));
    }

    @Test
    void anythingElseAndACallersTokenAreDropped() {
        String query = WmsProxyServlet.buildUpstreamQuery(params(
                "BBOX", "1,2,3,4", "TOKEN", "caller-token", "token", "caller-token", "SLD", "http://example.com/x.sld",
                "EXCEPTIONS", "INIMAGE", "x", "1"), "tok", null);

        Map<String, List<String>> upstream = decoded(query);
        assertEquals(List.of("BBOX", "TOKEN"), new ArrayList<>(upstream.keySet()));
        assertEquals(List.of("tok"), upstream.get("TOKEN"));
    }

    @Test
    void theConfiguredLayersReplaceTheCallers() {
        Map<String, List<String>> upstream = decoded(WmsProxyServlet.buildUpstreamQuery(
                params("layers", "internal", "LAYERS", "other", "BBOX", "1,2,3,4"), null, "layerA"));

        assertEquals(List.of("layerA"), upstream.get("LAYERS"));
        assertFalse(upstream.containsKey("TOKEN"), "no token configured, none sent");
    }

    @Test
    void withoutConfiguredLayersTheCallersAreForwarded() {
        Map<String, List<String>> upstream = decoded(WmsProxyServlet.buildUpstreamQuery(
                params("layers", "cells", "BBOX", "1,2,3,4"), "tok", ""));

        assertEquals(List.of("cells"), upstream.get("LAYERS"));
    }

    // ------------------------------------------------------------------ the token stays out of the logs

    private static ListAppender<ILoggingEvent> attachLogAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(WmsProxyServlet.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.TRACE);
        return appender;
    }

    private static void detachLogAppender(ListAppender<ILoggingEvent> appender) {
        Logger logger = (Logger) LoggerFactory.getLogger(WmsProxyServlet.class);
        logger.detachAppender(appender);
        logger.setLevel(null);
    }

    private static void assertNoEventCarries(ListAppender<ILoggingEvent> appender, String secret) {
        for (ILoggingEvent event : appender.list) {
            assertFalse(event.getFormattedMessage().contains(secret), "logged: " + event.getFormattedMessage());
            IThrowableProxy thrown = event.getThrowableProxy();
            while (thrown != null) {
                assertFalse(String.valueOf(thrown.getMessage()).contains(secret), "logged: " + thrown.getMessage());
                thrown = thrown.getCause();
            }
        }
    }

    /** Proxies one tile request, anonymous and unprotected, to the given provider */
    private void proxyOneTile(String provider) throws Exception {
        WmsProxyServlet servlet = new WmsProxyServlet();
        protect(servlet, Boolean.FALSE);
        servlet.wmsProvider = provider;
        servlet.wmsPassword = "tok-secret";
        HttpServletRequest req = anonymousRequest();
        when(req.getParameterMap()).thenReturn(params("BBOX", "1,2,3,4", "WIDTH", "256", "HEIGHT", "256"));

        servlet.doGet(req, responseWithWriter());
    }

    @Test
    void aFailingProviderDoesNotWriteTheTokenToTheLog() throws Exception {
        for (int status : new int[] { 401, 404, 500 }) {
            try (HttpStub provider = HttpStub.start()) {
                provider.respondStatus(status);
                ListAppender<ILoggingEvent> appender = attachLogAppender();
                try {
                    proxyOneTile(provider.baseUrl() + "/wms");

                    assertEquals("tok-secret", decoded(provider.lastRequest().query()).get("TOKEN").get(0),
                            "the provider still gets the token");
                    assertTrue(appender.list.stream().anyMatch(e -> e.getLevel() == Level.WARN),
                            "the failure is logged (" + status + ")");
                    assertTrue(appender.list.stream().anyMatch(e -> e.getFormattedMessage().contains("TOKEN=***")),
                            "the logged URL shows a token is sent (" + status + ")");
                    assertNoEventCarries(appender, "tok-secret");
                } finally {
                    detachLogAppender(appender);
                }
            }
        }
    }

    @Test
    void anUnusableProviderDoesNotWriteTheTokenToTheLog() throws Exception {
        ListAppender<ILoggingEvent> appender = attachLogAppender();
        try {
            proxyOneTile("unknown-scheme://wms.example.com/wms");

            assertTrue(appender.list.stream().anyMatch(e -> e.getLevel() == Level.WARN));
            assertNoEventCarries(appender, "tok-secret");
        } finally {
            detachLogAppender(appender);
        }
    }

    // ------------------------------------------------------------------ the tile cache

    @TempDir
    Path cacheFolder;

    /** The tile 8/136/79 of the Web Mercator grid, as a web map asks for it */
    private static final String TILE_BOX = "1252344.271424327,7514065.628545966,1408887.305352368,7670608.662474007";

    private static Map<String, String[]> tileParams() {
        return params("SERVICE", "WMS", "VERSION", "1.3.0", "REQUEST", "GetMap", "FORMAT", "image/png",
                "STYLES", "", "TRANSPARENT", "TRUE", "LAYERS", "cells", "WIDTH", "256", "HEIGHT", "256",
                "CRS", "EPSG:3857", "BBOX", TILE_BOX);
    }

    private static HttpServletRequest userRequest(Map<String, String[]> params) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getUserPrincipal()).thenReturn(() -> "editor");
        when(req.getParameterMap()).thenReturn(params);
        when(req.getDateHeader("If-Modified-Since")).thenReturn(-1L);
        return req;
    }

    private HttpServletRequest anonymousRequest(Map<String, String[]> params) {
        HttpServletRequest req = anonymousRequest();
        when(req.getParameterMap()).thenReturn(params);
        when(req.getDateHeader("If-Modified-Since")).thenReturn(-1L);
        return req;
    }

    /** A caller who holds the user role in the current domain, or no role */
    private static CurrentUserContext userRole(boolean held) {
        CurrentUserContext caller = mock(CurrentUserContext.class);
        when(caller.currentUserRoles()).thenReturn(held ? Set.of(Roles.USER) : Set.of());
        return caller;
    }

    /** A signed-in account without a role in the domain is answered as an anonymous visitor */
    @Test
    void anAccountWithoutTheUserRoleGetsWhatAnAnonymousCallerGets() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            servlet.currentUserContext = userRole(false);

            Answer refused = new Answer();
            servlet.doGet(userRequest(tileParams()), refused.response);
            verify(refused.response).setStatus(HttpServletResponse.SC_FORBIDDEN);
            assertEquals(0, provider.requestCount(), "the provider is not asked for a refused tile");

            protect(servlet, Boolean.FALSE);
            Answer open = new Answer();
            servlet.doGet(userRequest(tileParams()), open.response);
            assertEquals(1, provider.requestCount());
            assertTrue(cachedFiles().isEmpty(), "the open proxy serves it past the cache");
        }
    }

    /** A response double that keeps the body written to it */
    private static final class Answer {
        final HttpServletResponse response = mock(HttpServletResponse.class);
        final ByteArrayOutputStream body = new ByteArrayOutputStream();

        Answer() throws IOException {
            when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
            when(response.getOutputStream()).thenReturn(new ServletOutputStream() {
                @Override
                public void write(int b) {
                    body.write(b);
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener listener) {
                }
            });
        }
    }

    private static byte[] png(int side) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    /** A protected servlet whose tile cache keeps a tile for the given number of days; 0 switches the cache off */
    private WmsProxyServlet servletWithCache(HttpStub provider, int days) {
        WmsProxyServlet servlet = new WmsProxyServlet();
        protect(servlet, Boolean.TRUE);
        servlet.wmsProvider = provider.baseUrl() + "/wms";
        servlet.wmsPassword = "tok-secret";
        servlet.currentUserContext = userRole(true);
        servlet.cache = new WmsTileCache(cacheFolder, Clock.systemUTC(), () -> Long.MAX_VALUE, days, 200);
        return servlet;
    }

    private List<Path> cachedFiles() throws IOException {
        try (Stream<Path> walk = Files.walk(cacheFolder)) {
            return walk.filter(Files::isRegularFile).toList();
        }
    }

    @Test
    void aUsersTileIsFetchedOnceAndThenAnsweredFromTheCache() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 7);

            Answer first = new Answer();
            servlet.doGet(userRequest(tileParams()), first.response);
            Answer second = new Answer();
            servlet.doGet(userRequest(tileParams()), second.response);

            verify(first.response).setHeader(WmsProxyServlet.CACHE_HEADER, "MISS");
            verify(second.response).setHeader(WmsProxyServlet.CACHE_HEADER, "HIT");
            for (Answer answer : List.of(first, second)) {
                verify(answer.response).setContentType("image/png");
                verify(answer.response).setContentLength(answer.body.size());
                verify(answer.response).setHeader("Cache-Control", "private, max-age=86400");
                verify(answer.response).setDateHeader(eq("Last-Modified"), anyLong());
                verify(answer.response, never()).addHeader(eq("Cache-Control"), anyString());
            }
            BufferedImage tile = ImageIO.read(new ByteArrayInputStream(first.body.toByteArray()));
            assertEquals(256, tile.getWidth(), "the answer is the provider's tile");
            assertArrayEquals(first.body.toByteArray(), second.body.toByteArray(), "a hit is the bytes of the miss");
            assertEquals(1, provider.requestCount(), "the provider was asked once");
            assertEquals(1, cachedFiles().size());
        }
    }

    @Test
    void theProvidersTokenIsInNoCachedPath() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 7);

            servlet.doGet(userRequest(tileParams()), new Answer().response);

            assertEquals("tok-secret", decoded(provider.lastRequest().query()).get("TOKEN").get(0),
                    "the provider still gets the token");
            Path cached = cachedFiles().get(0);
            assertFalse(cached.toString().contains("tok-secret"), "the token names no file: " + cached);
            String place = cacheFolder.relativize(cached).toString().replace('\\', '/');
            assertTrue(place.matches("127\\.0\\.0\\.1_" + provider.port() + "/[0-9a-f]{32}/8/136/79\\.png"),
                    "host and port, variant, zoom, column, row: " + place);
        }
    }

    @Test
    void anAnonymousCallerIsForbiddenAndGetsNoCachedTile() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            servlet.doGet(userRequest(tileParams()), new Answer().response);

            Answer anonymous = new Answer();
            servlet.doGet(anonymousRequest(tileParams()), anonymous.response);

            verify(anonymous.response).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(anonymous.response, never()).getOutputStream();
            verify(anonymous.response, never()).setHeader(eq(WmsProxyServlet.CACHE_HEADER), anyString());
            assertEquals(0, anonymous.body.size(), "no tile for an anonymous caller, cached or not");
            assertEquals(1, provider.requestCount(), "and nothing was fetched for one");
            assertTrue(servlet.cache.line().contains(" hits=0 misses=1 "), "the cache was not read: "
                    + "only the user's request reached it");
        }
    }

    @Test
    void anAnonymousCallerOfAnOpenProxyIsProxiedWithoutTheCache() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            protect(servlet, Boolean.FALSE);
            servlet.doGet(userRequest(tileParams()), new Answer().response);
            long cachedAt = Files.getLastModifiedTime(cachedFiles().get(0)).toMillis();

            Answer anonymous = new Answer();
            servlet.doGet(anonymousRequest(tileParams()), anonymous.response);

            // The tile is in the cache, and the anonymous caller's answer still comes from the provider
            assertEquals(2, provider.requestCount(), "the provider is asked for the anonymous caller");
            verify(anonymous.response, never()).setHeader(eq(WmsProxyServlet.CACHE_HEADER), anyString());
            assertKeptADay(anonymous.response);
            assertEquals(256, ImageIO.read(new ByteArrayInputStream(anonymous.body.toByteArray())).getWidth());
            assertEquals(cachedAt, Files.getLastModifiedTime(cachedFiles().get(0)).toMillis(),
                    "the cached tile was not written again");
            assertTrue(servlet.cache.line().contains(" files=1 cap=209715200 hits=0 misses=1 stale=0 failed=0"
                    + " bypassed=1 "), "the cache was neither read nor written for the anonymous caller");
        }
    }

    @Test
    void withTheCacheOffAUsersTileIsProxiedAsBefore() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 0);

            Answer first = new Answer();
            servlet.doGet(userRequest(tileParams()), first.response);
            Answer second = new Answer();
            servlet.doGet(userRequest(tileParams()), second.response);

            assertEquals(2, provider.requestCount(), "every request goes to the provider");
            for (Answer answer : List.of(first, second)) {
                assertKeptADay(answer.response);
                verify(answer.response).setContentType("image/png");
                verify(answer.response, never()).setHeader(anyString(), anyString());
                verify(answer.response, never()).setContentLength(anyInt());
                assertEquals(256, ImageIO.read(new ByteArrayInputStream(answer.body.toByteArray())).getWidth());
            }
            assertEquals(List.of(), cachedFiles(), "nothing is cached");
        }
    }

    @Test
    void aRequestThatIsNoTileIsProxiedWithoutTheCache() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(512));
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            Map<String, String[]> params = tileParams();
            params.put("WIDTH", new String[] { "512" });
            params.put("HEIGHT", new String[] { "512" });

            Answer answer = new Answer();
            servlet.doGet(userRequest(params), answer.response);
            servlet.doGet(userRequest(params), new Answer().response);

            assertEquals(2, provider.requestCount());
            assertKeptADay(answer.response);
            verify(answer.response, never()).setHeader(eq(WmsProxyServlet.CACHE_HEADER), anyString());
            assertEquals(512, ImageIO.read(new ByteArrayInputStream(answer.body.toByteArray())).getWidth());
            assertEquals(List.of(), cachedFiles());
            assertTrue(servlet.cache.line().contains(" bypassed=2 "));
        }
    }

    @Test
    void aBrowserThatHoldsTheTileIsAnswered304() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            Answer first = new Answer();
            servlet.doGet(userRequest(tileParams()), first.response);
            ArgumentCaptor<Long> fetchedAt = ArgumentCaptor.forClass(Long.class);
            verify(first.response).setDateHeader(eq("Last-Modified"), fetchedAt.capture());

            // A browser sends the date back in whole seconds
            HttpServletRequest revalidation = userRequest(tileParams());
            when(revalidation.getDateHeader("If-Modified-Since")).thenReturn(fetchedAt.getValue() / 1000 * 1000);
            Answer notModified = new Answer();
            servlet.doGet(revalidation, notModified.response);

            HttpServletRequest olderCopy = userRequest(tileParams());
            when(olderCopy.getDateHeader("If-Modified-Since")).thenReturn(fetchedAt.getValue() - 5_000);
            Answer modified = new Answer();
            servlet.doGet(olderCopy, modified.response);

            verify(notModified.response).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
            verify(notModified.response).setHeader("Cache-Control", "private, max-age=86400");
            verify(notModified.response, never()).getOutputStream();
            verify(modified.response, never()).setStatus(HttpServletResponse.SC_NOT_MODIFIED);
            assertArrayEquals(first.body.toByteArray(), modified.body.toByteArray(),
                    "a browser with an older copy gets the tile");
            assertEquals(1, provider.requestCount());
        }
    }

    @Test
    void whenTheProviderFailsAndThereIsNoCopyTheBlankImageIsKeptFiveMinutes() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondStatus(500);
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            ListAppender<ILoggingEvent> appender = attachLogAppender();
            try {
                Answer answer = new Answer();
                servlet.doGet(userRequest(tileParams()), answer.response);

                assertTheBlankImage(answer);
                verify(answer.response).setHeader("Cache-Control", "private, max-age=300");
                verify(answer.response, never()).addHeader(eq("Cache-Control"), anyString());
                verify(answer.response, never()).setHeader(eq(WmsProxyServlet.CACHE_HEADER), anyString());
                assertEquals(List.of(), cachedFiles(), "a failed fetch stores nothing");
                assertTrue(appender.list.stream().anyMatch(e -> e.getLevel() == Level.WARN
                        && e.getFormattedMessage().contains("TOKEN=***")), "the failure is logged, the token masked");
                assertNoEventCarries(appender, "tok-secret");
            } finally {
                detachLogAppender(appender);
            }
        }
    }

    @Test
    void aRequestTheProviderRefusesDoesNotPauseTheProviderForEverybody() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondStatus(400);
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            Map<String, String[]> unknownStyle = tileParams();
            unknownStyle.put("STYLES", new String[] { "nosuch" });

            for (int request = 0; request < 4; request++) {
                Answer refused = new Answer();
                servlet.doGet(userRequest(unknownStyle), refused.response);
                assertTheBlankImage(refused);
            }
            provider.respondBytes("image/png", png(256));
            Answer tile = new Answer();
            servlet.doGet(userRequest(tileParams()), tile.response);

            verify(tile.response).setHeader(WmsProxyServlet.CACHE_HEADER, "MISS");
            assertEquals(5, provider.requestCount(), "the provider is asked every time: it was never paused");
            assertEquals(1, cachedFiles().size(), "and only the tile it answered is cached");
        }
    }

    @Test
    void aProviderThatFailsThreeTimesIsNotAskedForAWhile() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondStatus(503);
            WmsProxyServlet servlet = servletWithCache(provider, 7);
            for (int request = 0; request < 3; request++) {
                servlet.doGet(userRequest(tileParams()), new Answer().response);
            }
            provider.respondBytes("image/png", png(256));

            Answer paused = new Answer();
            servlet.doGet(userRequest(tileParams()), paused.response);

            assertTheBlankImage(paused);
            assertEquals(3, provider.requestCount(), "the fourth request did not reach the provider");
        }
    }

    /**
     * A save that lands while a request runs, here between the gate and the tile's name, does not split the request:
     * the tile is named, fetched, stored and logged with the provider, token and layers the request read at its start.
     * The next request uses the saved ones.
     */
    @Test
    void aRequestKeepsTheSettingsItReadAtItsStart() throws Exception {
        try (HttpStub first = HttpStub.start(); HttpStub saved = HttpStub.start()) {
            first.respondBytes("image/png", png(256));
            saved.respondBytes("image/png", png(256));
            WmsProxyServlet servlet = servletWithCache(first, 7);
            servlet.wmsLayers = "layerA";
            HttpServletRequest request = userRequest(tileParams());
            AtomicInteger principalAsked = new AtomicInteger();
            when(request.getUserPrincipal()).thenAnswer(call -> {
                if (principalAsked.incrementAndGet() == 1) {
                    // The refresh of a save on the Settings page
                    servlet.wmsProvider = saved.baseUrl() + "/wms";
                    servlet.wmsPassword = "tok-saved";
                    servlet.wmsLayers = "layerB";
                }
                return (Principal) () -> "editor";
            });
            ListAppender<ILoggingEvent> appender = attachLogAppender();
            try {
                Answer answer = new Answer();
                servlet.doGet(request, answer.response);

                assertEquals(1, principalAsked.get(), "precondition: the save landed between the settings' read and the tile");
                verify(answer.response).setHeader(WmsProxyServlet.CACHE_HEADER, "MISS");
                assertEquals(1, first.requestCount(), "the provider the request started with was asked");
                assertEquals(0, saved.requestCount(), "the saved one was not, by this request");
                Map<String, List<String>> upstream = decoded(first.lastRequest().query());
                assertEquals(List.of("tok-secret"), upstream.get("TOKEN"));
                assertEquals(List.of("layerA"), upstream.get("LAYERS"));
                List<Path> files = cachedFiles();
                assertEquals(1, files.size());
                assertTrue(cacheFolder.relativize(files.get(0)).startsWith("127.0.0.1_" + first.port()),
                        "stored under the provider it came from: " + files.get(0));
                assertTrue(appender.list.stream().anyMatch(e -> e.getFormattedMessage().equals("Loading image "
                                + first.baseUrl() + "/wms?" + WmsProxyServlet.upstreamQuery(
                                WmsProxyServlet.forwardedParams(tileParams(), "layerA"), "***", true))),
                        "the logged line is of the same request: " + appender.list);
            } finally {
                detachLogAppender(appender);
            }

            servlet.doGet(userRequest(tileParams()), new Answer().response);

            assertEquals(1, saved.requestCount(), "the next request asks the saved provider");
            Map<String, List<String>> next = decoded(saved.lastRequest().query());
            assertEquals(List.of("tok-saved"), next.get("TOKEN"));
            assertEquals(List.of("layerB"), next.get("LAYERS"));
        }
    }

    @Test
    void onlyAStatusAboutTheRequestItselfIsARefusal() {
        for (int status : new int[] { 400, 404, 405, 410, 414, 422 }) {
            assertTrue(WmsProxyServlet.refusesTheRequest(status), "HTTP " + status);
        }
        for (int status : new int[] { 200, 302, 401, 403, 408, 429, 500, 502, 503 }) {
            assertFalse(WmsProxyServlet.refusesTheRequest(status), "HTTP " + status
                    + " says something about the provider or the access to it, or is no error");
        }
    }

    @Test
    void anAnswerOfAnotherSizeIsNotCached() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(16));
            WmsProxyServlet servlet = servletWithCache(provider, 7);

            Answer answer = new Answer();
            servlet.doGet(userRequest(tileParams()), answer.response);

            // The provider's 16 x 16 image is not passed on: the caller gets the blank picture
            assertTheBlankImage(answer);
            verify(answer.response).setHeader("Cache-Control", "private, max-age=300");
            assertEquals(List.of(), cachedFiles(), "an image that is no tile is not stored under a tile's name");
        }
    }

    // ------------------------------------------------------------------ the bounds of a picture

    /** An unprotected servlet without the tile cache, asking the given provider */
    private static WmsProxyServlet openServlet(HttpStub provider) {
        WmsProxyServlet servlet = new WmsProxyServlet();
        protect(servlet, Boolean.FALSE);
        servlet.wmsProvider = provider.baseUrl() + "/wms";
        return servlet;
    }

    @Test
    void aSizeThatIsNoWholeNumberFrom1To2048IsRefusedAndNeverSentOn() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            for (String size : new String[] { "2049", "99999999999", "0", "-256", "256.5", "wide", "", " " }) {
                for (String name : new String[] { "WIDTH", "height" }) {
                    Answer open = new Answer();
                    openServlet(provider).doGet(anonymousRequest(params("BBOX", "1,2,3,4", name, size)), open.response);
                    verify(open.response).setStatus(HttpServletResponse.SC_BAD_REQUEST);

                    Map<String, String[]> tile = tileParams();
                    tile.put(name.toUpperCase(java.util.Locale.ROOT), new String[] { size });
                    Answer cached = new Answer();
                    servletWithCache(provider, 7).doGet(userRequest(tile), cached.response);
                    verify(cached.response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
                }
            }
            assertEquals(0, provider.requestCount(), "the provider was never asked");
        }
    }

    @Test
    void theLargestSizeAndARequestWithoutASizeAreSentOn() throws Exception {
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", png(256));
            for (Map<String, String[]> params : List.of(
                    params("BBOX", "1,2,3,4", "WIDTH", "2048", "HEIGHT", "1"), params("BBOX", "1,2,3,4"))) {
                Answer answer = new Answer();
                openServlet(provider).doGet(anonymousRequest(params), answer.response);
                assertEquals(256, ImageIO.read(new ByteArrayInputStream(answer.body.toByteArray())).getWidth());
            }
            assertEquals(2, provider.requestCount());
        }
    }

    /** The answer is the blank picture on both paths, and nothing is stored */
    private void assertNoTile(HttpStub provider) throws Exception {
        Answer open = new Answer();
        openServlet(provider).doGet(
                anonymousRequest(params("BBOX", "1,2,3,4", "WIDTH", "256", "HEIGHT", "256")), open.response);
        assertTheBlankImage(open);
        assertKeptFiveMinutes(open.response);

        Answer cached = new Answer();
        servletWithCache(provider, 7).doGet(userRequest(tileParams()), cached.response);
        assertTheBlankImage(cached);
        assertEquals(List.of(), cachedFiles(), "no tile is stored");
    }

    @Test
    void anImageLargerThanTheProxyAsksForIsNoTile() throws Exception {
        ByteArrayOutputStream wide = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2049, 1, BufferedImage.TYPE_INT_RGB), "png", wide);
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", wide.toByteArray());
            assertNoTile(provider);
        }
    }

    @Test
    void anAnswerOfMoreBytesThanAPictureTakesIsNoTile() throws Exception {
        // A tile, with bytes after it that a decoder would never look at
        byte[] answer = java.util.Arrays.copyOf(png(256), WmsProxyServlet.MAX_ANSWER_BYTES + 1);
        try (HttpStub provider = HttpStub.start()) {
            provider.respondBytes("image/png", answer);
            assertNoTile(provider);
        }
    }

    @Test
    void aRedirectOfTheProviderIsNotFollowed() throws Exception {
        try (HttpStub provider = HttpStub.start(); HttpStub other = HttpStub.start()) {
            other.respondBytes("image/png", png(256));
            provider.respondWith(HttpStub.StubResponse.redirect(302, other.baseUrl() + "/wms"));

            assertNoTile(provider);

            assertEquals(2, provider.requestCount(), "the provider was asked, once on each path");
            assertEquals(0, other.requestCount(), "the address it named was not");
        }
    }
}
