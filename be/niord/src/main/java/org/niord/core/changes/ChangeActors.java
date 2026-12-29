/*
 * Copyright 2026 Danish Emergency Management Agency.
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
package org.niord.core.changes;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.batch.BatchData;
import org.niord.core.publication.series.ActorKind;
import org.niord.core.user.CurrentUserContext;
import org.niord.core.user.TicketService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

/**
 * Says who makes the change that the current thread carries out: the signed-in user of a request, the person who
 * started an import, or the system itself. It reads no database row, so it also answers while a transaction fails.
 */
@Service
public class ChangeActors {

    /** How a log line names the system, when no person is known */
    static final String SYSTEM_LABEL = "system";

    private static final ThreadLocal<Actor> IMPORTER = new ThreadLocal<>();

    private final CurrentUserContext currentUserContext;

    private final TicketService ticketService;

    ChangeActors(CurrentUserContext currentUserContext, TicketService ticketService) {
        this.currentUserContext = currentUserContext;
        this.ticketService = ticketService;
    }

    /**
     * Who makes a change.
     *
     * @param kind     a person, an import or the system
     * @param username the login of the person, or null when none is known; never a made-up one
     * @param domainId the domain an import was started in, or null
     */
    public record Actor(ActorKind kind, String username, String domainId) {
    }

    /**
     * Work done for an import
     *
     * @param <T> the result
     * @param <E> the exception the work may throw
     */
    @FunctionalInterface
    public interface Work<T, E extends Exception> {
        T call() throws E;
    }

    /** Returns who makes the change the current thread carries out */
    public Actor current() {
        Actor importer = IMPORTER.get();
        if (importer != null) {
            return importer;
        }
        String username = currentUsername();
        return new Actor(username != null ? ActorKind.USER : ActorKind.SYSTEM, username, null);
    }

    /** Returns the login of the person who makes the change, or {@value #SYSTEM_LABEL}, for a log line */
    public String label() {
        return StringUtils.defaultIfBlank(current().username(), SYSTEM_LABEL);
    }

    private String currentUsername() {
        if (currentUserContext.isAnonymous()) {
            TicketService.TicketData ticket = ticketService.getTicketDataForCurrentThread();
            return ticket == null ? null : StringUtils.trimToNull(ticket.getUser());
        }
        Jwt principal = currentUserContext.getCallerPrincipal();
        return principal == null ? null : StringUtils.trimToNull(principal.getClaimAsString("preferred_username"));
    }

    /**
     * Does a part of a batch job's work in the name of the person who started the job: the job's thread has no
     * signed-in user.
     *
     * @param job  the job, or null
     * @param work the work
     * @return the result of the work
     */
    public static <T, E extends Exception> T asImporter(BatchData job, Work<T, E> work) throws E {
        return asImporter(new Actor(ActorKind.IMPORT,
                job == null || job.getUser() == null ? null : job.getUser().getUsername(),
                job == null || job.getDomain() == null ? null : job.getDomain().getDomainId()), work);
    }

    /** Does the work as the import of the person who makes the current change, for an import inside a request */
    public <T, E extends Exception> T asImport(Work<T, E> work) throws E {
        Actor actor = current();
        return asImporter(new Actor(ActorKind.IMPORT, actor.username(), actor.domainId()), work);
    }

    private static <T, E extends Exception> T asImporter(Actor importer, Work<T, E> work) throws E {
        Actor previous = IMPORTER.get();
        IMPORTER.set(importer);
        try {
            return work.call();
        } finally {
            if (previous == null) {
                IMPORTER.remove();
            } else {
                IMPORTER.set(previous);
            }
        }
    }
}
