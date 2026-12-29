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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests of the client roles {@link CurrentUserContext#getKeycloakClientRoles(String)} reads from the caller's token.
 */
class CurrentUserContextTest {

    private final CurrentUserContext context = new CurrentUserContext();

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(Object resourceAccess) {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                Jwt.withTokenValue("test-token").header("alg", "none").claim("resource_access", resourceAccess).build(),
                List.of()));
    }

    @Test
    void theRolesOfTheNamedClientAloneAreRead() {
        signIn(Map.of(
                "realm-management", Map.of("roles", List.of("manage-users", "view-clients")),
                "niord-nw", Map.of("roles", List.of("admin"))));

        assertEquals(Set.of("manage-users", "view-clients"), context.getKeycloakClientRoles("realm-management"));
        assertEquals(Set.of(), context.getKeycloakClientRoles("niord-nm"));
    }

    @Test
    void aTokenWithoutClientRolesOrNoTokenHoldsNone() {
        assertEquals(Set.of(), context.getKeycloakClientRoles("realm-management"));

        signIn("unexpected");
        assertEquals(Set.of(), context.getKeycloakClientRoles("realm-management"));

        signIn(Map.of("realm-management", Map.of()));
        assertEquals(Set.of(), context.getKeycloakClientRoles("realm-management"));
    }
}
