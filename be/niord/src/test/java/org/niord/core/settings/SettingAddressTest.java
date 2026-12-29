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
package org.niord.core.settings;

import org.junit.jupiter.api.Test;
import org.niord.core.defaults.DefaultSettings;
import org.niord.core.settings.SettingAddress.Form;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tier-1 tests for {@link SettingAddress}, the check of the settings that hold an address: which forms a save takes
 * and refuses for each kind of address, that a refusal never repeats the value, and that every address of the base
 * product's settings file passes its own check.
 */
class SettingAddressTest {

    private final SettingAddress check = new SettingAddress();

    private void accepted(String key, String... values) {
        for (String value : values) {
            assertNull(check.refusal(key, value), key + " takes " + value);
        }
    }

    private void refused(String key, String... values) {
        for (String value : values) {
            String refusal = check.refusal(key, value);
            assertNotNull(refusal, key + " refuses " + value);
            assertTrue(refusal.startsWith(key + " takes an http or https address with a host"), refusal);
        }
    }

    /** What a development machine, a cluster and a deployment use */
    private static final String[] BASE_ADDRESSES = {
            "https://niord.example.org", "https://niord.example.org/", "https://niord.example.org:8443/niord",
            "HTTPS://niord.example.org", "http://localhost:8888", "http://127.0.0.1:4200", "http://[::1]:8080",
            "http://niord-app:8080", "http://10.1.2.3"};

    private static final String[] NO_ADDRESSES = {
            "niord.example.org", "//niord.example.org", "/niord", "https://", "https:///niord", "https:niord",
            "ftp://niord.example.org", "file:///srv/niord", "javascript:void(0)", "https://niord example.org",
            " https://niord.example.org", "https://user@niord.example.org", "https://user:word@niord.example.org",
            "https://niord.example.org/#top", "https://niord.example.org#", "https://${host}/", "${baseUri}"};

    @Test
    void theAddressesPathsAreAppendedToTakeAPlainAddress() {
        for (String key : List.of("baseUri", "adminAppUrl", "documentationUrl")) {
            accepted(key, BASE_ADDRESSES);
            refused(key, NO_ADDRESSES);
            refused(key, "https://niord.example.org?a=b", "https://niord.example.org/?");
        }
    }

    @Test
    void theChartServicesAddressMayHaveAQuery() {
        accepted("wmsProvider", BASE_ADDRESSES);
        accepted("wmsProvider", "https://charts.example.org/wms?map=sea&version=1.3.0");
        refused("wmsProvider", NO_ADDRESSES);
    }

    @Test
    void aTileAddressHoldsThePlacesOfTheTilesNumbersAndARangeOfHosts() {
        for (String key : List.of("osmUrl", "openSeaMapUrl")) {
            accepted(key, "https://tiles.example.org/{z}/{x}/{y}.png", "https://{a-c}.tiles.example.org/{z}/{x}/{-y}.png",
                    "https://t{1-12}.example.org/{z}/{x}/{y}.png", "http://127.0.0.1:9/{z}/{x}/{y}.png",
                    "https://tiles.example.org/{z}/{x}/{y}.png?key=abc", "//tiles.example.org/{z}/{x}/{y}.png");
            refused(key, "tiles.example.org/{z}/{x}/{y}.png", "ftp://tiles.example.org/{z}/{x}/{y}.png",
                    "https://user:word@tiles.example.org/{z}/{x}/{y}.png", "https://tiles.example.org/${name}/{z}/{x}/{y}.png",
                    "https://tiles.example.org/{z}/{x}/{y}.png#a", "/{z}/{x}/{y}.png");
        }
    }

    @Test
    void onlyTheServersOwnAddressIsNeverEmpty() {
        for (String key : SettingAddress.FORMS.keySet()) {
            for (String empty : new String[]{null, "", "  "}) {
                if (key.equals("baseUri")) {
                    assertNotNull(check.refusal(key, empty), "an empty baseUri is refused");
                } else {
                    assertNull(check.refusal(key, empty), key + " may be empty");
                }
            }
        }
    }

    @Test
    void aRefusalNeverRepeatsTheValue() {
        for (String key : SettingAddress.FORMS.keySet()) {
            for (String value : List.of("https://user:xyzzy@niord.example.org", "https://user:xyzzy@niord example.org",
                    "ftp:user:xyzzy@niord.example.org", "https://niord.example.org/?word=xyzzy#a")) {
                String refusal = check.refusal(key, value);
                assertNotNull(refusal, key + ": " + value);
                assertFalse(refusal.contains("xyzzy"), refusal);
            }
        }
    }

    @Test
    void anotherSettingIsNotChecked() {
        assertNull(check.refusal("organisation", "not an address"));
        assertNull(check.refusal("mapImageSize", 256));
    }

    /** Every key is a declared setting the Settings page edits, and what the base product ships passes its own check */
    @Test
    void theBaseProductsOwnAddressesPass() {
        DefaultSettings defaults = DefaultSettings.read(getClass().getClassLoader());
        SettingAddress.FORMS.forEach((key, form) -> {
            SettingsCatalog.Entry entry = defaults.entry(key);
            assertNotNull(entry, key + " is a declared setting");
            assertTrue(entry.editable(), key + " is editable");
            assertNull(check.refusal(key, entry.codeDefault()), key + ": the default in the code");
            assertNull(check.refusal(key, entry.baseValue()), key + ": the base product's settings file");
            assertNull(check.refusal(key, defaults.defaultValue(key)), key + ": the default in force");
        });
        assertEquals(Form.REQUIRED_BASE, SettingAddress.FORMS.get("baseUri"));
    }
}
