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
import jakarta.persistence.TypedQuery;
import org.niord.core.user.User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lets the issues of a publication follow the languages a save adds to it or takes from it.
 *
 * An issue has a row for each language, and its document, its link and its name in that language are on the row. The
 * open issues follow; an issue that is released keeps the languages it went out in, except the one issue of a
 * one-off, which follows in every status. A new language gets a row with a suggested name. A language that is taken
 * away leaves the file it shares with the languages that stay, and takes its own file and link with it. And a change
 * of the settings takes no document from a released issue that follows.
 *
 * In two calls around the save, in one transaction: {@link #before} first, before anything of the publication is
 * changed, because the settings say whose document a file is and the save may change them; then {@link #follow} with
 * the saved publication. It acts on what this save changed and on nothing else, so it is not part of
 * {@link PublicationSeriesService#update}, which a change of status and a transfer of the owner run as well.
 */
@Service
@Transactional
public class IssueLanguages {

    private final EntityManager em;

    private final IssueAuditService audit;

    IssueLanguages(EntityManager em, IssueAuditService audit) {
        this.em = em;
        this.audit = audit;
    }

    /**
     * One language's document as it was before the save.
     *
     * @param address what readers got ({@link IssuePublicationMapping#linkOf}), or null
     * @param link    the link stored for the language, or null: an address without one is that of a file
     * @param heldBy  the language whose row holds the file that is this language's document, also behind a link, or
     *                null where it has none
     */
    public record Document(String address, String link, String heldBy) {
    }

    /**
     * A publication as it was stored before a save: its languages, the two settings that say what its documents are,
     * and the documents of the issues that follow its languages.
     *
     * @param languages        the publication's languages
     * @param contentMode      its content type, or null for a publication that is being created
     * @param languageSpecific whether it has a file per language
     * @param documents        the documents by the issue's database id and the language
     */
    public record Before(List<String> languages, ContentMode contentMode, boolean languageSpecific,
                         Map<Integer, Map<String, Document>> documents) {

        /** Nothing stored: a publication that is being created. */
        public static final Before NONE = new Before(List.of(), null, false, Map.of());

        /** The document the issue had in this language, or null where it had no row for it or does not follow. */
        public Document documentOf(PublicationIssue issue, String lang) {
            return issue == null || issue.getId() == null ? null
                    : documents.getOrDefault(issue.getId(), Map.of()).get(lang);
        }
    }

    /**
     * Reads what {@link #follow} compares the save with. Call it before anything of the publication is changed.
     *
     * The stored publication is read, so a detached one that already holds the changes can be handed over.
     */
    public Before before(PublicationSeries series) {
        PublicationSeries stored = series == null || series.getId() == null
                ? null : em.find(PublicationSeries.class, series.getId());
        if (stored == null) {
            return Before.NONE;
        }
        Map<Integer, Map<String, Document>> documents = new LinkedHashMap<>();
        for (PublicationIssue issue : issuesThatFollow(stored)) {
            Map<String, Document> byLang = new LinkedHashMap<>();
            for (PublicationIssueDesc desc : issue.getDescs()) {
                PublicationIssueDesc holder = IssuePublicationMapping.documentHolder(desc);
                String link = desc.getLink() == null || desc.getLink().isBlank() ? null : desc.getLink();
                byLang.put(desc.getLang(), new Document(IssuePublicationMapping.linkOf(desc), link,
                        IssueDocuments.hasFile(holder) ? holder.getLang() : null));
            }
            documents.put(issue.getId(), byLang);
        }
        return new Before(List.copyOf(stored.getLanguages()), stored.getContentMode(), stored.isLanguageSpecific(),
                documents);
    }

    private List<PublicationIssue> issuesThatFollow(PublicationSeries stored) {
        TypedQuery<PublicationIssue> query = em.createQuery(
                "SELECT i FROM PublicationIssue i WHERE i.series = :series AND i.status IN :statuses ORDER BY i.id",
                PublicationIssue.class);
        return query.setParameter("series", stored)
                .setParameter("statuses", stored.isOneOff() ? List.of(IssueStatus.values()) : List.of(IssueStatus.OPEN))
                .getResultList();
    }

    /**
     * Gives the issues the languages the save added, takes from them the ones it removed, and lets the languages of
     * a released one keep the file they had where the settings no longer give it to them.
     *
     * An empty list of languages, as a draft has, removes nothing. An issue this changes gets a new version, so a
     * page that was read before is refused as stale: nobody releases a language he has not seen.
     *
     * @param before what {@link #before} answered
     * @param saved  the publication as it is saved
     * @param actor  who made the change, for the history; null for the system
     * @return whether an issue was changed
     */
    public boolean follow(Before before, PublicationSeries saved, User actor) {
        List<String> now = saved.getLanguages();
        List<String> added = now.stream().filter(lang -> !before.languages().contains(lang)).distinct().toList();
        List<String> removed = now.isEmpty() ? List.of()
                : before.languages().stream().filter(lang -> !now.contains(lang)).toList();
        boolean languagesChanged = !added.isEmpty() || !removed.isEmpty();
        boolean any = false;
        for (Integer id : before.documents().keySet()) {
            PublicationIssue issue = em.find(PublicationIssue.class, id);
            if (issue == null || issue.getStatus() != IssueStatus.OPEN && !saved.isOneOff()) {
                continue;
            }
            boolean changed = addRows(issue, saved, added);
            changed |= removeRows(before, issue, removed, actor);
            if (issue.getStatus() != IssueStatus.OPEN) {
                changed |= languagesChanged && IssueDocuments.nameTheOneFileInEveryLanguage(issue);
                changed |= keepFiles(before, issue);
            }
            if (changed) {
                StaleVersionGuard.forceIncrement(em, issue);
                any = true;
            }
        }
        return any;
    }

    /**
     * Gives each language that has lost its file with the settings that file again, also one behind a link. Nothing
     * is written while the settings still answer for it, so an unchanged save leaves the issue alone.
     */
    private static boolean keepFiles(Before before, PublicationIssue issue) {
        boolean changed = false;
        for (PublicationIssueDesc desc : issue.getDescs()) {
            Document document = before.documentOf(issue, desc.getLang());
            if (document == null || document.heldBy() == null
                    || IssueDocuments.hasFile(IssuePublicationMapping.documentHolder(desc))) {
                continue;
            }
            PublicationIssueDesc holder = issue.getDescs().stream()
                    .filter(d -> document.heldBy().equals(d.getLang()) && IssueDocuments.hasFile(d))
                    .findFirst().orElse(null);
            if (holder != null) {
                IssueDocuments.nameFileOf(holder, desc);
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Removes every row of the issue in a language the publication does not list, by the rule of {@link #follow}.
     *
     * For the save of a one-off, whose issue has exactly the publication's languages, whatever it had before. Call
     * it after {@link #follow}. An empty list removes nothing.
     *
     * @return whether the issue was changed; its version is then moved
     */
    public boolean removeUnlisted(Before before, PublicationIssue issue, PublicationSeries saved, User actor) {
        List<String> listed = saved.getLanguages();
        if (listed.isEmpty()) {
            return false;
        }
        List<String> unlisted = issue.getDescs().stream().map(PublicationIssueDesc::getLang)
                .filter(lang -> lang != null && !listed.contains(lang)).toList();
        boolean changed = removeRows(before, issue, unlisted, actor);
        if (changed) {
            StaleVersionGuard.forceIncrement(em, issue);
        }
        return changed;
    }

    private static boolean addRows(PublicationIssue issue, PublicationSeries saved, List<String> added) {
        boolean changed = false;
        for (String lang : added) {
            if (issue.getDescs().stream().noneMatch(d -> lang.equals(d.getLang()))) {
                // The new row alone is named: the others keep the names they have
                issue.createDesc(lang).setName(IssueShape.nameInNewLanguage(issue, saved, lang));
                changed = true;
            }
        }
        return changed;
    }

    private boolean removeRows(Before before, PublicationIssue issue, List<String> languages, User actor) {
        List<PublicationIssueDesc> leaving = new ArrayList<>();
        List<PublicationIssueDesc> staying = new ArrayList<>();
        for (PublicationIssueDesc desc : issue.getDescs()) {
            (languages.contains(desc.getLang()) ? leaving : staying).add(desc);
        }
        if (leaving.isEmpty()) {
            return false;
        }
        // The rows that say where their file came from last: by then a language that takes the file over names it, and
        // is given its origin too, also where it answered with another of the rows that leave
        List<PublicationIssueDesc> originLast = leaving.stream()
                .sorted(Comparator.comparing(d -> d.getFileSource() != null)).toList();
        for (PublicationIssueDesc desc : originLast) {
            IssueDocuments.leaveFileWith(desc, staying.stream()
                    .filter(d -> IssueDocuments.sameFile(d, desc) || answeredWith(before, issue, d, desc))
                    .toList());
        }
        issue.getDescs().removeIf(d -> languages.contains(d.getLang()));
        for (PublicationIssueDesc desc : leaving) {
            recordWhatWent(issue, desc, staying, actor);
        }
        return true;
    }

    /** Whether the row, which names no file, had the other one's file as its document; a new row has it from now on. */
    private static boolean answeredWith(Before before, PublicationIssue issue, PublicationIssueDesc desc,
                                        PublicationIssueDesc other) {
        if (IssueDocuments.hasFile(desc)) {
            return false;
        }
        Document document = before.documentOf(issue, desc.getLang());
        return document != null
                ? other.getLang().equals(document.heldBy())
                : IssuePublicationMapping.documentHolder(desc) == other;
    }

    /** A file another language still has did not go, and neither did a link to it. */
    private void recordWhatWent(PublicationIssue issue, PublicationIssueDesc gone, List<PublicationIssueDesc> staying,
                                User actor) {
        if (IssueDocuments.hasFile(gone) && staying.stream().noneMatch(d -> IssueDocuments.sameFile(d, gone))) {
            audit.fileEvent(issue, actor, AuditAction.FILE_CLEARED, gone.getLang(), gone.getFileName(),
                    null, null, null);
        }
        if (IssueDocuments.LINK.equals(IssueDocuments.servedBy(gone))) {
            audit.linkEvent(issue, actor, AuditAction.LINK_CLEARED, gone.getLang(), gone.getLink());
        }
    }
}
