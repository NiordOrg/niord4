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
package org.niord.core;

import io.restassured.http.ContentType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.niord.core.settings.Setting;
import org.niord.core.settings.SettingsRefresher;
import org.niord.core.settings.SettingsService;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether the running deployment is not production ({@link NiordApp#isNonProduction()}), the one fact the test-data
 * label and the test banners of both frontends follow, follows the {@code mode} setting under a running server: a save
 * on the Settings page, and another node's save found by the poll. A node whose mode an environment variable or system
 * property sets stays as it says whatever is saved.
 *
 * <p>The suite runs in mode {@code production}, from the test settings file's row, and every test here commits: each
 * puts the row, and with it the field, back in a finally block, so no other class sees another mode.
 */
class NiordAppModeITTest extends ITTest {

    private static final String MODE = "mode";

    @Autowired
    NiordApp app;

    @Autowired
    SettingsService settingsService;

    @Autowired
    SettingsRefresher settingsRefresher;

    @PersistenceContext
    EntityManager em;

    @Test
    void theSuiteRunsInProductionAsItsStoredRowSays() {
        assertFalse(app.isNonProduction());
        assertEquals("production", app.getMode());
        assertEquals(NiordApp.ModeSource.STORED_ROW, app.getModeSource());
        given()
                .when().get("/rest/settings/web")
                .then().statusCode(200)
                .body("mode", is("production"))
                .body("nonProduction", is(false));
    }

    @Test
    void aSaveOnTheSettingsPageLabelsTheDeploymentAtOnce() {
        Object original = rowValue();
        try {
            put("test-p");

            assertTrue(app.isNonProduction(), "the label follows the saved mode, without a restart");
            assertEquals("test-p", app.getMode());
            given()
                    .when().get("/rest/settings/web")
                    .then().statusCode(200)
                    .body("mode", is("test-p"))
                    .body("nonProduction", is(true));

            put(" Production ");
            assertFalse(app.isNonProduction(), "production in any case and with spaces is production");
        } finally {
            put(original);
        }
        assertFalse(app.isNonProduction());
        assertEquals(original, app.getMode());
    }

    @Test
    void anotherNodesSaveIsFollowedAtThePoll() {
        settingsRefresher.pollForChanges();
        Object original = rowValue();
        try {
            saveAsAnotherNode("staging");
            assertFalse(app.isNonProduction(), "precondition: this node has not seen the save yet");

            settingsRefresher.pollForChanges();

            assertTrue(app.isNonProduction(), "the poll found the other node's save");
            assertEquals("staging", app.getMode());
        } finally {
            saveAsAnotherNode(original);
            settingsRefresher.pollForChanges();
        }
        assertFalse(app.isNonProduction());
    }

    @Test
    void aNodePinnedToProductionStaysProductionWhateverIsSaved() {
        Object original = rowValue();
        System.setProperty(MODE, "production");
        try {
            app.resolveMode(false);
            assertEquals(NiordApp.ModeSource.ENVIRONMENT, app.getModeSource());

            put("test");

            assertFalse(app.isNonProduction(), "the override wins over the saved row, as for every reader");
            assertEquals("production", app.getMode());
            app.resolveMode(false);
            assertFalse(app.isNonProduction(), "and a resolution reads the override, not the row");
        } finally {
            System.clearProperty(MODE);
            put(original);
            app.resolveMode(false);
        }
        assertFalse(app.isNonProduction());
        assertEquals(NiordApp.ModeSource.STORED_ROW, app.getModeSource());
    }

    // ------------------------------------------------------------------------------------------- //

    /** Saves the mode through the Settings page's endpoint, as a sysadmin */
    private void put(Object value) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("key", MODE);
        body.put("value", value);
        given().auth().oauth2(accessToken())
                .contentType(ContentType.JSON)
                .body(body)
                .when().put("/rest/settings/setting/" + MODE)
                .then().statusCode(200);
    }

    /** Writes the row behind this node's cache and raises the change count, as a save on another node does */
    private void saveAsAnotherNode(Object value) {
        Tx.requiringNew().run(() -> em.find(Setting.class, MODE).setValue(value));
        Tx.requiringNew().run(() -> {
            Setting count = em.find(Setting.class, SettingsRefresher.CHANGE_COUNT.getKey());
            Long before = count != null ? toLong(count.getValue()) : null;
            settingsService.writeState(SettingsRefresher.CHANGE_COUNT, (before != null ? before : 0L) + 1);
        });
    }

    private static Long toLong(Object value) {
        return value instanceof Number n ? Long.valueOf(n.longValue())
                : value == null || value.toString().isBlank() ? null : Long.valueOf(value.toString().trim());
    }

    private Object rowValue() {
        return Tx.requiringNew().call(() -> em.find(Setting.class, MODE).getValue());
    }
}
