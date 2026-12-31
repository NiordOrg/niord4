/*
 * Copyright 2024 Danish Maritime Authority.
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
package org.niord.core.keycloak;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecordService;
import org.niord.core.domain.Domain;
import org.niord.core.user.CurrentUserContext;
import org.niord.core.user.vo.GroupVo;
import org.niord.core.user.vo.UserVo;
import org.niord.test.http.KeycloakAdminStub;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Tier-1 unit tests for the {@link KeycloakIntegrationService} admin operations that the existing
 * {@code KeycloakIntegrationServiceHttpTest} does not cover — domain (client) creation with its role
 * set, user-group membership, group role-mappings, join/leave and user update/delete.
 *
 * <p>The Keycloak admin API is replaced by {@link KeycloakAdminStub}, a reusable in-memory fake. No
 * Quarkus, no container: the service is instantiated directly and its package-private collaborators
 * are set by hand; the {@link CurrentUserContext} is a tiny authenticated fake.
 */
public class KeycloakIntegrationServiceAdminStubTest {

    /** Reflection field-setter that walks the class hierarchy. */
    private static void set(Object target, String field, Object value) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(field);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(field);
    }

    private static CurrentUserContext authenticatedContext() {
        return new CurrentUserContext() {
            @Override
            // PORT: getCallerPrincipal() now returns a Spring Security Jwt (was a Quarkus
            // OidcJwtCallerPrincipal). A non-null return marks the caller as authenticated.
            public Jwt getCallerPrincipal() {
                return Jwt.withTokenValue("tok")
                        .header("alg", "none")
                        .claim("preferred_username", "tester")
                        .build();
            }

            @Override
            public String getKeycloakAccessToken() {
                return "test-token";
            }
        };
    }

    private final ChangeRecordService changeRecords = mock(ChangeRecordService.class);

    private KeycloakIntegrationService service(KeycloakAdminStub stub) throws Exception {
        KeycloakIntegrationService svc = new KeycloakIntegrationService();
        set(svc, "authServerUrl", stub.baseUrl());
        set(svc, "log", LoggerFactory.getLogger("kc-admin"));
        set(svc, "currentUserContext", authenticatedContext());
        set(svc, "changeRecordService", changeRecords);
        return svc;
    }

    private static Domain domain(String domainId) {
        Domain d = new Domain();
        d.setDomainId(domainId);
        d.setName("Domain " + domainId);
        return d;
    }

    @Test
    public void createKeycloakDomainCreatesTheClientAndItsRoleSet() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start()) {
            KeycloakIntegrationService svc = service(stub);

            boolean created = svc.createKeycloakDomain(domain("niord-client-xyz"));

            assertTrue(created, "a fresh domain must be created");
            // The client now exists in Keycloak (the stub recorded the POST and stored the client).
            assertNotNull(stub.clientUuid("niord-client-xyz"),
                    "the client must have been created in Keycloak");

            // The four-role ladder (user/editor/admin/sysadmin) must have been POSTed for the client.
            String uuid = stub.clientUuid("niord-client-xyz");
            long rolePosts = stub.http().requests().stream()
                    .filter(r -> r.method().equals("POST"))
                    .filter(r -> r.path().endsWith("/clients/" + uuid + "/roles"))
                    .count();
            assertEquals(4, rolePosts, "user, editor, admin and sysadmin roles must be created");

            // Authenticated admin writes carry the bearer token.
            assertEquals("Bearer test-token",
                    stub.http().firstRequestForPath("/admin/realms/niord/clients").header("Authorization"));
        }
    }

    @Test
    public void createKeycloakDomainReturnsFalseWhenTheClientAlreadyExists() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withClient("niord-client-existing")) {
            KeycloakIntegrationService svc = service(stub);

            boolean created = svc.createKeycloakDomain(domain("niord-client-existing"));

            assertFalse(created, "an existing domain must not be re-created");
            // No client POST should have been issued.
            boolean anyClientPost = stub.http().requests().stream()
                    .anyMatch(r -> r.method().equals("POST") && r.path().equals("/admin/realms/niord/clients"));
            assertFalse(anyClientPost, "no client should be POSTed when the domain already exists");
        }
    }

    @Test
    public void getKeycloakUserGroupsMapsTheGroupTree() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start()) {
            org.keycloak.representations.idm.GroupRepresentation g =
                    new org.keycloak.representations.idm.GroupRepresentation();
            g.setId("g-1");
            g.setName("Editors");
            g.setPath("/Editors");
            stub.withUserGroups("u-1", g);

            List<GroupVo> groups = service(stub).getKeycloakUserGroups("u-1");

            assertEquals(1, groups.size());
            assertEquals("g-1", groups.get(0).getId());
            assertEquals("Editors", groups.get(0).getDesc("en").getName());
            assertEquals("/Editors", groups.get(0).getPath());
            assertEquals("Bearer test-token",
                    stub.http().firstRequestForPath("/admin/realms/niord/users/u-1/groups").header("Authorization"));
        }
    }

    @Test
    public void getKeycloakRolesReturnsTheGroupsClientRoleNames() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withClient("niord-client-nw")) {
            String clientUuid = stub.clientUuid("niord-client-nw");
            stub.withGroupClientRoles("grp-7", clientUuid, "user", "editor");

            List<String> roles = service(stub).getKeycloakRoles(clientUuid, "grp-7");

            assertEquals(List.of("user", "editor"), roles);
        }
    }

    @Test
    public void joinAndLeaveKeycloakGroupIssuePutAndDelete() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start()) {
            KeycloakIntegrationService svc = service(stub);

            svc.joinKeycloakGroup("u-9", "g-9");
            svc.leaveKeycloakGroup("u-9", "g-9");

            String path = "/admin/realms/niord/users/u-9/groups/g-9";
            boolean put = stub.http().requests().stream()
                    .anyMatch(r -> r.method().equals("PUT") && r.path().equals(path));
            boolean delete = stub.http().requests().stream()
                    .anyMatch(r -> r.method().equals("DELETE") && r.path().equals(path));
            assertTrue(put, "joining a group must PUT the membership");
            assertTrue(delete, "leaving a group must DELETE the membership");
        }
    }

    @Test
    public void deleteKeycloakUserIssuesADelete() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start()) {
            service(stub).deleteKeycloakUser("u-del");

            boolean deleted = stub.http().requests().stream()
                    .anyMatch(r -> r.method().equals("DELETE") && r.path().equals("/admin/realms/niord/users/u-del"));
            assertTrue(deleted, "deleting a user must issue a DELETE on the user resource");
        }
    }

    @Test
    public void getKeycloakUsernameReadsTheUser() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withUser("u-read", "leaving.user")) {
            assertEquals("leaving.user", service(stub).getKeycloakUsername("u-read"));

            assertEquals("GET", stub.http().firstRequestForPath("/admin/realms/niord/users/u-read").method());
            assertEquals("Bearer test-token",
                    stub.http().firstRequestForPath("/admin/realms/niord/users/u-read").header("Authorization"));
        }
    }

    @Test
    public void updateKeycloakUserFetchesThenPutsTheUser() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withUser("u-up", "alice")) {
            UserVo user = new UserVo();
            user.setKeycloakId("u-up");
            user.setUsername("alice-renamed");
            user.setEmail("alice@example.com");

            service(stub).updateKeycloakUser(user);

            boolean got = stub.http().requests().stream()
                    .anyMatch(r -> r.method().equals("GET") && r.path().equals("/admin/realms/niord/users/u-up"));
            boolean put = stub.http().requests().stream()
                    .anyMatch(r -> r.method().equals("PUT") && r.path().equals("/admin/realms/niord/users/u-up"));
            assertTrue(got, "update must first read the existing user");
            assertTrue(put, "update must PUT the modified user");
            // The names of the changed fields, never the person's address
            verify(changeRecords).recordMade(ChangeKind.USER, "alice-renamed", ChangeAction.UPDATED,
                    Map.of("changed", List.of("email")));
        }
    }

    @Test
    public void getKeycloakClientUuidsMapsEachClientIdToItsUuid() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withClient("niord-nw")) {
            assertEquals(Map.of(
                            "niord-nw", stub.clientUuid("niord-nw"),
                            KeycloakAdminStub.REALM_MANAGEMENT, KeycloakAdminStub.REALM_MANAGEMENT_UUID),
                    service(stub).getKeycloakClientUuids());
        }
    }

    @Test
    public void getEffectiveGroupRolesReadsWhatAMemberGetsOnEachClient() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withClient("niord-nw").withClient("niord-nm")) {
            String nw = stub.clientUuid("niord-nw");
            String nm = stub.clientUuid("niord-nm");
            stub.withGroupClientRoles("grp-1", nw, "editor")
                    .withEffectiveGroupRoles("grp-1", nw, "editor", "user");

            assertEquals(Map.of("niord-nw", Set.of("editor", "user"), "niord-nm", Set.of()),
                    service(stub).getEffectiveGroupRoles("grp-1", Map.of("niord-nw", nw, "niord-nm", nm)));
            assertEquals("Bearer test-token", stub.http().firstRequestForPath(
                    "/admin/realms/niord/groups/grp-1/role-mappings/clients/" + nw + "/composite")
                    .header("Authorization"));
        }
    }

    @Test
    public void getEffectiveUserRolesReadsWhatTheAccountHoldsOnEachClient() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withClient("niord-nw").withClient("niord-nm")) {
            String nw = stub.clientUuid("niord-nw");
            String nm = stub.clientUuid("niord-nm");
            stub.withEffectiveUserRoles("u-1", nm, "admin", "editor", "user");

            assertEquals(Map.of("niord-nw", Set.of(), "niord-nm", Set.of("admin", "editor", "user")),
                    service(stub).getEffectiveUserRoles("u-1", Map.of("niord-nw", nw, "niord-nm", nm)));
        }
    }

    @Test
    public void addKeycloakUserSetsThePasswordOnTheAccountItCreatedWhateverIdTheTemplateHas() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withUser("u-existing", "somebody")) {
            UserVo user = new UserVo();
            user.setKeycloakId("u-existing");
            user.setUsername("new.user");
            user.setKeycloakPassword("test-password");

            service(stub).addKeycloakUser(user);

            assertEquals(List.of(
                            "POST /admin/realms/niord/users",
                            "PUT /admin/realms/niord/users/created-user-1/reset-password"),
                    stub.writes(), "the only writes are the create and the created account's password");
            verify(changeRecords).recordMade(ChangeKind.USER, "new.user", ChangeAction.CREATED, null);
            verify(changeRecords).recordMade(ChangeKind.USER, "new.user", ChangeAction.UPDATED,
                    Map.of("password", "set"));
        }
    }

    /**
     * Keycloak drops the required action UPDATE_PASSWORD when a password is set that is not temporary, and adds it for
     * a temporary one: so the password is temporary exactly when the caller asks for the action
     */
    @ParameterizedTest
    @CsvSource(nullValues = "none", value = {
            "UPDATE_PASSWORD, true",
            "UPDATE_PROFILE;UPDATE_PASSWORD, true",
            "UPDATE_PROFILE, false",
            "none, false"})
    public void aPasswordIsTemporaryWhenTheUserIsToChooseANewOne(String actions, boolean temporary) throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withUser("u-up", "alice")) {
            UserVo user = new UserVo();
            user.setKeycloakId("u-up");
            user.setUsername("alice");
            user.setKeycloakPassword("test-password");
            user.setKeycloakActions(actions == null ? null : List.of(actions.split(";")));

            service(stub).addKeycloakUser(user);
            service(stub).updateKeycloakUser(user);

            for (String id : List.of("created-user-1", "u-up")) {
                String body = stub.http()
                        .firstRequestForPath("/admin/realms/niord/users/" + id + "/reset-password").bodyString();
                assertTrue(body.contains("\"temporary\":" + temporary), id + " got " + body);
            }
        }
    }

    /**
     * A new password for an account that is still to choose its own leaves that pending, unless the caller says which
     * actions the account has
     */
    @ParameterizedTest
    @CsvSource(nullValues = "none", value = {
            "UPDATE_PASSWORD, none, true",
            "UPDATE_PROFILE;UPDATE_PASSWORD, none, true",
            "UPDATE_PROFILE, none, false",
            "none, none, false",
            "UPDATE_PASSWORD, UPDATE_PROFILE, false",
            "UPDATE_PASSWORD, '', false"})
    public void aNewPasswordKeepsAPendingPasswordChange(String pending, String actions, boolean temporary)
            throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withUser("u-up", "alice")) {
            if (pending != null) {
                stub.withPendingActions("u-up", pending.split(";"));
            }
            UserVo user = new UserVo();
            user.setKeycloakId("u-up");
            user.setUsername("alice");
            user.setKeycloakPassword("test-password");
            user.setKeycloakActions(actions == null ? null : actions.isEmpty() ? List.of() : List.of(actions.split(";")));

            service(stub).updateKeycloakUser(user);

            String body = stub.http()
                    .firstRequestForPath("/admin/realms/niord/users/u-up/reset-password").bodyString();
            assertTrue(body.contains("\"temporary\":" + temporary), "got " + body);
        }
    }

    /** Without the header that names the new account, the account with exactly the username is the created one */
    @Test
    public void addKeycloakUserFindsTheCreatedAccountByItsExactUsernameWhenTheAnswerDoesNotNameIt() throws Exception {
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withoutUserLocation()
                .withUser("u-other", "new.user.two").withUser("u-new", "new.user")) {
            UserVo user = new UserVo();
            user.setKeycloakId("u-other");
            user.setUsername("New.User");
            user.setKeycloakPassword("test-password");

            service(stub).addKeycloakUser(user);

            assertEquals(List.of(
                            "POST /admin/realms/niord/users",
                            "PUT /admin/realms/niord/users/u-new/reset-password"),
                    stub.writes());
        }
    }

    /** One line in the log per password set: whose it is and who set it, and not the password */
    @Test
    public void aPasswordThatIsSetIsLoggedWithTheAccountAndTheCaller() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger("kc-admin");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (KeycloakAdminStub stub = KeycloakAdminStub.start().withUser("u-up", "alice")) {
            UserVo user = new UserVo();
            user.setKeycloakId("u-up");
            user.setUsername("alice");
            service(stub).updateKeycloakUser(user);
            assertEquals(List.of(), appender.list, "no password, no line");
            verifyNoInteractions(changeRecords);

            user.setKeycloakPassword("test-password");
            service(stub).updateKeycloakUser(user);

            assertEquals(List.of("Password of Keycloak user alice set by tester"),
                    appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        } finally {
            logger.detachAppender(appender);
        }
    }
}
