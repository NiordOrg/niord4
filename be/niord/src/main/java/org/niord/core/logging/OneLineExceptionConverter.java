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

import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter;

import java.util.Arrays;

/**
 * Prints a stack trace as Boot's patterns do ({@code %wEx}), with the message of each exception in it on one line
 * ({@link LogText#oneLine}): a message may quote a value of the request. The frames keep their lines.
 */
public class OneLineExceptionConverter extends ExtendedWhitespaceThrowableProxyConverter {

    /** {@inheritDoc} */
    @Override
    protected String throwableProxyToString(IThrowableProxy tp) {
        return super.throwableProxyToString(new OneLineThrowable(tp));
    }

    /** The exception as it is, but for its message, its causes' and its suppressed exceptions' */
    private record OneLineThrowable(IThrowableProxy throwable) implements IThrowableProxy {

        private static IThrowableProxy of(IThrowableProxy throwable) {
            return throwable == null ? null : new OneLineThrowable(throwable);
        }

        @Override
        public String getMessage() {
            return LogText.oneLine(throwable.getMessage());
        }

        @Override
        public String getOverridingMessage() {
            return LogText.oneLine(throwable.getOverridingMessage());
        }

        @Override
        public String getClassName() {
            return throwable.getClassName();
        }

        @Override
        public StackTraceElementProxy[] getStackTraceElementProxyArray() {
            return throwable.getStackTraceElementProxyArray();
        }

        @Override
        public int getCommonFrames() {
            return throwable.getCommonFrames();
        }

        @Override
        public IThrowableProxy getCause() {
            return of(throwable.getCause());
        }

        @Override
        public IThrowableProxy[] getSuppressed() {
            IThrowableProxy[] suppressed = throwable.getSuppressed();
            return suppressed == null ? null
                    : Arrays.stream(suppressed).map(OneLineThrowable::of).toArray(IThrowableProxy[]::new);
        }

        @Override
        public boolean isCyclic() {
            return throwable.isCyclic();
        }
    }
}
