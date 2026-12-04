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

import com.itextpdf.text.BaseColor;
import com.itextpdf.text.Document;
import com.itextpdf.text.DocumentException;
import com.itextpdf.text.Rectangle;
import com.itextpdf.text.pdf.BaseFont;
import com.itextpdf.text.pdf.PdfContentByte;
import com.itextpdf.text.pdf.PdfGState;
import com.itextpdf.text.pdf.PdfName;
import com.itextpdf.text.pdf.PdfPageEvent;
import com.itextpdf.text.pdf.PdfPageEventHelper;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.PdfStamper;
import com.itextpdf.text.pdf.PdfString;
import com.itextpdf.text.pdf.PdfWriter;
import org.niord.core.TestDataLabel;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * The test-data mark a non-production deployment puts on the PDFs it hands out: a large diagonal
 * {@link TestDataLabel#SHORT} over every page, a banner with {@link TestDataLabel#LONG} at the top of the first page,
 * and a key in the document information dictionary that says the PDF carries the mark, so it is never marked twice.
 * The key's value is the number of pages that were marked: a PDF whose page count is another (pages added to a marked
 * document, as a merge does) does not count as marked.
 * <p>
 * The mark is drawn over the content, with a low opacity for the watermark, so it shows over text and over images
 * alike and the content stays readable under it. It is drawn by code, not by a template: the templates and the stored
 * PDFs of a test deployment are copies of production's.
 * <p>
 * One instance serves one document: it holds the font and the graphics states that every page of that document
 * shares. Create a new instance for every document.
 */
public final class TestDataPdfMark {

    /**
     * The key of the document information dictionary that marks a PDF as carrying the test-data mark; its value is the
     * number of pages marked
     */
    public static final String MARKER_KEY = "NiordTestDataMark";

    /** The colour of the mark */
    private static final BaseColor RED = new BaseColor(0xCC, 0x00, 0x00);

    /** The watermark's text spans this part of the page's diagonal... */
    private static final float WATERMARK_SPAN = 0.7f;

    /** ...unless its capital letters would then be taller than this part of the page's shorter side */
    private static final float WATERMARK_MAX_HEIGHT = 0.3f;

    /** The opacity of the watermark's letters, and of their outline, which keeps them visible over dark images */
    private static final float WATERMARK_FILL_OPACITY = 0.1f;
    private static final float WATERMARK_STROKE_OPACITY = 0.25f;

    /** The banner's largest font size, and its distance from the edges of the page, in points */
    private static final float BANNER_FONT_SIZE = 28f;
    private static final float BANNER_INSET = 24f;

    /** The opacity of the banner's white background, which keeps its text readable over what lies under it */
    private static final float BANNER_BACKGROUND_OPACITY = 0.85f;

    private final BaseFont font;
    private final PdfGState watermarkState;
    private final PdfGState bannerBackgroundState;

    /** Creates the mark for one document */
    public TestDataPdfMark() {
        try {
            font = BaseFont.createFont(BaseFont.HELVETICA_BOLD, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
        } catch (DocumentException | IOException e) {
            // One of the fonts every PDF reader has, built into iText: it is always there
            throw new IllegalStateException("Cannot create the font of the test-data mark", e);
        }
        watermarkState = new PdfGState();
        watermarkState.setFillOpacity(WATERMARK_FILL_OPACITY);
        watermarkState.setStrokeOpacity(WATERMARK_STROKE_OPACITY);
        bannerBackgroundState = new PdfGState();
        bannerBackgroundState.setFillOpacity(BANNER_BACKGROUND_OPACITY);
    }

    /**
     * Draws {@link TestDataLabel#SHORT} across the page, large, centred and along the diagonal from the bottom-left
     * corner to the top-right one, in red with a low opacity. Draw it with the content byte that lies over the page's
     * content, after the content.
     *
     * @param over the content byte to draw with
     * @param page the area of the page to draw on, in the content byte's coordinates (for a rotated page, the area as
     *             it is shown)
     */
    public void drawWatermark(PdfContentByte over, Rectangle page) {
        float width = page.getWidth();
        float height = page.getHeight();
        float unitWidth = font.getWidthPoint(TestDataLabel.SHORT, 1f);
        float unitCapHeight = font.getFontDescriptor(BaseFont.CAPHEIGHT, 1f);
        float size = Math.min(WATERMARK_SPAN * (float) Math.hypot(width, height) / unitWidth,
                WATERMARK_MAX_HEIGHT * Math.min(width, height) / unitCapHeight);
        double angle = Math.atan2(height, width);
        float cos = (float) Math.cos(angle);
        float sin = (float) Math.sin(angle);

        over.saveState();
        over.setGState(watermarkState);
        over.setColorFill(RED);
        over.setColorStroke(RED);
        over.setLineWidth(size / 50f);
        // The page's centre becomes the origin, the diagonal the x axis
        over.concatCTM(cos, sin, -sin, cos, page.getLeft() + width / 2, page.getBottom() + height / 2);
        over.beginText();
        over.setTextRenderingMode(PdfContentByte.TEXT_RENDER_MODE_FILL_STROKE);
        over.setFontAndSize(font, size);
        over.setTextMatrix(-unitWidth * size / 2, -unitCapHeight * size / 2);
        over.showText(TestDataLabel.SHORT);
        over.endText();
        over.restoreState();
    }

    /**
     * Draws {@link TestDataLabel#LONG} in a red-bordered box across the top of the page: at most 28 points large,
     * smaller where the page is too narrow for it, on a nearly opaque white background. Meant for the first page.
     *
     * @param over the content byte to draw with
     * @param page the area of the page to draw on, in the content byte's coordinates (for a rotated page, the area as
     *             it is shown)
     */
    public void drawBanner(PdfContentByte over, Rectangle page) {
        float inset = Math.min(BANNER_INSET, page.getWidth() / 20);
        float boxWidth = page.getWidth() - 2 * inset;
        float unitWidth = font.getWidthPoint(TestDataLabel.LONG, 1f);
        float size = Math.min(BANNER_FONT_SIZE, boxWidth / 1.1f / unitWidth);
        float capHeight = font.getFontDescriptor(BaseFont.CAPHEIGHT, size);
        float boxHeight = capHeight + size;
        float left = page.getLeft() + inset;
        float bottom = page.getTop() - inset - boxHeight;

        over.saveState();
        over.saveState();
        over.setGState(bannerBackgroundState);
        over.setColorFill(BaseColor.WHITE);
        over.rectangle(left, bottom, boxWidth, boxHeight);
        over.fill();
        over.restoreState();
        over.setColorStroke(RED);
        over.setLineWidth(2f);
        over.rectangle(left, bottom, boxWidth, boxHeight);
        over.stroke();
        over.setColorFill(RED);
        over.beginText();
        over.setFontAndSize(font, size);
        over.setTextMatrix(left + (boxWidth - unitWidth * size) / 2, bottom + (boxHeight - capHeight) / 2);
        over.showText(TestDataLabel.LONG);
        over.endText();
        over.restoreState();
    }

    /**
     * Marks a PDF that is being stamped: the watermark over every page, the banner on the first page and the
     * {@linkplain #writeMarker(PdfStamper) marker}. The stamper must turn its content with the page's rotation, as a
     * new stamper does, so the mark stands upright on a rotated page.
     *
     * @param reader  the PDF being stamped
     * @param stamper the stamper
     */
    public void stamp(PdfReader reader, PdfStamper stamper) {
        for (int page = 1; page <= reader.getNumberOfPages(); page++) {
            Rectangle area = visibleArea(reader, page);
            PdfContentByte over = stamper.getOverContent(page);
            drawWatermark(over, area);
            if (page == 1) {
                drawBanner(over, area);
            }
        }
        writeMarker(stamper, reader.getNumberOfPages());
    }

    /**
     * Returns the part of a page a reader shows, its crop box, in the coordinates a stamper's content byte for the
     * page draws in: the page's own for a page that is not rotated; for a rotated page, those the stamper turns its
     * content into, where the page stands upright.
     *
     * @param reader the PDF
     * @param page   the page number, from 1
     * @return the area of the page that is shown
     */
    public static Rectangle visibleArea(PdfReader reader, int page) {
        Rectangle crop = reader.getCropBox(page);
        // The page size as the stamper turns it: its right and top edges are the offsets of the stamper's rotation
        Rectangle turned = reader.getPageSizeWithRotation(page);
        return switch (turned.getRotation() % 360) {
            case 90 -> new Rectangle(crop.getBottom(), turned.getTop() - crop.getRight(),
                    crop.getTop(), turned.getTop() - crop.getLeft());
            case 180 -> new Rectangle(turned.getRight() - crop.getRight(), turned.getTop() - crop.getTop(),
                    turned.getRight() - crop.getLeft(), turned.getTop() - crop.getBottom());
            case 270 -> new Rectangle(turned.getRight() - crop.getTop(), crop.getLeft(),
                    turned.getRight() - crop.getBottom(), crop.getRight());
            default -> new Rectangle(crop.getLeft(), crop.getBottom(), crop.getRight(), crop.getTop());
        };
    }

    /**
     * Returns a page event that marks a document as it is written: the watermark over every page as the page is
     * finished, the last page included, and, as the document closes, the {@linkplain #writeMarker(PdfWriter, int)
     * marker} with the number of pages it marked. One event serves one document: set a new one on the writer before
     * the document is opened.
     *
     * @return the page event
     */
    public PdfPageEvent pageEvent() {
        return new PdfPageEventHelper() {
            /** The pages marked so far */
            private int pages;

            @Override
            public void onEndPage(PdfWriter writer, Document document) {
                drawWatermark(writer.getDirectContent(), document.getPageSize());
                pages++;
            }

            @Override
            public void onCloseDocument(PdfWriter writer, Document document) {
                writeMarker(writer, pages);
            }
        };
    }

    /**
     * Writes the marker into the document information of a PDF being written.
     *
     * @param writer the writer
     * @param pages  the number of pages marked
     */
    public static void writeMarker(PdfWriter writer, int pages) {
        writer.getInfo().put(new PdfName(MARKER_KEY), new PdfString(Integer.toString(pages)));
    }

    /**
     * Writes the marker into the document information of a PDF being stamped. The PDF's other document information
     * is kept.
     *
     * @param stamper the stamper
     * @param pages   the number of pages marked
     */
    public static void writeMarker(PdfStamper stamper, int pages) {
        Map<String, String> moreInfo = stamper.getMoreInfo() == null
                ? new HashMap<>()
                : new HashMap<>(stamper.getMoreInfo());
        moreInfo.put(MARKER_KEY, Integer.toString(pages));
        stamper.setMoreInfo(moreInfo);
    }

    /**
     * Returns whether the PDF already carries the test-data mark: its document information holds the marker, and the
     * marker names the PDF's own number of pages, so no page was added since the pages were marked.
     *
     * @param reader the PDF
     * @return whether the PDF is marked
     */
    public static boolean isMarked(PdfReader reader) {
        return Integer.toString(reader.getNumberOfPages()).equals(reader.getInfo().get(MARKER_KEY));
    }
}
