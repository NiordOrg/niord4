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

import org.springframework.stereotype.Service;
import jakarta.inject.Inject;
import org.springframework.transaction.annotation.Transactional;
import org.niord.core.service.BaseService;
import org.niord.core.user.User;
import org.niord.core.util.WebUtils;

import org.niord.core.repo.RepoPaths;
import org.niord.core.repo.RepoStore;
import org.niord.core.repo.TestDataPdfStamp;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;

/**
 * Per-language file upload and clear (C6).
 *
 * Upload is legal on a PUBLISHED issue as well as an OPEN one, and that is the
 * design rather than an oversight: it is the post-publish correction path. A
 * wrong PDF on the public site has to be replaceable without retiring the issue
 * and republishing, because retiring changes what the record says happened.
 *
 * An upload onto a published or retired issue archives what it replaces FIRST.
 * C3 keeps every generation indefinitely, so overwriting without archiving
 * destroys the published artefact -- and that is the one people cited. Retiring
 * keeps the file at its link, so a retired issue's document is still the cited
 * one: uploaded again under its own name it is replaced in place and archived,
 * as a published one is. Under a new name it moves the address instead, which
 * is what retiring is for, and the released file stays where it was. Its name
 * then stays taken: a later upload under it, in any language, is refused rather
 * than written over the released bytes.
 *
 * The sticky flag stops the next publish regenerating over a hand-uploaded
 * correction. Without it the correction survives exactly until somebody presses
 * publish again, which is the least predictable moment for it to vanish.
 */
@Service
public class IssueFileService extends BaseService {

    /** An upload under a name whose file a released issue still keeps (see {@link #upload}). */
    public static final String FILE_NAME_TAKEN = "FILE_NAME_TAKEN";

    /** An upload whose content is not a PDF, whatever its name says (see {@link #upload}). */
    public static final String FILE_NOT_PDF = "FILE_NOT_PDF";

    /** A published document is replaced under its own name alone. Carries that name, so a client can say it. */
    public static class FileNameImmutableException extends IssueLifecycleService.TransitionRefusedException {
        private final String requiredFileName;

        FileNameImmutableException(String requiredFileName, String message) {
            super("FILE_NAME_IMMUTABLE", message);
            this.requiredFileName = requiredFileName;
        }

        public String requiredFileName() {
            return requiredFileName;
        }
    }

    @Inject
    RepoStore store;

    @Inject
    IssueArchiveService archives;

    @Inject
    IssueAuditService audit;

    /**
     * A file name reduced to a bare name: any path stripped, then trimmed.
     * Null where nothing usable is left.
     *
     * TWO CALLERS, ONE RULE, and that is why it lives here rather than at either
     * of them. The upload takes a name out of a multipart body and the issue edit
     * takes one out of a JSON body, and both end up resolved against the issue's
     * repository folder -- a name carrying `..` or an absolute path would write
     * outside it. A second copy of the stripping is a second chance to get it
     * wrong, on the half of the estate that happens to use the other endpoint.
     *
     * It returns rather than throws, because the two callers refuse differently:
     * an upload with no usable name is a malformed multipart body, and an edit
     * with one is a bad field. One sanitiser, two refusals.
     *
     * The rule itself is {@link WebUtils#bareFileName(String)}, which every
     * multipart upload's file name now passes through as well; this keeps the
     * name the publication code already calls.
     */
    public static String bareFileName(String fileName) {
        return WebUtils.bareFileName(fileName);
    }

    /**
     * Stores the document of one language, replacing the one it has.
     *
     * Languages that share a file have one document, and it is replaced for all of them: written once, archived once,
     * and filed under the one language {@link IssueDocuments} names. So an upload in a language without a file goes to
     * the one that holds the file of every language: a second file would give the languages different documents, and
     * move a released address with nothing archived. A language that gets a file of its own leaves the shared one
     * with the others.
     *
     * The document is a PDF: every door that serves one says so, and a reader is offered nothing else. The content is
     * asked rather than the name, which says nothing about the bytes.
     *
     * The last document given is the one served, so an upload also takes away the link its language has
     * ({@link #clearReplacedLinks}).
     *
     * @return the row the file is filed under, which need not be the one of the language it was uploaded for
     */
    @Transactional
    public PublicationIssueDesc upload(PublicationIssue issue, String uploadedFor, String fileName,
                                       byte[] bytes, User actor) {
        PublicationIssueDesc uploaded = descFor(issue, uploadedFor);
        PublicationIssueDesc desc = IssueDocuments.leadOf(uploaded);
        List<PublicationIssueDesc> together = IssueDocuments.replacedTogether(uploaded);
        List<PublicationIssueDesc> left = issue.getDescs().stream()
                .filter(d -> !together.contains(d) && IssueDocuments.sameFile(d, desc)).toList();
        String lang = desc.getLang();
        String replacedPath = desc.getFilePath();
        boolean replacing = replacedPath != null;
        boolean published = issue.getStatus() == IssueStatus.PUBLISHED;
        // A RETIRED issue's released document, uploaded again under its own name, is replaced in place and archived
        // first, as a PUBLISHED one is; a new name stays the documented way to move a retired issue's address. Not
        // where other languages keep the file: this one is to get its own, under a name they do not have.
        boolean retiredSameName = issue.getStatus() == IssueStatus.RETIRED && replacing && left.isEmpty()
                && fileName.equals(desc.getFileName());
        boolean inPlace = replacing && (published || retiredSameName);

        if (!TestDataPdfStamp.hasPdfHeader(bytes)) {
            throw new IssueLifecycleService.TransitionRefusedException(FILE_NOT_PDF,
                    "the " + lang + " document '" + fileName + "' is not a PDF. A publication's document is a "
                            + "PDF file: save it as one and upload that.");
        }

        // EVERY REFUSAL HAPPENS BEFORE A BYTE IS WRITTEN.
        //
        // The write used to run first and the checks after, so a refused upload
        // had already overwritten the file on disk -- and on a published issue
        // that is the cited document, destroyed by a request the server then
        // answered with an error. @Transactional cannot undo it: the rollback
        // reverts the row and leaves the bytes.

        // The target. For a published replacement it is the desc's OWN stored
        // path, not one re-derived from the issue's folder: an imported issue keeps
        // the legacy layout, revision segment and all, so a re-derived path would
        // write beside the cited file rather than over it.
        String target = inPlace
                ? desc.getFilePath()
                : issue.getRepoPath() + "/" + fileName;

        // D-3. A new file name is one no other language has, whose file this is not.
        //
        // Every language writes into the SAME repoPath, so two languages sharing
        // a name are two languages sharing a file: whichever uploads second
        // overwrites the first, and the issue then serves the Danish PDF to an
        // English reader with nothing anywhere recording that it happened. A file
        // replaced in place keeps its own address, whatever the others are called.
        for (PublicationIssueDesc other : issue.getDescs()) {
            if (!inPlace && !together.contains(other) && (fileName.equals(other.getFileName())
                    || IssueDocuments.samePath(target, other.getFilePath()))) {
                throw new IssueLifecycleService.TransitionRefusedException("FILE_NAME_NOT_DISTINCT",
                        "'" + fileName + "' is already the file name for '" + other.getLang()
                                + "'. Both languages write into the same folder, so sharing a name "
                                + "means one silently overwrites the other.");
            }
        }

        // The published address does not move. A citation is a stored URL inside
        // message HTML, and correcting the document must not change where it
        // lives -- a replacement under a new name leaves every citation pointing
        // at the old bytes and the download link pointing at the new ones.
        if (inPlace && !fileName.equals(desc.getFileName())) {
            throw new FileNameImmutableException(desc.getFileName(),
                    "this issue is published and its " + lang + " document already lives at '"
                            + desc.getFileName() + "'. A correction replaces those bytes in place; "
                            + "uploading under the name '" + fileName + "' would leave every stored "
                            + "citation pointing at the old file. Retire the issue if the address "
                            + "itself has to change.");
        }

        // A new address must be a free one once the issue has been released.
        //
        // Moving a retired issue's address leaves the released file where every
        // citation points, but no desc names it any more. Without this check a
        // later upload under that name -- in the same language or in another,
        // where the distinct-name check above no longer sees it -- would write
        // over the released bytes with no archive copy and record a first upload.
        // An OPEN issue never released anything, so its files are free to reuse.
        if (issue.getStatus() != IssueStatus.OPEN && !inPlace && store.exists(target)) {
            throw new IssueLifecycleService.TransitionRefusedException(FILE_NAME_TAKEN,
                    "a document of this issue that has been released still lives at '" + fileName
                            + "', and citations may point at it. Choose another name for the "
                            + lang + " document.");
        }

        // Archive what is about to be overwritten, and do it before the write.
        // Every generation is kept indefinitely, so overwriting without archiving
        // destroys the published artefact -- the one people cited.
        String archived = inPlace ? archiveExisting(issue, desc) : null;

        // The row joins this transaction: a refusal after this point takes the bytes
        // back with the columns, which a file on disk never did.
        try {
            store.write(target, bytes, Instant.now());
        } catch (RuntimeException e) {
            throw new IssueLifecycleService.TransitionRefusedException("FILE_WRITE_FAILED",
                    "could not write " + target + ": " + e.getMessage());
        }

        // Read before the rows change: a replacement records what it replaced.
        FileSource replacedSource = inPlace ? desc.getFileSource() : null;

        if (!inPlace) {
            IssueDocuments.leaveFileWith(desc, left);
        }

        // Who replaced what was there, and when.
        //
        // Only on a REPLACEMENT: a first upload replaces nothing, and recording
        // an actor against it would make every issue look like it had been
        // corrected once. The pair is what turns "this file is not the one that
        // was published" from something a reader infers off an archive folder
        // into something the issue itself says.
        if (replacing) {
            desc.setReplacedBy(actor);
            desc.setReplacedAt(new Date());
        }

        for (PublicationIssueDesc row : together) {
            row.setFileName(fileName);
            row.setFilePath(target);
            row.setFileSource(row == desc ? FileSource.UPLOADED : null);
            row.setFileSourceSticky(true);
        }
        if (issue.getStatus() != IssueStatus.OPEN) {
            IssueDocuments.nameTheOneFileInEveryLanguage(issue);
        }

        clearReplacedLinks(issue, uploaded, together, target, inPlace ? null : replacedPath, actor);

        // A hand replacement of a released document is its own action. Reading
        // "FILE_UPLOADED" against a published issue tells nobody whether a
        // document appeared or a cited one was overwritten, and those are
        // different events to anyone reading the trail afterwards.
        IssueAuditEntry entry = audit.fileEvent(issue, actor,
                inPlace ? AuditAction.FILE_REPLACED_MANUALLY : AuditAction.FILE_UPLOADED, lang, desc.getFileName(),
                (long) bytes.length, sha256(bytes), replacedSource);
        if (archived != null) {
            entry.setArchivePath(IssueArchiveService.encode(List.of(archived)));
        }
        em.merge(desc);
        bumpIssueRevision(issue);
        return desc;
    }

    /**
     * The links the uploaded file replaces, cleared, each with its entry in the history.
     *
     * A link is served before a file, so one left in place would hide the file that was given after it. The link of
     * the language the file was uploaded for goes, and where the publication is one uploaded file for every language,
     * the link of every language the file serves. Any other language keeps its link, which is the last document
     * given for it, unless it links to the file that was left for the new one. A link to the very file that was
     * written stays: a carried-over issue holds its own file's address as its link, and replacing the file in place
     * changes nothing about that.
     *
     * @param together the rows that were given the file
     * @param left     the path those rows had before, or null where the file was replaced in place
     */
    private void clearReplacedLinks(PublicationIssue issue, PublicationIssueDesc uploaded,
                                    List<PublicationIssueDesc> together, String target, String left, User actor) {
        PublicationSeries series = issue.getSeries();
        boolean oneFileForAll = series != null && !series.isLanguageSpecific()
                && series.getContentMode() == ContentMode.UPLOADED_FILE;
        for (PublicationIssueDesc desc : issue.getDescs()) {
            String link = desc.getLink();
            if (link == null || link.isBlank() || namesFile(link, target)) {
                continue;
            }
            boolean serves = oneFileForAll && IssueDocuments.samePath(
                    target, IssuePublicationMapping.documentHolder(desc).getFilePath());
            boolean namesLeft = left != null && together.contains(desc) && namesFile(link, left);
            if (desc == uploaded || serves || namesLeft) {
                clearLink(issue, desc, actor);
            }
        }
    }

    private void clearLink(PublicationIssue issue, PublicationIssueDesc desc, User actor) {
        String link = desc.getLink();
        desc.setLink(null);
        audit.linkEvent(issue, actor, AuditAction.LINK_CLEARED, desc.getLang(), link);
    }

    /**
     * Whether the link is this installation's address of the file at the path, in any spelling a link is stored in.
     *
     * The address starts at the root. One that names a host is a link to another place, whatever path it has there.
     */
    static boolean namesFile(String link, String path) {
        String address = link.trim();
        if (!address.startsWith(RepoPaths.FILE_URL_PREFIX)) {
            return false;
        }
        String written = address.substring(RepoPaths.FILE_URL_PREFIX.length()).split("[?#]", 2)[0];
        return RepoPaths.candidates(written).stream().anyMatch(named -> IssueDocuments.samePath(named, path));
    }

    /**
     * Clears an uploaded file, returning the language to generated content.
     *
     * Only while the issue is OPEN. Clearing a published file would leave a dead
     * link where a cited document used to be; the way to fix a published file is
     * to upload a replacement over it. As an upload does, it finds the one file of
     * a publication that has one for every language, and takes it from every row
     * that names it, with the links to it. With a file per language it takes the
     * file from its own language alone, and the others that share it keep it.
     */
    @Transactional
    public PublicationIssueDesc clear(PublicationIssue issue, String clearedFor, User actor) {
        if (issue.getStatus() != IssueStatus.OPEN) {
            throw new IssueLifecycleService.TransitionRefusedException("ISSUE_NOT_OPEN",
                    "clearing a published file would leave a dead link where a cited document was; "
                            + "upload a replacement instead");
        }
        PublicationIssueDesc asked = descFor(issue, clearedFor);
        PublicationIssueDesc desc = IssueDocuments.leadOf(asked);
        List<PublicationIssueDesc> together = IssueDocuments.replacedTogether(asked);
        String lang = desc.getLang();
        // Read before it is cleared: the entry names the file that went.
        String cleared = desc.getFileName();
        String path = desc.getFilePath();
        List<PublicationIssueDesc> served = issue.getDescs().stream()
                .filter(d -> together.contains(d) || IssuePublicationMapping.documentHolder(d) == desc).toList();
        IssueDocuments.leaveFileWith(desc, issue.getDescs().stream()
                .filter(d -> !together.contains(d) && IssueDocuments.sameFile(d, desc)).toList());
        for (PublicationIssueDesc row : together) {
            row.setFileName(null);
            row.setFilePath(null);
            row.setFileSource(null);
            row.setFileSourceSticky(false);
        }
        audit.fileEvent(issue, actor, AuditAction.FILE_CLEARED, lang, cleared, null, null, null);
        for (PublicationIssueDesc row : served) {
            if (path != null && row.getLink() != null && namesFile(row.getLink(), path)) {
                clearLink(issue, row, actor);
            }
        }
        PublicationIssueDesc merged = em.merge(desc);
        bumpIssueRevision(issue);
        return merged;
    }

    /**
     * Points a language at an external document, or stops pointing at one.
     *
     * The other half of C6. A hosted publication carries a file; an external one
     * carries a link, and an EXTERNAL_LINK issue with no link is a publication
     * that resolves to nothing -- which was the state every such issue was stuck
     * in, because nothing could set it.
     *
     * Editable on a PUBLISHED issue, for the same reason an upload is: a wrong
     * address on the public site has to be correctable without retiring the issue,
     * since retiring changes what the record says happened. Clearing is allowed
     * there too, unlike clearing a file -- a file that is cleared leaves a dead
     * repository link where a cited document was, while a link that is cleared
     * leaves nothing at all, which is the honest state for a publication whose
     * external host took the document down.
     *
     * A link is served before a file, so a link saved on a language that has one
     * takes its place, as the last document given. The file is kept: it is the
     * language's document again once the link is cleared. On a released issue the
     * file is then named in the language's own row, as a release does, so that no
     * later change of the publication's settings takes it away.
     *
     * Blank is normalised to null. An empty string is not an address, and a desc
     * holding one reports itself as a LINK publication that resolves nowhere.
     *
     * Anything else must be an address a reader can follow ({@link IssueLinkRule}):
     * a link that is not one is refused with LINK_INVALID before anything is
     * written, rather than published as a dead link.
     */
    @Transactional
    public PublicationIssueDesc setLink(PublicationIssue issue, String lang, String link, User actor) {
        PublicationIssueDesc desc = descFor(issue, lang);
        String cleaned = IssueLinkRule.validated(link);

        // A clear records the address that went, which is gone from the row once it is written
        String removed = desc.getLink();
        desc.setLink(cleaned);
        if (cleaned == null && issue.getStatus() != IssueStatus.OPEN) {
            IssueDocuments.nameTheOneFileInEveryLanguage(issue);
        }
        audit.linkEvent(issue, actor, cleaned == null ? AuditAction.LINK_CLEARED : AuditAction.LINK_SET, lang,
                cleaned == null ? removed : cleaned);
        PublicationIssueDesc merged = em.merge(desc);
        bumpIssueRevision(issue);
        return merged;
    }

    /**
     * The issue's revision moves because its DOCUMENT changed, though the change
     * is stored on a desc row rather than on the issue.
     *
     * The same hole curation had, on the endpoints where it costs the most. A desc
     * is a child row: writing one leaves the parent's counter exactly where it was,
     * so two admins who both loaded the issue at revision 7 both pass
     * {@link StaleVersionGuard#check} at revision 7 and the second upload buries
     * the first one's correction in the archive with nothing said to either of
     * them. The resources all compare before they call in here; without this the
     * comparison is decorative.
     *
     * Every mutation on this service takes it -- an upload, a replacement, a clear
     * and a link set or clear alike -- because "what document does this language
     * resolve to" is one answer, and a caller that was refused for one of them and
     * not the others would have to know which write it had made.
     */
    private void bumpIssueRevision(PublicationIssue issue) {
        StaleVersionGuard.forceIncrement(em, issue);
    }

    /** "sha256:" and the hex digest of the bytes, the hash the data model gives a file event. */
    static String sha256(byte[] bytes) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform is required to provide SHA-256.
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private String archiveExisting(PublicationIssue issue, PublicationIssueDesc desc) {
        return archives.archive(issue, desc, new Date().getTime());
    }

    private PublicationIssueDesc descFor(PublicationIssue issue, String lang) {
        return issue.getDescs().stream()
                .filter(d -> lang.equals(d.getLang()))
                .findFirst()
                .orElseThrow(() -> new IssueLifecycleService.TransitionRefusedException("NO_SUCH_LANGUAGE",
                        "the issue has no " + lang + " desc row; the series may not be configured for it"));
    }
}
