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

import java.util.List;
import java.util.Objects;

/**
 * Whether the settings a save gives a one-off are true of the documents it has.
 *
 * A one-off and its one issue are edited as one publication, so a setting that says something else than its documents
 * is refused:
 *
 * <ul>
 * <li>one file for every language, while the languages have different files ({@link #FILES_DIFFER_BY_LANGUAGE});</li>
 * <li>reference only, while a language has a document ({@link #DOCUMENT_STILL_SERVED}).</li>
 * </ul>
 *
 * Only a change is judged, so a publication stored with such a setting can still be edited. The setting of a file per
 * language is judged for uploaded publications alone: with the other types it does not decide what a language's
 * document is. A series is not judged at all; its settings are for the issues to come.
 *
 * Static, and it reads the publication's rows alone, so the rule can be tested without a database.
 */
public final class OneOffDocumentRule {

    /** One file for every language, but the languages have different files. */
    public static final String FILES_DIFFER_BY_LANGUAGE = "FILES_DIFFER_BY_LANGUAGE";

    /** Reference only, but a language still has a document. */
    public static final String DOCUMENT_STILL_SERVED = "DOCUMENT_STILL_SERVED";

    private OneOffDocumentRule() {
    }

    /**
     * Refuses the save. Asked last, when the links and the languages of the issue are as the save leaves them.
     *
     * @param before the publication as it was stored, {@link IssueLanguages.Before#NONE} on a create
     * @param saved  the publication as it is saved
     * @param issue  its issue, or null where it has none
     */
    public static void check(IssueLanguages.Before before, PublicationSeries saved, PublicationIssue issue) {
        if (issue == null) {
            return;
        }
        if (becomesOneFile(before, saved) && filesDiffer(issue)) {
            throw new IssueLifecycleService.TransitionRefusedException(FILES_DIFFER_BY_LANGUAGE,
                    "the languages of this publication have different files, so it cannot be one file for every "
                            + "language. In a draft, clear one of the files first.");
        }
        if (becomesReferenceOnly(before, saved, issue) && hasDocument(issue)) {
            throw new IssueLifecycleService.TransitionRefusedException(DOCUMENT_STILL_SERVED,
                    "this publication has a document, so it cannot be reference only. Empty its links, or clear the "
                            + "file of a draft, first.");
        }
    }

    private static boolean becomesOneFile(IssueLanguages.Before before, PublicationSeries saved) {
        return saved.getContentMode() == ContentMode.UPLOADED_FILE && !saved.isLanguageSpecific()
                && (before.contentMode() != ContentMode.UPLOADED_FILE || before.languageSpecific());
    }

    /** Also where it was reference only already, and this save gives it a link. */
    private static boolean becomesReferenceOnly(IssueLanguages.Before before, PublicationSeries saved,
                                                PublicationIssue issue) {
        return saved.getContentMode() == ContentMode.NONE
                && (before.contentMode() != ContentMode.NONE || issue.getDescs().stream()
                .anyMatch(desc -> isGivenALink(before.documentOf(issue, desc.getLang()), desc)));
    }

    private static boolean isGivenALink(IssueLanguages.Document before, PublicationIssueDesc desc) {
        return desc.getLink() != null && !desc.getLink().isBlank()
                && !Objects.equals(desc.getLink(), before == null ? null : before.link());
    }

    /** Asked of the files and never of the links: a file behind a link is served once the link is emptied. */
    private static boolean filesDiffer(PublicationIssue issue) {
        List<PublicationIssueDesc> withFile = issue.getDescs().stream().filter(IssueDocuments::hasFile).toList();
        return withFile.stream().anyMatch(desc -> !IssueDocuments.sameFile(desc, withFile.getFirst()));
    }

    private static boolean hasDocument(PublicationIssue issue) {
        return issue.getDescs().stream().anyMatch(desc -> IssueDocuments.servedBy(desc) != null);
    }
}
