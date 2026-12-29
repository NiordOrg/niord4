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

package org.niord.core.mail;

import org.apache.commons.lang3.StringUtils;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/**
 * Reads an address of the Mail Queue as it is stored: {@code name <address>}, or the address alone
 * ({@link IMailable#computeInternetAddress()}).
 * <p>
 * The name is stored as it was written, without quotes, so it may hold signs that mean something in a mail header: a
 * comma, a semicolon, a colon, an open bracket or a quote. Such a text is still one address with a name, and the
 * recipient gets the mail with the name shown as written. The stored form stays as it is, since stored senders and
 * recipients are found by comparing the text.
 */
final class StoredMailAddress {

    private StoredMailAddress() {
    }

    /**
     * Reads a stored address.
     * <p>
     * When the text ends in {@code <address>}, only that last part says where the mail goes, never the name before it.
     *
     * @param stored the address as stored
     * @return the address, its name encoded for a mail header
     * @throws AddressException if the text holds no single, valid address
     */
    static InternetAddress parse(String stored) throws AddressException {
        String text = withoutControlCharacters(stored);
        int start = text.endsWith(">") ? text.lastIndexOf('<') : -1;

        InternetAddress address;
        try {
            address = new InternetAddress(text);
            if (address.isGroup()) {
                throw new AddressException("A group, not a single address", text);
            }
            if (start >= 0 && !text.substring(start + 1, text.length() - 1).trim().equals(address.getAddress())) {
                throw new AddressException("The name holds an address of its own", text);
            }
        } catch (AddressException e) {
            if (start < 0) {
                throw e;
            }
            return withName(addressAlone(text.substring(start + 1, text.length() - 1).trim()),
                    text.substring(0, start).trim());
        }
        return withName(address, address.getPersonal());
    }

    /** A line break or another control character has no place in a mail header: a space takes its place */
    private static String withoutControlCharacters(String text) {
        return StringUtils.defaultString(text).replaceAll("\\p{Cc}+", " ").trim();
    }

    /** Reads the part in the angle brackets, which must be one address with a domain and nothing else */
    private static InternetAddress addressAlone(String text) throws AddressException {
        InternetAddress address = new InternetAddress(text, true);
        if (address.isGroup() || !text.equals(address.getAddress())) {
            throw new AddressException("Not a single address", text);
        }
        return address;
    }

    /**
     * Sets the name with the library's own method, which quotes and encodes it for the header. A name stored in its
     * encoded form is first readable here, so its control characters are taken out here too: the library keeps them.
     */
    private static InternetAddress withName(InternetAddress address, String name) throws AddressException {
        try {
            address.setPersonal(StringUtils.trimToNull(withoutControlCharacters(name)), StandardCharsets.UTF_8.name());
            return address;
        } catch (UnsupportedEncodingException e) {
            throw new AddressException("The name cannot be encoded", name);
        }
    }
}
