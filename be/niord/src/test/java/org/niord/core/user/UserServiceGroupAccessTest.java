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
package org.niord.core.user;

import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecordService;
import org.niord.core.domain.Domain;
import org.niord.core.keycloak.KeycloakAdminException;
import org.niord.core.keycloak.KeycloakIntegrationService;
import org.niord.core.user.vo.GroupVo;
import org.niord.core.user.vo.UserVo;
import org.niord.core.web.NiordWebException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of the caller's own roles as the limit of the user administration on the Users &amp; Contacts page.
 * <p>
 * A group is active, so that an administrator may add users to it and remove them from it, when it maps, in the
 * domain the caller works in, one of the four domain roles that the caller holds, and gives nothing above the caller's
 * own roles: no higher role in any domain or on the base client, and no right on Keycloak's own client
 * {@code realm-management} that the caller lacks. The list marks the groups, and a join or leave asks the same. An
 * account is changed or deleted only when it holds nothing above the caller's own roles either. A refused change is a
 * 403, and Keycloak is not asked for it.
 * <p>
 * A client role outside the four gives nothing, even to a caller whose token holds it (a realm set up from an earlier
 * version may keep the role {@code publication-curate} in the admin composite and in a group's mapping).
 */
class UserServiceGroupAccessTest {

    private static final String KEPT_ROLE = "publication-curate";
    private static final String NW = "niord-nw";
    private static final String NM = "niord-nm";
    private static final String BASE = "niord-client-master";
    private static final String REALM = UserService.REALM_MANAGEMENT;

    private static final String USER_ID = "u-1";
    private static final String GROUP_ID = "g-1";

    private static final Set<String> AN_EDITOR = Set.of("user", "editor");
    private static final Set<String> AN_ADMIN = Set.of("user", "editor", "admin");
    private static final Set<String> A_SYSADMIN = Set.of("user", "editor", "admin", "sysadmin");
    private static final Set<String> MANAGE_USERS = Set.of("manage-users");

    private static final List<Domain> DOMAINS = List.of(domain(NW), domain(NM));

    private final KeycloakIntegrationService keycloak = mock(KeycloakIntegrationService.class);
    private final ChangeRecordService changeRecords = mock(ChangeRecordService.class);

    private static Domain domain(String domainId) {
        Domain domain = new Domain();
        domain.setDomainId(domainId);
        return domain;
    }

    private static GroupVo group(String id) {
        GroupVo group = new GroupVo();
        group.setId(id);
        return group;
    }

    /** The service, for a signed-in caller holding the roles in the current domain and the realm-management rights */
    private UserService service(Set<String> callerRoles, Set<String> callerRights) throws Exception {
        UserService svc = new UserService();
        CurrentUserContext ctx = mock(CurrentUserContext.class);
        when(ctx.isAnonymous()).thenReturn(false);
        when(ctx.currentUserRoles()).thenReturn(callerRoles);
        when(ctx.getKeycloakClientRoles(REALM)).thenReturn(callerRights);
        // Keycloak's id of a client is its client id with "-uuid" after it
        when(keycloak.getKeycloakClientUuids()).thenReturn(Stream.of(NW, NM, BASE, REALM, "account")
                .collect(Collectors.toMap(c -> c, c -> c + "-uuid")));
        svc.currentUserContext = ctx;
        svc.keycloakIntegrationService = keycloak;
        svc.changeRecordService = changeRecords;
        svc.baseClient = BASE;
        return svc;
    }

    /** Keycloak has the group: the roles mapped to it in NW, and the effective ones by client */
    private void groupInKeycloak(String id, List<String> mappedInNw, Map<String, Set<String>> effective)
            throws Exception {
        when(keycloak.getKeycloakRoles(NW + "-uuid", id)).thenReturn(mappedInNw);
        when(keycloak.getEffectiveGroupRoles(eq(id), any()))
                .thenAnswer(call -> onlyAsked(effective, call.getArgument(1)));
    }

    private void accountInKeycloak(Map<String, Set<String>> effective) throws Exception {
        when(keycloak.getEffectiveUserRoles(eq(USER_ID), any()))
                .thenAnswer(call -> onlyAsked(effective, call.getArgument(1)));
    }

    /** The roles on the clients that were asked for: a client the service does not ask for answers nothing */
    private static Map<String, Set<String>> onlyAsked(Map<String, Set<String>> effective, Map<String, String> asked) {
        Map<String, Set<String>> answer = new HashMap<>();
        asked.keySet().forEach(client -> answer.put(client, effective.getOrDefault(client, Set.of())));
        return answer;
    }

    /** The groups' active marks, by id, for groups that map the given roles in NW and give nothing else */
    private Map<String, Boolean> activeMarks(UserService svc, Map<String, List<String>> rolesInNw) throws Exception {
        for (Map.Entry<String, List<String>> e : rolesInNw.entrySet()) {
            groupInKeycloak(e.getKey(), e.getValue(), Map.of(NW, Set.copyOf(e.getValue())));
        }
        return listed(svc, rolesInNw.keySet().toArray(String[]::new));
    }

    private Map<String, Boolean> listed(UserService svc, String... ids) throws Exception {
        when(keycloak.getKeycloakGroups()).thenReturn(Arrays.stream(ids)
                .map(UserServiceGroupAccessTest::group).toList());
        Map<String, Boolean> active = new LinkedHashMap<>();
        svc.getKeycloakGroups(DOMAINS.getFirst(), DOMAINS).forEach(g -> active.put(g.getId(), g.isActive()));
        return active;
    }

    private void join(UserService svc) {
        svc.joinKeycloakGroup(DOMAINS.getFirst(), DOMAINS, USER_ID, GROUP_ID);
    }

    private void leave(UserService svc) {
        svc.leaveKeycloakGroup(DOMAINS.getFirst(), DOMAINS, USER_ID, GROUP_ID);
    }

    private static void assertAnswers(int status, String detail, Executable change) {
        NiordWebException e = assertThrows(NiordWebException.class, change);
        assertEquals(status, e.getStatusCode().value());
        assertEquals(detail, e.getReason());
    }

    /** Both a join and a leave are answered 403 with the sentence, and neither reaches Keycloak */
    private void assertMembershipRefused(UserService svc, String detail) throws Exception {
        assertAnswers(403, detail, () -> join(svc));
        assertAnswers(403, detail, () -> leave(svc));
        assertNoMembershipChange();
    }

    /** No change was asked of Keycloak, and none is recorded */
    private void assertNoMembershipChange() throws Exception {
        verifyNoInteractions(changeRecords);
        verify(keycloak, never()).joinKeycloakGroup(anyString(), anyString());
        verify(keycloak, never()).leaveKeycloakGroup(anyString(), anyString());
    }

    private void assertMembershipChanged(UserService svc) throws Exception {
        assertDoesNotThrow(() -> join(svc));
        assertDoesNotThrow(() -> leave(svc));
        verify(keycloak).joinKeycloakGroup(USER_ID, GROUP_ID);
        verify(keycloak).leaveKeycloakGroup(USER_ID, GROUP_ID);
        // Keycloak tells the mock's caller no names, so the records hold its ids
        verify(changeRecords).recordMade(ChangeKind.USER, USER_ID, ChangeAction.JOINED, Map.of("group", GROUP_ID));
        verify(changeRecords).recordMade(ChangeKind.USER, USER_ID, ChangeAction.LEFT, Map.of("group", GROUP_ID));
    }

    // ------------------------------------------------------------------------------------------- //
    // The list
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aGroupMappingOnlyAKeptNonDomainRoleIsNotActiveForACallerHoldingIt() throws Exception {
        // An administrator whose admin composite still carries the kept role
        UserService svc = service(Set.of("user", "editor", "admin", KEPT_ROLE), MANAGE_USERS);

        Map<String, Boolean> active = activeMarks(svc, Map.of(
                "kept-only", List.of(KEPT_ROLE),
                "sysadmin-and-kept", List.of("sysadmin", KEPT_ROLE),
                "admin", List.of("admin", KEPT_ROLE)));

        assertFalse(active.get("kept-only"),
                "a group that maps only a role outside the four is not offered to the administrator");
        assertFalse(active.get("sysadmin-and-kept"),
                "a system administrators' group that also maps the kept role is not offered to an administrator");
        assertTrue(active.get("admin"), "a group that maps a domain role the caller holds is offered");
    }

    @Test
    void aGroupMappingADomainRoleTheCallerLacksIsNotActive() throws Exception {
        Map<String, Boolean> active = activeMarks(service(AN_EDITOR, Set.of()), Map.of(
                "admins", List.of("admin"),
                "users", List.of("user")));

        assertFalse(active.get("admins"), "the administrators' group is not offered to an editor");
        assertTrue(active.get("users"), "the users' group is offered to an editor");
    }

    @Test
    void aGroupGivingAHigherRoleElsewhereIsNotActive() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        groupInKeycloak("above", List.of("admin"), Map.of(NW, AN_ADMIN, NM, A_SYSADMIN));
        groupInKeycloak("equal", List.of("admin"), Map.of(NW, AN_ADMIN, NM, AN_ADMIN));

        assertEquals(Map.of("above", false, "equal", true), listed(svc, "above", "equal"));
    }

    @Test
    void aSubGroupIsMarkedByItsOwnRoles() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        groupInKeycloak("parent", List.of("admin"), Map.of(NW, AN_ADMIN));
        groupInKeycloak("child", List.of("editor"), Map.of(NW, A_SYSADMIN));
        GroupVo parent = group("parent");
        parent.setChildren(List.of(group("child")));
        when(keycloak.getKeycloakUserGroups(USER_ID)).thenReturn(List.of(parent));

        GroupVo read = svc.getKeycloakUserGroups(DOMAINS.getFirst(), DOMAINS, USER_ID).getFirst();

        assertTrue(read.isActive());
        assertFalse(read.getChildren().getFirst().isActive());
    }

    @Test
    void theGroupsAreListedInactiveWhenTheClientsCannotBeRead() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));
        when(keycloak.getKeycloakClientUuids()).thenThrow(new KeycloakAdminException("refused", 403, null));

        assertEquals(Map.of(GROUP_ID, false), listed(svc, GROUP_ID));
    }

    // ------------------------------------------------------------------------------------------- //
    // Join and leave
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aGroupWithoutARoleTheCallerHoldsInTheDomainIsRefused() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        String detail = "The group gives no role you hold in the domain you work in, so the user's groups are unchanged";

        groupInKeycloak(GROUP_ID, List.of("sysadmin"), Map.of(NW, A_SYSADMIN));
        assertMembershipRefused(svc, detail);

        // A role in another domain only
        groupInKeycloak(GROUP_ID, List.of(), Map.of(NM, Set.of("user")));
        assertMembershipRefused(svc, detail);

        // No domain is chosen
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));
        assertAnswers(403, detail, () -> svc.joinKeycloakGroup(null, DOMAINS, USER_ID, GROUP_ID));
        assertAnswers(403, detail, () -> svc.leaveKeycloakGroup(null, DOMAINS, USER_ID, GROUP_ID));
        assertNoMembershipChange();
    }

    @ParameterizedTest
    @ValueSource(strings = {NW, NM, BASE})
    void aGroupGivingAHeldRoleAndAHigherOneIsRefused(String clientOfTheHigherRole) throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        Map<String, Set<String>> effective = new HashMap<>(Map.of(NW, Set.of("editor", "user")));
        effective.put(clientOfTheHigherRole, A_SYSADMIN);
        groupInKeycloak(GROUP_ID, List.of("editor"), effective);

        assertMembershipRefused(svc, "The group gives a role above your own, so the user's groups are unchanged");
    }

    @Test
    void aGroupGivingAKeycloakRightTheCallerLacksIsRefused() throws Exception {
        groupInKeycloak(GROUP_ID, List.of("admin"), Map.of(NW, AN_ADMIN, REALM, Set.of("manage-users", "manage-realm")));

        assertMembershipRefused(service(AN_ADMIN, MANAGE_USERS),
                "The group gives a right in Keycloak that you do not hold, so the user's groups are unchanged");
        assertMembershipRefused(service(A_SYSADMIN, MANAGE_USERS),
                "The group gives a right in Keycloak that you do not hold, so the user's groups are unchanged");
    }

    @Test
    void theGroupsOfAnAccountAboveTheCallerAreNotChanged() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));

        accountInKeycloak(Map.of(NM, A_SYSADMIN));
        assertMembershipRefused(svc, "The user holds a role above your own, so the user's groups are unchanged");

        accountInKeycloak(Map.of(REALM, Set.of("manage-realm")));
        assertMembershipRefused(svc,
                "The user holds a right in Keycloak that you do not hold, so the user's groups are unchanged");
    }

    @ParameterizedTest
    @ValueSource(strings = {"user", "editor", "admin"})
    void aGroupOfAnEqualOrLowerRoleIsChangedInEveryDomain(String role) throws Exception {
        // Here and in another domain, by an administrator of this one; the account is an administrator too
        groupInKeycloak(GROUP_ID, List.of(role),
                Map.of(NW, Set.of(role), NM, Set.of(role), BASE, Set.of(role), REALM, MANAGE_USERS));
        accountInKeycloak(Map.of(NM, AN_ADMIN, REALM, MANAGE_USERS));

        assertMembershipChanged(service(AN_ADMIN, MANAGE_USERS));
    }

    @Test
    void aSystemAdministratorChangesAGroupAndAnAccountOfAnyDomainRole() throws Exception {
        groupInKeycloak(GROUP_ID, List.of("sysadmin"), Map.of(NW, A_SYSADMIN, NM, A_SYSADMIN, BASE, A_SYSADMIN));
        accountInKeycloak(Map.of(NW, A_SYSADMIN, BASE, A_SYSADMIN));

        assertMembershipChanged(service(A_SYSADMIN, MANAGE_USERS));
    }

    @ParameterizedTest
    @CsvSource({
            "403, 403, 'Keycloak refused to add the user to the group, so the user''s groups are unchanged'",
            "404, 404, 'Keycloak has no such user or group, so the user''s groups are unchanged'",
            "503, 502, 'Keycloak failed to add the user to the group (it answered 503)'"})
    void aMembershipIsNotChangedWhenTheRolesCannotBeRead(int keycloakStatus, int status, String detail)
            throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        KeycloakAdminException failure = new KeycloakAdminException("failed", keycloakStatus, null);

        // The account's roles, then the group's effective ones, then the mapped ones, then the clients
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));
        when(keycloak.getEffectiveUserRoles(any(), any())).thenThrow(failure);
        assertAnswers(status, detail, () -> join(svc));
        when(keycloak.getEffectiveGroupRoles(any(), any())).thenThrow(failure);
        assertAnswers(status, detail, () -> join(svc));
        when(keycloak.getKeycloakRoles(any(), any())).thenThrow(failure);
        assertAnswers(status, detail, () -> join(svc));
        when(keycloak.getKeycloakClientUuids()).thenThrow(failure);
        assertAnswers(status, detail, () -> join(svc));

        assertNoMembershipChange();
    }

    @Test
    void aMembershipIsRecordedWithTheLoginAndTheGroupsPath() throws Exception {
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));
        when(keycloak.getKeycloakUsername(USER_ID)).thenReturn("somebody");
        when(keycloak.getKeycloakGroupPath(GROUP_ID)).thenReturn("/niord/user");

        join(service(AN_ADMIN, MANAGE_USERS));

        verify(changeRecords).recordMade(ChangeKind.USER, "somebody", ChangeAction.JOINED,
                Map.of("group", "/niord/user"));
    }

    @Test
    void aMembershipThatKeycloakRefusesIsNotRecorded() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));
        KeycloakAdminException refused = new KeycloakAdminException("refused", 403, null);
        doThrow(refused).when(keycloak).joinKeycloakGroup(USER_ID, GROUP_ID);
        doThrow(refused).when(keycloak).leaveKeycloakGroup(USER_ID, GROUP_ID);

        assertThrows(NiordWebException.class, () -> join(svc));
        assertThrows(NiordWebException.class, () -> leave(svc));

        verifyNoInteractions(changeRecords);
    }

    @Test
    void nothingIsChangedWhenKeycloakDoesNotShowTheCallerEveryClient() throws Exception {
        // Keycloak leaves out the clients the caller may not view; its own client is in every realm
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        groupInKeycloak(GROUP_ID, List.of("user"), Map.of(NW, Set.of("user")));
        when(keycloak.getKeycloakClientUuids()).thenReturn(Map.of(NW, NW + "-uuid"));

        assertAnswers(403, "Keycloak refused to add the user to the group, so the user's groups are unchanged",
                () -> join(svc));
        assertAnswers(403, "Keycloak refused to change the user, so the user is unchanged",
                () -> svc.updateKeycloakUser(DOMAINS, account(null)));
        assertNoMembershipChange();
        verify(keycloak, never()).updateKeycloakUser(any());
    }

    // ------------------------------------------------------------------------------------------- //
    // Update and delete of an account
    // ------------------------------------------------------------------------------------------- //

    private static UserVo account(String password) {
        UserVo user = new UserVo();
        user.setKeycloakId(USER_ID);
        user.setUsername("somebody");
        user.setKeycloakPassword(password);
        return user;
    }

    @ParameterizedTest
    @ValueSource(strings = {NW, NM, BASE})
    void anAccountAboveTheCallerIsNotUpdatedOrDeleted(String client) throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        accountInKeycloak(Map.of(client, A_SYSADMIN));

        for (String password : new String[] {null, "test-password"}) {
            assertAnswers(403, "The user holds a role above your own, so the user is unchanged",
                    () -> svc.updateKeycloakUser(DOMAINS, account(password)));
        }
        assertAnswers(403, "The user holds a role above your own, so the user is not deleted",
                () -> svc.deleteKeycloakUser(DOMAINS, USER_ID));

        verify(keycloak, never()).updateKeycloakUser(any());
        verify(keycloak, never()).deleteKeycloakUser(any());
    }

    @Test
    void anAccountIsNotUpdatedOrDeletedWhenItsRolesCannotBeRead() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        when(keycloak.getEffectiveUserRoles(any(), any()))
                .thenThrow(new KeycloakAdminException("no such user", 404, null))
                .thenThrow(new IllegalStateException("connection refused"));

        assertAnswers(404, "Keycloak has no such user, so the user is unchanged",
                () -> svc.updateKeycloakUser(DOMAINS, account(null)));
        assertAnswers(502, "Keycloak could not be reached to delete the user",
                () -> svc.deleteKeycloakUser(DOMAINS, USER_ID));

        verify(keycloak, never()).updateKeycloakUser(any());
        verify(keycloak, never()).deleteKeycloakUser(any());
    }

    /** Niord's own records, by user name in any case, for the service to find and save */
    @SuppressWarnings("unchecked")
    private static EntityManager records(UserService svc, User... users) {
        EntityManager em = mock(EntityManager.class);
        when(em.createNamedQuery("User.findByUsername", User.class)).thenAnswer(call -> {
            TypedQuery<User> query = mock(TypedQuery.class);
            when(query.setParameter(eq("username"), any())).thenAnswer(named -> {
                String username = named.getArgument(1, String.class);
                when(query.getSingleResult()).thenAnswer(read -> Arrays.stream(users)
                        .filter(u -> u.getUsername().equalsIgnoreCase(username))
                        .findFirst().orElseThrow(NoResultException::new));
                return query;
            });
            return query;
        });
        when(em.merge(any())).thenAnswer(call -> call.getArgument(0));
        ReflectionTestUtils.setField(svc, "em", em);
        return em;
    }

    private static User record(int id, String username) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setEmail(username + "@example.org");
        return user;
    }

    @ParameterizedTest
    @ValueSource(strings = {"somebody", "SomeBody"})
    void anAccountOfAnEqualRoleIsUpdatedUnderTheNameKeycloakHas(String sentUsername) throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        accountInKeycloak(Map.of(NW, AN_ADMIN, NM, AN_ADMIN));
        when(keycloak.getKeycloakUsername(USER_ID)).thenReturn("somebody");
        User somebody = record(1, "somebody");
        User other = record(2, "other");
        EntityManager em = records(svc, somebody, other);

        UserVo user = account(null);
        user.setUsername(sentUsername);
        user.setEmail("changed@example.org");
        UserVo saved = svc.updateKeycloakUser(DOMAINS, user);

        assertEquals("somebody", saved.getUsername());
        assertEquals("changed@example.org", somebody.getEmail());
        assertEquals("other@example.org", other.getEmail());
        verify(keycloak).updateKeycloakUser(argThat(u -> u.getUsername().equals("somebody")
                && u.getKeycloakId().equals(USER_ID) && u.getEmail().equals("changed@example.org")));
        verify(em).merge(somebody);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "other", "nobody"})
    void anUpdateWithAUserNameThatIsNotTheAccountsChangesNothing(String sentUsername) throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        when(keycloak.getKeycloakUsername(USER_ID)).thenReturn("somebody");
        User other = record(2, "other");
        EntityManager em = records(svc, record(1, "somebody"), other);

        UserVo user = account("test-password");
        user.setUsername(sentUsername);
        user.setEmail("changed@example.org");
        assertAnswers(400, "The user name is not the one Keycloak has for the user, so the user is unchanged",
                () -> svc.updateKeycloakUser(DOMAINS, user));

        assertEquals("other@example.org", other.getEmail());
        verify(keycloak, never()).updateKeycloakUser(any());
        verify(em, never()).merge(any());
        verify(em, never()).persist(any());
    }

    @Test
    void anAccountIsNotUpdatedWhenItsUserNameCannotBeRead() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        when(keycloak.getKeycloakUsername(USER_ID)).thenThrow(new KeycloakAdminException("failed", 503, null));

        assertAnswers(502, "Keycloak failed to change the user (it answered 503)",
                () -> svc.updateKeycloakUser(DOMAINS, account(null)));

        verify(keycloak, never()).updateKeycloakUser(any());
    }

    @Test
    void anAccountOfAnEqualRoleIsDeleted() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        svc.userDeletionService = mock(UserDeletionService.class);
        accountInKeycloak(Map.of(NW, AN_ADMIN, NM, AN_ADMIN));
        when(keycloak.getKeycloakUsername(USER_ID)).thenReturn("somebody");

        svc.deleteKeycloakUser(DOMAINS, USER_ID);

        verify(keycloak).deleteKeycloakUser(USER_ID);
        verify(changeRecords).recordMade(ChangeKind.USER, "somebody", ChangeAction.DELETED, null);
    }

    // ------------------------------------------------------------------------------------------- //
    // The rights on Keycloak's own client
    // ------------------------------------------------------------------------------------------- //

    @ParameterizedTest
    @CsvSource({
            "manage-users, manage-users, true",
            "manage-users, view-users, true",
            "manage-users, query-users, true",
            "manage-users, query-groups, true",
            "manage-clients, view-clients, true",
            "manage-clients, query-clients, true",
            "manage-clients, view-users, false",
            "manage-clients, query-groups, false",
            "view-clients, manage-clients, false",
            "manage-users, impersonation, false",
            "manage-users, realm-admin, false"})
    void aRightToManageHoldsTheRightToViewAndQuery(String held, String right, boolean holds) {
        assertEquals(holds, UserService.holdsKeycloakRight(Set.of(held), right));
    }

    /**
     * A password of spaces only is no password: it is refused with a reason, for a new user and for a change, and
     * Keycloak is not asked. It used to be dropped while the answer said that the user was saved.
     */
    @Test
    void aPasswordOfSpacesOnlyIsRefused() throws Exception {
        UserService svc = service(AN_ADMIN, MANAGE_USERS);
        accountInKeycloak(Map.of());
        when(keycloak.getKeycloakUsername(USER_ID)).thenReturn("somebody");
        for (String password : List.of(" ", "   ", "\t ")) {
            assertAnswers(400, "The password holds only spaces, so no user is added",
                    () -> svc.addKeycloakUser(account(password)));
            assertAnswers(400, "The password holds only spaces, so the user is unchanged",
                    () -> svc.updateKeycloakUser(DOMAINS, account(password)));
        }
        verify(keycloak, never()).addKeycloakUser(any());
        verify(keycloak, never()).updateKeycloakUser(any());
    }
}
