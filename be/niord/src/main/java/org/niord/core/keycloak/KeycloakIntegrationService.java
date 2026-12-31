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
package org.niord.core.keycloak;

import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.keycloak.admin.client.CreatedResponseUtil;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.RoleMappingResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.GroupRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.niord.core.NiordApp;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecordService;
import org.niord.core.domain.Domain;
import org.niord.core.keycloak.KeycloakAdminException.Refusal;
import org.niord.core.settings.Setting.Type;
import org.niord.core.settings.annotation.Setting;
import org.niord.core.user.Roles;
import org.niord.core.user.CurrentUserContext;
import org.niord.core.user.vo.GroupVo;
import org.niord.core.user.vo.UserVo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

/**
 * Provides an interface for Keycloak integration.
 * <p>
 * "Domains" in Niord are mapped to Keycloak bearer-only clients.
 * <p>
 * All authenticated admin operations (clients, roles, users, groups) are performed through the official
 * {@code keycloak-admin-client} Java client ({@link #adminCall}), constructed per request with the current
 * caller's bearer token.
 * <p>
 * The realm is the deployment's, read from the token issuer ({@link #realm()}): one Keycloak can serve several
 * deployments, each in a realm of its own (the shared Keycloak of the test cluster, realms {@code niord-dk} and
 * {@code niord-gl}). {@link #browserUrl()} is the Keycloak the browser reaches, which
 * {@code GET /rest/settings/keycloak} hands the web app at start.
 */
@Service
public class KeycloakIntegrationService {

    /** The realm when the token issuer names none: the base product's own */
    public static final String KEYCLOAK_REALM       = "niord";

    /** The Spring property naming the token issuer: {@code <Keycloak URL>/realms/<realm>} */
    public static final String ISSUER_URI_PROPERTY = "spring.security.oauth2.resourceserver.jwt.issuer-uri";

    /** Keycloak's required action that asks the user for a new password at the next sign-in */
    private static final String UPDATE_PASSWORD = "UPDATE_PASSWORD";

    @Inject
    CurrentUserContext currentUserContext;

    /**
     * The token issuer the resource server validates, {@code <Keycloak URL>/realms/<realm>}. It names the realm
     * the deployment uses and the Keycloak the browser reaches, so both are read from it ({@link #realm()},
     * {@link #browserUrl()}): one deployment value, and the realm cannot drift from the issuer the tokens carry.
     * Empty when the property is not set, as in a unit test; then the realm is {@link #KEYCLOAK_REALM}.
     */
    @Value("${" + ISSUER_URI_PROPERTY + ":}")
    String issuerUri;

        @Setting(value = "authServerUrl", defaultValue = "/auth", editable = false,
            description = "The Keycloak URL. Deployment configuration, not on the Settings page: set by an environment variable or system property of this name, or the settings file.")
    String authServerUrl;

    /**
     * Whether the admin client trusts any TLS certificate and host name on the Keycloak connection. Off
     * by default: the client forwards the caller's bearer token, so the connection must be verified. For
     * a development setup whose Keycloak has a certificate the JVM does not trust; set it as an
     * environment variable or system property, it is read once at start-up.
     */
        @Setting(value = "authServerTrustAllCertificates", defaultValue = "false", type = Type.Boolean, editable = false,
            description = "Development only: trust any TLS certificate and host name on the Keycloak admin connection")
    Boolean authServerTrustAllCertificates;

    @Inject
    NiordApp app;

    /** An account is recorded here, step by step: a password Keycloak refuses leaves the account changed */
    @Inject
    ChangeRecordService changeRecordService;

    private Logger log = LoggerFactory.getLogger(KeycloakIntegrationService.class);

    /******************************/
    /** Keycloak configuration   **/
    /******************************/

    /**
     * Computes the fully-qualified URL to the Keycloak server. A relative {@code authServerUrl} is
     * resolved against the configured {@code baseUri} - never against the Host of the request, which
     * the caller chooses, since the admin client sends the caller's bearer token to this URL.
     */
    private String resolveAuthServerUrl() {
        String url = authServerUrl;
        if (StringUtils.isBlank(url)) {
            throw new RuntimeException("No authServerUrl setting defined");
        }

        // Handle relative auth server url
        if (!url.toLowerCase().startsWith("http")) {
            String baseUri = StringUtils.defaultString(app.getBaseUri());
            if (!url.startsWith("/") && !baseUri.endsWith("/")) {
                url = "/" + url;
            } else if (url.startsWith("/") && baseUri.endsWith("/")) {
                url = url.substring(1);
            }
            url = baseUri + url;
        }

        return url;
    }

    /**
     * Returns the realm of this deployment: the last segment of the token issuer, or {@link #KEYCLOAK_REALM}
     * when the issuer is not set or does not name one.
     */
    public String realm() {
        return StringUtils.defaultIfBlank(realmOf(issuerUri), KEYCLOAK_REALM);
    }

    /**
     * Returns the Keycloak URL the browser reaches, taken from the token issuer: the issuer without its
     * {@code /realms/<realm>} tail. Null when the issuer is not set or does not end in {@code /realms/<realm>}.
     */
    public String browserUrl() {
        String realm = realmOf(issuerUri);
        if (realm == null) {
            return null;
        }
        String issuer = StringUtils.stripEnd(StringUtils.trimToEmpty(issuerUri), "/");
        String url = issuer.substring(0, issuer.length() - "/realms/".length() - realm.length());
        return url.isEmpty() ? null : url;
    }

    /** The realm an issuer names: the segment after its final {@code /realms/}, or null when there is none */
    static String realmOf(String issuerUri) {
        String issuer = StringUtils.stripEnd(StringUtils.trimToEmpty(issuerUri), "/");
        int at = issuer.lastIndexOf("/realms/");
        if (at < 0) {
            return null;
        }
        String realm = issuer.substring(at + "/realms/".length());
        return realm.isEmpty() || realm.contains("/") ? null : realm;
    }

    /********************************/
    /** Keycloak admin client      **/
    /********************************/

    /**
     * Builds a Keycloak admin client bound to the current caller's bearer token.
     * <p>
     * The client forwards the caller's token, so TLS is verified against the JVM's trust store. Only the
     * {@code authServerTrustAllCertificates} setting, meant for a development setup, switches that off.
     *
     * @return an admin client the caller must {@code close()}
     */
    private Keycloak keycloakAdmin() {
        // PORT: getCallerPrincipal() returns a Spring Security Jwt (was a Quarkus principal); a non-null
        // value marks the caller as authenticated.
        Jwt principal = currentUserContext.getCallerPrincipal();
        if (principal == null) {
            throw new IllegalStateException("User not authenticated");
        }
        return Keycloak.getInstance(
                resolveAuthServerUrl(),          // base url; the client appends /admin/realms/{realm}
                realm(),
                null, null,                      // username, password (unused with a pre-issued token)
                null, null,                      // clientId, clientSecret (unused)
                null,                            // sslContext (the JVM default)
                null,                            // custom Jackson provider (default)
                trustAllCertificates(),          // disableTrustManager: off unless a development setup asks
                currentUserContext.getKeycloakAccessToken(),   // pre-issued bearer token
                null);                           // scope
    }

    /** Whether the admin client skips TLS verification: only when the setting explicitly asks for it */
    boolean trustAllCertificates() {
        return Boolean.TRUE.equals(authServerTrustAllCertificates);
    }

    /**
     * Runs an admin operation against the Niord realm, normalizing any Keycloak error response into a
     * {@link KeycloakAdminException} carrying the status (its message the "status = NNN" contract the callers
     * expect) and closing the underlying client afterwards.
     */
    private <R> R adminCall(AdminOp<R> op) throws Exception {
        try (Keycloak keycloak = keycloakAdmin()) {
            try {
                return op.apply(keycloak.realm(realm()));
            } catch (WebApplicationException e) {
                // Inside the client's block: the body of the answer cannot be read once the client is closed
                int status = e.getResponse() != null ? e.getResponse().getStatus() : -1;
                throw new KeycloakAdminException("Unable to execute Keycloak admin request, status = " + status,
                        status, e, refusals(e.getResponse()));
            }
        }
    }

    /**
     * Reads what Keycloak has against a request from the body of its answer: one {@code errorMessage}, with the
     * {@code field} it is about when there is one, or several of them in {@code errors}; and for a password the
     * realm's password policy refuses, an {@code error_description}. Anything else gives no reason.
     */
    private static List<Refusal> refusals(Response response) {
        List<Refusal> refusals = new ArrayList<>();
        try {
            JsonNode body = JsonMapper.shared().readTree(response.readEntity(String.class));
            for (JsonNode error : body.path("errors").isArray() ? body.path("errors") : List.of(body)) {
                String reason = StringUtils.firstNonBlank(error.path("errorMessage").asString(""),
                        error.path("error_description").asString(""));
                String field = StringUtils.trimToNull(error.path("field").asString(""));
                if (reason != null || field != null) {
                    refusals.add(new Refusal(field, reason));
                }
            }
        } catch (RuntimeException e) {
            // No body, or not JSON: the status alone says what happened
        }
        return refusals;
    }

    /** An admin operation performed against the {@link RealmResource} of the Niord realm. */
    @FunctionalInterface
    private interface AdminOp<R> {
        R apply(RealmResource realm) throws Exception;
    }

    /********************************/
    /** Keycloak clients (domains) **/
    /********************************/

    /**
     * Returns the keycloak client for the given domain
     * @param realm the Niord realm resource
     * @param domainId the domain
     * @return the keycloak client for the given domain, or null if not found
     */
    private ClientRepresentation getKeycloakDomainClient(RealmResource realm, String domainId) {
        return realm.clients().findAll().stream()
                .filter(c -> domainId.equals(c.getClientId()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the list of Keycloak domain IDs
     * @return the list of Keycloak domain IDs
     */
    public Set<String> getKeycloakDomainIds() throws Exception {
        return adminCall(realm -> realm.clients().findAll()
                .stream()
                .map(ClientRepresentation::getClientId)
                .collect(Collectors.toSet()));
    }

    /**
     * Returns the id Keycloak knows each client by, keyed by the client id (a domain's client id is the domain's id).
     * Keycloak leaves out the clients the caller may not view.
     */
    public Map<String, String> getKeycloakClientUuids() throws Exception {
        return adminCall(realm -> realm.clients().findAll()
                .stream()
                .collect(Collectors.toMap(ClientRepresentation::getClientId, ClientRepresentation::getId)));
    }

    /**
     * Creates a new Keycloak client based on the given domain template
     * @param domain the domain template
     * @return if the domain was successfully created
     */
    public boolean createKeycloakDomain(Domain domain) throws Exception {
        return adminCall(realm -> {

            // If the domain already exists, bail out
            if (getKeycloakDomainClient(realm, domain.getDomainId()) != null) {
                log.warn("Domain " + domain.getDomainId() + " already exists");
                return false;
            }

            // Create a template for the new client.
            // Jackson 3 removed ObjectMapper.readValue(URL, ...); read the classpath template via its stream.
            ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
            ClientRepresentation client;
            try (InputStream is = getClass().getResourceAsStream("/keycloak-client-template.json")) {
                client = mapper.readValue(is, ClientRepresentation.class);
            }

            // Instantiate it from the domain
            client.setId(null);
            client.setClientId(domain.getDomainId());
            client.setName(domain.getName());

            // Create the client in Keycloak
            try (Response response = realm.clients().create(client)) {
                if (response.getStatus() < 200 || response.getStatus() > 299) {
                    log.error("Failed creating Keycloak domain client " + domain.getDomainId()
                            + ", status = " + response.getStatus());
                    return false;
                }
            }
            log.info("Created Keycloak domain client " + domain.getDomainId());

            // Get hold of the newly created client (with a proper ID)
            ClientRepresentation created = getKeycloakDomainClient(realm, domain.getDomainId());
            ClientResource clientResource = realm.clients().get(created.getId());

            // Define the list of roles to set up for the client
            RoleRepresentation[] roleReps = new RoleRepresentation[] {
                    new RoleRepresentation(Roles.USER, "User", false),
                    new RoleRepresentation(Roles.EDITOR, "Editor", false),
                    new RoleRepresentation(Roles.ADMIN, "Administrator", false),
                    new RoleRepresentation(Roles.SYSADMIN, "System administrator", false),
            };

            // Create the roles in Keycloak.
            // All roles, bar the first, are composite roles that include all previously defined roles
            List<RoleRepresentation> prevRoles = new ArrayList<>();
            for (RoleRepresentation role : roleReps) {
                // Post the new role
                clientResource.roles().create(role);
                log.info("Created role " + role.getName() + " for client " + domain.getDomainId());

                // Fetch the newly created role, in order to retrieve its ID
                RoleRepresentation createdRole = clientResource.roles().get(role.getName()).toRepresentation();

                // The roles are ordered, so that a role is a composite of its previous roles
                if (!prevRoles.isEmpty()) {
                    clientResource.roles().get(createdRole.getName()).addComposites(new ArrayList<>(prevRoles));
                }
                prevRoles.add(createdRole);
            }

            return true;
        });
    }

    /******************************/
    /** Keycloak users & groups  **/
    /******************************/

    /**
     * Adds the user to Keycloak. The password is set on the account Keycloak answers it created; a Keycloak id in the
     * template is ignored.
     * @param user the template user to add
     * @throws KeycloakAdminException when Keycloak does not create the account
     * @throws KeycloakPasswordException when the account is created, but its password is not set
     */
    public void addKeycloakUser(UserVo user) throws Exception {

        boolean withPassword = StringUtils.isNotBlank(user.getKeycloakPassword());

        String createdId = adminCall(realm -> {
            UserRepresentation userRep = new UserRepresentation();
            userRep.setUsername(user.getUsername());
            userRep.setEmail(user.getEmail());
            userRep.setFirstName(user.getFirstName());
            userRep.setLastName(user.getLastName());
            userRep.setEnabled(true);
            if (user.getKeycloakActions() != null) {
                userRep.setRequiredActions(user.getKeycloakActions());
            }

            try (Response response = realm.users().create(userRep)) {
                // UsersResource.create() returns the response instead of throwing, so a rejected
                // creation (e.g. 409 duplicate username/email, 400 validation) must be detected and
                // propagated here — otherwise the caller would sync a user Keycloak never created.
                if (response.getStatus() < 200 || response.getStatus() > 299) {
                    throw new KeycloakAdminException("Unable to create Keycloak user " + user.getUsername()
                            + ", status = " + response.getStatus(), response.getStatus(), null, refusals(response));
                }
                // The Location header carries the new account's id, which only the password step needs
                if (!withPassword) {
                    return null;
                }
                return response.getLocation() != null
                        ? CreatedResponseUtil.getCreatedId(response)
                        : findUserId(realm, user.getUsername());
            }
        });

        changeRecordService.recordMade(ChangeKind.USER, user.getUsername(), ChangeAction.CREATED, null);

        if (withPassword) {
            resetKeycloakPassword(createdId, user, asksForNewPassword(user.getKeycloakActions()));
        }
    }

    /**
     * Updates the user in Keycloak and the local Niord DB. A template without actions keeps the ones the account has
     * pending; so a new password for a user who is still to choose their own is temporary, as the first one was.
     * @param user the template user to update
     * @throws KeycloakAdminException when Keycloak does not change the account
     * @throws KeycloakPasswordException when the account is changed, but its password is not set
     */
    public void updateKeycloakUser(UserVo user) throws Exception {

        AccountUpdate update = adminCall(realm -> {
            UserResource userResource = realm.users().get(user.getKeycloakId());

            // Look up the original user
            UserRepresentation origUser = userResource.toRepresentation();
            List<String> changed = changedFields(origUser, user);

            // Update the user
            origUser.setUsername(user.getUsername());
            origUser.setEmail(user.getEmail());
            origUser.setFirstName(user.getFirstName());
            origUser.setLastName(user.getLastName());
            origUser.setEnabled(true);
            if (user.getKeycloakActions() != null) {
                origUser.setRequiredActions(user.getKeycloakActions());
            }

            userResource.update(origUser);
            return new AccountUpdate(changed, asksForNewPassword(origUser.getRequiredActions()));
        });
        if (!update.changedFields().isEmpty()) {
            changeRecordService.recordMade(ChangeKind.USER, user.getUsername(), ChangeAction.UPDATED,
                    Map.of("changed", update.changedFields()));
        }

        if (StringUtils.isNotBlank(user.getKeycloakPassword())) {
            resetKeycloakPassword(user.getKeycloakId(), user, update.asksForNewPassword());
        }
    }

    /** What an update changed on the account, and whether the account is left with a pending password change **/
    private record AccountUpdate(List<String> changedFields, boolean asksForNewPassword) {
    }

    /** Whether the actions, which may be null, ask the user to choose a new password at the next sign-in **/
    private static boolean asksForNewPassword(List<String> actions) {
        return actions != null && actions.contains(UPDATE_PASSWORD);
    }

    /**
     * The names of the account's fields that the update changes. A change record holds the names only: the name and
     * the address of a person are not kept past the account.
     */
    private static List<String> changedFields(UserRepresentation account, UserVo user) {
        List<String> changed = new ArrayList<>();
        if (differs(account.getEmail(), user.getEmail())) {
            changed.add("email");
        }
        if (differs(account.getFirstName(), user.getFirstName())) {
            changed.add("firstName");
        }
        if (differs(account.getLastName(), user.getLastName())) {
            changed.add("lastName");
        }
        if (Boolean.FALSE.equals(account.isEnabled())) {
            changed.add("enabled");
        }
        if (user.getKeycloakActions() != null && !Set.copyOf(user.getKeycloakActions()).equals(
                account.getRequiredActions() == null ? Set.of() : Set.copyOf(account.getRequiredActions()))) {
            changed.add("requiredActions");
        }
        return changed;
    }

    private static boolean differs(String before, String after) {
        return !StringUtils.defaultString(before).equals(StringUtils.defaultString(after));
    }

    /** Returns the id of the account with exactly this username; Keycloak does not tell letter case apart **/
    private String findUserId(RealmResource realm, String username) throws Exception {
        return realm.users().searchByUsername(username, true).stream()
                .filter(u -> u.getUsername().equalsIgnoreCase(username))
                .map(UserRepresentation::getId)
                .findFirst()
                .orElseThrow(() -> new Exception("Keycloak user " + username + " was created but is not found"));
    }

    /**
     * Sets the password of the account with the given Keycloak id. The log says whose password was set and by whom,
     * never the password.
     * <p>
     * The password is temporary when the user is to choose a new one (the required action UPDATE_PASSWORD): Keycloak
     * takes that action off an account whose password is set as one that is not temporary.
     */
    private void resetKeycloakPassword(String userId, UserVo user, boolean temporary) throws KeycloakPasswordException {
        String username = user.getUsername();
        try {
            adminCall(realm -> {
                CredentialRepresentation credential = new CredentialRepresentation();
                credential.setType(CredentialRepresentation.PASSWORD);
                credential.setValue(user.getKeycloakPassword());
                credential.setTemporary(temporary);

                realm.users().get(userId).resetPassword(credential);
                return null;
            });
        } catch (Exception e) {
            throw new KeycloakPasswordException(e);
        }
        log.info("Password of Keycloak user " + username + " set by "
                + currentUserContext.getCallerPrincipal().getClaimAsString("preferred_username"));
        changeRecordService.recordMade(ChangeKind.USER, username, ChangeAction.UPDATED, Map.of("password", "set"));
    }

    /**
     * Returns the user name of the Keycloak user
     * @param userId the Keycloak ID of the user
     * @return the user name
     */
    public String getKeycloakUsername(String userId) throws Exception {
        return adminCall(realm -> realm.users().get(userId).toRepresentation().getUsername());
    }

    /**
     * Deletes the user from Keycloak
     * @param userId the user to delete
     */
    public void deleteKeycloakUser(String userId) throws Exception {
        adminCall(realm -> {
            realm.users().get(userId).remove();
            return null;
        });
    }

    /**
     * Searches the users from Keycloak matching the given search criteria
     * @return the users from Keycloak
     */
    public List<UserVo> searchKeycloakUsers(String search, int first, int max) throws Exception {
        return adminCall(realm -> realm.users().search(search, first, max)
                .stream()
                .map(this::readUser)
                .collect(Collectors.toList()));
    }

    /** Converts a Keycloak GroupRepresentation to a UserVo **/
    private UserVo readUser(UserRepresentation u) {
        UserVo user = new UserVo();
        user.setKeycloakId(u.getId());
        user.setUsername(u.getUsername());
        user.setEmail(u.getEmail());
        user.setFirstName(u.getFirstName());
        user.setLastName(u.getLastName());
        return user;
    }

    /**
     * Loads the group tree from Keycloak
     * @return the group tree from Keycloak
     */
    public List<GroupVo> getKeycloakGroups() throws Exception {
        return adminCall(realm -> realm.groups().groups()
                .stream()
                .map(this::readGroup)
                .collect(Collectors.toList()));
    }

    /**
     * Returns the groups associated with the given user from Keycloak
     * @return the groups associated with the given user from Keycloak
     */
    public List<GroupVo> getKeycloakUserGroups(String userId) throws Exception {
        return adminCall(realm -> realm.users().get(userId).groups()
                .stream()
                .map(this::readGroup)
                .collect(Collectors.toList()));
    }

    /** Converts a Keycloak GroupRepresentation to a GroupVo **/
    private GroupVo readGroup(GroupRepresentation g) {
        GroupVo group = new GroupVo();
        group.setId(g.getId());
        group.checkCreateDesc("en").setName(g.getName());
        group.setPath(g.getPath());
        if (g.getSubGroups() != null && !g.getSubGroups().isEmpty()) {
            group.setChildren(g.getSubGroups().stream()
                .map(this::readGroup)
                .collect(Collectors.toList()));
        }
        return group;
    }

    /**
     * Returns the path of the group in Keycloak's group tree
     * @param groupId the Keycloak group ID
     * @return the path, which ends with the group's name
     */
    public String getKeycloakGroupPath(String groupId) throws Exception {
        return adminCall(realm -> realm.groups().group(groupId).toRepresentation().getPath());
    }

    /**
     * Assign the user to the given group
     * @param userId the Keycloak user ID
     * @param groupId the Keycloak group ID
     */
    public void joinKeycloakGroup(String userId, String groupId) throws Exception {
        adminCall(realm -> {
            realm.users().get(userId).joinGroup(groupId);
            return null;
        });
    }

    /**
     * Remove the user from the given group
     * @param userId the Keycloak user ID
     * @param groupId the Keycloak group ID
     */
    public void leaveKeycloakGroup(String userId, String groupId) throws Exception {
        adminCall(realm -> {
            realm.users().get(userId).leaveGroup(groupId);
            return null;
        });
    }

    /**
     * Returns the roles of the client that are mapped to the group itself: not those of a parent group, and a
     * composite role by its own name only
     * @param clientUuid the id Keycloak knows the client by, see {@link #getKeycloakClientUuids()}
     * @param groupId the Keycloak group ID
     */
    public List<String> getKeycloakRoles(String clientUuid, String groupId) throws Exception {
        return adminCall(realm -> realm.groups().group(groupId).roles().clientLevel(clientUuid).listAll()
                .stream()
                .map(RoleRepresentation::getName)
                .collect(Collectors.toList()));
    }

    /**
     * Returns the roles a member of the group gets on each of the clients: the group's own and its parent groups',
     * with the roles inside a composite role
     * @param groupId the Keycloak group ID
     * @param clientUuids the clients to read, client id to the id Keycloak knows the client by
     * @return the role names by client id
     */
    public Map<String, Set<String>> getEffectiveGroupRoles(String groupId, Map<String, String> clientUuids)
            throws Exception {
        return effectiveRoles(realm -> realm.groups().group(groupId).roles(), clientUuids);
    }

    /**
     * Returns the roles the account holds on each of the clients: its own and its groups', with the roles inside a
     * composite role
     * @param userId the Keycloak user ID
     * @param clientUuids the clients to read, client id to the id Keycloak knows the client by
     * @return the role names by client id
     */
    public Map<String, Set<String>> getEffectiveUserRoles(String userId, Map<String, String> clientUuids)
            throws Exception {
        return effectiveRoles(realm -> realm.users().get(userId).roles(), clientUuids);
    }

    private Map<String, Set<String>> effectiveRoles(Function<RealmResource, RoleMappingResource> holder,
                                                    Map<String, String> clientUuids) throws Exception {
        return adminCall(realm -> {
            RoleMappingResource mappings = holder.apply(realm);
            Map<String, Set<String>> roles = new HashMap<>();
            clientUuids.forEach((clientId, uuid) -> roles.put(clientId, mappings.clientLevel(uuid).listEffective()
                    .stream()
                    .map(RoleRepresentation::getName)
                    .collect(Collectors.toSet())));
            return roles;
        });
    }
}
