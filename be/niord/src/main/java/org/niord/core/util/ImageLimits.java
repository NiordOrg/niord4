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

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Iterator;
import java.util.Optional;

/**
 * How large a picture the server decodes. A small file can declare a picture far larger than it holds, and decoding
 * it would allocate the whole raster, so the size is read from the picture's header and a picture above the limits is
 * refused before a pixel is decoded.
 *
 * @param maxPixels the most pixels a picture may have
 * @param maxSide the most pixels its width, and its height, may have
 */
public record ImageLimits(long maxPixels, int maxSide) {

    /** 100 megapixels, which covers camera photos and scanned charts */
    public static final long MAX_PIXELS = 100_000_000L;

    /** The long side of an A0 sheet (1,189 mm) scanned at 600 dpi is about 28,000 pixels */
    public static final int MAX_SIDE = 30_000;

    /** The limits of a picture somebody uploads */
    public static final ImageLimits UPLOADED = new ImageLimits(MAX_PIXELS, MAX_SIDE);

    /** A large picture is decoded subsampled to about this many times the size it is needed in */
    private static final int SUBSAMPLED_SIZE_FACTOR = 4;

    /**
     * Checks the size a picture's header declares, and decodes nothing.
     *
     * @param in the picture, which is closed; null, as ImageIO answers when it can open no stream, is no picture
     * @return whether there is a reader for the picture; false when the bytes are no picture
     * @throws ImageTooLargeException when the picture is above a limit
     * @throws IOException when the header cannot be read
     */
    public boolean check(ImageInputStream in) throws IOException {
        return read(in, reader -> true).isPresent();
    }

    /**
     * Decodes a whole picture that is within the limits.
     *
     * @param in the picture, which is closed; null is no picture
     * @return the picture, or empty when the bytes are no picture
     * @throws ImageTooLargeException when the picture is above a limit
     * @throws IOException when the picture cannot be decoded
     */
    public Optional<BufferedImage> decode(ImageInputStream in) throws IOException {
        return read(in, reader -> reader.read(0, reader.getDefaultReadParam()));
    }

    /**
     * Decodes a picture that is within the limits, to be shown in a box of the given size. Of a large picture only
     * every n-th pixel is decoded, so the raster stays a few times the box whatever the size of the picture; a
     * picture up to that size is decoded whole.
     *
     * @param in the picture, which is closed; null is no picture
     * @param boxSize the width and height, in pixels, of the box the picture is needed for
     * @return the picture, or empty when the bytes are no picture
     * @throws ImageTooLargeException when the picture is above a limit
     * @throws IOException when the picture cannot be decoded
     */
    public Optional<Decoded> decodeFor(ImageInputStream in, int boxSize) throws IOException {
        return read(in, reader -> {
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            ImageReadParam param = reader.getDefaultReadParam();
            int subsampling = Math.max(1, Math.max(width, height) / (boxSize * SUBSAMPLED_SIZE_FACTOR));
            if (subsampling > 1) {
                param.setSourceSubsampling(subsampling, subsampling, 0, 0);
            }
            BufferedImage image = reader.read(0, param);
            return image == null ? null : new Decoded(image, width, height, subsampling > 1);
        });
    }

    /** Finds the picture's reader, checks the declared size, and hands the reader on; both are closed afterwards */
    private <T> Optional<T> read(ImageInputStream in, ReaderCall<T> call) throws IOException {
        if (in == null) {
            return Optional.empty();
        }
        try (in) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                requireWithin(reader.getWidth(0), reader.getHeight(0));
                return Optional.ofNullable(call.apply(reader));
            } finally {
                reader.dispose();
            }
        }
    }

    private void requireWithin(int width, int height) throws ImageTooLargeException {
        if (width > maxSide || height > maxSide || (long) width * (long) height > maxPixels) {
            throw new ImageTooLargeException("The picture is too large: it is " + width + " x " + height
                    + " pixels, and at most " + maxSide + " pixels on a side and " + maxPixels
                    + " pixels in all are accepted");
        }
    }

    /** What is done with a reader whose picture is within the limits */
    @FunctionalInterface
    private interface ReaderCall<T> {
        T apply(ImageReader reader) throws IOException;
    }

    /**
     * A picture decoded for a box
     *
     * @param image the decoded raster, smaller than the picture when it was subsampled
     * @param width the picture's own width
     * @param height the picture's own height
     * @param subsampled whether only some of the pixels were decoded
     */
    public record Decoded(BufferedImage image, int width, int height, boolean subsampled) {
    }

    /** A picture whose header declares more than the limits; the message is a sentence for the person who sent it */
    public static class ImageTooLargeException extends IOException {
        ImageTooLargeException(String message) {
            super(message);
        }
    }
}
