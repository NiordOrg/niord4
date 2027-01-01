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

import org.niord.core.repo.RepoPaths;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Which languages of an issue share a document, and whose row it is filed under.
 *
 * Languages whose rows name the same file hold one document. It is replaced once for all of them, and while the
 * issue is not published a language can leave it for a file of its own, if the publication has a file per language:
 *
 * <ul>
 * <li>one file for every language, in any status: every row with the file goes along;</li>
 * <li>a file per language, published: every row with the file goes along, for a released address does not move;</li>
 * <li>a file per language, open or withdrawn: the language alone, under a name no other language has.</li>
 * </ul>
 *
 * Rows with files at different addresses never go together, whatever the setting says. The shared file is filed
 * under one row, the lead: the one it was uploaded in, or the first by language where none says so. The lead alone
 * has the source of the file and who replaced it, and the history and the archive name its language.
 *
 * Static, and it reads and changes the issue's rows alone, so the rule can be tested without a database.
 */
public final class IssueDocuments {

    /** {@link #servedBy}: readers of the language get a link that was given for it. */
    public static final String LINK = "LINK";

    /** {@link #servedBy}: readers of the language get a file of the issue. */
    public static final String FILE = "FILE";

    private static final Comparator<PublicationIssueDesc> BY_LANGUAGE =
            Comparator.comparing(PublicationIssueDesc::getLang);

    private IssueDocuments() {
    }

    /**
     * What readers of this row's language get: {@link #LINK}, {@link #FILE}, or null where it has no document.
     *
     * A link to the language's own file, as carried-over issues have, is the file and not a link.
     */
    public static String servedBy(PublicationIssueDesc desc) {
        String path = IssuePublicationMapping.documentHolder(desc).getFilePath();
        if (!isBlank(desc.getLink()) && (isBlank(path) || !IssueFileService.namesFile(desc.getLink(), path))) {
            return LINK;
        }
        return isBlank(desc.getLink()) && isBlank(path) ? null : FILE;
    }

    /**
     * The language whose row the file of this row's language is filed under, or null where the language has no file.
     *
     * It is the row an upload to this language writes to, so languages with the same answer are replaced together.
     * Also answered for a language that is served by a link: it is then the file behind the link.
     */
    public static String fileHeldBy(PublicationIssueDesc desc) {
        PublicationIssueDesc lead = leadOf(desc);
        return isBlank(lead.getFilePath()) ? null : lead.getLang();
    }

    /** Whether both rows name the same file. */
    public static boolean sameFile(PublicationIssueDesc one, PublicationIssueDesc other) {
        return !isBlank(one.getFilePath()) && samePath(one.getFilePath(), other.getFilePath());
    }

    /** Whether the row has a file of its own to name, also one it shares. */
    static boolean hasFile(PublicationIssueDesc desc) {
        return !isBlank(desc.getFilePath());
    }

    static boolean samePath(String one, String other) {
        String path = RepoPaths.normalize(one);
        return path != null && path.equals(RepoPaths.normalize(other));
    }

    /** The row an upload to this row's language is filed under. */
    static PublicationIssueDesc leadOf(PublicationIssueDesc desc) {
        List<PublicationIssueDesc> together = replacedTogether(desc);
        return together.stream()
                .filter(d -> d.getFileSource() == FileSource.UPLOADED)
                .findFirst()
                .orElse(together.getFirst());
    }

    /**
     * The rows an upload to this row's language, or a clear of it, changes: at least one, by language.
     *
     * A language that has no file and answers with another's, as the setting says, joins that one's rows and is not
     * itself among them.
     */
    static List<PublicationIssueDesc> replacedTogether(PublicationIssueDesc desc) {
        PublicationIssueDesc holder = IssuePublicationMapping.documentHolder(desc);
        PublicationIssue issue = holder.getEntity();
        if (!hasFile(holder) || issue == null || !sharesOneFile(issue)) {
            return List.of(holder);
        }
        return issue.getDescs().stream()
                .filter(d -> d == holder || sameFile(d, holder))
                .sorted(BY_LANGUAGE)
                .toList();
    }

    private static boolean sharesOneFile(PublicationIssue issue) {
        return issue.getStatus() == IssueStatus.PUBLISHED
                || issue.getSeries() != null && !issue.getSeries().isLanguageSpecific();
    }

    /**
     * Gives every language that answers with another's file the file itself, so that no later change of the
     * publication's settings, type or languages takes the document away.
     *
     * What a release does, and an upload to a released issue or a link that is emptied there.
     *
     * @return whether a row was changed
     */
    static boolean nameTheOneFileInEveryLanguage(PublicationIssue issue) {
        boolean changed = false;
        for (PublicationIssueDesc desc : issue.getDescs()) {
            PublicationIssueDesc holder = IssuePublicationMapping.documentHolder(desc);
            if (holder != desc) {
                nameFileOf(holder, desc);
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Gives a row without a file the one of another row. The name goes along with the path, and the mark that no
     * release generates over the file. Where the file came from stays with the row it was uploaded in alone.
     */
    static void nameFileOf(PublicationIssueDesc holder, PublicationIssueDesc desc) {
        desc.setFileName(holder.getFileName());
        desc.setFilePath(holder.getFilePath());
        desc.setFileSourceSticky(true);
    }

    /**
     * Leaves the file of a row with the others whose document it is, before the row is removed or gets another file.
     *
     * Each of them names the file afterwards, and the first by language takes over where it came from and who
     * replaced it, unless one of them says so already.
     */
    static void leaveFileWith(PublicationIssueDesc leaving, Collection<PublicationIssueDesc> heirs) {
        if (!hasFile(leaving) || heirs.isEmpty()) {
            return;
        }
        for (PublicationIssueDesc heir : heirs) {
            if (!sameFile(heir, leaving)) {
                heir.setFileName(leaving.getFileName());
                heir.setFilePath(leaving.getFilePath());
            }
            heir.setFileSourceSticky(heir.isFileSourceSticky() || leaving.isFileSourceSticky());
        }
        if (leaving.getFileSource() != null && heirs.stream().allMatch(d -> d.getFileSource() == null)) {
            PublicationIssueDesc first = heirs.stream().min(BY_LANGUAGE).orElseThrow();
            first.setFileSource(leaving.getFileSource());
            first.setReplacedBy(leaving.getReplacedBy());
            first.setReplacedAt(leaving.getReplacedAt());
        }
    }

    /** Whether a release or an amendment writes a generated file for this language. */
    static boolean isGenerated(PublicationIssueDesc desc) {
        PublicationIssue issue = desc.getEntity();
        PublicationSeries series = issue.getSeries();
        return !desc.isFileSourceSticky() && series.getContentMode() != ContentMode.UPLOADED_FILE
                && EffectiveReport.idOf(issue, series) != null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
