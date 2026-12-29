/*
 * Copyright 2026 Danish Emergency Management Agency.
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
package org.niord.core.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.OutputStreamAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.logging.LoggingSystemFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that a log message is written on one line whatever its values hold, while a stack trace keeps its lines. The
 * context is one of the test's own, so the log of the test run is not touched.
 */
class NiordLoggingSystemTest {

    private final LoggerContext context = new LoggerContext();

    private final ByteArrayOutputStream written = new ByteArrayOutputStream();

    @BeforeEach
    void setUpLog() {
        context.setMDCAdapter(new LogbackMDCAdapter());
        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern("%m%n%wEx");
        encoder.start();
        OutputStreamAppender<ILoggingEvent> appender = new OutputStreamAppender<>();
        appender.setContext(context);
        appender.setEncoder(encoder);
        appender.setOutputStream(written);
        appender.start();
        context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);

        NiordLoggingSystem.writeMessagesOnOneLine(context);
    }

    private String written() {
        return written.toString(StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @CsvSource({
            "13, \\r", "10, \\n", "9, \\t", "27, \\u001b", "0, \\u0000", "133, \\u0085",
            "8232, \\u2028", "8233, \\u2029"
    })
    void aControlCharacterOfAValueIsWrittenAsAVisibleEscape(int character, String escape) {
        context.getLogger("test").info("Missing: {}", "a" + (char) character + "b");

        assertEquals("Missing: a" + escape + "b" + System.lineSeparator(), written());
    }

    @Test
    void anOrdinaryMessageIsWrittenAsItIs() {
        context.getLogger("test").info("Fyret p\u00e5 \u00f8en \\ 55\u00b0 \ud83d\ude00");

        assertEquals("Fyret p\u00e5 \u00f8en \\ 55\u00b0 \ud83d\ude00" + System.lineSeparator(), written());
    }

    @Test
    void aStackTraceKeepsItsLinesAndEachExceptionsMessageIsOnOne() {
        Exception failure = new IllegalStateException("outer\nvalue", new IllegalArgumentException("inner\r\nvalue"));
        failure.addSuppressed(new IllegalArgumentException("aside\nvalue"));

        context.getLogger("test").error("Failed", failure);

        assertTrue(written().contains("IllegalStateException: outer\\nvalue" + System.lineSeparator()), written());
        assertTrue(written().contains("IllegalArgumentException: inner\\r\\nvalue" + System.lineSeparator()), written());
        assertTrue(written().contains("IllegalArgumentException: aside\\nvalue" + System.lineSeparator()), written());
        assertTrue(written().lines().noneMatch(line -> line.startsWith("value")), written());
        assertTrue(written().lines().filter(line -> line.startsWith("\tat ")).count() > 1, "the frames keep their lines");
    }

    @Test
    void theReportOfAFailedStartKeepsItsLayout() {
        context.getLogger(OneLineMessageConverter.START_FAILURE_REPORT).error("Description:\n\nAction:");

        assertEquals("Description:\n\nAction:" + System.lineSeparator(), written());
    }

    /** The class name as text: renamed in Boot, the exemption would silently end */
    @Test
    void theExemptedLoggerIsBootsReporter() throws Exception {
        assertEquals(OneLineMessageConverter.START_FAILURE_REPORT,
                Class.forName(OneLineMessageConverter.START_FAILURE_REPORT).getName());
    }

    @Test
    void anApplicationWithTheLibraryUsesIt() {
        assertInstanceOf(NiordLoggingSystem.class,
                LoggingSystemFactory.fromSpringFactories().getLoggingSystem(LoggingSystem.class.getClassLoader()));
    }
}
