/*
 * Copyright 2016 Danish Maritime Authority.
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

import jakarta.mail.Address;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.apache.commons.lang3.StringUtils;

import java.io.UnsupportedEncodingException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Instantiated with a comma-separated list of valid recipients, this class can
 * be used to filter an array of mail recipients into valid recipients.
 * <p>
 *     If the special token "ALL" is used as the {@code validMailRecipients}
 *     parameter, then allValid recipients are valid. Use this in production.
 * </p>
 * <p>
 *     If the special token "LOG" is used as the {@code validMailRecipients}
 *     parameter, then mails will only be logged, not actually sent.
 * </p>
 * <p>
 *     Otherwise, if an invalid recipient is encountered, the first mail address
 *     in the {@code validMailRecipients} list is used instead.
 * </p>
 * <p>
 *     A value that is none of these ({@link #isValid}), such as a mistyped "LOG", counts as "LOG":
 *     it names no address a mail could go to, so no mail is sent.
 * </p>
 */
class ValidMailRecipients {

    public static final String ALL_RECIPIENTS_VALID_TOKEN = "ALL";
    public static final String LOG_VALID_TOKEN = "LOG";

    private Set<String> validAddresses = new LinkedHashSet<>();
    private boolean allValid;
    private boolean simulate;

    /**
     * Constructor
     * @param validMailRecipients "ALL", "LOG" or a comma-separated list of valid recipients; any other value
     *                            counts as "LOG"
     */
    public ValidMailRecipients(String validMailRecipients) {
        String value = StringUtils.trimToEmpty(validMailRecipients);
        if (ALL_RECIPIENTS_VALID_TOKEN.equalsIgnoreCase(value)) {
            allValid = true;
        } else if (LOG_VALID_TOKEN.equalsIgnoreCase(value) || !isValid(value)) {
            allValid = true;
            simulate = true;
        } else {
            for (String r : value.split(",")) {
                validAddresses.add(r.trim().toLowerCase());
            }
        }
    }

    /**
     * Returns whether the value is "ALL" or "LOG", in any case, or a comma-separated list where every part is a full
     * e-mail address. Spaces around the value and its parts are allowed, and so is a comma at the end. An address
     * with a name ("Name &lt;address&gt;") is no part of a list: the filter compares the address alone.
     *
     * @param validMailRecipients the value
     * @return whether the filter can use it; an empty value is not valid
     */
    static boolean isValid(String validMailRecipients) {
        String value = StringUtils.trimToEmpty(validMailRecipients);
        if (ALL_RECIPIENTS_VALID_TOKEN.equalsIgnoreCase(value) || LOG_VALID_TOKEN.equalsIgnoreCase(value)) {
            return true;
        }
        String[] parts = value.split(",");
        return parts.length > 0 && Arrays.stream(parts).allMatch(part -> isAddress(part.trim()));
    }

    /** Whether the text is one full e-mail address and nothing else, by the rule the filter holds a recipient to */
    private static boolean isAddress(String text) {
        try {
            InternetAddress address = new InternetAddress(text);
            address.validate();
            return text.contains("@") && text.equals(address.getAddress());
        } catch (AddressException e) {
            return false;
        }
    }

    /**
     * Returns if sending emails should only be simulated
     * @return if sending emails should only be simulated
     */
    public boolean simulate() {
        return simulate;
    }

    /**
     * Filters the address and ensures that it is a valid address
     * @param addr the address to filter
     * @return the valid address
     */
    public Address filter(String addr) throws AddressException {

        // Check that it can be parsed as a single email address
        InternetAddress addrs[] = InternetAddress.parse(addr);
        if (addrs.length != 1) {
            throw new AddressException("Invalid recipient: " + addr);
        }

        return filter(addrs[0]);
    }

    /**
     * Filters the address and ensures that it is a valid address
     * @param addr the address to filter
     * @return the valid address
     */
    public Address filter(InternetAddress addr) throws AddressException {

        if (addr == null) {
            throw new AddressException("Undefined recipient");
        }

        addr.validate();

        if (reachesItself(addr)) {
            return addr;

        } else {
            // Return the first valid email address
            try {
                return new InternetAddress(validAddresses.iterator().next(), "(" + addr + ")");
            } catch (UnsupportedEncodingException e) {
                throw new AddressException("Invalid recipient with no substitute address: " + addr);
            }
        }
    }

    /**
     * Whether {@link #filter(InternetAddress)} redirects the address to the first listed address: a valid address that
     * a list of addresses does not name. Under ALL and LOG no address is redirected, and an address that is not valid
     * is not redirected either: the filter refuses it. The filter decides by the same rule.
     *
     * @param addr the address to check
     * @return whether the filter redirects the address
     */
    public boolean redirects(InternetAddress addr) {
        if (addr == null) {
            return false;
        }
        try {
            addr.validate();
        } catch (AddressException e) {
            return false;
        }
        return !reachesItself(addr);
    }

    /** Whether a valid address is let through as it is: always under ALL and LOG, and under a list when it is listed */
    private boolean reachesItself(InternetAddress addr) {
        return allValid || validAddresses.contains(addr.getAddress().toLowerCase());
    }
}
