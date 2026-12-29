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
package org.niord.core.aton;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * The time the AtoN filters of one request may take together. The terms of a filter are regular expressions, and an
 * expression can take very long on some texts; a match found to have used up the time ends with a
 * {@link PassedException}.
 * <p>
 * The clock is read when a match starts and after every {@value #CHARS_PER_LOOK} characters the matches read. Java's
 * matcher offers no other place to look, so the work between two readings is not timed: the limit is on matches
 * that read text, and is not an exact bound on the time a request takes.
 * <p>
 * Used by one thread.
 */
public final class MatchDeadline {

    /** The time for the filters of one request; a real filter takes well under a millisecond */
    static final Duration MAX_TIME = Duration.ofSeconds(2);

    /** The clock is read once for this many characters a match looks at; a power of two */
    private static final int CHARS_PER_LOOK = 1024;

    private final LongSupplier nanoClock;
    private final long start;
    private int chars;

    private MatchDeadline(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
        this.start = nanoClock.getAsLong();
    }

    /** A deadline {@link #MAX_TIME} from now */
    public static MatchDeadline start() {
        return new MatchDeadline(System::nanoTime);
    }

    /** The same on a clock of nanoseconds that a test sets */
    static MatchDeadline start(LongSupplier nanoClock) {
        return new MatchDeadline(nanoClock);
    }

    /**
     * Whether the whole text matches the regular expression, as {@link String#matches} answers.
     *
     * @param text the text
     * @param pattern the regular expression
     * @return whether the text matches
     * @throws PassedException when the time is used up
     */
    public boolean matches(String text, String pattern) {
        check();
        return Pattern.compile(pattern).matcher(new WatchedText(text)).matches();
    }

    private void check() {
        if (nanoClock.getAsLong() - start > MAX_TIME.toNanos()) {
            throw new PassedException();
        }
    }

    /** The time is used up */
    public static final class PassedException extends RuntimeException {
        private PassedException() {
            super("The AtoN filters took more than " + MAX_TIME.toSeconds() + " seconds");
        }
    }

    /** A text that looks at the clock as a match reads its characters */
    private final class WatchedText implements CharSequence {

        private final CharSequence text;

        private WatchedText(CharSequence text) {
            this.text = text;
        }

        @Override
        public char charAt(int index) {
            if ((++chars & (CHARS_PER_LOOK - 1)) == 0) {
                check();
            }
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new WatchedText(text.subSequence(start, end));
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }
}
