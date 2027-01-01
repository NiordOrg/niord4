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
package org.niord.core.script.pdf;

import com.itextpdf.text.pdf.BaseFont;
import org.xhtmlrenderer.extend.FontContext;
import org.xhtmlrenderer.extend.OutputDevice;
import org.xhtmlrenderer.pdf.ITextFSFont;
import org.xhtmlrenderer.pdf.ITextFSFontMetrics;
import org.xhtmlrenderer.pdf.ITextTextRenderer;
import org.xhtmlrenderer.render.FSFont;
import org.xhtmlrenderer.render.FSFontMetrics;
import org.xhtmlrenderer.render.JustificationInfo;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The text renderer of every PDF the backend renders. It remembers the characters the document's fonts do not have:
 * the PDF library leaves such a character out without a word, so "&#8805; 5 m" becomes "5 m" when a style sheet names a
 * font without the sign.
 * <p>
 * The text is read as it is measured for the layout, with the font it is set in: what a style sheet hides is not
 * reported, and what it adds is. Reading it as it is drawn would miss a text that holds nothing but such characters:
 * it has no width, so it is never drawn.
 * <p>
 * A non-breaking hyphen is measured and drawn as an ordinary one, which looks the same and which every font has. The
 * layout still reads the character itself, so no line breaks there.
 * <p>
 * It also corrects the measures of the embedded font ({@link #getFSFontMetrics}).
 * <p>
 * One instance serves one document.
 */
class PdfTextRenderer extends ITextTextRenderer {

    /** The most characters {@link #describeMissing()} names: a text in another script can lack hundreds */
    private static final int MAX_NAMED = 20;

    private static final char NON_BREAKING_HYPHEN = '\u2011';

    /** The characters looked up so far, by font */
    private final Map<BaseFont, BitSet> lookedUp = new HashMap<>();

    /** The missing characters, each with its font, in the order they were met */
    private final Set<String> missing = new LinkedHashSet<>();

    /** {@inheritDoc} */
    @Override
    public int getWidth(FontContext context, FSFont font, String text) {
        String string = printed(text);
        BaseFont baseFont = ((ITextFSFont) font).getFontDescription().getFont();
        BitSet known = lookedUp.computeIfAbsent(baseFont, f -> new BitSet());
        string.codePoints().filter(c -> !known.get(c)).forEach(c -> {
            known.set(c);
            if (!isInvisible(c) && !baseFont.charExists(c)) {
                // By code and name, never the character itself: the text is the users', and this goes to the log
                missing.add("U+%04X %s (%s)".formatted(c, Character.getName(c), baseFont.getPostscriptFontName()));
            }
        });
        return super.getWidth(context, font, string);
    }

    /** {@inheritDoc} */
    @Override
    public void drawString(OutputDevice outputDevice, String string, float x, float y) {
        super.drawString(outputDevice, printed(string), x, y);
    }

    /** {@inheritDoc} */
    @Override
    public void drawString(OutputDevice outputDevice, String string, float x, float y, JustificationInfo info) {
        super.drawString(outputDevice, printed(string), x, y, info);
    }

    /** The text as it is printed, as long as the text itself */
    private static String printed(String text) {
        return text.replace(NON_BREAKING_HYPHEN, '-');
    }

    /**
     * {@inheritDoc}
     * <p>
     * Two things Flying Saucer gets wrong for the embedded font, which iText knows:
     * <ul>
     *   <li>It takes the font's tallest and deepest letter for the height of a text, so the background of a highlighted
     *       word would cover the ends of the letters in the line above. The font's own ascent and descent do not.</li>
     *   <li>It reads the underline and the strike-through as if the font's unit were a thousandth of the font size. It
     *       is 1/2048, so a struck text would get the line above its letters.</li>
     * </ul>
     */
    @Override
    public FSFontMetrics getFSFontMetrics(FontContext context, FSFont font, String string) {
        FSFontMetrics metrics = super.getFSFontMetrics(context, font, string);
        BaseFont baseFont = ((ITextFSFont) font).getFontDescription().getFont();
        if (baseFont.getFontType() == BaseFont.FONT_TYPE_TTUNI && metrics instanceof ITextFSFontMetrics scaled) {
            float size = font.getSize2D();
            scaled.setAscent(baseFont.getFontDescriptor(BaseFont.AWT_ASCENT, size));
            scaled.setDescent(-baseFont.getFontDescriptor(BaseFont.AWT_DESCENT, size));
            float underline = baseFont.getFontDescriptor(BaseFont.UNDERLINE_THICKNESS, size);
            // iText gives the middle of the underline, Flying Saucer draws it from the top
            scaled.setUnderlineOffset(-baseFont.getFontDescriptor(BaseFont.UNDERLINE_POSITION, size) - underline / 2);
            scaled.setUnderlineThickness(underline);
            scaled.setStrikethroughOffset(-baseFont.getFontDescriptor(BaseFont.STRIKETHROUGH_POSITION, size));
            scaled.setStrikethroughThickness(baseFont.getFontDescriptor(BaseFont.STRIKETHROUGH_THICKNESS, size));
        }
        return metrics;
    }

    /** Whether the character has nothing to show: a control character, a soft hyphen, a joiner. A space is not one. */
    private static boolean isInvisible(int c) {
        int type = Character.getType(c);
        return type == Character.CONTROL || type == Character.FORMAT;
    }

    /**
     * Returns the characters the document lacks because its fonts do not have them, by code, name and font, or an
     * empty string when there are none.
     */
    String describeMissing() {
        String named = missing.stream().limit(MAX_NAMED).collect(Collectors.joining(", "));
        return missing.size() > MAX_NAMED ? named + " and " + (missing.size() - MAX_NAMED) + " more" : named;
    }
}
