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
package org.niord.core;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.settings.Setting;
import org.niord.core.settings.SettingChangedEvent;
import org.niord.core.settings.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Locale;

/**
 * Common settings and functionality for the Niord app
 */
@Component
@SuppressWarnings("unused")
public class NiordApp implements SmartInitializingSingleton {

    // The possible execution modes of Niord
    public enum ExecutionMode { DEVELOPMENT, TEST, PRODUCTION }

    /** What decided the mode the backend runs on */
    enum ModeSource {
        ENVIRONMENT("an environment variable or system property"),
        STORED_ROW("the stored setting"),
        SETTINGS_FILE("the settings file's default"),
        UNKNOWN("an unknown source, the lookup of the stored setting failed");

        private final String text;

        ModeSource(String text) {
            this.text = text;
        }
    }

    // Required, with no code default: the base product's settings file gives the generic deployable a neutral
    // value and every country's settings file sets its own
    private static final Setting ORGANISATION =
            new Setting("organisation", null)
                    .type(Setting.Type.String)
                    .description("The organisation of the service")
                    .editable(true)
                    .required(true);

    private static final Setting BASE_URI =
            new Setting("baseUri", "http://localhost:8080")
                    .description("The base application server URI")
                    .editable(true);

    private static final Setting ADMIN_APP_URL =
            new Setting("adminAppUrl", "")
                    .description("URL of the administration web app. Message links in mails and tweets point here, "
                            + "and a backend that does not serve the app itself redirects its root (/) here. "
                            + "Empty: the links use baseUri.")
                    .editable(true);

    // Required, with no code default, as the organisation; S-124 takes the warnings' nationality, ids and MRN from it
    private static final Setting COUNTRY =
            new Setting("country", null)
                    .type(Setting.Type.String)
                    .description("The country")
                    .editable(true)
                    .required(true);

    // PG5: SettingsService reads the settings files in its constructor and adds the keys a database lacks in
    // init(), at HIGHEST_PRECEDENCE, before any other ApplicationReadyEvent listener reads a setting. A read
    // before that (e.g. a @PostConstruct reader) resolves to the settings file's value and writes nothing. This
    // non-null ["en"] default is what a key no settings file sets resolves to; it matches the English fallback
    // in getLanguages().
    private static final Setting LANGUAGES =
            new Setting("modelLanguages", List.of("en"))
                    .description("The default message model languages")
                    .web(true)
                    .editable(true);

    private static final String MODE_DESCRIPTION = "The Niord execution mode: 'production' on a production "
            + "deployment. Any other value, such as 'test' or 'staging', is not production: the web apps show it on "
            + "a test banner, and public output is labelled as test data.";

    // Every mode but 'production' (trimmed, in any case; a blank mode counts as production) is a non-production
    // deployment (isNonProduction()): both frontends show a test banner with the mode's text, the public site in
    // front of mariners, and the backend labels what it sends to the public as test data. The settings file
    // (defaults/base/settings.json, or a country's) says 'test', so that a deployment that forgot its mode is
    // labelled rather than a test site passing as production. A production deployment sets mode=production by
    // environment, a system property or environment variable named like the key, which SettingsService honours
    // ahead of the stored row; a local run overrides it the same way (start-local.sh). getExecutionMode() reads the
    // same value as one of three named modes, for the templates.
    private static final Setting EXECUTION_MODE =
            new Setting("mode", "production")
                    .description(MODE_DESCRIPTION)
                    .editable(true)
                    .web(true);

    private static final Setting DEFAULT_LANGUAGE =
            new Setting("defaultLanguage", "en")
                    .description("The default UI and model text language")
                    .web(true)
                    .editable(true);

    private static final Logger log = LoggerFactory.getLogger(NiordApp.class);

    private final SettingsService settingsService;

    // The mode as resolved last (resolveMode()) and what decided it; null before anything did
    private volatile String mode;
    private volatile ModeSource modeSource;

    // Whether the deployment is not production: read on every use of the test-data label, so a plain field that
    // resolveMode() keeps current. False until a mode is known, and on a node whose mode an environment variable or
    // system property sets, the value of that from the constructor on.
    private volatile boolean nonProduction;

    // The mode as an @Setting field, for its refresh only: a save on the Settings page, a settings import and the
    // poll that follows another node's save set it again and publish a SettingChangedEvent when it changes, which
    // settingChanged() follows. Nothing reads it: injected before the database can be read, it may hold the
    // settings file's value for a while. The declaration is EXECUTION_MODE's, word for word.
    @org.niord.core.settings.annotation.Setting(value = "mode", defaultValue = "production",
            description = MODE_DESCRIPTION, web = true, editable = true)
    private volatile String modeSetting;

    NiordApp(SettingsService settingsService) {
        this.settingsService = settingsService;
        // Before the settings can be read, only an override decides
        String override = settingsService.override(EXECUTION_MODE.getKey());
        if (override != null) {
            mode = override;
            modeSource = ModeSource.ENVIRONMENT;
            nonProduction = isNonProductionMode(override);
        }
    }

    /**
     * Resolves the mode as soon as the database can be read, once every singleton exists and before the web server,
     * the scheduled jobs and the message listeners start: nothing is sent unlabelled from a non-production deployment
     * while the start-up completes. The settings are not complete yet (start-up adds the missing ones later), so a
     * mode without a row resolves to the settings file's value, as a read then does; {@link #logModeAtStart()}
     * resolves it again once they are.
     */
    @Override
    public void afterSingletonsInstantiated() {
        resolveMode(false);
    }

    /**
     * Resolves the mode again once the settings are complete, right after start-up has added the missing ones and
     * injected the settings fields again, and logs it
     */
    @Order(Ordered.HIGHEST_PRECEDENCE + 2)
    @EventListener(ApplicationReadyEvent.class)
    void logModeAtStart() {
        resolveMode(true);
    }

    /**
     * Resolves the mode again, and logs it, when it has changed under the running server: saved on the Settings page
     * or by a settings import on this node, or on another node and found by the poll
     *
     * @param event the changed setting
     */
    @EventListener
    void settingChanged(SettingChangedEvent event) {
        if (EXECUTION_MODE.getKey().equals(event.key())) {
            resolveMode(true);
        }
    }

    /**
     * Resolves the mode as every reader of the setting does ({@link SettingsService#getString}): an environment
     * variable or system property named {@code mode}, else the stored row, else the settings file's value; and sets
     * {@link #isNonProduction()} from it. An override is used without reading the database, so a node whose mode an
     * override sets is never anything else. A mode that cannot be read keeps the last one resolved; a mode that was
     * read is taken even when the lookup of what decided it fails, which then is {@link ModeSource#UNKNOWN}.
     *
     * @param report whether to log the mode, what decided it and whether the test-data label is on
     */
    synchronized void resolveMode(boolean report) {
        String key = EXECUTION_MODE.getKey();
        String resolved = settingsService.override(key);
        ModeSource source = ModeSource.ENVIRONMENT;
        if (resolved == null) {
            try {
                resolved = settingsService.getString(EXECUTION_MODE);
            } catch (RuntimeException e) {
                log.warn("The mode could not be read; test-data labelling stays {}: {}", onOff(nonProduction),
                        e.toString());
                return;
            }
            // What decided it is only named in the log line: a failed lookup does not lose the mode read
            try {
                source = settingsService.getSetting(key) != null ? ModeSource.STORED_ROW : ModeSource.SETTINGS_FILE;
            } catch (RuntimeException e) {
                source = ModeSource.UNKNOWN;
            }
        }
        mode = resolved;
        modeSource = source;
        nonProduction = isNonProductionMode(resolved);
        if (report) {
            String text = modeReport(resolved, source, nonProduction);
            if (source == ModeSource.ENVIRONMENT) {
                log.info(text);
            } else {
                log.warn(text);
            }
        }
    }

    /**
     * The start-up line: the mode, what decided it and whether the test-data label is on; for a mode no environment
     * variable or system property sets, that a deployment is expected to set it so
     */
    static String modeReport(String mode, ModeSource source, boolean nonProduction) {
        String text = "Execution mode is '" + mode + "', decided by " + source.text + ": test-data labelling is "
                + onOff(nonProduction);
        return source == ModeSource.ENVIRONMENT
                ? text
                : text + ". A deployment is expected to set its mode itself, by an environment variable or system "
                        + "property named mode (mode=production on a production deployment)";
    }

    private static String onOff(boolean on) {
        return on ? "ON" : "OFF";
    }

    // PORT: the Quarkus launcher entry point `int run(String...)` (QuarkusApplication)
    // was removed; the Spring Boot application class lives in the deployable module (niord-app, or a country's).

    /**
     * Returns the build version: the version of the niord-base library, which the build writes
     * ({@code 4.0.<run>} in a published build, {@code 4.0.0-SNAPSHOT} in a local one), see {@link NiordBaseVersion}
     * @return the build version, never blank
     */
    public String getBuildVersion() {
        return NiordBaseVersion.get();
    }

    /**
     * Returns the organisation responsible for this application
     * @return the organisation responsible for this application
     */
    public String getOrganisation() {
        return settingsService.getString(ORGANISATION);
    }

    /**
     * Returns the base URI used to access this application
     * @return the base URI used to access this application
     */
    public String getBaseUri() {
        return settingsService.getString(BASE_URI);
    }

    /**
     * Returns the URL of the administration web app, empty when none is configured
     * @return the URL of the administration web app
     */
    public String getAdminAppUrl() {
        return settingsService.getString(ADMIN_APP_URL);
    }

    /**
     * Returns the base URI that message links point at: the URL of the administration web app without
     * trailing slashes, or the base URI when no administration web app URL is configured
     * @return the base URI that message links point at
     */
    public String getMessageLinkBaseUri() {
        String adminAppUrl = StringUtils.stripEnd(StringUtils.trim(getAdminAppUrl()), "/");
        return StringUtils.isBlank(adminAppUrl) ? getBaseUri() : adminAppUrl;
    }

    /**
     * Returns the country
     * @return the country
     */
    public String getCountry() {
        return settingsService.getString(COUNTRY);
    }

    /**
     * Returns the list of languages supported by the MSI-NM application
     * @return the list of languages supported by the MSI-NM application
     */
    public String[] getLanguages() {
        @SuppressWarnings("unchecked")
        List<String> languages = (List<String>)settingsService.get(LANGUAGES);
        return (languages == null || languages.size() == 0)
                ? new String[]{"en"}
                : languages.toArray(new String[languages.size()]);
    }

    /**
     * Returns the list of languages supported by the MSI-NM application with the given language first
     * @return the list of languages supported by the MSI-NM application the given language first
     */
    public String[] getLanguages(String lang) {
        lang = getLanguage(lang);
        String[] languages = getLanguages();
        for (int x = 1; x < languages.length; x++) {
            if (languages[x].equals(lang)) {
                String temp = languages[0];
                languages[0] = languages[x];
                languages[x] = temp;
            }
        }
        return languages;
    }

    /**
     * Returns the default language
     * @return the default language
     */
    public String getDefaultLanguage() {
        String[] languages = getLanguages();
        String configured = settingsService.getString(DEFAULT_LANGUAGE);
        for (String supported : languages) {
            if (supported.equalsIgnoreCase(configured)) return supported;
        }
        return languages[0];
    }

    /**
     * Ensures that the given language is a supported language and
     * returns the default language if not
     * @param lang the language to check
     * @return the language if supported, otherwise the default language
     */
    public String getLanguage(String lang) {
        for (String l : getLanguages()) {
            if (l.equalsIgnoreCase(lang)) {
                return l;
            }
        }
        return getDefaultLanguage();
    }

    /**
     * Ensures that the given language is a supported language and
     * returns the default locale if not
     * @param lang the language to check
     * @return the associated locale if supported, otherwise the default locale
     */
    public Locale getLocale(String lang) {
        return new Locale(getLanguage(lang));
    }

    /**
     * Returns the execution mode of the Niord system
     * @return the execution mode of the Niord system
     */
    public ExecutionMode getExecutionMode() {
        String mode = settingsService.getString(EXECUTION_MODE);
        try {
            return ExecutionMode.valueOf(mode.toUpperCase());
        } catch (Exception ignored) {
        }
        // An unreadable mode is no reason to label the deployment as something it may not be
        return ExecutionMode.PRODUCTION;
    }

    /**
     * Returns the mode the backend runs on, as resolved last: the text of the {@code mode} setting, untrimmed, which
     * the web apps show on their test banner. Null before any mode was resolved, as when nothing sets one.
     * @return the mode, or null
     */
    public String getMode() {
        return mode;
    }

    /** What decided the mode resolved last, null before any was */
    ModeSource getModeSource() {
        return modeSource;
    }

    /**
     * Returns whether this is a non-production deployment, whose output to the public is labelled as test data
     * ({@link TestDataLabel}) and whose web apps show a test banner: whether its mode is not production
     * ({@link #isNonProductionMode}). A field read, kept current as the mode changes; false until a mode is known.
     * @return whether this is a non-production deployment
     */
    public boolean isNonProduction() {
        return nonProduction;
    }

    /**
     * Returns whether the mode is not production: trimmed, it is not empty and not {@code production} in any case. A
     * blank or missing mode counts as production; any other text ({@code test}, {@code staging}, {@code development}
     * and the like) does not.
     * @param mode the text of the mode setting, or null
     * @return whether the mode is not production
     */
    public static boolean isNonProductionMode(String mode) {
        String trimmed = StringUtils.trimToEmpty(mode);
        return !trimmed.isEmpty() && !trimmed.equalsIgnoreCase("production");
    }
}
