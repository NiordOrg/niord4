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

import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Checks the settings that hold an address, when they are saved ({@link SettingValueCheck}): each takes an http or
 * https address with a host. The links in mails, the pictures of mails and PDFs, the maps and the help buttons are
 * built from these addresses as text, so an address of another form would break them all at once.
 *
 * <p>Only the form is checked, and no name is looked up: {@code http}, {@code localhost} and a host inside the
 * deployment's own network are addresses a development machine and a cluster use. A refusal never repeats the value,
 * which may hold a password.
 */
@Component
public class SettingAddress implements SettingValueCheck {

    /** What the address of a setting may hold besides its scheme, host, port and path */
    enum Form {

        /** The server's own address: paths are appended to it, so it has no query, and it is never empty */
        REQUIRED_BASE,

        /** An address paths are appended to, so it has no query; empty when there is none */
        BASE,

        /** An address that may have a query, such as a chart service's; empty when there is none */
        WITH_QUERY,

        /**
         * A map tile address, with the places of the tile's numbers ({@code {z}}, {@code {x}}, {@code {y}}) and
         * perhaps a range of hosts ({@code {a-c}}); it may have a query and may leave the scheme out
         * ({@code //host/...}), as the maps read it; empty for the default
         */
        TILES
    }

    /** The settings that hold an address, each with its form */
    static final Map<String, Form> FORMS = Map.of(
            "baseUri", Form.REQUIRED_BASE,
            "adminAppUrl", Form.BASE,
            "documentationUrl", Form.BASE,
            "wmsProvider", Form.WITH_QUERY,
            "osmUrl", Form.TILES,
            "openSeaMapUrl", Form.TILES);

    /** The places a map tile address holds: a number of the tile, or a range of hosts */
    private static final Pattern TILE_PLACE =
            Pattern.compile("\\{(?:-?[xyz]|[a-z]-[a-z]|[0-9]+-[0-9]+)}", Pattern.CASE_INSENSITIVE);

    /** {@inheritDoc} */
    @Override
    public String refusal(String key, Object value) {
        Form form = FORMS.get(key);
        return form == null ? null : refusal(key, value, form);
    }

    /**
     * Returns why the value is no address of the form
     *
     * @param key   the setting's key
     * @param value the value
     * @param form  the form
     * @return the refusal, which does not hold the value, or null when the value is an address of the form
     */
    static String refusal(String key, Object value, Form form) {
        if (SettingsService.isBlank(value)) {
            return form == Form.REQUIRED_BASE ? key + " takes " + takes(form) + ", not an empty value" : null;
        }
        return isAddress(value.toString(), form) ? null : key + " takes " + takes(form);
    }

    /** What a setting of the form takes, for the refusal */
    private static String takes(Form form) {
        return "an http or https address with a host, such as " + switch (form) {
            case REQUIRED_BASE, BASE -> "https://niord.example.org, without a user name, a query or a fragment";
            case WITH_QUERY -> "https://charts.example.org/wms, without a user name or a fragment";
            case TILES -> "https://tiles.example.org/{z}/{x}/{y}.png, without a user name or a fragment";
        };
    }

    /** Whether the text is an address of the form */
    private static boolean isAddress(String text, Form form) {
        if (form == Form.TILES) {
            text = TILE_PLACE.matcher(text).replaceAll("0");
            if (text.startsWith("//")) {
                text = "https:" + text;
            }
        }
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            return false;
        }
        return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost() != null
                && uri.getRawUserInfo() == null
                && uri.getRawFragment() == null
                && (uri.getRawQuery() == null || form == Form.WITH_QUERY || form == Form.TILES);
    }
}
