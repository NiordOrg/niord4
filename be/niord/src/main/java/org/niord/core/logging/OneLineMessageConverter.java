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

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * Writes the message of a log line ({@code %m}) on one line, see {@link LogText#oneLine}.
 * <p>
 * Boot's report of a failed start is left as it is: its lines are the layout an operator reads, it is written before
 * any request is served, and no request is in it.
 */
public class OneLineMessageConverter extends MessageConverter {

    static final String START_FAILURE_REPORT = "org.springframework.boot.diagnostics.LoggingFailureAnalysisReporter";

    /** {@inheritDoc} */
    @Override
    public String convert(ILoggingEvent event) {
        String message = super.convert(event);
        return START_FAILURE_REPORT.equals(event.getLoggerName()) ? message : LogText.oneLine(message);
    }
}
