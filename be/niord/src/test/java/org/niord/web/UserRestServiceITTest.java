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
package org.niord.web;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.niord.core.keycloak.KeycloakIntegrationService;
import org.niord.core.user.User;
import org.niord.test.ITTest;
import org.niord.test.NiordTestContainers;
import org.niord.test.Tx;
import org.niord.test.http.HttpStub;
import org.niord.test.http.KeycloakAdminStub;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Integration tests for {@link UserRestService}: the HTTP contract of the {@code /rest/users} endpoints,
 * with the authorization matrix exercised against a real Keycloak token.
 *
 * <p>The endpoints split into two role tiers:
 * <ul>
 *   <li>{@code /search} and {@code /search-emails} require the {@code user} role: they back the user and
 *       e-mail autocomplete fields. Their search is bounded (see {@code UserService.searchUsers}): a name
 *       shorter than two characters matches nothing, LIKE wildcards in it match only themselves, and at
 *       most 25 users are returned.</li>
 *   <li>{@code /all} (the whole user directory), {@code /kc-users}, {@code /kc-groups} and the
 *       {@code /kc-user/...} mutators require {@code admin}.</li>
 * </ul>
 *
 * <p>The bare testuser token carries no base role (its {@code user} is on {@code niord-nw}'s client), so the
 * USER-protected endpoints reject it (403) until a {@code NiordDomain} header lets the augmentor grant that
 * domain's roles. The sysadmin token's base roles ({@code sysadmin, admin, editor, user}) reach the USER- and
 * ADMIN-protected endpoints with the bare token directly.
 *
 * <p>The {@code search-emails} endpoint echoes the {@code name} query parameter back as the first entry when
 * it matches {@code UserService.EMAIL_PATTERN}, before appending any matched users. No users are seeded, so
 * that echo is the only deterministic, seed-independent assertion available for that endpoint.
 *
 * <p>The {@code kc-users}/{@code kc-groups} endpoints reach out to the Keycloak <em>admin</em> API, which is
 * unreachable from the test environment; the service swallows the resulting error and returns an empty list,
 * so those endpoints answer 200 with an empty body even though no admin call succeeded (the old system's
 * behaviour, kept). A group join or leave does not swallow it: the tests at the end point the service at an
 * {@link HttpStub} that refuses or fails, and the call answers 403, 404 or 502 with a sentence. A change of a group or
 * an account above the caller's own roles is refused by Niord itself, before Keycloak is asked for it: those tests
 * point the service at a {@link KeycloakAdminStub}, which received no write.
 *
 * <p>The one row a test here makes, Niord's own record of the user {@link #NEW_USER}, is removed in
 * {@link #cleanup()}, which is also a best-effort guard for any user ids accidentally created. All data
 * tokens use an {@code IT-REST-} prefix that never occurs in the seed data, keeping tests independent.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class UserRestServiceITTest extends ITTest {

    /** Keycloak user ids accidentally created via REST, removed best-effort in {@link #cleanup()}. */
    private final List<String> createdUserIds = new ArrayList<>();

    @Autowired
    KeycloakIntegrationService keycloakIntegrationService;

    @PersistenceContext
    EntityManager em;

    /** The service's own Keycloak URL while a test points it at a stub; put back in {@link #cleanup()} */
    private Object originalAuthServerUrl;

    @AfterEach
    void cleanup() {
        if (originalAuthServerUrl != null) {
            ReflectionTestUtils.setField(keycloakTarget(), "authServerUrl", originalAuthServerUrl);
            originalAuthServerUrl = null;
        }
        for (String userId : createdUserIds) {
            try {
                given().auth().oauth2(accessToken())
                        .delete("/rest/users/kc-user/" + userId);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        createdUserIds.clear();
        Tx.requiringNew().run(() -> em.createNamedQuery("User.findByUsername", User.class)
                .setParameter("username", NEW_USER).getResultList().forEach(em::remove));
    }

    // ------------------------------------------------------------------------------------------- //
    // USER endpoints — no token -> 401
    // ------------------------------------------------------------------------------------------- //

    @Test
    void allWithoutTokenIsUnauthorized() {
        given()
                .when().get("/rest/users/all")
                .then().statusCode(401);
    }

    @Test
    void searchWithoutTokenIsUnauthorized() {
        given()
                .queryParam("name", "IT-REST-anything")
                .when().get("/rest/users/search")
                .then().statusCode(401);
    }

    @Test
    void searchEmailsWithoutTokenIsUnauthorized() {
        given()
                .queryParam("name", "it-rest-anything@example.com")
                .when().get("/rest/users/search-emails")
                .then().statusCode(401);
    }

    // ------------------------------------------------------------------------------------------- //
    // USER endpoints — authenticated-but-insufficient-role -> 403
    // ------------------------------------------------------------------------------------------- //

    @Test
    void allAsPlainUserIsForbidden() {
        // /all lists every user's name and e-mail across all domains, so it is ADMIN, not USER: the
        // testuser identity holds 'user' (granted through the NiordDomain header) and nothing above it.
        given().auth().oauth2(accessToken("user"))
                .header("NiordDomain", "niord-nw")
                .when().get("/rest/users/all")
                .then().statusCode(403);
    }

    @Test
    void allAsEditorIsForbidden() {
        given().auth().oauth2(accessToken("editor"))
                .header("NiordDomain", "niord-nw")
                .when().get("/rest/users/all")
                .then().statusCode(403);
    }

    @Test
    void allAsAdminReturnsJsonArray() {
        // The bare testadmin token carries 'admin' on the base client, which is all /all requires.
        given().auth().oauth2(accessToken("admin"))
                .when().get("/rest/users/all")
                .then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(0));
    }

    @Test
    void searchEmailsWithBareTokenButNoDomainIsForbidden() {
        // search-emails is @RolesAllowed("user"). testuser holds 'user' only on niord-nw's client, so
        // without a NiordDomain header to trigger the role-chain augmentor its bare token holds no role
        // and the authenticated request is rejected as forbidden.
        given().auth().oauth2(accessToken("user"))
                .queryParam("name", "it-rest-forbidden@example.com")
                .when().get("/rest/users/search-emails")
                .then().statusCode(403);
    }

    // ------------------------------------------------------------------------------------------- //
    // USER endpoints — succeed with token + NiordDomain header (augmentor grants the role chain)
    // ------------------------------------------------------------------------------------------- //

    @Test
    void allWithDomainReturnsJsonArray() {
        // The sysadmin token carries 'admin', so the ADMIN-protected endpoint is reachable (with or without
        // the header). No users are seeded and other tests may create rows, so only the shape (a JSON array)
        // is asserted, not an exact count.
        given().auth().oauth2(accessToken())
                .header("NiordDomain", "niord-nw")
                .when().get("/rest/users/all")
                .then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(0));
    }

    @Test
    void searchEmailsWithEmailNameEchoesNameVerbatim() {
        // searchEmails adds the 'name' verbatim as the first entry when it matches UserService.EMAIL_PATTERN,
        // before appending any matched users. No users are seeded, so the echoed email is the deterministic,
        // seed-independent outcome here.
        String email = "it-rest-echo@example.com";
        given().auth().oauth2(accessToken())
                .header("NiordDomain", "niord-nw")
                .queryParam("name", email)
                .when().get("/rest/users/search-emails")
                .then().statusCode(200)
                .body("$", hasItem(email));
    }

    @Test
    void searchEmailsWithNonEmailNameReturnsEmpty() {
        // A non-email name does not match EMAIL_PATTERN, so it is not echoed; with no seeded user matching
        // it either, the result is an empty list and must not contain the supplied string.
        String nonEmail = "notanemail";
        given().auth().oauth2(accessToken())
                .header("NiordDomain", "niord-nw")
                .queryParam("name", nonEmail)
                .when().get("/rest/users/search-emails")
                .then().statusCode(200)
                .body("size()", is(0))
                .body("$", not(hasItem(nonEmail)));
    }

    @Test
    void searchWithNoMatchingNameReturnsEmpty() {
        // No user matches the unique IT-REST token, so the search returns an empty array.
        given().auth().oauth2(accessToken())
                .header("NiordDomain", "niord-nw")
                .queryParam("name", "IT-REST-NoSuchUser")
                .when().get("/rest/users/search")
                .then().statusCode(200)
                .body("size()", is(0));
    }

    @Test
    void searchWithAOneCharacterNameReturnsEmpty() {
        // Below the two-character minimum the search matches nothing, however many users contain the
        // character. The name is echoed only when it is an e-mail address, which one character is not.
        given().auth().oauth2(accessToken("user"))
                .header("NiordDomain", "niord-nw")
                .queryParam("name", "e")
                .when().get("/rest/users/search")
                .then().statusCode(200)
                .body("size()", is(0));
    }

    @Test
    void searchWithWildcardsOnlyMatchesThemLiterally() {
        // '%' and '_' are matched as text, so a name made of wildcards is not a way to list every user.
        for (String wildcards : List.of("%%", "__", "%_")) {
            given().auth().oauth2(accessToken("user"))
                    .header("NiordDomain", "niord-nw")
                    .queryParam("name", wildcards)
                    .when().get("/rest/users/search")
                    .then().statusCode(200)
                    .body("size()", is(0));
        }
    }

    @Test
    void searchEmailsWithWildcardsOnlyReturnsEmpty() {
        given().auth().oauth2(accessToken("user"))
                .header("NiordDomain", "niord-nw")
                .queryParam("name", "%%")
                .when().get("/rest/users/search-emails")
                .then().statusCode(200)
                .body("size()", is(0));
    }

    // ------------------------------------------------------------------------------------------- //
    // ADMIN endpoints — no token -> 401
    // ------------------------------------------------------------------------------------------- //

    @Test
    void kcUsersWithoutTokenIsUnauthorized() {
        given()
                .when().get("/rest/users/kc-users")
                .then().statusCode(401);
    }

    @Test
    void kcGroupsWithoutTokenIsUnauthorized() {
        given()
                .when().get("/rest/users/kc-groups")
                .then().statusCode(401);
    }

    @Test
    void kcUserGroupsWithoutTokenIsUnauthorized() {
        given()
                .when().get("/rest/users/kc-user/IT-REST-no-such-user/kc-groups")
                .then().statusCode(401);
    }

    @Test
    void addKcUserWithoutTokenIsUnauthorized() {
        given().contentType(ContentType.JSON)
                .body(Map.of("username", "IT-REST-unauth-user"))
                .when().post("/rest/users/kc-user/")
                .then().statusCode(401);
    }

    @Test
    void updateKcUserWithoutTokenIsUnauthorized() {
        given().contentType(ContentType.JSON)
                .body(Map.of("keycloakId", "IT-REST-unauth", "username", "IT-REST-unauth-user"))
                .when().put("/rest/users/kc-user/IT-REST-unauth")
                .then().statusCode(401);
    }

    @Test
    void deleteKcUserWithoutTokenIsUnauthorized() {
        given()
                .when().delete("/rest/users/kc-user/IT-REST-unauth")
                .then().statusCode(401);
    }

    @Test
    void joinKcGroupWithoutTokenIsUnauthorized() {
        given()
                .when().put("/rest/users/kc-user/IT-REST-unauth/kc-groups/IT-REST-group")
                .then().statusCode(401);
    }

    @Test
    void leaveKcGroupWithoutTokenIsUnauthorized() {
        given()
                .when().delete("/rest/users/kc-user/IT-REST-unauth/kc-groups/IT-REST-group")
                .then().statusCode(401);
    }

    // ------------------------------------------------------------------------------------------- //
    // ADMIN endpoints — reachable with the bare sysadmin token (admin role present)
    // ------------------------------------------------------------------------------------------- //

    @Test
    void kcUsersWithBareTokenReturnsEmptyList() {
        // The bare sysadmin token carries the 'admin' role, so authorization passes. The Keycloak ADMIN
        // API is unreachable from the test, so searchKeycloakUsers swallows the error and returns an empty
        // list -> 200 with an empty JSON array.
        given().auth().oauth2(accessToken())
                .when().get("/rest/users/kc-users")
                .then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("size()", is(0));
    }

    @Test
    void kcGroupsWithBareTokenReturnsEmptyList() {
        // Same as kc-users: admin role passes authorization, but the unreachable Keycloak ADMIN API makes
        // getKeycloakGroups swallow the error and return an empty list -> 200 with an empty JSON array.
        given().auth().oauth2(accessToken())
                .when().get("/rest/users/kc-groups")
                .then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("size()", is(0));
    }

    @Test
    void updateKcUserWithMismatchedIdReturns400() {
        // updateKeycloakUser throws NiordWebException(400) when the path userId differs from the body's
        // keycloakId, BEFORE any Keycloak call, so this is deterministically assertable with the bare token.
        given().auth().oauth2(accessToken())
                .contentType(ContentType.JSON)
                .body(Map.of("keycloakId", "IT-REST-ID-B", "username", "IT-REST-mismatch-user"))
                .when().put("/rest/users/kc-user/IT-REST-ID-A")
                .then().statusCode(400);
    }

    // ------------------------------------------------------------------------------------------- //
    // Group join and leave — a Keycloak that refuses or fails is reported, never taken as done
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aGroupJoinOrLeaveThatKeycloakRefusesAnswers403WithItsReason() throws Exception {
        try (HttpStub keycloak = HttpStub.start()) {
            keycloak.respondStatus(403);
            pointKeycloakAt(keycloak.baseUrl());

            membership("PUT").statusCode(403)
                    .body("detail", is("Keycloak refused to add the user to the group, so the user's groups are "
                            + "unchanged"));
            membership("DELETE").statusCode(403)
                    .body("detail", is("Keycloak refused to remove the user from the group, so the user's groups "
                            + "are unchanged"));
            assertEquals(List.of("GET", "GET"), keycloak.requests().stream().map(HttpStub.RecordedRequest::method)
                    .toList(), "the roles cannot be read, so Keycloak is not asked for the change");
        }
    }

    @Test
    void aGroupJoinOrLeaveThatKeycloakRefusesAfterTheRolesWereReadAnswers403() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("user").answerWritesWith(403)) {
            pointKeycloakAt(keycloak.baseUrl());

            membership("PUT").statusCode(403)
                    .body("detail", is("Keycloak refused to add the user to the group, so the user's groups are "
                            + "unchanged"));
            membership("DELETE").statusCode(403)
                    .body("detail", is("Keycloak refused to remove the user from the group, so the user's groups "
                            + "are unchanged"));
            assertEquals(List.of("PUT " + MEMBERSHIP_PATH, "DELETE " + MEMBERSHIP_PATH), keycloak.writes(),
                    "one change asked for each");
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // The caller's own roles are the limit: a change above them is refused, and Keycloak is not asked for it
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anAdministratorChangesTheMembershipOfAGroupWithinTheOwnRoles() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor")) {
            pointKeycloakAt(keycloak.baseUrl());

            membership("admin", "PUT").statusCode(204);
            membership("admin", "DELETE").statusCode(204);

            assertEquals(List.of("PUT " + MEMBERSHIP_PATH, "DELETE " + MEMBERSHIP_PATH), keycloak.writes());
        }
    }

    @Test
    void anAdministratorCannotChangeTheMembershipOfAGroupWithAHigherRoleInAnotherDomain() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor").withClient("niord-nm")) {
            keycloak.withGroupClientRoles(KC_GROUP, keycloak.clientUuid("niord-nm"), "sysadmin");
            pointKeycloakAt(keycloak.baseUrl());

            for (String verb : List.of("PUT", "DELETE")) {
                membership("admin", verb).statusCode(403)
                        .body("detail", is("The group gives a role above your own, so the user's groups are unchanged"));
            }
            given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                    .when().get("/rest/users/kc-groups")
                    .then().statusCode(200)
                    .body("find { it.id == '" + KC_GROUP + "' }.active", is(false));
            assertEquals(List.of(), keycloak.writes());
        }
    }

    @Test
    void anAdministratorCannotUpdateOrDeleteAnAccountWithAHigherRole() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor")) {
            keycloak.withEffectiveUserRoles(KC_USER, keycloak.clientUuid("niord-nw"), "sysadmin", "admin");
            pointKeycloakAt(keycloak.baseUrl());

            given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                    .contentType(ContentType.JSON)
                    .body(Map.of("keycloakId", KC_USER, "username", "it-rest-above", "keycloakPassword", "test-password"))
                    .when().put("/rest/users/kc-user/" + KC_USER)
                    .then().statusCode(403)
                    .body("detail", is("The user holds a role above your own, so the user is unchanged"));
            given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                    .when().delete("/rest/users/kc-user/" + KC_USER)
                    .then().statusCode(403)
                    .body("detail", is("The user holds a role above your own, so the user is not deleted"));
            membership("admin", "PUT").statusCode(403)
                    .body("detail", is("The user holds a role above your own, so the user's groups are unchanged"));
            assertEquals(List.of(), keycloak.writes());
        }
    }

    @Test
    void anUpdateWithAUserNameThatIsNotTheAccountsAnswers400() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor").withUser(KC_USER, "it-rest-kc-named")) {
            pointKeycloakAt(keycloak.baseUrl());

            given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                    .contentType(ContentType.JSON)
                    .body(Map.of("keycloakId", KC_USER, "username", "it-rest-kc-other"))
                    .when().put("/rest/users/kc-user/" + KC_USER)
                    .then().statusCode(400)
                    .body("detail", is("The user name is not the one Keycloak has for the user, so the user is "
                            + "unchanged"));
            assertEquals(List.of(), keycloak.writes());
        }
    }

    @Test
    void aGroupJoinOrLeaveOfAnUnknownUserOrGroupAnswers404() throws Exception {
        try (HttpStub keycloak = HttpStub.start()) {
            keycloak.respondStatus(404);
            pointKeycloakAt(keycloak.baseUrl());

            membership("PUT").statusCode(404)
                    .body("detail", is("Keycloak has no such user or group, so the user's groups are unchanged"));
            membership("DELETE").statusCode(404)
                    .body("detail", is("Keycloak has no such user or group, so the user's groups are unchanged"));
        }
    }

    @Test
    void aGroupJoinOrLeaveThatKeycloakFailsAnswers502WithItsStatus() throws Exception {
        try (HttpStub keycloak = HttpStub.start()) {
            keycloak.respondStatus(503);
            pointKeycloakAt(keycloak.baseUrl());

            membership("PUT").statusCode(502)
                    .body("detail", is("Keycloak failed to add the user to the group (it answered 503)"));
            membership("DELETE").statusCode(502)
                    .body("detail", is("Keycloak failed to remove the user from the group (it answered 503)"));
        }
    }

    @Test
    void aGroupJoinOrLeaveWhileKeycloakCannotBeReachedAnswers502() throws Exception {
        // A port that was just closed: the connection is refused
        String gone;
        try (HttpStub keycloak = HttpStub.start()) {
            gone = keycloak.baseUrl();
        }
        pointKeycloakAt(gone);

        membership("PUT").statusCode(502)
                .body("detail", containsString("Keycloak could not be reached to add the user to the group"));
        membership("DELETE").statusCode(502)
                .body("detail", containsString("Keycloak could not be reached to remove the user from the group"));
    }

    // ------------------------------------------------------------------------------------------- //
    // A create or an update that Keycloak does not carry out is answered with its reason
    // ------------------------------------------------------------------------------------------- //

    private static final String NEW_USER = "it-rest-new-user";

    /** What Keycloak answers (status, body), and what Niord answers: the status, and the sentence up to its outcome */
    static Stream<Arguments> refusedDetails() {
        return Stream.of(
                Arguments.of(409, "{\"errorMessage\":\"User exists with same username\"}",
                        409, "The user name 'it-rest-new-user' is already in use"),
                Arguments.of(409, "{\"errorMessage\":\"User exists with same email\"}",
                        409, "The e-mail address 'taken@example.org' is already in use"),
                Arguments.of(409, "{\"errorMessage\":\"User exists with same username or email\"}",
                        409, "The user name 'it-rest-new-user' or the e-mail address 'taken@example.org' is already "
                                + "in use"),
                Arguments.of(400, "{\"field\":\"username\",\"errorMessage\":\"error-username-invalid-character\","
                                + "\"params\":[\"username\"]}",
                        400, "Keycloak does not accept the user name (username invalid character)"),
                Arguments.of(400, "{\"errors\":[{\"field\":\"email\",\"errorMessage\":\"error-invalid-email\"},"
                                + "{\"field\":\"lastName\",\"errorMessage\":\"error-person-name-invalid-character\"}]}",
                        400, "Keycloak does not accept the e-mail address (invalid email) and the last name (person "
                                + "name invalid character)"),
                Arguments.of(400, "{\"errorMessage\":\"User name is missing\"}",
                        400, "Keycloak does not accept the user (User name is missing)"),
                Arguments.of(400, "not JSON", 400, "Keycloak does not accept the user"),
                Arguments.of(403, "{\"error\":\"HTTP 403 Forbidden\"}", 403, "Keycloak refused to %s the user"));
    }

    @ParameterizedTest
    @MethodSource("refusedDetails")
    void aCreateOrUpdateThatKeycloakRefusesAnswersItsReason(int keycloakStatus, String keycloakBody, int status,
                                                            String reason) throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor").withUser(KC_USER, NEW_USER)
                .answerWritesWith(keycloakStatus, keycloakBody)) {
            pointKeycloakAt(keycloak.baseUrl());

            save("POST", Map.of("username", NEW_USER, "email", "taken@example.org")).statusCode(status)
                    .body("detail", is(reason.formatted("add") + ", so no user is added"));
            save("PUT", Map.of("keycloakId", KC_USER, "username", NEW_USER, "email", "taken@example.org"))
                    .statusCode(status)
                    .body("detail", is(reason.formatted("change") + ", so the user is unchanged"));
        }
        assertEquals(0L, records(NEW_USER), "Niord keeps no record of a user that Keycloak did not take");
    }

    @Test
    void aCreateOrUpdateThatKeycloakFailsAnswers502() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor").withUser(KC_USER, NEW_USER)
                .answerWritesWith(503)) {
            pointKeycloakAt(keycloak.baseUrl());

            save("POST", Map.of("username", NEW_USER)).statusCode(502)
                    .body("detail", is("Keycloak failed to add the user (it answered 503)"));
            save("PUT", Map.of("keycloakId", KC_USER, "username", NEW_USER)).statusCode(502)
                    .body("detail", is("Keycloak failed to change the user (it answered 503)"));
        }
    }

    /** The account is made, or changed, before its password is set, and the sentence says so */
    @Test
    void aPasswordThatKeycloakDoesNotAcceptAnswers400WithItsReason() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor").withUser(KC_USER, NEW_USER)
                .answerPasswordsWith(400, "{\"error\":\"invalidPasswordMinLengthMessage\","
                        + "\"error_description\":\"Invalid password: minimum length 8.\"}")) {
            pointKeycloakAt(keycloak.baseUrl());

            save("POST", Map.of("username", NEW_USER, "keycloakPassword", "short")).statusCode(400)
                    .body("detail", is("The user is added, but Keycloak does not accept the password (Invalid password: "
                            + "minimum length 8), so the user has none. Edit the user to set one"));
            save("PUT", Map.of("keycloakId", KC_USER, "username", NEW_USER, "keycloakPassword", "short"))
                    .statusCode(400)
                    .body("detail", is("Any other change is saved in Keycloak, but Keycloak does not accept the "
                            + "password (Invalid password: minimum length 8), so the password is unchanged"));

            keycloak.answerPasswordsWith(503, "");
            save("POST", Map.of("username", NEW_USER, "keycloakPassword", "test-password")).statusCode(502)
                    .body("detail", is("The user is added, but Keycloak failed to set the password (it answered 503). "
                            + "Edit the user to set one"));
            save("PUT", Map.of("keycloakId", KC_USER, "username", NEW_USER, "keycloakPassword", "test-password"))
                    .statusCode(502)
                    .body("detail", is("Any other change is saved in Keycloak, but Keycloak failed to set the password "
                            + "(it answered 503)"));
        }
    }

    /** The suite's own Keycloak: what it does with a first password, and how it words what it refuses */
    @Test
    void aRealKeycloakAsksForANewPasswordAndNamesWhatItRefuses() {
        String keycloak = NiordTestContainers.keycloakAuthServerUrl();
        pointKeycloakAt(keycloak);
        String users = keycloak + "/admin/realms/niord/users";
        String email = NEW_USER + "@example.org";
        try {
            saveAsSysadmin(Map.of("username", "IT-Rest-New-USER", "email", email, "firstName", "New", "lastName",
                    "User", "keycloakPassword", "test-password", "keycloakActions", List.of("UPDATE_PASSWORD")))
                    .statusCode(200);
            given().auth().oauth2(accessToken()).queryParam("username", NEW_USER).queryParam("exact", true)
                    .when().get(users)
                    .then().statusCode(200)
                    .body("username", is(List.of(NEW_USER)))
                    .body("[0].requiredActions", is(List.of("UPDATE_PASSWORD")));

            // Another password before the first sign-in, sent as the page sends an edit: without actions
            String id = given().auth().oauth2(accessToken()).queryParam("username", NEW_USER)
                    .queryParam("exact", true).when().get(users).then().extract().path("[0].id");
            given().auth().oauth2(accessToken()).header("NiordDomain", "niord-nw").contentType(ContentType.JSON)
                    .body(Map.of("keycloakId", id, "username", NEW_USER, "email", email, "firstName", "New",
                            "lastName", "User", "keycloakPassword", "another-password"))
                    .when().put("/rest/users/kc-user/" + id)
                    .then().statusCode(200);
            given().auth().oauth2(accessToken()).when().get(users + "/" + id)
                    .then().statusCode(200)
                    .body("requiredActions", is(List.of("UPDATE_PASSWORD")));

            saveAsSysadmin(Map.of("username", NEW_USER, "email", "it-rest-other@example.org")).statusCode(409)
                    .body("detail", is("The user name 'it-rest-new-user' is already in use, so no user is added"));
            saveAsSysadmin(Map.of("username", "it-rest-other", "email", email)).statusCode(409)
                    .body("detail", is("The e-mail address '" + email + "' is already in use, so no user is added"));
            saveAsSysadmin(Map.of("username", "", "email", "it-rest-other@example.org")).statusCode(400)
                    .body("detail", is("Keycloak does not accept the user (User name is missing), so no user is added"));
        } finally {
            List<String> ids = given().auth().oauth2(accessToken()).queryParam("search", "it-rest-")
                    .when().get(users).then().extract().path("id");
            ids.forEach(id -> given().auth().oauth2(accessToken()).when().delete(users + "/" + id));
        }
    }

    private ValidatableResponse saveAsSysadmin(Map<String, Object> user) {
        return given().auth().oauth2(accessToken()).header("NiordDomain", "niord-nw")
                .contentType(ContentType.JSON).body(user)
                .when().post("/rest/users/kc-user/").then();
    }

    // ------------------------------------------------------------------------------------------- //
    // Keycloak keeps a user name in small letters, whatever was typed
    // ------------------------------------------------------------------------------------------- //

    @Test
    void theLanguageOfAUserAddedWithCapitalLettersIsShownAndKept() throws Exception {
        try (KeycloakAdminStub keycloak = keycloakWithGroup("editor").withUser(KC_USER, NEW_USER)) {
            pointKeycloakAt(keycloak.baseUrl());

            save("POST", Map.of("username", "IT-Rest-New-USER", "language", "en")).statusCode(200);
            String shown = languageInTheList();
            assertEquals("en", shown);

            // The editor sends back the language the list gave it
            save("PUT", Map.of("keycloakId", KC_USER, "username", NEW_USER, "lastName", "Changed", "language", shown))
                    .statusCode(200);
            assertEquals("en", languageInTheList());
            assertEquals(1L, records(NEW_USER));
        }
    }

    private String languageInTheList() {
        return given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                .when().get("/rest/users/kc-users")
                .then().statusCode(200)
                .extract().path("find { it.username == '" + NEW_USER + "' }.language");
    }

    private ValidatableResponse save(String verb, Map<String, Object> user) {
        var request = given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                .contentType(ContentType.JSON).body(user);
        return (verb.equals("POST") ? request.when().post("/rest/users/kc-user/")
                : request.when().put("/rest/users/kc-user/" + KC_USER)).then();
    }

    /** Niord's own records of the user name, in any case */
    private long records(String username) {
        return em.createQuery("select count(u) from User u where lower(u.username) = :username", Long.class)
                .setParameter("username", username).getSingleResult();
    }

    private static final String KC_USER = "IT-REST-kc-user";
    private static final String KC_GROUP = "IT-REST-kc-group";
    private static final String MEMBERSHIP_PATH = "/admin/realms/niord/users/" + KC_USER + "/groups/" + KC_GROUP;

    /** A Keycloak with the domain niord-nw and the group, which maps the role in it */
    private static KeycloakAdminStub keycloakWithGroup(String role) throws Exception {
        KeycloakAdminStub keycloak = KeycloakAdminStub.start().withClient("niord-nw")
                .withGroup(KC_GROUP, KC_GROUP, "/" + KC_GROUP);
        return keycloak.withGroupClientRoles(KC_GROUP, keycloak.clientUuid("niord-nw"), role);
    }

    private ValidatableResponse membership(String verb) {
        return membership("sysadmin", verb);
    }

    private ValidatableResponse membership(String identity, String verb) {
        String token = identity.equals("sysadmin") ? accessToken() : accessToken(identity);
        var request = given().auth().oauth2(token).header("NiordDomain", "niord-nw");
        String path = "/rest/users/kc-user/" + KC_USER + "/kc-groups/" + KC_GROUP;
        return (verb.equals("PUT") ? request.when().put(path) : request.when().delete(path)).then();
    }

    private void pointKeycloakAt(String url) {
        if (originalAuthServerUrl == null) {
            originalAuthServerUrl = ReflectionTestUtils.getField(keycloakTarget(), "authServerUrl");
        }
        ReflectionTestUtils.setField(keycloakTarget(), "authServerUrl", url);
    }

    private KeycloakIntegrationService keycloakTarget() {
        return AopTestUtils.getTargetObject(keycloakIntegrationService);
    }
}
