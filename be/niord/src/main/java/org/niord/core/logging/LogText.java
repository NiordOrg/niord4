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

/**
 * Text as it is written to the log: on one line, whatever it holds.
 */
final class LogText {

    private LogText() {
    }

    /**
     * Returns the text with every control character and Unicode line or paragraph separator written as a visible
     * escape ({@code \n}, {@code \r}, {@code \t}, else a backslash, a {@code u} and four hex digits), so a value
     * that comes from a request neither starts a line of its own nor sends a terminal a command.
     *
     * @param text the text, or null
     * @return the text on one line; the same instance when there is nothing to escape
     */
    static String oneLine(String text) {
        if (text == null || text.chars().noneMatch(LogText::isEscaped)) {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length() + 16);
        text.chars().forEach(c -> {
            switch (c) {
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (isEscaped(c)) {
                        result.append(String.format("\\u%04x", c));
                    } else {
                        result.append((char) c);
                    }
                }
            }
        });
        return result.toString();
    }

    private static boolean isEscaped(int c) {
        int type = Character.getType(c);
        return type == Character.CONTROL || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
}
