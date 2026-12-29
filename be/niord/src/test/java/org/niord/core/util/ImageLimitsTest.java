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
package org.niord.core.util;

import org.junit.jupiter.api.Test;
import org.niord.core.util.ImageLimits.ImageTooLargeException;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageLimits}: a picture's size is read from its header, one above a limit is refused before a pixel of it is
 * decoded, and one within the limits is decoded, subsampled when it is much larger than the box it is for. The limits
 * are small here, so no test makes a large picture.
 */
class ImageLimitsTest {

    /** At most 5,000 pixels, and 100 on a side */
    private static final ImageLimits SMALL = new ImageLimits(5_000, 100);

    private static byte[] image(String format, int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out), format);
        return out.toByteArray();
    }

    private static ImageInputStream stream(byte[] bytes) {
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
    }

    /** A PNG cut off after its header: its size can be read, and a decode would fail with another exception */
    private static byte[] headerOnly(int width, int height) throws IOException {
        return Arrays.copyOf(image("png", width, height), 40);
    }

    @Test
    void aPictureAboveALimitIsRefusedFromItsHeader() throws Exception {
        byte[] tooManyPixels = headerOnly(90, 90);
        byte[] tooWide = headerOnly(101, 10);
        byte[] tooHigh = headerOnly(10, 101);
        for (byte[] picture : new byte[][] { tooManyPixels, tooWide, tooHigh }) {
            assertThrows(ImageTooLargeException.class, () -> SMALL.check(stream(picture)));
            assertThrows(ImageTooLargeException.class, () -> SMALL.decode(stream(picture)));
            assertThrows(ImageTooLargeException.class, () -> SMALL.decodeFor(stream(picture), 10));
        }
    }

    @Test
    void theRefusalNamesThePicturesSizeAndTheLimits() throws Exception {
        ImageTooLargeException e = assertThrows(ImageTooLargeException.class,
                () -> SMALL.check(stream(headerOnly(101, 10))));

        assertEquals("The picture is too large: it is 101 x 10 pixels, and at most 100 pixels on a side and 5000 pixels"
                + " in all are accepted", e.getMessage());
    }

    @Test
    void aPictureAtTheLimitsPasses() throws Exception {
        assertTrue(SMALL.check(stream(image("png", 100, 50))));
    }

    @Test
    void theUsualFormatsAreDecodedWhole() throws Exception {
        for (String format : new String[] { "png", "jpg", "gif" }) {
            BufferedImage decoded = SMALL.decode(stream(image(format, 60, 40))).orElseThrow();
            assertEquals(60, decoded.getWidth(), format);
            assertEquals(40, decoded.getHeight(), format);
        }
    }

    @Test
    void aPictureMuchLargerThanItsBoxIsDecodedSubsampledAndKeepsItsOwnSize() throws Exception {
        ImageLimits.Decoded large = SMALL.decodeFor(stream(image("png", 100, 50)), 5).orElseThrow();
        assertTrue(large.subsampled());
        assertEquals(20, large.image().getWidth(), "every fifth pixel: 100 / (5 * 4)");
        assertEquals(100, large.width());
        assertEquals(50, large.height());

        ImageLimits.Decoded small = SMALL.decodeFor(stream(image("png", 30, 20)), 10).orElseThrow();
        assertFalse(small.subsampled(), "a picture of a few times the box is decoded whole");
        assertEquals(30, small.image().getWidth());
    }

    @Test
    void bytesThatAreNoPictureHaveNoReader() throws Exception {
        byte[] text = "this is no picture".getBytes(StandardCharsets.UTF_8);
        assertFalse(SMALL.check(stream(text)));
        assertTrue(SMALL.decode(stream(text)).isEmpty());
        assertTrue(SMALL.decodeFor(stream(text), 10).isEmpty());
        assertFalse(SMALL.check(null), "ImageIO answers null when it can open no stream");
    }

    @Test
    void theStreamIsClosedWhetherThePictureIsTakenOrRefused() throws Exception {
        for (byte[] picture : new byte[][] { image("png", 10, 10), headerOnly(101, 10), new byte[] { 1, 2, 3 } }) {
            ImageInputStream in = stream(picture);
            try {
                SMALL.check(in);
            } catch (ImageTooLargeException expected) {
                // The refused one
            }
            assertThrows(IOException.class, in::close, "a closed stream refuses a second close");
        }
    }
}
