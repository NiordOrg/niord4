package org.niord.core;

import org.junit.jupiter.api.Test;
import org.niord.core.settings.Setting;
import org.niord.core.settings.SettingChangedEvent;
import org.niord.core.settings.SettingsService;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class NiordAppTest {
    @Test
    void defaultLanguageUsesTheCachedWebSettingIndependentlyOfModelOrder() {
        var settings = mock(SettingsService.class);
        when(settings.get(any(Setting.class))).thenReturn(List.of("en", "kl", "da"));
        when(settings.getString(any(Setting.class))).thenReturn("da");
        assertEquals("da", new NiordApp(settings).getDefaultLanguage());

        var setting = ArgumentCaptor.forClass(Setting.class);
        verify(settings).getString(setting.capture());
        assertEquals("defaultLanguage", setting.getValue().getKey());
        assertEquals("en", setting.getValue().getValue());
        assertTrue(setting.getValue().isCached());
        assertTrue(setting.getValue().isWeb());
        assertTrue(setting.getValue().isEditable());
        verify(settings, never()).peek(anyString());
    }

    @Test
    void unsupportedDefaultUsesTheFirstModelLanguage() {
        var settings = mock(SettingsService.class);
        when(settings.get(any(Setting.class))).thenReturn(List.of("da", "en", "kl"));
        when(settings.getString(any(Setting.class))).thenReturn("fr");
        assertEquals("da", new NiordApp(settings).getDefaultLanguage());
    }

    @Test
    void adminAppUrlIsAnEditableServerSideSettingReturnedAsConfigured() {
        var settings = linkSettings("https://admin.example.org/", "https://niord.example.org");
        assertEquals("https://admin.example.org/", new NiordApp(settings).getAdminAppUrl());

        var setting = ArgumentCaptor.forClass(Setting.class);
        verify(settings).getString(setting.capture());
        assertEquals("adminAppUrl", setting.getValue().getKey());
        assertEquals("", setting.getValue().getValue());
        assertTrue(setting.getValue().isEditable());
        assertFalse(setting.getValue().isWeb());
    }

    @Test
    void messageLinksPointAtTheAdminAppWithoutTrailingSlashes() {
        var app = new NiordApp(linkSettings(" https://admin.example.org// ", "https://niord.example.org"));
        assertEquals("https://admin.example.org", app.getMessageLinkBaseUri());
    }

    @Test
    void messageLinksUseTheBaseUriWhenNoAdminAppIsConfigured() {
        for (String adminAppUrl : new String[]{null, "", "  ", "/"}) {
            var app = new NiordApp(linkSettings(adminAppUrl, "https://niord.example.org"));
            assertEquals("https://niord.example.org", app.getMessageLinkBaseUri(),
                    "adminAppUrl '" + adminAppUrl + "' configures no administration web app");
        }
    }

    @Test
    void anUnconfiguredModeIsProductionAndShippedToTheBrowser() {
        // SettingsService.get persists the declared default when no row exists, so the default is
        // what a database nobody configured reads from then on
        var settings = mock(SettingsService.class);
        when(settings.getString(any(Setting.class))).thenAnswer(invocation ->
                String.valueOf(invocation.<Setting>getArgument(0).getValue()));
        assertEquals(NiordApp.ExecutionMode.PRODUCTION, new NiordApp(settings).getExecutionMode());

        var setting = ArgumentCaptor.forClass(Setting.class);
        verify(settings).getString(setting.capture());
        assertEquals("mode", setting.getValue().getKey());
        assertEquals("production", setting.getValue().getValue());
        assertTrue(setting.getValue().isWeb(), "both frontends read the mode from /rest/settings/web");
        assertTrue(setting.getValue().isEditable());
    }

    @Test
    void theConfiguredModeIsReadWhateverItsCase() {
        for (var mode : new String[][]{{"development", "DEVELOPMENT"}, {"Test", "TEST"}, {"PRODUCTION", "PRODUCTION"}}) {
            var settings = mock(SettingsService.class);
            when(settings.getString(any(Setting.class))).thenReturn(mode[0]);
            assertEquals(NiordApp.ExecutionMode.valueOf(mode[1]), new NiordApp(settings).getExecutionMode());
        }
    }

    @Test
    void anUnreadableModeIsProduction() {
        for (String mode : new String[]{null, "", "staging", "dev"}) {
            var settings = mock(SettingsService.class);
            when(settings.getString(any(Setting.class))).thenReturn(mode);
            assertEquals(NiordApp.ExecutionMode.PRODUCTION, new NiordApp(settings).getExecutionMode(),
                    "mode '" + mode + "' names no execution mode");
        }
    }

    @Test
    void everyModeButProductionIsNonProduction() {
        String[] production = {"production", "PRODUCTION", " production ", "Production", "", "   ", null};
        String[] nonProduction = {"test", "Test", "test-p", "staging", "development", " Test ", "dev", "prod"};
        for (String mode : production) {
            assertFalse(NiordApp.isNonProductionMode(mode), "mode '" + mode + "' is production");
        }
        for (String mode : nonProduction) {
            assertTrue(NiordApp.isNonProductionMode(mode), "mode '" + mode + "' is not production");
        }
    }

    @Test
    void beforeTheSettingsAreReadAnOverrideAloneDecides() {
        // A node whose mode an environment variable pins is never labelled, not even for a moment at start-up: the
        // settings file's 'test' is not consulted
        var pinned = mock(SettingsService.class);
        when(pinned.override("mode")).thenReturn("production");
        when(pinned.getString(any(Setting.class))).thenReturn("test");
        var production = new NiordApp(pinned);
        assertFalse(production.isNonProduction());
        assertEquals("production", production.getMode());
        assertEquals(NiordApp.ModeSource.ENVIRONMENT, production.getModeSource());

        var test = mock(SettingsService.class);
        when(test.override("mode")).thenReturn("test-p");
        assertTrue(new NiordApp(test).isNonProduction(), "a node pinned to a test mode is labelled from the start");

        // Without an override nothing is labelled until the mode is read
        var unpinned = mock(SettingsService.class);
        when(unpinned.getString(any(Setting.class))).thenReturn("test");
        var app = new NiordApp(unpinned);
        assertFalse(app.isNonProduction());
        assertNull(app.getMode());
        verify(unpinned, never()).getString(any(Setting.class));
    }

    @Test
    void aPinnedModeIsResolvedWithoutReadingTheDatabase() {
        var settings = mock(SettingsService.class);
        when(settings.override("mode")).thenReturn(" Production ");
        when(settings.getString(any(Setting.class))).thenReturn("test");
        var app = new NiordApp(settings);

        app.afterSingletonsInstantiated();
        app.resolveMode(true);

        assertFalse(app.isNonProduction());
        assertEquals(" Production ", app.getMode(), "the text as set, which the banner shows");
        assertEquals(NiordApp.ModeSource.ENVIRONMENT, app.getModeSource());
        verify(settings, never()).getString(any(Setting.class));
        verify(settings, never()).getSetting(anyString());
    }

    @Test
    void anUnpinnedModeIsTheStoredRowElseTheSettingsFilesValue() {
        var settings = mock(SettingsService.class);
        when(settings.getString(any(Setting.class))).thenReturn("staging");
        when(settings.getSetting("mode")).thenReturn(new Setting("mode", "staging"));
        var app = new NiordApp(settings);

        app.afterSingletonsInstantiated();

        assertTrue(app.isNonProduction());
        assertEquals("staging", app.getMode());
        assertEquals(NiordApp.ModeSource.STORED_ROW, app.getModeSource());
        var setting = ArgumentCaptor.forClass(Setting.class);
        verify(settings).getString(setting.capture());
        assertEquals("mode", setting.getValue().getKey(), "read as every reader of the setting reads it");

        // No row: the settings file's value, which start-up then writes to a new row
        when(settings.getSetting("mode")).thenReturn(null);
        when(settings.getString(any(Setting.class))).thenReturn("test");
        app.resolveMode(true);
        assertTrue(app.isNonProduction());
        assertEquals(NiordApp.ModeSource.SETTINGS_FILE, app.getModeSource());
    }

    @Test
    void aChangedModeIsFollowedAndOtherKeysAreNot() {
        var settings = mock(SettingsService.class);
        when(settings.getString(any(Setting.class))).thenReturn("production");
        when(settings.getSetting("mode")).thenReturn(new Setting("mode", "production"));
        var app = new NiordApp(settings);
        app.afterSingletonsInstantiated();
        assertFalse(app.isNonProduction());

        when(settings.getString(any(Setting.class))).thenReturn("test");
        app.settingChanged(new SettingChangedEvent("mailSender", true));
        assertFalse(app.isNonProduction(), "another key's change reads nothing");

        app.settingChanged(new SettingChangedEvent("mode", false));
        assertTrue(app.isNonProduction(), "a save found by the poll");
        assertEquals("test", app.getMode());

        when(settings.getString(any(Setting.class))).thenReturn("production");
        app.settingChanged(new SettingChangedEvent("mode", true));
        assertFalse(app.isNonProduction(), "a save on this node");
    }

    @Test
    void aModeThatCannotBeReadKeepsTheLastOneResolved() {
        var settings = mock(SettingsService.class);
        when(settings.getString(any(Setting.class))).thenReturn("test");
        var app = new NiordApp(settings);
        app.afterSingletonsInstantiated();
        assertTrue(app.isNonProduction());

        when(settings.getString(any(Setting.class))).thenThrow(new IllegalStateException("no database"));
        app.resolveMode(true);

        assertTrue(app.isNonProduction());
        assertEquals("test", app.getMode());
    }

    @Test
    void aModeReadIsTakenWhenOnlyTheLookupOfItsSourceFails() {
        var settings = mock(SettingsService.class);
        when(settings.getString(any(Setting.class))).thenReturn("production");
        when(settings.getSetting("mode")).thenReturn(new Setting("mode", "production"));
        var app = new NiordApp(settings);
        app.afterSingletonsInstantiated();
        assertFalse(app.isNonProduction());

        when(settings.getString(any(Setting.class))).thenReturn("test");
        when(settings.getSetting("mode")).thenThrow(new IllegalStateException("no database"));
        app.settingChanged(new SettingChangedEvent("mode", false));

        assertTrue(app.isNonProduction(), "the mode read is taken");
        assertEquals("test", app.getMode());
        assertEquals(NiordApp.ModeSource.UNKNOWN, app.getModeSource());
        assertTrue(NiordApp.modeReport("test", NiordApp.ModeSource.UNKNOWN, true).contains("unknown source"));
    }

    @Test
    void theStartUpLineSaysTheModeWhatDecidedItAndWhetherTheLabelIsOn() {
        String pinned = NiordApp.modeReport("production", NiordApp.ModeSource.ENVIRONMENT, false);
        assertTrue(pinned.contains("'production'") && pinned.contains("environment variable or system property")
                && pinned.endsWith("labelling is OFF"), pinned);

        String forgotten = NiordApp.modeReport("test", NiordApp.ModeSource.SETTINGS_FILE, true);
        assertTrue(forgotten.contains("'test'") && forgotten.contains("settings file")
                && forgotten.contains("labelling is ON")
                && forgotten.contains("expected to set its mode itself"), forgotten);

        String stored = NiordApp.modeReport("production", NiordApp.ModeSource.STORED_ROW, false);
        assertTrue(stored.contains("stored setting") && stored.contains("expected to set its mode itself"), stored);
    }

    @Test
    void buildVersionIsTheNiordBaseVersion() {
        // The build writes the version into niord-base.properties only; a resource nothing filters would
        // answer its placeholder on every build
        String version = new NiordApp(mock(SettingsService.class)).getBuildVersion();
        assertEquals(NiordBaseVersion.get(), version);
        assertFalse(version.isBlank());
        assertFalse(version.contains("${") || version.contains("@"), "an unreplaced placeholder: " + version);
    }

    /** Settings answering adminAppUrl and baseUri with the given values */
    private static SettingsService linkSettings(String adminAppUrl, String baseUri) {
        var settings = mock(SettingsService.class);
        when(settings.getString(any(Setting.class))).thenAnswer(invocation ->
                switch (invocation.<Setting>getArgument(0).getKey()) {
                    case "adminAppUrl" -> adminAppUrl;
                    case "baseUri" -> baseUri;
                    default -> null;
                });
        return settings;
    }
}
