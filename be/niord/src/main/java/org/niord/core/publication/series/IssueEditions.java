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

package org.niord.core.publication.series;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which issues a list has to name by their edition as well, because the name alone does not tell them apart.
 * <p>
 * A new edition is often called what the issue it replaces is called, on purpose, and a list then shows one name
 * twice. An issue is told from the others by its edition where the issue it replaces, or a released edition that
 * replaces it, has the same name in the same language. Every other issue is listed by its name alone, a first edition
 * that nothing has replaced among them.
 * <p>
 * An OPEN new edition does not count for the issue it replaces: until its release, nobody is told of it by the row of
 * an issue that is public.
 */
@Service
public class IssueEditions {

    private final EntityManager em;

    IssueEditions(EntityManager em) {
        this.em = em;
    }

    /**
     * The languages in which each issue shares its name with another edition of it, by the issue's public id.
     */
    public record SharedNames(Map<String, Set<String>> languages) {

        /**
         * The edition to show beside the issue's name, or null where the name is enough.
         *
         * @param issue the issue
         * @param shown the languages the names are shown in
         */
        public String editionOf(PublicationIssue issue, Collection<String> shown) {
            if (shown.stream().noneMatch(languages.getOrDefault(issue.getPublicId(), Set.of())::contains)) {
                return null;
            }
            // An issue that states no edition counts as the first, as it does when its new edition is numbered
            String edition = issue.getEdition();
            return edition == null || edition.isBlank() ? IssueShape.FIRST_EDITION_TEXT : edition.trim();
        }
    }

    /**
     * Compares the issues with their other editions, in one query for all of them.
     */
    @Transactional(readOnly = true)
    public SharedNames sharedNames(Collection<PublicationIssue> issues) {
        Set<Integer> series = issues.stream()
                .map(PublicationIssue::getSeries)
                .filter(Objects::nonNull)
                .map(PublicationSeries::getId)
                .collect(Collectors.toSet());
        if (series.isEmpty()) {
            return new SharedNames(Map.of());
        }

        Map<String, Set<String>> languages = new HashMap<>();
        em.createQuery("SELECT e.publicId, e.status, r.publicId, ed.lang "
                        + "FROM PublicationIssue e JOIN e.supersedes r JOIN e.descs ed JOIN r.descs rd "
                        + "WHERE e.series.id IN (:series) AND ed.lang = rd.lang AND ed.name = rd.name",
                        Object[].class)
                .setParameter("series", series)
                .getResultList()
                .forEach(row -> {
                    String lang = (String) row[3];
                    languages.computeIfAbsent((String) row[0], id -> new HashSet<>()).add(lang);
                    if (row[1] != IssueStatus.OPEN) {
                        languages.computeIfAbsent((String) row[2], id -> new HashSet<>()).add(lang);
                    }
                });
        return new SharedNames(languages);
    }
}
