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

package org.niord.core.message;

import jakarta.persistence.EntityManager;
import org.apache.commons.lang3.StringUtils;
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainService;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;
import org.niord.model.message.MessageVo;
import org.niord.model.message.ReferenceVo;
import org.niord.model.message.Status;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who reads which message, decided in one place: a message of a public status ({@link Status#isPublic()}: published,
 * expired or cancelled) is everybody's; any other (a draft, a verified or a deleted message) is read by a user of
 * the domain that holds its message series only.
 * <p>
 * The reader is a set of message series ids: the series whose messages the reader sees in every status. For the
 * caller of a request it is {@link #ownSeriesIds()}; whoever acts for the public (the public API, the official
 * document of a publication) passes an empty set, whoever is signed in. An empty set means "public messages only",
 * never "no restriction".
 */
@Service
@Transactional
public class MessageVisibility {

    /** The statuses everybody reads */
    static final List<Status> PUBLIC_STATUSES = Arrays.stream(Status.values()).filter(Status::isPublic).toList();

    /** How many message ids go into one look-up */
    private static final int LOOKUP_CHUNK = 1000;

    private final EntityManager em;

    private final DomainService domainService;

    private final UserService userService;

    MessageVisibility(EntityManager em, DomainService domainService, UserService userService) {
        this.em = em;
        this.domainService = domainService;
        this.userService = userService;
    }

    /**
     * The message series whose messages the caller reads in every status: those of the current domain, when the
     * caller holds the user role there.
     *
     * @return the series ids; empty, so public messages only, for a caller without the role, without a domain, or in
     *         a domain that has no message series
     */
    public Set<String> ownSeriesIds() {
        if (!userService.isCallerInRole(Roles.USER)) {
            return Set.of();
        }
        Domain domain = domainService.currentDomain();
        return domain == null
                ? Set.of()
                : domain.getMessageSeries().stream()
                        .map(MessageSeries::getSeriesId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
    }

    /**
     * Whether the caller may read the message.
     *
     * @param message the message
     * @return whether its status is public, or its series is one of the caller's own
     */
    public boolean mayRead(Message message) {
        return isPublic(message.getStatus()) || message.getMessageSeries() != null
                && ownSeriesIds().contains(message.getMessageSeries().getSeriesId());
    }

    /**
     * Which of the messages with the given UIDs the caller may read, in one query a thousand.
     *
     * @param uids the UIDs of messages
     * @return the UIDs of the readable ones; a UID no message has is not among them
     */
    public Set<String> readableUids(Collection<String> uids) {
        Set<String> own = ownSeriesIds();
        Set<String> readable = new HashSet<>();
        for (List<String> chunk : chunks(uids)) {
            for (Object[] row : em.createQuery("select m.uid, m.status, s.seriesId from Message m "
                            + "left join m.messageSeries s where m.uid in (:uids)", Object[].class)
                    .setParameter("uids", chunk)
                    .getResultList()) {
                if (isReadable((Status) row[1], (String) row[2], own)) {
                    readable.add((String) row[0]);
                }
            }
        }
        return readable;
    }

    /**
     * Leaves out of the messages every reference to a message the reader may not read: the reference holds the id of
     * that message. A reference shows by itself once its message is published. One whose id names no message Niord
     * holds stays: an id from before Niord is allowed there. A short id more than one message has is kept when the
     * reader may read one of them.
     * <p>
     * It changes the value objects only, never the stored messages, and asks the database once for the whole answer.
     * So a caller hands over all messages of the answer together.
     *
     * @param messages the messages of the answer
     * @param ownSeriesIds the message series whose messages the reader reads in every status; empty for the public
     */
    public void dropHiddenReferences(Collection<? extends MessageVo> messages, Set<String> ownSeriesIds) {
        Set<String> referenced = messages.stream()
                .filter(m -> m != null && m.getReferences() != null)
                .flatMap(m -> m.getReferences().stream())
                .map(MessageVisibility::referenceKey)
                .filter(StringUtils::isNotEmpty)
                .collect(Collectors.toSet());

        Set<String> hidden = new HashSet<>();
        Set<String> readable = new HashSet<>();
        for (List<String> chunk : chunks(referenced)) {
            for (Object[] row : em.createQuery("select lower(m.uid), lower(m.shortId), m.status, s.seriesId "
                            + "from Message m left join m.messageSeries s "
                            + "where lower(m.uid) in (:ids) or lower(m.shortId) in (:ids)", Object[].class)
                    .setParameter("ids", chunk)
                    .getResultList()) {
                Set<String> ids = isReadable((Status) row[2], (String) row[3], ownSeriesIds) ? readable : hidden;
                ids.add((String) row[0]);
                ids.add((String) row[1]);
            }
        }
        hidden.removeAll(readable);
        if (hidden.isEmpty()) {
            return;
        }

        for (MessageVo message : messages) {
            if (message != null && message.getReferences() != null) {
                List<ReferenceVo> kept = message.getReferences().stream()
                        .filter(r -> !hidden.contains(referenceKey(r)))
                        .collect(Collectors.toList());
                // A message without a reference has no list at all, as the mapping leaves it
                message.setReferences(kept.isEmpty() ? null : kept);
            }
        }
    }

    /** The id a reference names, in the form it is compared in: message ids are matched whatever their case */
    private static String referenceKey(ReferenceVo reference) {
        return StringUtils.strip(StringUtils.defaultString(reference.getMessageId())).toLowerCase(Locale.ROOT);
    }

    private static boolean isPublic(Status status) {
        return status != null && status.isPublic();
    }

    private static boolean isReadable(Status status, String seriesId, Set<String> ownSeriesIds) {
        return isPublic(status) || seriesId != null && ownSeriesIds.contains(seriesId);
    }

    private static List<List<String>> chunks(Collection<String> values) {
        List<String> all = new ArrayList<>(new HashSet<>(values));
        List<List<String>> chunks = new ArrayList<>();
        for (int from = 0; from < all.size(); from += LOOKUP_CHUNK) {
            chunks.add(all.subList(from, Math.min(from + LOOKUP_CHUNK, all.size())));
        }
        return chunks;
    }
}
