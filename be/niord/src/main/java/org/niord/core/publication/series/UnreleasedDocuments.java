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
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainService;
import org.niord.core.publication.vo.PublicationStatus;
import org.niord.core.repo.RepoPaths;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * Who is given the files of a publication issue that is not released yet.
 * <p>
 * A document uploaded to an OPEN issue lies at its final address at once, so that the address can be copied and cited
 * before the release. Until the release its files are given to a user of the domain that owns the series only; the
 * repository answers everybody else as for a file that does not exist. A released issue's files are everybody's, a
 * retired one's too: the citations of it still lead there.
 * <p>
 * The issue's folder decides and not the file's name, so a file that an issue no longer names is covered as well. An
 * issue taken over from the old publication model keeps that publication's folder; while the old publication is
 * released, the folder is public.
 * <p>
 * The answer is a look-up of its own transaction, finished before a file is streamed.
 */
@Service
@Transactional(readOnly = true)
public class UnreleasedDocuments {

    /** Who may be given a file */
    public enum Access {
        /** Everybody */
        PUBLIC,
        /** The caller, as a user of the domain that owns the unreleased issue: not to be kept by any cache */
        DOMAIN_USER,
        /** Not the caller: to be answered as a missing file */
        HIDDEN
    }

    private final EntityManager em;

    private final DomainService domainService;

    private final UserService userService;

    UnreleasedDocuments(EntityManager em, DomainService domainService, UserService userService) {
        this.em = em;
        this.domainService = domainService;
        this.userService = userService;
    }

    /**
     * Whether the caller is given the file, or the listing of the folder.
     *
     * @param path a normalised repository path of a file or a folder
     * @return the access
     */
    public Access accessTo(String path) {
        if (!RepoPaths.isBelow(path, RepoPaths.PUBLICATIONS_ROOT)) {
            return Access.PUBLIC;
        }
        List<String> folders = foldersOf(path);
        List<Object[]> issues = em.createQuery("SELECT i.status, d.domainId FROM PublicationIssue i "
                        + "JOIN i.series s LEFT JOIN s.domain d WHERE i.repoPath IN (:folders)", Object[].class)
                .setParameter("folders", folders)
                .getResultList();
        if (issues.isEmpty() || issues.stream().anyMatch(i -> i[0] != IssueStatus.OPEN)
                || releasedInTheOldModel(folders)) {
            return Access.PUBLIC;
        }
        if (!userService.isCallerInRole(Roles.USER)) {
            return Access.HIDDEN;
        }
        Domain current = domainService.currentDomain();
        String currentId = current == null ? null : current.getDomainId();
        return issues.stream().anyMatch(i -> i[1] == null || i[1].equals(currentId))
                ? Access.DOMAIN_USER
                : Access.HIDDEN;
    }

    /** Whether a publication of the old model with one of the folders is, or has been, released */
    private boolean releasedInTheOldModel(List<String> folders) {
        return em.createQuery("SELECT COUNT(p) FROM Publication p WHERE p.repoPath IN (:folders) "
                        + "AND p.status IN (:released)", Long.class)
                .setParameter("folders", folders)
                .setParameter("released", List.of(PublicationStatus.ACTIVE, PublicationStatus.INACTIVE))
                .getSingleResult() > 0;
    }

    /** The path itself, which a listing names, and every folder above it, below the root of the publications */
    private static List<String> foldersOf(String path) {
        List<String> folders = new ArrayList<>();
        for (String folder = path; !folder.equals(RepoPaths.PUBLICATIONS_ROOT);
                folder = folder.substring(0, folder.lastIndexOf('/'))) {
            folders.add(folder);
        }
        return folders;
    }
}
