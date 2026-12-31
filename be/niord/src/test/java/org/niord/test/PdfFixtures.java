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
package org.niord.test;

import com.itextpdf.text.Document;
import com.itextpdf.text.PageSize;
import com.itextpdf.text.Paragraph;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.PdfWriter;
import com.itextpdf.text.pdf.parser.PdfTextExtractor;
import org.niord.core.script.pdf.TestDataPdfMark;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * PDFs for the tests of what a deployment that is not production hands out: a PDF of a few A4 pages made with iText,
 * a file that only claims to be one, and what a served PDF says.
 */
public final class PdfFixtures {

    /** A file named like a PDF that no reader opens */
    public static final byte[] DAMAGED = "%PDF-1.4\nnothing that a reader can open\n%%EOF\n"
            .getBytes(StandardCharsets.UTF_8);

    private PdfFixtures() {
    }

    /** The text behind a PDF's header: what an upload takes for a PDF, and a test can still read back as text */
    public static String withHeader(String text) {
        return "%PDF-1.4\n" + text;
    }

    /** The bytes of {@link #withHeader} */
    public static byte[] bytesWithHeader(String text) {
        return withHeader(text).getBytes(StandardCharsets.UTF_8);
    }

    /** A PDF of A4 pages, each saying "<text> page <n>" */
    public static byte[] pdf(String text, int pages) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document document = new Document(PageSize.A4);
            PdfWriter.getInstance(document, out);
            document.open();
            for (int page = 1; page <= pages; page++) {
                if (page > 1) {
                    document.newPage();
                }
                document.add(new Paragraph(text + " page " + page));
            }
            document.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The text of one page of a PDF, from 1 */
    public static String textOf(byte[] pdf, int page) {
        try {
            PdfReader reader = new PdfReader(pdf);
            try {
                return PdfTextExtractor.getTextFromPage(reader, page);
            } finally {
                reader.close();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether a PDF carries the test-data marker in its document information */
    public static boolean isMarked(byte[] pdf) {
        try {
            PdfReader reader = new PdfReader(pdf);
            try {
                return TestDataPdfMark.isMarked(reader);
            } finally {
                reader.close();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
