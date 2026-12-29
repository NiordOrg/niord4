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
import org.niord.core.util.LimitedInputStream.LimitException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** {@link LimitedInputStream}: the read that passes the number of bytes, or the deadline, fails */
class LimitedInputStreamTest {

    private static InputStream bytes(int length) {
        return new ByteArrayInputStream(new byte[length]);
    }

    @Test
    void aSourceUpToTheLimitIsReadWhole() throws IOException {
        assertEquals(10, new LimitedInputStream(bytes(10), 10).readAllBytes().length);
    }

    @Test
    void aSourceAboveTheLimitFailsHoweverItIsRead() throws IOException {
        assertThrows(LimitException.class, () -> new LimitedInputStream(bytes(11), 10).readAllBytes());

        LimitedInputStream byteByByte = new LimitedInputStream(bytes(3), 2);
        byteByByte.read();
        byteByByte.read();
        assertThrows(LimitException.class, byteByByte::read);

        assertThrows(LimitException.class, () -> new LimitedInputStream(bytes(11), 10).skip(11),
                "bytes passed over are counted too");
    }

    @Test
    void theEndOfTheSourceIsNotCounted() throws IOException {
        LimitedInputStream in = new LimitedInputStream(bytes(1), 1);
        in.read();
        assertEquals(-1, in.read());
        assertEquals(-1, in.read(new byte[4], 0, 4));
    }

    @Test
    void aReadAfterTheDeadlineFails() throws IOException {
        long now = System.nanoTime();
        assertEquals(5, new LimitedInputStream(bytes(5), 10, now + 60_000_000_000L).readAllBytes().length);
        assertThrows(LimitException.class, () -> new LimitedInputStream(bytes(5), 10, now - 1).readAllBytes());
    }

    @Test
    void bytesCannotBeReadAgainUncounted() {
        LimitedInputStream in = new LimitedInputStream(bytes(5), 10);
        assertFalse(in.markSupported());
        assertThrows(IOException.class, in::reset);
    }
}
