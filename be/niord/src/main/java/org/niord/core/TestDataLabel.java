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
package org.niord.core;

/**
 * The words a non-production deployment ({@link NiordApp#isNonProduction()}) puts on what it sends to the public: the
 * public API's message titles, the PDFs, the e-mails. English only and fixed in code, so a database copied from
 * production cannot change or remove them.
 */
public final class TestDataLabel {

    /** Put in front of a title or a subject, with the space that separates it from the text */
    public static final String TITLE_PREFIX = "[TEST DATA - NOT FOR NAVIGATION] ";

    /** The label in full, for the start of a document or a mail */
    public static final String LONG = "TEST DATA - NOT FOR NAVIGATION";

    /** The label where little room is left, such as a watermark */
    public static final String SHORT = "TEST DATA";

    /** The bracketed label without its trailing space: what a missing or blank text becomes */
    private static final String BARE_PREFIX = TITLE_PREFIX.trim();

    private TestDataLabel() {
    }

    /**
     * Returns the text with {@link #TITLE_PREFIX} in front of it. A text that already starts with the bracketed label
     * is returned as it is, so labelling twice labels once; a null or blank text becomes the bracketed label alone,
     * without the trailing space.
     *
     * @param text the text, or null
     * @return the labelled text, never null
     */
    public static String prefix(String text) {
        if (text == null || text.isBlank()) {
            return BARE_PREFIX;
        }
        if (text.startsWith(BARE_PREFIX)) {
            return text;
        }
        return TITLE_PREFIX + text;
    }

    /**
     * Returns the text without one leading label: the bracketed label with the space after it ({@link #TITLE_PREFIX}),
     * or without one, as {@link #prefix} makes of a blank text. Any other text, null included, is returned as it is.
     *
     * @param text the text, or null
     * @return the text without its label
     */
    public static String strip(String text) {
        if (text == null) {
            return null;
        }
        if (text.startsWith(TITLE_PREFIX)) {
            return text.substring(TITLE_PREFIX.length());
        }
        if (text.startsWith(BARE_PREFIX)) {
            return text.substring(BARE_PREFIX.length());
        }
        return text;
    }
}
