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
package org.niord.core.user;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link UserService#isCallerInRole(String)} on the ticket-authenticated branch (TICKET1), and for
 * {@link UserService#isStaffCaller()}, which says who is answered as staff.
 *
 * <p>A ticket issued with no {@code role} parameter (the common download-link flow) has
 * {@code TicketData.roles == null}. The original code ran {@code Arrays.asList((String[]) null)} which
 * threw a {@link NullPointerException} → HTTP 500. The null-guard makes a role-less ticket grant no role
 * rather than crashing — a ticket only carries a role once {@code TicketRestService} verified the issuing
 * caller held it, so "no roles" means "never checked". These tests use Mockito doubles for the injected
 * collaborators (no container).
 */
class UserServiceIsCallerInRoleTest {

    private UserService serviceWithTicket(TicketService.TicketData ticketData) {
        UserService svc = new UserService();
        CurrentUserContext ctx = mock(CurrentUserContext.class);
        when(ctx.isAnonymous()).thenReturn(true);
        TicketService ticketService = mock(TicketService.class);
        when(ticketService.getTicketDataForCurrentThread()).thenReturn(ticketData);
        svc.currentUserContext = ctx;
        svc.ticketService = ticketService;
        return svc;
    }

    @Test
    void roleLessTicketWithNullRolesGrantsNoRoleInsteadOfNpe() {
        TicketService.TicketData td = mock(TicketService.TicketData.class);
        when(td.getUser()).thenReturn("bob");
        when(td.getRoles()).thenReturn(null); // role-less ticket

        UserService svc = serviceWithTicket(td);

        // Before the fix this threw NullPointerException (HTTP 500); now it returns false.
        assertFalse(svc.isCallerInRole("editor"),
                "a role-less ticket must not NPE and must grant no role");
    }

    @Test
    void ticketWithMatchingRoleStillGrantsThatRoleOnly() {
        TicketService.TicketData td = mock(TicketService.TicketData.class);
        when(td.getUser()).thenReturn("bob");
        when(td.getRoles()).thenReturn(new String[]{"editor"});

        UserService svc = serviceWithTicket(td);

        assertTrue(svc.isCallerInRole("editor"), "the ticket's own role is granted");
        assertFalse(svc.isCallerInRole("admin"), "a role the ticket does not carry is not granted");
    }

    /** The service with a caller whose record in the database is the given one, and whose answers are the given */
    private static UserService withCaller(UserService svc, User user) {
        UserService spy = spy(svc);
        doReturn(user).when(spy).currentUser();
        return spy;
    }

    private static UserService signedInWithRoles(String... roles) {
        UserService svc = new UserService();
        svc.currentUserContext = mock(CurrentUserContext.class);
        when(svc.currentUserContext.isAnonymous()).thenReturn(false);
        when(svc.currentUserContext.currentUserRoles()).thenReturn(Set.of(roles));
        svc.ticketService = mock(TicketService.class);
        return withCaller(svc, new User());
    }

    @Test
    void aSignedInCallerIsStaffOnlyWithTheUserRole() {
        assertTrue(signedInWithRoles("user").isStaffCaller());
        assertTrue(signedInWithRoles("user", "editor", "admin").isStaffCaller());
        assertFalse(signedInWithRoles().isStaffCaller(), "an account without a role here is a visitor");
        assertFalse(signedInWithRoles("some-other-role").isStaffCaller());
    }

    @Test
    void anAnonymousCallerIsNotStaff() {
        assertFalse(withCaller(serviceWithTicket(null), null).isStaffCaller());
    }

    @Test
    void aTicketIsStaffOnlyWhenItWasIssuedToStaff() {
        TicketService.TicketData staff = mock(TicketService.TicketData.class);
        when(staff.getUser()).thenReturn("bob");
        when(staff.isStaff()).thenReturn(true);
        UserService withStaffTicket = withCaller(serviceWithTicket(staff), new User());
        assertTrue(withStaffTicket.isStaffCaller());
        assertFalse(withStaffTicket.isCallerInRole("user"), "being staff's ticket grants no role");

        TicketService.TicketData other = mock(TicketService.TicketData.class);
        when(other.getUser()).thenReturn("eve");
        assertFalse(withCaller(serviceWithTicket(other), new User()).isStaffCaller());
        assertFalse(withCaller(serviceWithTicket(staff), null).isStaffCaller(), "a ticket of a user who is gone");
    }
}
