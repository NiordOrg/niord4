/*
 * Copyright 2017 Danish Maritime Authority.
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

import org.junit.jupiter.api.Test;
import org.niord.core.mail.Mail.MailRecipient;
import org.niord.core.mail.ScheduledMailRecipient.RecipientType;
import org.niord.core.mail.vo.ScheduledMailRecipientVo;

import jakarta.mail.Message;
import jakarta.mail.internet.InternetAddress;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link ScheduledMailRecipient}.
 *
 * <p>Pins the observable contract of the two converters:
 * <ul>
 *     <li>{@link ScheduledMailRecipient#toVo()} copies {@code address} and {@code recipientType}
 *         straight into a {@link ScheduledMailRecipientVo}.</li>
 *     <li>{@link ScheduledMailRecipient#toMailRecipient()} maps the local {@link RecipientType}
 *         to the corresponding {@link jakarta.mail.Message.RecipientType} and wraps the address
 *         in an {@code InternetAddress}, returning {@code null} when the address cannot be parsed.</li>
 * </ul>
 */
public class ScheduledMailRecipientTest {

    /* ------------------------------------------------------------------ */
    /* toVo()                                                             */
    /* ------------------------------------------------------------------ */

    @Test
    public void toVoCopiesAddressAndRecipientType() {
        String addr = "to-" + System.nanoTime() + "@example.com";
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.CC, addr);

        ScheduledMailRecipientVo vo = recipient.toVo();

        assertNotNull(vo);
        assertEquals(addr, vo.getAddress());
        // The enum reference is copied verbatim, not transformed.
        assertSame(RecipientType.CC, vo.getRecipientType());
    }

    @Test
    public void toVoPreservesTypeForEachRecipientType() {
        String addr = "any-" + System.nanoTime() + "@example.com";

        assertSame(RecipientType.TO, new ScheduledMailRecipient(RecipientType.TO, addr).toVo().getRecipientType());
        assertSame(RecipientType.CC, new ScheduledMailRecipient(RecipientType.CC, addr).toVo().getRecipientType());
        assertSame(RecipientType.BCC, new ScheduledMailRecipient(RecipientType.BCC, addr).toVo().getRecipientType());
    }

    @Test
    public void toVoCarriesNullAddressThrough() {
        // Behaviour: toVo() does no validation, so a null address is copied as-is.
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.TO, null);

        ScheduledMailRecipientVo vo = recipient.toVo();

        assertNull(vo.getAddress());
        assertSame(RecipientType.TO, vo.getRecipientType());
    }

    /* ------------------------------------------------------------------ */
    /* toMailRecipient() - type mapping + address                         */
    /* ------------------------------------------------------------------ */

    @Test
    public void toMailRecipientMapsToToJakartaTo() {
        String addr = "to-" + System.nanoTime() + "@example.com";
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.TO, addr);

        MailRecipient mr = recipient.toMailRecipient();

        assertNotNull(mr);
        assertSame(Message.RecipientType.TO, mr.getType());
        assertNotNull(mr.getAddress());
        assertEquals(addr, mr.getAddress().toString());
    }

    @Test
    public void toMailRecipientMapsCcToJakartaCc() {
        String addr = "cc-" + System.nanoTime() + "@example.com";
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.CC, addr);

        MailRecipient mr = recipient.toMailRecipient();

        assertNotNull(mr);
        assertSame(Message.RecipientType.CC, mr.getType());
        assertNotNull(mr.getAddress());
        assertEquals(addr, mr.getAddress().toString());
    }

    @Test
    public void toMailRecipientMapsBccToJakartaBcc() {
        String addr = "bcc-" + System.nanoTime() + "@example.com";
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.BCC, addr);

        MailRecipient mr = recipient.toMailRecipient();

        assertNotNull(mr);
        assertSame(Message.RecipientType.BCC, mr.getType());
        assertNotNull(mr.getAddress());
        assertEquals(addr, mr.getAddress().toString());
    }

    @Test
    public void toMailRecipientAddressIsInternetAddress() {
        // The wrapped Address is a jakarta.mail.internet.InternetAddress, as built by toMailRecipient().
        String addr = "inet-" + System.nanoTime() + "@example.com";
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.TO, addr);

        MailRecipient mr = recipient.toMailRecipient();

        assertNotNull(mr);
        assertEquals(jakarta.mail.internet.InternetAddress.class, mr.getAddress().getClass());
        assertEquals(addr, mr.getAddress().toString());
    }

    /* ------------------------------------------------------------------ */
    /* toMailRecipient() - unparseable address returns null               */
    /* ------------------------------------------------------------------ */

    @Test
    public void toMailRecipientReturnsNullForEmptyAddress() {
        // new InternetAddress("") throws AddressException ("Empty address"), which is caught and
        // turned into a null return value.
        ScheduledMailRecipient recipient = new ScheduledMailRecipient(RecipientType.TO, "");

        assertNull(recipient.toMailRecipient());
    }

    /* ------------------------------------------------------------------ */
    /* toMailRecipient() - signs in the name                              */
    /* ------------------------------------------------------------------ */

    private static InternetAddress read(String stored) {
        MailRecipient recipient = new ScheduledMailRecipient(RecipientType.TO, stored).toMailRecipient();
        return recipient == null ? null : (InternetAddress) recipient.getAddress();
    }

    /** The name is stored as it was written; whatever signs it holds, the mail goes to the address with that name. */
    @Test
    public void toMailRecipientReadsANameWithAnySigns() throws Exception {
        for (String name : List.of("Jensen, Kaj", "Port office; night watch", "Port office: night watch",
                "Kaj (harbour", "Kaj harbour)", "Kaj (harbour)", "Kaj [harbour", "Kaj <harbour", "Kaj > harbour",
                "Kaj \"the pilot", "Kaj \"the pilot\" Jensen", "K. Jensen", "Søren Ærø, Ålborg", "Kaj\\",
                "office@example.org, Kaj", "office@example.org", "Kaj <office@example.org>")) {
            InternetAddress address = read(name + " <kaj@example.com>");
            assertNotNull(address, name);
            assertEquals("kaj@example.com", address.getAddress(), name);
            assertEquals(name, address.getPersonal(), name);

            // What the mail's header says is read back as the same single address and name
            String header = address.toString();
            assertTrue(header.chars().allMatch(c -> c >= ' ' && c < 127), "encoded for the header: " + header);
            InternetAddress[] sent = InternetAddress.parse(header, true);
            assertEquals(1, sent.length, header);
            assertEquals("kaj@example.com", sent[0].getAddress(), header);
            assertEquals(name, sent[0].getPersonal(), header);
        }
    }

    /** Only one plain address in the angle brackets is taken: anything else gives no recipient, as before. */
    @Test
    public void toMailRecipientReturnsNullForAMalformedAddressBehindAName() {
        for (String email : List.of("", " ", "no-domain", "two@ats@example.com", "a@example.com, b@example.com",
                "team: a@example.com;", "spaces in@example.com")) {
            assertNull(read("Jensen, Kaj <" + email + ">"), email);
        }
        assertNull(read("Jensen, Kaj"));
        assertNull(read(null));
    }

    /** A line break in a stored name never reaches a mail header. */
    @Test
    public void toMailRecipientTakesLineBreaksOutOfTheName() {
        for (String name : List.of("Kaj\r\nJensen", "Jensen,\r\nKaj", "Jensen,\nKaj", "Jensen,\rKaj")) {
            InternetAddress address = read(name + " <kaj@example.com>");
            assertNotNull(address);
            assertEquals("kaj@example.com", address.getAddress());
            assertEquals(name.replaceAll("[\r\n]+", " "), address.getPersonal());
            assertFalse(address.toString().contains("\r") || address.toString().contains("\n"));
        }
    }

    /** A name stored in the encoded form of a mail header is cleaned as well, once it has been decoded. */
    @Test
    public void toMailRecipientTakesControlCharactersOutOfAnEncodedName() {
        for (String name : List.of("=?UTF-8?Q?Kaj=0D=0AJensen?=", "=?UTF-8?Q?Kaj=0AJensen?=",
                "=?UTF-8?Q?Kaj=0DJensen?=", "=?UTF-8?Q?Kaj=09Jensen?=", "=?UTF-8?B?S2FqDQpKZW5zZW4=?=",
                "=?UTF-8?Q?=0D=0AKaj_Jensen=0D=0A?=")) {
            InternetAddress address = read(name + " <kaj@example.com>");
            assertNotNull(address, name);
            assertEquals("kaj@example.com", address.getAddress(), name);
            assertEquals("Kaj Jensen", address.getPersonal(), name);
            assertTrue(address.toString().chars().noneMatch(Character::isISOControl), name);
        }

        // The same beside a sign that makes the name and the address be read apart
        InternetAddress address = read("Office, =?UTF-8?Q?Kaj=0D=0AJensen?= <kaj@example.com>");
        assertNotNull(address);
        assertEquals("kaj@example.com", address.getAddress());
        assertTrue(address.getPersonal().chars().noneMatch(Character::isISOControl));
        assertTrue(address.toString().chars().noneMatch(Character::isISOControl));
    }

    /** An encoded name without control characters is shown as it was written. */
    @Test
    public void toMailRecipientKeepsAnEncodedName() throws Exception {
        String stored = new InternetAddress("kaj@example.com", "Søren Ærø, Ålborg", "UTF-8").toString();
        InternetAddress address = read(stored);
        assertNotNull(address);
        assertEquals("kaj@example.com", address.getAddress());
        assertEquals("Søren Ærø, Ålborg", address.getPersonal());
    }

    /** A recipient is one address: a text that reads as a group of addresses gives none. */
    @Test
    public void toMailRecipientReturnsNullForAGroup() {
        for (String group : List.of("team: a@example.com;", "team: a@example.com, b@example.com;",
                "team: Kaj <a@example.com>;", "team:;")) {
            assertNull(read(group), group);
        }
    }
}
