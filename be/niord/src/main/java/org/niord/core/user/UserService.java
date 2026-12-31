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

package org.niord.core.user;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecordService;
import org.niord.core.domain.Domain;
import org.niord.core.keycloak.KeycloakAdminException;
import org.niord.core.keycloak.KeycloakIntegrationService;
import org.niord.core.keycloak.KeycloakPasswordException;
import org.niord.core.service.BaseService;
import org.niord.core.user.vo.GroupVo;
import org.niord.core.user.vo.UserVo;
import org.niord.core.util.TextUtils;
import org.niord.core.web.NiordWebException;
import org.niord.model.DataFilter.UserResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.inject.Inject;
import jakarta.persistence.NoResultException;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Defines the API for accessing users either from the database or from Keycloak
 */
@Service
@SuppressWarnings("unused")
public class UserService extends BaseService {

    public static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[_A-Za-z0-9-\\+]+(\\.[_A-Za-z0-9-]+)*@"
                    + "[A-Za-z0-9-]+(\\.[A-Za-z0-9]+)*(\\.[A-Za-z]{2,})$");

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    /** The shortest (trimmed) name {@link #searchUsers(String)} searches for; a shorter one matches nothing. */
    static final int MIN_SEARCH_TERM_LENGTH = 2;

    /** The most users {@link #searchUsers(String)} returns. */
    static final int MAX_SEARCH_RESULTS = 25;

    /** The client whose roles hold in every domain, as {@code SecurityConfig} reads it */
    @Value("${niord.oidc.base-client:niord-client-master}")
    String baseClient;

    @Inject
    TicketService ticketService;

    @Inject
    KeycloakIntegrationService keycloakIntegrationService;

    @Inject
    ChangeRecordService changeRecordService;

    @Inject
    CurrentUserContext currentUserContext;

    @Inject
    UserCreationService userCreationService;

    @Inject
    UserDeletionService userDeletionService;

    /************************/
    /** Current User       **/
    /************************/

    /**
     * Returns the currently authenticated user.
     * If necessary the user is created and updated in the database
     *
     * @return the currently authenticated user
     */
    @Transactional
    public User currentUser() {
        if (currentUserContext.isAnonymous()) {

            // Check if the ticket service has resolved a ticket for the current thread
            TicketService.TicketData ticketData = ticketService.getTicketDataForCurrentThread();
            if (ticketData != null && StringUtils.isNotBlank(ticketData.getUser())) {
                return findByUsername(ticketData.getUser());
            } else {
                return null;
            }
        }

        // PORT: OidcJwtCallerPrincipal.getName() returned the "preferred_username" claim;
        // PORT: Jwt.getName() returns the subject, so read the claim explicitly to stay faithful.
        String username = currentUserContext.getCallerPrincipal().getClaimAsString("preferred_username");
        User user = findByUsername(username);

        if (user == null) {
            // New user: create the mirror row in its own short transaction (UserCreationService), so
            // a duplicate insert — a concurrent first request for the same user, or a second
            // get-or-create within this request — aborts only that transaction instead of failing
            // this one at commit with a duplicate key / HTTP 500.
            RuntimeException creationFailure = null;
            try {
                userCreationService.createUser(currentUserContext.getCallerPrincipal());
            } catch (RuntimeException e) {
                creationFailure = e;
                log.debug("User " + username + " was created concurrently: " + e.getMessage());
            }

            // Return the committed row — ours, or the creation-race winner's — managed in this transaction
            user = findByUsername(username);
            if (user == null) {
                throw creationFailure != null
                        ? creationFailure
                        : new IllegalStateException("Unable to create or resolve user " + username);
            }

        } else if (user.userChanged(currentUserContext.getCallerPrincipal())) {
            // User data updated
            user.copyToken(currentUserContext.getCallerPrincipal());
            user = saveEntity(user);
            log.info("Updated user " + user);
        }
        return user;
    }

    /**
     * Returns a user resolver that, for the duration of the current transaction only,
     * may be used by a DataFilter to check the current user.
     * @return a user resolver
     */
    public UserResolver userResolver() {
        return new CurrentTransactionUserResolver(this, currentUserContext);
    }

    /**
     * Test if the caller has a given security role.
     *
     * @param role The name of the security role.
     * @return True if the caller has the specified role.
     */
    public boolean isCallerInRole(String role) {
        if (currentUserContext.isAnonymous()) {

            // Check if the ticket service has resolved a ticket for the current thread
            TicketService.TicketData ticketData = ticketService.getTicketDataForCurrentThread();
            if (ticketData != null && StringUtils.isNotBlank(ticketData.getUser())) {
                // A role-less ticket (issued with no 'role' param) has null roles — grant no role
                // rather than NPE. A ticket only carries a role once TicketRestService verified the
                // issuing caller held it, so "no roles" means "never checked". TICKET1.
                String[] ticketRoles = ticketData.getRoles();
                return ticketRoles != null && Arrays.asList(ticketRoles).contains(role);
            }
            return false;
        }

        // PORT: identity.hasRole(role) -> match against the granted authorities. Re-wire the
        // PORT: exact Keycloak-role -> authority mapping (prefix handling) during the IT stage.
        return currentUserContext.currentUserRoles().contains(role);
    }

    /**
     * Returns whether the caller is staff of the current domain: a signed-in user who holds the user role there, or
     * a caller with a ticket issued to such a user. Everybody else, a signed-in account without a role in the domain
     * among them, is answered as an anonymous visitor where an endpoint gives staff more.
     * <p>
     * It says who the caller is, and grants no role: what needs a role asks {@link #isCallerInRole(String)}.
     *
     * @return whether the caller is staff of the current domain
     */
    @Transactional
    public boolean isStaffCaller() {
        // Also adds a user who signs in for the first time to the database
        if (currentUser() == null) {
            return false;
        }
        if (currentUserContext.isAnonymous()) {
            TicketService.TicketData ticketData = ticketService.getTicketDataForCurrentThread();
            return ticketData != null && ticketData.isStaff();
        }
        return isCallerInRole(Roles.USER);
    }

    /*************************/
    /** Database Users      **/
    /*************************/

    /**
     * Looks up the {@code User} with the given username
     *
     * @param username the user name
     * @return the user or null
     */
    public User findByUsername(String username) {
        if (StringUtils.isBlank(username)) {
            return null;
        }
        try {
            return em.createNamedQuery("User.findByUsername", User.class)
                    .setParameter("username", username)
                    .getSingleResult();
        } catch (NoResultException e) {
            // Only "no such user" maps to null; infrastructure failures must surface rather than
            // masquerade as an anonymous caller (a swallowed lookup failure turns into a duplicate
            // user insert).
            return null;
        }
    }

    /**
     * Looks up a {@code User} with the email.
     * <p>
     * An address is not unique among users (the column has no unique constraint, and data carried over from
     * the earlier product holds addresses that two users share), so one user or several mean "a user has this
     * address", never an error; of several, the one created first (the lowest id) is returned.
     *
     * @param email the user email
     * @return the user with the lowest id that has the email, or null if no user has it
     */
    public User findByEmail(String email) {
        if (StringUtils.isBlank(email)) {
            return null;
        }
        List<User> users = em.createNamedQuery("User.findByEmail", User.class)
                .setParameter("email", email)
                .setMaxResults(1)
                .getResultList();
        return users.isEmpty() ? null : users.getFirst();
    }

    /**
     * Looks up the {@code User}s with the given usernames
     *
     * @param usernames the user names
     * @return the users with the names, an empty list for none
     * @throws jakarta.persistence.PersistenceException if the look-up fails: a failure is not reported as "none found"
     */
    public List<User> findByUsernames(Set<String> usernames) {
        if (usernames != null && !usernames.isEmpty()) {
            // Lower-case (not upper-case) to match the named query's "lower(u.username) in (:usernames)".
            // Under MySQL's case-insensitive collation the mismatched upper-casing happened to match; on
            // PostgreSQL's case-sensitive IN it matched nothing, silently breaking findByUsernames.
            usernames = usernames.stream()
                    .map(UserService::usernameKey)
                    .collect(Collectors.toSet());
            return em.createNamedQuery("User.findByUsernames", User.class)
                    .setParameter("usernames", usernames)
                    .getResultList();
        }
        return Collections.emptyList();
    }

    /**
     * The key a user name is looked up by in a map: Keycloak keeps every user name in small letters, while Niord's own
     * record holds the name as it was typed until the user signs in
     */
    private static String usernameKey(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    /**
     * Searches for users whose user name, e-mail, first or last name contains the given name.
     * <p>
     * The search backs the user and e-mail autocomplete fields, which any signed-in user can call, so it
     * is bounded: the (trimmed) name must be at least {@link #MIN_SEARCH_TERM_LENGTH} characters, it is
     * matched as text (its LIKE wildcards are escaped), and at most {@link #MAX_SEARCH_RESULTS} users are
     * returned.
     *
     * @param name the name to match
     * @return the matching users
     */
    public List<User> searchUsers(String name) {
        String term = StringUtils.trimToEmpty(name);
        if (term.length() < MIN_SEARCH_TERM_LENGTH) {
            return Collections.emptyList();
        }
        return em.createNamedQuery("User.searchUsers", User.class)
                .setParameter("term", "%" + TextUtils.escapeLike(term.toLowerCase()) + "%")
                .setMaxResults(MAX_SEARCH_RESULTS)
                .getResultList();
    }

    /**
     * Returns a list of persisted users based on a list of template users
     * @param users the list of users to look up persisted users for
     * @return the list of corresponding persisted users
     */
    public List<User> persistedUsers(List<User> users) {
        return users.stream()
                .map(c -> findByUsername(c.getUsername()))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }

    /**
     * Returns all users
     * @return all users
     */
    public List<User> allUsers() {
        return getAll(User.class);
    }

    /*************************/
    /** Keycloak Users      **/
    /*************************/

    /**
     * Adds the user to Keycloak and the local Niord DB
     * @param user the template user to add
     * @throws NiordWebException 409 when the user name or the e-mail address is in use, 400 when the password holds
     *         only spaces or Keycloak does not accept a value, 403 when it refuses, and 502 when it fails or cannot be reached
     */
    public UserVo addKeycloakUser(UserVo user) {
        refusePasswordOfSpaces("so no user is added", user);
        try {
            keycloakIntegrationService.addKeycloakUser(user);
        } catch (KeycloakPasswordException e) {
            NiordWebException failure = passwordChangeFailed("so the user has none", e);
            throw new NiordWebException("The user is added, but " + failure.getReason() + ". Edit the user to set one",
                    failure.getStatusCode().value());
        } catch (Exception e) {
            throw userChangeFailed("add the user", "so no user is added", user, e);
        }
        return syncKeycloakUserWithNiord(user).toVo();
    }

    /**
     * Updates the user in Keycloak and the local Niord DB. The account is named by its Keycloak id and Niord's own
     * record by the user name, so both are written under the name Keycloak has for the id: an update never renames a
     * user, and never reaches the record of another one.
     * @param domains every domain, the inactive ones included
     * @param user the template user to update
     * @throws NiordWebException 403 when the account holds a role above the caller's own; 400 when the user name is
     *         not the account's (upper and lower case aside); and as {@link #addKeycloakUser}
     */
    public UserVo updateKeycloakUser(Collection<Domain> domains, UserVo user) {
        String action = "change the user";
        String outcome = "so the user is unchanged";
        refusePasswordOfSpaces(outcome, user);
        checkUserChange(action, outcome, domains, user.getKeycloakId());
        user.setUsername(accountUsername(action, outcome, user));
        try {
            keycloakIntegrationService.updateKeycloakUser(user);
        } catch (KeycloakPasswordException e) {
            NiordWebException failure = passwordChangeFailed("so the password is unchanged", e);
            throw new NiordWebException("Any other change is saved in Keycloak, but " + failure.getReason(),
                    failure.getStatusCode().value());
        } catch (Exception e) {
            throw userChangeFailed(action, outcome, user, e);
        }
        return syncKeycloakUserWithNiord(user).toVo();
    }

    /** Refuses a password of only spaces. No password, or an empty one, asks for no change of it */
    private static void refusePasswordOfSpaces(String outcome, UserVo user) {
        if (StringUtils.isNotEmpty(user.getKeycloakPassword()) && StringUtils.isBlank(user.getKeycloakPassword())) {
            throw new NiordWebException("The password holds only spaces, " + outcome, 400);
        }
    }

    /** The user name Keycloak has for the account, which must be the one the user is sent with */
    private String accountUsername(String action, String outcome, UserVo user) {
        String username;
        try {
            username = keycloakIntegrationService.getKeycloakUsername(user.getKeycloakId());
        } catch (Exception e) {
            throw keycloakChangeFailed(action, outcome, "user", e);
        }
        if (username == null || !username.equalsIgnoreCase(user.getUsername())) {
            throw new NiordWebException("The user name is not the one Keycloak has for the user, " + outcome, 400);
        }
        return username;
    }

    /**
     * Synchronize the Keycloak user to the local Niord DB
     * @param userVo the Keycloak user
     * @return the updated user
     */
    private User syncKeycloakUserWithNiord(UserVo userVo) {

        User user = findByUsername(userVo.getUsername());

        if (user == null) {
            // New user
            user = new User(userVo);
            user = saveEntity(user);
            log.info("Created new user from Keycloak " + user.getUsername());

        } else {
            // User data updated
            user.copyUser(userVo);
            user = saveEntity(user);
            log.info("Updated user from Keycloak " + user.getUsername());
        }

        return user;
    }

    /**
     * Deletes the user from Keycloak, once Niord's own record of the user has stopped mailing the user
     * ({@link UserDeletionService#stopMailing}, committed first, so that a failure anywhere is repaired by deleting
     * again): the user is off every mailing list and the mails queued for the user, and the record's e-mail address
     * is cleared, so that the Manage Recipients drawer and the e-mail suggestions no longer offer the user. The record
     * itself stays, for the messages, comments and history the user made; a user created again with the same user
     * name gets the address back, but not the lists.
     *
     * @param domains every domain, the inactive ones included
     * @param userId the Keycloak ID of the user to delete
     * @throws NiordWebException 403 when the account holds a role above the caller's own
     */
    public void deleteKeycloakUser(Collection<Domain> domains, String userId) throws Exception {
        checkUserChange("delete the user", "so the user is not deleted", domains, userId);
        String username = keycloakIntegrationService.getKeycloakUsername(userId);
        userDeletionService.stopMailing(username);
        keycloakIntegrationService.deleteKeycloakUser(userId);
        changeRecordService.recordMade(ChangeKind.USER, StringUtils.defaultIfBlank(username, userId),
                ChangeAction.DELETED, null);
    }

    /**
     * Returns the users from Keycloak
     * @return the users from Keycloak
     */
    public List<UserVo> searchKeycloakUsers(String search, int first, int max) {
        try {
            List<UserVo> users = keycloakIntegrationService.searchKeycloakUsers(search, first, max);

            // Merge the user data from Keycloak with local user data that is not stored in Keycloak
            // For now, this is only the "language" attribute
            Set<String> usernames = users.stream()
                    .map(UserVo::getUsername)
                    .collect(Collectors.toSet());
            Map<String, User> userMap = findByUsernames(usernames).stream()
                    .collect(Collectors.toMap(u -> usernameKey(u.getUsername()), Function.identity()));

            users.stream()
                .filter(u -> userMap.containsKey(usernameKey(u.getUsername())))
                .forEach(u -> u.setLanguage(userMap.get(usernameKey(u.getUsername())).getLanguage()));

            return users;
        } catch (Exception e) {
            log.error("Error reading Keycloak users: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Returns the domain groups from Keycloak
     * @param domain the domain the caller works in
     * @param domains every domain, the inactive ones included
     * @return the domain groups
     */
    public List<GroupVo> getKeycloakGroups(Domain domain, Collection<Domain> domains) {
        try {
            List<GroupVo> groups = keycloakIntegrationService.getKeycloakGroups();
            resolveKeycloakGroupAccess(domain, domains, groups);
            return groups;
        } catch (Exception e) {
            log.error("Error reading Keycloak groups: " + e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    /**
     * Returns the user groups from Keycloak
     * @param domain the domain the caller works in
     * @param domains every domain, the inactive ones included
     * @return the user groups
     */
    public List<GroupVo> getKeycloakUserGroups(Domain domain, Collection<Domain> domains, String userId) {
        try {
            List<GroupVo> groups =  keycloakIntegrationService.getKeycloakUserGroups(userId);
            resolveKeycloakGroupAccess(domain, domains, groups);
            return groups;
        } catch (Exception e) {
            log.debug("Error reading Keycloak user groups: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Marks the groups (and sub-groups) the caller may add users to and remove them from: the groups
     * {@link #groupRefusal} has nothing against. A group whose roles cannot be read is not active.
     **/
    private void resolveKeycloakGroupAccess(Domain domain, Collection<Domain> domains, List<GroupVo> groups) {
        Map<String, String> clients = null;
        try {
            clients = roleClients(domains);
        } catch (Exception e) {
            log.debug("Error reading Keycloak clients : " + e.getMessage());
        }
        for (GroupVo group : groups) {
            resolveKeycloakGroupAccess(domain, clients, group);
        }
    }

    private void resolveKeycloakGroupAccess(Domain domain, Map<String, String> clients, GroupVo group) {
        try {
            group.setActive(clients != null && groupRefusal(domain, clients, group.getId()) == null);
        } catch (Exception e) {
            group.setActive(false);
            log.debug("Error reading Keycloak group access : " + e.getMessage());
        }
        if (group.getChildren() != null) {
            group.getChildren().forEach(g -> resolveKeycloakGroupAccess(domain, clients, g));
        }
    }

    /**
     * Assign the user to the given group
     * @param domain the domain the caller works in
     * @param domains every domain, the inactive ones included
     * @param userId the Keycloak user ID
     * @param groupId the Keycloak group ID
     * @throws NiordWebException 403 when the group or the account is above the caller's own roles, before Keycloak is
     *         asked for the change; and when Keycloak refuses (403), knows no such user or group (404), or fails or
     *         cannot be reached (502): the change of access did not happen, and the caller must not be told it did
     */
    public void joinKeycloakGroup(Domain domain, Collection<Domain> domains, String userId, String groupId) {
        String action = "add the user to the group";
        checkGroupChange(action, domain, domains, userId, groupId);
        try {
            keycloakIntegrationService.joinKeycloakGroup(userId, groupId);
        } catch (Exception e) {
            throw groupChangeFailed(action, e);
        }
        recordGroupChange(ChangeAction.JOINED, userId, groupId);
    }

    /**
     * Records that a user was added to or removed from a group, once Keycloak has done it. The login and the group's
     * path are asked for afterwards; without an answer the record has Keycloak's ids, as the change is made.
     */
    private void recordGroupChange(ChangeAction action, String userId, String groupId) {
        changeRecordService.recordMade(ChangeKind.USER,
                nameOr(userId, () -> keycloakIntegrationService.getKeycloakUsername(userId)), action,
                Map.of("group", nameOr(groupId, () -> keycloakIntegrationService.getKeycloakGroupPath(groupId))));
    }

    private static String nameOr(String id, Callable<String> lookUp) {
        try {
            return StringUtils.defaultIfBlank(lookUp.call(), id);
        } catch (Exception e) {
            log.warn("No name from Keycloak for {}: {}", id, e.toString());
            return id;
        }
    }

    /**
     * Removes the user from the given group
     * @param domain the domain the caller works in
     * @param domains every domain, the inactive ones included
     * @param userId the Keycloak user ID
     * @param groupId the Keycloak group ID
     * @throws NiordWebException as {@link #joinKeycloakGroup}
     */
    public void leaveKeycloakGroup(Domain domain, Collection<Domain> domains, String userId, String groupId) {
        String action = "remove the user from the group";
        checkGroupChange(action, domain, domains, userId, groupId);
        try {
            keycloakIntegrationService.leaveKeycloakGroup(userId, groupId);
        } catch (Exception e) {
            throw groupChangeFailed(action, e);
        }
        recordGroupChange(ChangeAction.LEFT, userId, groupId);
    }

    /*****************************************/
    /** The caller's own roles as a ceiling **/
    /*****************************************/

    /**
     * The four domain roles, lowest first. Any other client role of a domain gives nothing in Niord, so it is not
     * weighed, even for a caller who holds it (a realm may keep one from an earlier version).
     */
    private static final List<String> ROLE_LADDER = List.of(Roles.USER, Roles.EDITOR, Roles.ADMIN, Roles.SYSADMIN);

    /** Keycloak's own client, whose roles are the rights to administer the realm */
    static final String REALM_MANAGEMENT = "realm-management";

    /** Refuses the change unless both the group and the account are within the caller's own roles */
    private void checkGroupChange(String action, Domain domain, Collection<Domain> domains, String userId,
                                  String groupId) {
        String refusal;
        try {
            Map<String, String> clients = roleClients(domains);
            refusal = groupRefusal(domain, clients, groupId);
            if (refusal == null) {
                refusal = userRefusal(clients, userId);
            }
        } catch (Exception e) {
            throw groupChangeFailed(action, e);
        }
        if (refusal != null) {
            throw refused(action, refusal, "so the user's groups are unchanged");
        }
    }

    /** Refuses the change unless the account is within the caller's own roles */
    private void checkUserChange(String action, String outcome, Collection<Domain> domains, String userId) {
        String refusal;
        try {
            refusal = userRefusal(roleClients(domains), userId);
        } catch (Exception e) {
            throw keycloakChangeFailed(action, outcome, "user", e);
        }
        if (refusal != null) {
            throw refused(action, refusal, outcome);
        }
    }

    private static NiordWebException refused(String action, String refusal, String outcome) {
        log.warn("Refused to " + action + ": " + refusal);
        return new NiordWebException(refusal + ", " + outcome, 403);
    }

    /**
     * The clients whose roles are weighed, client id to the id Keycloak knows the client by: every domain's, the base
     * client, whose roles hold in every domain, and Keycloak's own {@link #REALM_MANAGEMENT}. A domain without a
     * client in Keycloak gives nobody a role and is left out. Keycloak leaves out the clients the caller may not view,
     * and every realm has {@link #REALM_MANAGEMENT}, so without it the roles are not readable and nothing is allowed.
     */
    private Map<String, String> roleClients(Collection<Domain> domains) throws Exception {
        Map<String, String> clients = new HashMap<>(keycloakIntegrationService.getKeycloakClientUuids());
        if (!clients.containsKey(REALM_MANAGEMENT)) {
            throw new KeycloakAdminException("The caller may not view the clients of the realm", 403, null);
        }
        Set<String> weighed = domains.stream().map(Domain::getDomainId).collect(Collectors.toSet());
        weighed.add(baseClient);
        weighed.add(REALM_MANAGEMENT);
        clients.keySet().retainAll(weighed);
        return clients;
    }

    /**
     * Why the caller may not add users to the group or remove them from it, or null when the caller may. The group
     * must map, in the domain the caller works in, one of the four domain roles that the caller holds; and it must
     * give nothing above the caller's own roles, here or in any other domain.
     */
    private String groupRefusal(Domain domain, Map<String, String> clients, String groupId) throws Exception {
        String domainClient = domain == null ? null : clients.get(domain.getDomainId());
        if (domainClient == null || keycloakIntegrationService.getKeycloakRoles(domainClient, groupId).stream()
                .filter(ROLE_LADDER::contains).noneMatch(this::isCallerInRole)) {
            return "The group gives no role you hold in the domain you work in";
        }
        return switch (beyondCaller(keycloakIntegrationService.getEffectiveGroupRoles(groupId, clients))) {
            case NOTHING -> null;
            case ROLE -> "The group gives a role above your own";
            case KEYCLOAK_RIGHT -> "The group gives a right in Keycloak that you do not hold";
        };
    }

    /** Why the caller may not change the account, or null when the caller may: it holds more than the caller */
    private String userRefusal(Map<String, String> clients, String userId) throws Exception {
        return switch (beyondCaller(keycloakIntegrationService.getEffectiveUserRoles(userId, clients))) {
            case NOTHING -> null;
            case ROLE -> "The user holds a role above your own";
            case KEYCLOAK_RIGHT -> "The user holds a right in Keycloak that you do not hold";
        };
    }

    /** What a group or an account has beyond the caller */
    private enum Beyond { NOTHING, ROLE, KEYCLOAK_RIGHT }

    /**
     * Weighs effective roles, by client id, against the caller. The caller's level is the highest of the four roles
     * the caller holds in the current domain; an equal or lower role is within it in any domain, since an
     * administrator of one domain manages the users of all.
     */
    private Beyond beyondCaller(Map<String, Set<String>> rolesByClient) {
        int callersLevel = level(ROLE_LADDER.stream().filter(this::isCallerInRole).toList());
        boolean above = rolesByClient.entrySet().stream()
                .filter(e -> !e.getKey().equals(REALM_MANAGEMENT))
                .anyMatch(e -> level(e.getValue()) > callersLevel);
        if (above) {
            return Beyond.ROLE;
        }
        Set<String> callersRights = currentUserContext.getKeycloakClientRoles(REALM_MANAGEMENT);
        return rolesByClient.getOrDefault(REALM_MANAGEMENT, Set.of()).stream()
                .allMatch(right -> holdsKeycloakRight(callersRights, right)) ? Beyond.NOTHING : Beyond.KEYCLOAK_RIGHT;
    }

    /** The place of the highest of the roles on the ladder, -1 for none */
    private static int level(Collection<String> roles) {
        return roles.stream().mapToInt(ROLE_LADDER::indexOf).max().orElse(-1);
    }

    /**
     * Whether the caller's rights on {@link #REALM_MANAGEMENT} hold the given one. In Keycloak a right to manage a
     * thing includes viewing and querying it, but the role {@code manage-x} does not contain {@code view-x} and
     * {@code query-x}, so that is spelled out here; {@code manage-users} is also the right to the groups.
     */
    static boolean holdsKeycloakRight(Set<String> callersRights, String right) {
        if (callersRights.contains(right)) {
            return true;
        }
        if (right.equals("query-groups")) {
            return callersRights.contains("manage-users");
        }
        for (String lesser : List.of("view-", "query-")) {
            if (right.startsWith(lesser)) {
                return callersRights.contains("manage-" + right.substring(lesser.length()));
            }
        }
        return false;
    }

    /**
     * The answer to a group join or leave that Keycloak did not carry out, or whose roles it did not let Niord read.
     * The old system logged the failure and answered 204, so the administrator was told a change of access was done
     * when it was not.
     */
    static NiordWebException groupChangeFailed(String action, Exception e) {
        return keycloakChangeFailed(action, "so the user's groups are unchanged", "user or group", e);
    }

    /**
     * The answer to a user that Keycloak did not create or change: 409 when the user name or the e-mail address is in
     * use, 400 when Keycloak does not accept a value, and otherwise as {@link #keycloakChangeFailed}
     */
    private static NiordWebException userChangeFailed(String action, String outcome, UserVo user, Exception e) {
        if (e instanceof KeycloakAdminException kc && kc.getStatus() == 409) {
            log.warn("Keycloak did not " + action + ": " + e.getMessage());
            return new NiordWebException(valueInUse(kc, user) + " is already in use, " + outcome, 409);
        }
        return notAccepted(action, "user", outcome, e);
    }

    /** The answer to a password Keycloak did not set, once the account itself was created or changed */
    private static NiordWebException passwordChangeFailed(String outcome, KeycloakPasswordException e) {
        return notAccepted("set the password", "password", outcome, e.getCause());
    }

    /** 400 with Keycloak's reason when it does not accept a value, and otherwise as {@link #keycloakChangeFailed} */
    private static NiordWebException notAccepted(String action, String subject, String outcome, Exception e) {
        if (e instanceof KeycloakAdminException kc && kc.getStatus() == 400) {
            log.warn("Keycloak did not " + action + ": " + e.getMessage());
            String values = kc.getRefusals().stream()
                    .map(r -> FIELD_NAMES.getOrDefault(StringUtils.defaultString(r.field()),
                            StringUtils.defaultString(r.field(), subject)) + inWords(r.reason()))
                    .collect(Collectors.joining(" and the "));
            return new NiordWebException("Keycloak does not accept the " + StringUtils.defaultIfEmpty(values, subject)
                    + ", " + outcome, 400);
        }
        return keycloakChangeFailed(action, outcome, "user", e);
    }

    /** Keycloak's names of the fields of a user, as the sentences name them */
    private static final Map<String, String> FIELD_NAMES = Map.of("username", "user name", "email", "e-mail address",
            "firstName", "first name", "lastName", "last name");

    /**
     * Keycloak's reason in brackets, or nothing without one. The reason is a sentence, or a message key that is read as
     * words: "error-invalid-email" is "invalid email".
     */
    private static String inWords(String reason) {
        if (StringUtils.isBlank(reason)) {
            return "";
        }
        String words = reason.matches("error-[a-z0-9-]+")
                ? reason.substring("error-".length()).replace('-', ' ')
                : StringUtils.stripEnd(reason, ". ");
        return " (" + words + ")";
    }

    /** Which value of the user Keycloak says another account has: it names the user name, the address or both */
    private static String valueInUse(KeycloakAdminException e, UserVo user) {
        String reason = e.getRefusals().stream().map(KeycloakAdminException.Refusal::reason)
                .filter(Objects::nonNull).collect(Collectors.joining(" ")).toLowerCase(Locale.ROOT);
        String username = "user name '" + user.getUsername() + "'";
        String email = "e-mail address '" + user.getEmail() + "'";
        if (StringUtils.isBlank(user.getEmail()) || (reason.contains("username") && !reason.contains("email"))) {
            return "The " + username;
        }
        return reason.contains("email") && !reason.contains("username")
                ? "The " + email : "The " + username + " or the " + email;
    }

    /**
     * The answer to a change Keycloak did not carry out: 403 when Keycloak refused it, 404 when it knows no such
     * account or group, and 502 when it failed or could not be reached.
     */
    private static NiordWebException keycloakChangeFailed(String action, String outcome, String subject, Exception e) {
        log.warn("Keycloak did not " + action + ": " + e.getMessage());
        if (e instanceof KeycloakAdminException kc) {
            if (kc.getStatus() == 403) {
                return new NiordWebException("Keycloak refused to " + action + ", " + outcome, 403);
            }
            if (kc.getStatus() == 404) {
                return new NiordWebException("Keycloak has no such " + subject + ", " + outcome, 404);
            }
            return new NiordWebException("Keycloak failed to " + action + " (it answered " + kc.getStatus() + ")",
                    502);
        }
        // The exception's own text (the admin client's, naming the connection) stays in the log
        return new NiordWebException("Keycloak could not be reached to " + action, 502);
    }
}
