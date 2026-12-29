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
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.pattern.DynamicConverter;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.logging.LoggingSystemFactory;
import org.springframework.boot.logging.logback.LogbackLoggingSystem;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.util.ClassUtils;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Spring Boot's logback set-up, in which a log message, and the message of a logged exception, stays on one line
 * ({@link OneLineMessageConverter}, {@link OneLineExceptionConverter}): a value of a request that holds a line break
 * cannot be read as a line of its own.
 * <p>
 * It is done here, once for every log line, and not with a pattern or a logback file: Boot's patterns stay Boot's
 * (see {@code logging.pattern.level} in {@code niord-core-defaults.yml}), and Boot decides whether there is a log
 * file. {@code META-INF/spring.factories} registers it, so a country's application has it from the library. A
 * deployment that brings a logback file of its own ({@code logging.config}) decides its log's output itself.
 */
public class NiordLoggingSystem extends LogbackLoggingSystem {

    public NiordLoggingSystem(ClassLoader classLoader) {
        super(classLoader);
    }

    /** {@inheritDoc} */
    @Override
    protected void loadDefaults(LoggingInitializationContext initializationContext, LogFile logFile) {
        super.loadDefaults(initializationContext, logFile);
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            writeMessagesOnOneLine(context);
        }
    }

    /**
     * Gives the context the two converters under the words of the patterns, and lets the encoders read their
     * patterns again: Boot clears the context, registers its own words and starts the encoders in one go.
     */
    static void writeMessagesOnOneLine(LoggerContext context) {
        @SuppressWarnings("unchecked")
        Map<String, Supplier<DynamicConverter<?>>> registered = (Map<String, Supplier<DynamicConverter<?>>>)
                context.getObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS);
        Map<String, Supplier<DynamicConverter<?>>> words = registered == null
                ? new HashMap<>() : new HashMap<>(registered);
        for (String word : new String[] { "m", "msg", "message" }) {
            words.put(word, OneLineMessageConverter::new);
        }
        words.put("wEx", OneLineExceptionConverter::new);
        context.putObject(CoreConstants.PATTERN_RULE_REGISTRY_FOR_SUPPLIERS, words);

        Iterator<Appender<ILoggingEvent>> appenders =
                context.getLogger(Logger.ROOT_LOGGER_NAME).iteratorForAppenders();
        while (appenders.hasNext()) {
            if (appenders.next() instanceof OutputStreamAppender<ILoggingEvent> appender
                    && appender.getEncoder() instanceof PatternLayoutEncoder encoder) {
                // Makes a new layout of the pattern and takes it into use
                encoder.start();
            }
        }
    }

    /** Asked before Boot's own factory for logback */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class Factory implements LoggingSystemFactory {

        /** {@inheritDoc} */
        @Override
        public LoggingSystem getLoggingSystem(ClassLoader classLoader) {
            return ClassUtils.isPresent("ch.qos.logback.classic.LoggerContext", classLoader)
                    ? new NiordLoggingSystem(classLoader)
                    : null;
        }
    }
}
