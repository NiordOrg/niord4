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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A stream that gives at most a number of bytes and, when it has a deadline, only until then; the read that passes
 * either fails with a {@link LimitException}. What is counted is what is read, whatever length the source declares.
 */
public class LimitedInputStream extends FilterInputStream {

    private final long maxBytes;

    /** When reading must have ended, on the clock of {@link System#nanoTime()}; null for no deadline */
    private final Long deadlineNanos;

    private long count;

    /**
     * A stream without a deadline.
     *
     * @param in the source, closed with this stream
     * @param maxBytes the most bytes it may give
     */
    public LimitedInputStream(InputStream in, long maxBytes) {
        this(in, maxBytes, null);
    }

    /**
     * A stream with a deadline, which is looked at after each read: a source that is silent is bounded by its own
     * read timeout.
     *
     * @param in the source, closed with this stream
     * @param maxBytes the most bytes it may give
     * @param deadlineNanos when reading must have ended, on the clock of {@link System#nanoTime()}; null for none
     */
    public LimitedInputStream(InputStream in, long maxBytes, Long deadlineNanos) {
        super(in);
        this.maxBytes = maxBytes;
        this.deadlineNanos = deadlineNanos;
    }

    @Override
    public int read() throws IOException {
        int b = super.read();
        count(b < 0 ? 0 : 1);
        return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        int n = super.read(b, off, len);
        count(Math.max(0, n));
        return n;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = super.skip(n);
        count(skipped);
        return skipped;
    }

    /** Not supported: bytes read again would be counted twice */
    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public void mark(int readLimit) {
        // Not supported
    }

    @Override
    public void reset() throws IOException {
        throw new IOException("mark/reset not supported");
    }

    /**
     * Counts the bytes of one read, and fails when a limit is passed.
     *
     * @param n the bytes just read, 0 at the end of the stream
     * @throws IOException when a limit is passed
     */
    protected void count(long n) throws IOException {
        count += n;
        if (count > maxBytes) {
            throw new LimitException("More than " + maxBytes + " bytes");
        }
        if (deadlineNanos != null && System.nanoTime() - deadlineNanos > 0) {
            throw new LimitException("Not read to its end in the time allowed");
        }
    }

    /** The stream passed a limit */
    public static class LimitException extends IOException {
        LimitException(String message) {
            super(message);
        }
    }
}
