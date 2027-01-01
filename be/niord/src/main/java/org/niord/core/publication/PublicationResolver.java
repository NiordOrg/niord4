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

package org.niord.core.publication;

import org.springframework.stereotype.Service;
import org.niord.core.domain.Domain;
import org.niord.core.message.MemberSetDesignation;
import org.niord.core.message.MessageVisibility;
import org.niord.core.message.PublicationMemberSetSource;
import org.niord.core.publication.series.IssueEditions;
import org.niord.core.publication.series.IssueLifecycleService.TransitionRefusedException;
import org.niord.core.publication.series.IssueMemberListService;
import org.niord.core.publication.series.IssuePublicationMapping;
import org.niord.core.publication.series.IssueStatus;
import org.niord.core.publication.series.PublicationIssue;
import org.niord.core.publication.vo.PublicationStatus;
import org.niord.core.publication.vo.SystemPublicationVo;
import org.niord.core.service.BaseService;
import org.niord.core.util.TextUtils;
import org.niord.model.DataFilter;
import org.niord.model.publication.PublicationVo;
import org.niord.model.publication.PublicationType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The one place a {@code publication=} id is turned into something.
 *
 * There were two independent copies of this resolution -- one in the
 * authenticated message search, one in the public message API -- and a third
 * path, the mailing-list triggers, that parsed the parameter and then discarded
 * it. Three implementations of one rule is three chances to disagree, and they
 * did.
 *
 * THE DEFECT THIS CLOSES. Today an id that resolves to nothing is silently
 * dropped: the publication contributes no tag, no tag means no tag filter, no
 * tag filter means the default widening, and the caller receives every published
 * message. A typo returns 244 messages. So does every ACTIVE publication that
 * has no message tag, of which there are 27. Nothing in the response says the
 * filter was ignored.
 *
 * So resolution never widens. The order is: a new-model issue, then a legacy
 * publication, then refuse -- and refusing is an exception, not an empty result,
 * because an empty result is indistinguishable from a real one.
 *
 * NO EXISTENCE ORACLE. An id that exists but is not servable to this caller is
 * refused with byte-identical text to an id that does not exist. An anonymous
 * caller must not be able to tell a draft issue from a typo by comparing error
 * messages.
 */
@Service
public class PublicationResolver extends BaseService implements PublicationMemberSetSource {

    private static final Logger log = LoggerFactory.getLogger(PublicationResolver.class);

    /** The wire code. One code for both refusal reasons, deliberately. */
    public static final String UNRESOLVABLE = "PUBLICATION_UNRESOLVABLE";

    @Inject
    MessageNaming naming;

    @Inject
    MessageVisibility messageVisibility;

    @Inject
    IssueMemberListService memberList;

    @Inject
    IssueEditions editions;

    /**
     * {@inheritDoc}
     */
    @Override
    public MemberSetDesignation designate(Collection<String> publicationIds, Audience audience) {

        // Blanks are dropped BEFORE the emptiness test, not skipped inside the
        // loop. "?publication=" with no value parses to a set holding one empty
        // string, and skipping it inside the loop still returned a designation --
        // an always-false one, so a cleared filter blanked the result list and
        // suppressed the default domains at the same time. An empty parameter
        // names no publication, which is exactly what NONE means.
        Set<String> ids = publicationIds == null ? Set.of() : publicationIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        if (ids.isEmpty()) {
            return MemberSetDesignation.NONE;
        }

        // LinkedHashSet: the caller's order is meaningful -- the first publication
        // supplies the sort domain -- and it must not depend on hash order.
        Set<String> memberUids = new LinkedHashSet<>();
        Set<String> tagIds = new LinkedHashSet<>();
        List<String> unresolved = new ArrayList<>();

        for (String publicationId : ids) {

            // 1. The new model, first. An imported issue reuses the legacy id as
            //    its publicId, so checking legacy first would keep serving the old
            //    row forever after the import.
            //
            //    The category's publish flag gates the PUBLIC caller here exactly
            //    as it gates the single read (publicVo): an issue in an internal
            //    category is not a public publication, so its id designates
            //    nothing publicly and is refused like a missing one below.
            PublicationIssue issue = findIssue(publicationId);
            if (issue != null && designatable(issue, audience)
                    && (audience == Audience.INTERNAL || inAPublishingCategory(issue))) {
                memberUids.addAll(memberUids(issue));
                continue;
            }

            // 2. The legacy row -- reached ALSO when an issue exists but is not
            //    servable, and this is the ordinary case after an import rather
            //    than an edge case.
            //
            //    An imported issue adopts the legacy id as its publicId and sits
            //    at OPEN until it is first published. Refusing at step 1 rather
            //    than falling through would take that id dark for every anonymous
            //    caller between import and first publish -- while the legacy row
            //    is still ACTIVE and still the right answer. Every stored citation
            //    into it would break for exactly that window.
            Publication legacy = findLegacy(publicationId);
            if (legacy != null && servable(legacy, audience)
                    && (audience == Audience.INTERNAL || inAPublishingCategory(legacy))) {
                // By the STORED join only. Six tags are shared between
                // publications and two are each shared by three, so resolving by
                // scanning the tag table returns the other publications' contents.
                if (legacy.getType() == PublicationType.MESSAGE_REPORT && legacy.getMessageTag() != null) {
                    tagIds.add(legacy.getMessageTag().getTagId());
                }
                // No tag is a legitimate answer: this publication designates an
                // empty member set. Zero messages -- never "no publication named".
                continue;
            }

            unresolved.add(publicationId);
        }

        if (!unresolved.isEmpty()) {
            // One id failing fails the whole request. A partial answer to a
            // multi-id query is indistinguishable from a complete one.
            log.debug("refusing search: unresolvable publication ids {} for audience {}",
                    unresolved, audience);
            throw new TransitionRefusedException(UNRESOLVABLE, unresolvableMessage(unresolved));
        }

        return new MemberSetDesignation(true, memberUids, tagIds);
    }

    /**
     * Resolves one id to a new-model issue, or null.
     *
     * Public so the citation endpoints share this resolution rather than each
     * writing their own.
     */
    public PublicationIssue findIssue(String publicationId) {
        List<PublicationIssue> found = em.createQuery(
                        "SELECT i FROM PublicationIssue i WHERE i.publicId = :id", PublicationIssue.class)
                .setParameter("id", publicationId)
                .setMaxResults(1)
                .getResultList();
        return found.isEmpty() ? null : found.get(0);
    }

    /** Resolves one id to a legacy publication, or null. */
    public Publication findLegacy(String publicationId) {
        List<Publication> found = em.createNamedQuery("Publication.findByPublicationId", Publication.class)
                .setParameter("publicationId", publicationId)
                .setMaxResults(1)
                .getResultList();
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * A citation, in the public shape. New model first, then legacy, then null.
     *
     * Order matters and it is the same order the search uses: an imported issue
     * carries the legacy id as its own publicId, so checking legacy first would
     * keep serving the old row forever after the import.
     *
     * Null rather than an exception. This backs endpoints that answer 404 for an
     * unknown id, and turning that into a 400 would change a shape clients have
     * relied on since before the redesign.
     */
    public PublicationVo publicVo(String publicationId, String lang, Audience audience) {
        return publicVo(publicationId, lang, audience, false);
    }

    /**
     * The same citation row, with the document address of an UNRELEASED
     * publication withheld when asked.
     *
     * For the legacy citation renderer, which resolves at the INTERNAL audience
     * for every caller: a caller outside the signed-in tier still gets the row, so
     * a stored citation keeps its title, but not the address of a document that
     * has not been released. An upload to an OPEN issue is written into the
     * served repository before release, and a DRAFT or RECORDING legacy row's
     * files sit there too. Both the link and the file name are withheld, because
     * an issue's folder is derived from the very id the caller asked for.
     *
     * @param withholdUnreleasedFiles drop link and file name from every desc of an
     *                                OPEN issue or a DRAFT/RECORDING legacy row
     */
    public PublicationVo publicVo(String publicationId, String lang, Audience audience,
                                  boolean withholdUnreleasedFiles) {
        if (publicationId == null || publicationId.isBlank()) {
            return null;
        }

        PublicationIssue issue = findIssue(publicationId);
        if (issue != null && citable(issue, audience)) {
            // The publish flag of the CATEGORY, applied on this branch exactly as
            // it is on the legacy one below. Four imported issues land in
            // non-publishing categories on day one, and without the gate the same
            // issue is absent from the public list and readable by id -- so the
            // list and the single read disagree about what is public.
            if (audience == Audience.PUBLIC && !inAPublishingCategory(issue)) {
                return null;
            }
            // The public API's single read answers in the same form as its list
            PublicationVo vo = audience == Audience.PUBLIC
                    ? IssuePublicationMapping.toPublicPublicationVo(issue, lang, editions.sharedNames(List.of(issue)))
                    : IssuePublicationMapping.toPublicationVo(issue, lang);
            return withholdUnreleasedFiles && !released(issue) ? withoutDocument(vo) : vo;
        }

        // Falls through when the issue exists but is not servable, for the same
        // reason designate() does: between import and first publish the legacy row
        // is still the right answer, and every citation into that id depends on it.
        Publication legacy = findLegacy(publicationId);
        if (legacy == null || !servable(legacy, audience)) {
            return null;
        }
        // The publish flag of the CATEGORY, matching what the public list has
        // always applied. A publication in a non-publishing category is internal
        // even when it is ACTIVE.
        if (audience == Audience.PUBLIC && !inAPublishingCategory(legacy)) {
            return null;
        }
        PublicationVo vo = legacy.toVo(PublicationVo.class, DataFilter.get().lang(lang));
        return withholdUnreleasedFiles && !released(legacy) ? withoutDocument(vo) : vo;
    }

    /** Whether the issue has been released: PUBLISHED, or RETIRED after being published. */
    private static boolean released(PublicationIssue issue) {
        return IssuePublicationMapping.released(issue);
    }

    /** Whether the legacy row has been released: ACTIVE, or INACTIVE after being active. */
    private static boolean released(Publication legacy) {
        return legacy.getStatus() == PublicationStatus.ACTIVE
                || legacy.getStatus() == PublicationStatus.INACTIVE;
    }

    /** The row without the address of its document: no link and no file name on any desc. */
    private static PublicationVo withoutDocument(PublicationVo vo) {
        if (vo != null && vo.getDescs() != null) {
            vo.getDescs().forEach(desc -> {
                desc.setLink(null);
                desc.setFileName(null);
            });
        }
        return vo;
    }

    /**
     * A citation, in the system shape, for the editor.
     *
     * This is what makes the legacy citation machinery work unchanged against a
     * new-model issue: extract-message-publication and
     * update-message-publications read publicationId, messagePublication and the
     * per-language link and format, and an issue wearing this shape supplies all
     * four.
     *
     * No tier gate. Both endpoints that use it are EDITOR-only. An editor cites
     * a PUBLISHED issue: the citation dialog's picker offers no other. An OPEN
     * issue still reaches here, through a citation an import carried -- an
     * imported issue keeps the legacy id and sits at OPEN until it is first
     * published, and the messages that cited the legacy row cite it -- so the
     * method stays ungated and such a citation can still be opened and updated.
     */
    public SystemPublicationVo systemVo(String publicationId, String lang) {
        if (publicationId == null || publicationId.isBlank()) {
            return null;
        }

        PublicationIssue issue = findIssue(publicationId);
        if (issue != null) {
            return IssuePublicationMapping.toSystemPublicationVo(issue, lang);
        }

        Publication legacy = findLegacy(publicationId);
        return legacy == null ? null : legacy.toVo(SystemPublicationVo.class, DataFilter.get());
    }

    /**
     * The domain to sort by: the FIRST named publication's, whatever it is.
     *
     * The first, and only the first -- including when the first has no domain, in
     * which case the answer is null and the result is not domain-sorted. Falling
     * through to the second publication would read as an improvement and would
     * change the order of an existing mixed request; 17 live publications have no
     * domain, so it would fire.
     *
     * "The first" is only meaningful because the id set preserves the caller's
     * order -- it is a LinkedHashSet for exactly this. Both halves of the
     * transition answer here, so an imported series sorts the way its legacy rows
     * did.
     */
    public Domain sortDomain(Collection<String> publicationIds) {
        if (publicationIds == null || publicationIds.isEmpty()) {
            return null;
        }

        String first = publicationIds.iterator().next();

        PublicationIssue issue = findIssue(first);
        if (issue != null) {
            return issue.getSeries() == null ? null : issue.getSeries().getDomain();
        }

        Publication legacy = findLegacy(first);
        return legacy == null ? null : legacy.getDomain();
    }


    // ------------------------------------------------------- the other direction

    /**
     * One message that carries a citation, named the way a person reads it.
     *
     * THREE FIELDS BECAUSE THEY ARE THREE DIFFERENT FACTS. {@code uid} is the
     * identity and is always present. {@code messageId} is the short id -- display
     * text, not unique, and absent on a message that has not been numbered yet, so
     * NULL in that case rather than filled with the uid: a uid dressed up as a
     * short id is a string somebody will try to cite, and a dialog cannot tell it
     * apart from a real number. {@code title} is what names such a row instead --
     * an unnumbered draft citing a publication is exactly the row a refusal has to
     * be able to point at.
     */
    public record CitingMessage(String messageId, String uid, String title) {

        /** How this message reads in a sentence: its number, its name, or its key. */
        public String label() {
            if (messageId != null && !messageId.isBlank()) {
                return messageId;
            }
            return title != null && !title.isBlank() ? title : uid;
        }
    }

    /**
     * The messages citing a publication: a bounded sample, and the true total.
     *
     * @param sample the first few the caller may read, for naming in a refusal; empty when that is none of them
     * @param total  how many there are altogether, which is what a sentence counts
     */
    public record Citations(List<CitingMessage> sample, long total) {

        public boolean any() {
            return total > 0;
        }
    }

    /**
     * Which messages cite this publication.
     *
     * The reverse of everything above, and it belongs here for the same reason
     * the forward direction does: a citation has exactly ONE stored form, and a
     * second place that decided what one looks like would eventually disagree
     * with {@link PublicationUtils}, which writes them. The stored form is an
     * anchor or a span carrying {@code publication="<id>"} inside the message's
     * publication field -- internal citations sit in their own column and count
     * just as much, because an internal reference dangles as visibly as a public
     * one to the editor who wrote it.
     *
     * One id covers both halves of the estate: an imported issue adopts the
     * previous system's publication id AS its publicId, so a single lookup finds
     * citations written before and after the import.
     *
     * The pattern is escaped. A publication id may legitimately contain an
     * underscore -- 'dk-firing-areas_2016' would be an ordinary one -- and an
     * unescaped underscore is a LIKE wildcard, which would match a DIFFERENT
     * publication's citations and refuse a delete that should have gone through.
     *
     * A message is named to a caller who may read it ({@link MessageVisibility});
     * the others are counted and nothing else. The bound is applied to the readable
     * ones, so hidden messages never push a readable one out of the list.
     *
     * @param limit how many to name; the count is exact regardless
     * @param lang  the language the named rows are titled in; blank falls through
     *              to the first description that carries a title
     */
    public Citations citingMessages(String publicationId, int limit, String lang) {
        if (publicationId == null || publicationId.isBlank()) {
            return new Citations(List.of(), 0);
        }
        // The marker comes from the writer's own spelling rather than a second
        // copy of it: a search that drifted from what is stored would report that
        // nothing cites a publication that is cited everywhere -- and the delete
        // it is guarding would go through.
        String pattern = "%" + PublicationUtils.citationMarker(TextUtils.escapeLike(publicationId)) + "%";

        List<Object[]> citing = em.createQuery(
                        "SELECT DISTINCT m.id, m.shortId, m.uid FROM Message m JOIN m.descs d "
                                + "WHERE d.publication LIKE :p ESCAPE '!' "
                                + "OR d.internalPublication LIKE :p ESCAPE '!' "
                                + "ORDER BY m.id", Object[].class)
                .setParameter("p", pattern)
                .getResultList();
        if (citing.isEmpty()) {
            return new Citations(List.of(), 0);
        }

        Set<String> readable = messageVisibility.readableUids(
                citing.stream().map(row -> (String) row[2]).toList());
        List<Object[]> rows = citing.stream()
                .filter(row -> readable.contains((String) row[2]))
                .limit(Math.max(1, limit))
                .toList();

        // The titles for the whole bounded sample in one query. A message that has
        // not been assigned its number yet has NO short id, and this is what names
        // it instead -- previously such a row was named by its uid, so the refusal
        // listed a key nobody could look up beside real message numbers, and
        // nothing on the row said which kind of string it was.
        List<String> uids = new ArrayList<>();
        for (Object[] row : rows) {
            uids.add((String) row[2]);
        }
        Map<String, MessageNaming.Name> names = naming.namesOf(uids, lang);

        List<CitingMessage> sample = new ArrayList<>();
        for (Object[] row : rows) {
            String shortId = (String) row[1];
            String uid = (String) row[2];
            sample.add(new CitingMessage(
                    shortId == null || shortId.isBlank() ? null : shortId, uid,
                    names.getOrDefault(uid, MessageNaming.Name.NONE).title()));
        }
        return new Citations(List.copyOf(sample), citing.size());
    }

    /**
     * The member uids of an issue: what an OPEN one holds now, what any other was
     * published with.
     *
     * An open issue reaches this for the INTERNAL audience only; designatable()
     * refuses it to the public. The rows of an open issue are none, or what an
     * import copied from the old system, so they answer only where nothing can be
     * read live.
     */
    private Collection<String> memberUids(PublicationIssue issue) {
        if (issue.getStatus() == IssueStatus.OPEN) {
            Set<String> live = memberList.liveMemberUids(issue);
            if (live != null) {
                return live;
            }
        }
        return storedMemberUids(issue.getPublicId());
    }

    /** The stored member uids of an issue, in their stored order. */
    private List<String> storedMemberUids(String publicId) {
        return em.createQuery(
                        "SELECT m.messageUid FROM IssueMember m "
                                + "WHERE m.issue.publicId = :id ORDER BY m.sortIndex", String.class)
                .setParameter("id", publicId)
                .getResultList();
    }

    /**
     * Whether an id may designate this issue's member set.
     *
     * Everything but OPEN, for the public caller as well as the internal one. A
     * RETIRED issue is withdrawn from the public LIST, not unmade: its file link
     * and every citation written into it stay live, and the whole point of
     * retiring rather than deleting is that references do not dangle. Refusing it
     * here would break {@code ?publication=} for the entire imported archive on
     * day one, because the import maps every INACTIVE legacy row to RETIRED.
     *
     * OPEN is the one that is genuinely not there yet: no member set has been
     * frozen, so serving it publicly would publish an unfinished list. Staff get
     * what it holds at the moment they ask.
     *
     * The status is not the whole public gate. designate() also asks the
     * category's publish flag for a public caller, as the single read does: a
     * RETIRED issue in a publishing category designates, any issue in an internal
     * category does not.
     */
    private static boolean designatable(PublicationIssue issue, Audience audience) {
        return audience == Audience.INTERNAL || issue.getStatus() != IssueStatus.OPEN;
    }

    /**
     * Whether a public caller may be handed this issue as a citation row.
     *
     * PUBLISHED only, and the asymmetry with the rule above is deliberate. The
     * single read is what the public download page resolves a deep link through,
     * and a retired issue is exactly the thing that page must stop listing -- so
     * it answers as a missing id does, with no way to tell the two apart. The
     * membership question is a different question: "what was in this publication"
     * has a true answer for a withdrawn one.
     */
    private static boolean citable(PublicationIssue issue, Audience audience) {
        return audience == Audience.INTERNAL || issue.getStatus() == IssueStatus.PUBLISHED;
    }

    /** Whether the issue's series sits in a category the public page carries. */
    private static boolean inAPublishingCategory(PublicationIssue issue) {
        return issue.getSeries() != null
                && issue.getSeries().getCategory() != null
                && issue.getSeries().getCategory().isPublish();
    }

    /**
     * Whether the legacy publication sits in a category the public page carries.
     *
     * One helper for the single read and the designation, so the two cannot drift
     * apart on what a public publication is.
     */
    private static boolean inAPublishingCategory(Publication legacy) {
        return legacy.getCategory() != null && legacy.getCategory().isPublish();
    }

    /**
     * Whether a public caller may be served this legacy publication.
     *
     * ACTIVE only, and this filter is new. The legacy resolution had no status
     * filter at all, so a DRAFT or RECORDING publication's message tag resolved
     * anonymously -- an unfinished issue's contents, served to the public site by
     * anyone who knew the id.
     */
    private static boolean servable(Publication publication, Audience audience) {
        return audience == Audience.INTERNAL || publication.getStatus() == PublicationStatus.ACTIVE;
    }

    /**
     * The refusal text.
     *
     * One wording for every reason. "Does not exist", "not published yet" and
     * "not yours" must read identically, or the difference between them is an
     * oracle an anonymous caller can query.
     */
    private static String unresolvableMessage(List<String> ids) {
        return "The publication does not exist, or it is not available to you: " + String.join(", ", ids);
    }
}
