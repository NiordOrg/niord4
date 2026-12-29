/*
 * Copyright 2016 Danish Maritime Authority.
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

package org.niord.web;

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import org.niord.core.NiordApp;
import org.niord.core.publication.Publication;
import org.niord.core.publication.PublicationSearchParams;
import org.niord.core.publication.PublicationService;
import org.niord.core.message.MessageSearchParams;
import org.niord.core.message.PublicationMemberSetSource;
import org.niord.core.publication.PublicationResolver;
import org.niord.core.publication.vo.MessagePublication;
import org.niord.core.publication.vo.PublicationMainType;
import org.niord.core.publication.vo.PublicationStatus;
import org.niord.core.publication.vo.SystemPublicationVo;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;
import org.niord.core.util.TextUtils;
import org.niord.model.DataFilter;
import org.niord.model.publication.PublicationType;
import org.niord.model.publication.PublicationVo;
import org.niord.model.search.PagedSearchResultVo;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.transaction.annotation.Transactional;
import org.niord.core.web.NiordWebException;
import org.niord.core.publication.series.IssuePublicationMapping;
import org.niord.core.publication.series.PublicationIssue;
import org.niord.core.publication.series.PublicationSearchAdapter;

import java.util.*;
import java.util.stream.Collectors;

/**
 * REST interface for reading the publications of the old model.
 * <p>
 * Reads only, and it stays so ({@code PublicationRestServiceReadOnlyTest}): publications are made, changed,
 * published and removed as publication series, issues and one-off publications. An issue imported from an old
 * publication serves its files from that publication's folder, so nothing here may write a row or a file. The
 * one writer of these rows is the {@code publication-import} batch job, run by the bootstrap and by batch sets.
 */
@RestController
@RequestMapping("/rest/publications")
@Transactional
@PermitAll
public class PublicationRestService {

    private final PublicationService publicationService;

    private final PublicationResolver publicationResolver;

    private final PublicationSearchAdapter publicationSearchAdapter;

    private final UserService userService;

    private final NiordApp app;

    PublicationRestService(PublicationService publicationService, PublicationResolver publicationResolver, PublicationSearchAdapter publicationSearchAdapter, UserService userService, NiordApp app) {
        this.publicationService = publicationService;
        this.publicationResolver = publicationResolver;
        this.publicationSearchAdapter = publicationSearchAdapter;
        this.userService = userService;
        this.app = app;
    }

    /**
     * Searches publications based on the given search parameters.
     * <p>
     * A caller who is not a signed-in user of a domain reads the PUBLIC tier: ACTIVE publications of
     * main type PUBLICATION in a publishing category, PUBLISHED issues only, whatever the request asks
     * for in those three, and at most {@link MessageSearchParams#MAX_PAGE_SIZE} rows a page. A signed-in
     * user (the admin app's pickers) keeps the unfiltered search.
     */
    @GetMapping(value = "/search", produces = "application/json;charset=UTF-8")
    public PagedSearchResultVo<PublicationVo> searchPublications(
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "domain", required = false) String domain,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "messagePublication", required = false) MessagePublication messagePublication,
            @RequestParam(name = "mainType", defaultValue = "PUBLICATION") PublicationMainType mainType,
            @RequestParam(name = "type", required = false) PublicationType type,
            @RequestParam(name = "status", required = false) Set<PublicationStatus> statuses,
            @RequestParam(name = "title", defaultValue = "") String title,
            @RequestParam(name = "maxSize", defaultValue = "100") int maxSize,
            @RequestParam(name = "page", defaultValue = "0") int page) {

        PublicationSearchParams params = new PublicationSearchParams()
                .language(lang)
                .mainType(mainType)
                .type(type)
                .statuses(statuses)
                .domain(domain)
                .category(category)
                .messagePublication(messagePublication)
                .title(title);
        params.maxSize(maxSize).page(page);

        boolean publicTier = isPublicTier();
        if (publicTier) {
            toPublicTier(params);
            params.maxSize(publicTierMaxSize(maxSize));
        }

        DataFilter dataFilter = DataFilter.get().defaultLanguage(app.getDefaultLanguage()).lang(lang);

        return unionWithIssues(params,
                p -> publicationService.searchPublications(p)
                        .map(row -> row.toVo(PublicationVo.class, dataFilter)),
                issue -> IssuePublicationMapping.toPublicationVo(issue, lang),
                publicTier);
    }

    /**
     * Whether the caller reads the PUBLIC tier of the legacy publication reads.
     * <p>
     * Every caller without the user role: an anonymous caller, and a token whose only roles are on a
     * domain client the NiordDomain header does not name. The base client's editor, admin and sysadmin
     * are users in every domain, so such a token reads the unfiltered list with or without the header,
     * as do the admin app's pickers, which always send token and header; the public site never calls
     * this resource.
     */
    private boolean isPublicTier() {
        return !userService.isCallerInRole(Roles.USER);
    }

    /**
     * Narrows a search to the public tier: ACTIVE, main type PUBLICATION, in a publishing category.
     * <p>
     * Overwrites whatever the request asked for in those three, since each of them was a way to widen
     * an anonymous search to drafts, templates or internal categories. The ACTIVE status is what the
     * issue half reads as PUBLISHED, and the publish flag applies to both halves. The narrower filters
     * (title, type, category, domain, messagePublication) still apply.
     */
    static PublicationSearchParams toPublicTier(PublicationSearchParams params) {
        return params
                .statuses(Set.of(PublicationStatus.ACTIVE))
                .published(Boolean.TRUE)
                .mainType(PublicationMainType.PUBLICATION);
    }

    /**
     * The page size a public-tier read may ask for: within [1, {@link MessageSearchParams#MAX_PAGE_SIZE}], the
     * ceiling of the message searches. The caller chooses it, and both reads load every matching row before
     * they cut one page out of it, so it bounds what one anonymous request serialises. (A size below 1 would
     * otherwise mean the whole list to the search.) The signed-in tier keeps the size it asks for; the admin
     * app's pickers ask for 50 at most.
     *
     * @param requested the requested page size
     * @return the page size to use
     */
    static int publicTierMaxSize(int requested) {
        return Math.clamp(requested, 1, MessageSearchParams.MAX_PAGE_SIZE);
    }

    /**
     * Searches publications based on the given search parameters - returns details information for each publication.
     * <p>
     * ADMIN, like its new-model twin {@code /publication-series/search-details}: the system shape
     * carries the administration configuration of every domain's publications (the message tag
     * filter among it) and every status, which is more than the user tier needs.
     */
    @GetMapping(value = "/search-details", produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.ADMIN)
    public PagedSearchResultVo<SystemPublicationVo> searchSystemPublications(
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "domain", required = false) String domain,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "messagePublication", required = false) MessagePublication messagePublication,
            @RequestParam(name = "mainType", defaultValue = "PUBLICATION") PublicationMainType mainType,
            @RequestParam(name = "type", required = false) PublicationType type,
            @RequestParam(name = "status", required = false) Set<PublicationStatus> statuses,
            @RequestParam(name = "title", defaultValue = "") String title,
            @RequestParam(name = "maxSize", defaultValue = "100") int maxSize,
            @RequestParam(name = "page", defaultValue = "0") int page) {

        PublicationSearchParams params = new PublicationSearchParams()
                .language(lang)
                .mainType(mainType)
                .type(type)
                .statuses(statuses)
                .domain(domain)
                .category(category)
                .messagePublication(messagePublication)
                .title(title);
        params.maxSize(maxSize).page(page);

        DataFilter dataFilter = DataFilter.get().defaultLanguage(app.getDefaultLanguage()).lang(lang);

        return unionWithIssues(params,
                p -> publicationService.searchPublications(p)
                        .map(row -> row.toVo(SystemPublicationVo.class, dataFilter)),
                issue -> IssuePublicationMapping.toSystemPublicationVo(issue, lang),
                false);
    }

    /**
     * The legacy half and the issue half, merged, ISSUES FIRST.
     *
     * Issues first because PublicationResolver resolves them first: an imported
     * issue borrows its legacy row's id, so the two halves collide by design and
     * whichever the picker offers has to be the one a citation will resolve to.
     * Offering the legacy row and resolving to the issue would show one title and
     * cite another.
     *
     * Without this an issue with no legacy twin -- every issue created natively
     * in this system -- is resolvable by id and findable by nobody, which makes
     * the current week the one publication an editor cannot cite.
     *
     * MERGED BEFORE PAGING, so the two halves cannot each page independently and
     * leave the merge working on two wrong lists.
     *
     * WHICH IS WHY THE LEGACY HALF IS FETCHED UNPAGED. Prepending the complete
     * issue list to whatever page the legacy query returned put every issue at the
     * top of EVERY page and then cut the result to size, so page 2 began with the
     * same rows page 1 did and no legacy row past the first page was ever
     * reachable -- the paging was dead for the whole archive. Ordering the union
     * once and slicing it afterwards is the only arrangement in which a page means
     * what it says. The legacy query already materialises every matching id before
     * it sublists, so asking it for the whole match set costs the hydration of
     * about eleven hundred rows and no extra round trip.
     *
     * SystemPublicationVo extends PublicationVo, so one instanceof covers both
     * shapes this is called with.
     *
     * For the PUBLIC tier a legacy row an issue has taken over is dropped as
     * well, by the rule the public list applies (see
     * PublicationSearchAdapter.legacyIdsTakenOver): otherwise retiring an
     * imported issue would bring its still-ACTIVE legacy twin back into the
     * anonymous search.
     */
    private <V> PagedSearchResultVo<V> unionWithIssues(
            PublicationSearchParams params,
            java.util.function.Function<PublicationSearchParams, PagedSearchResultVo<V>> legacyHalf,
            java.util.function.Function<PublicationIssue, V> asVo,
            boolean publicTier) {

        int page = params.getPage();
        int maxSize = params.getMaxSize();

        List<PublicationIssue> issues = publicationSearchAdapter.search(params);

        // Widened for the legacy fetch only. The adapter above reads neither
        // field, and nothing downstream reads params again.
        params.maxSize(Integer.MAX_VALUE).page(0);
        PagedSearchResultVo<V> legacy = legacyHalf.apply(params);

        List<V> issueVos = new ArrayList<>();
        List<String> issueIds = new ArrayList<>();
        for (PublicationIssue issue : issues) {
            issueIds.add(issue.getPublicId());
            issueVos.add(asVo.apply(issue));
        }
        // A TWINNED LEGACY ROW FOLLOWS ITS TWIN, and without this it does not.
        //
        // The legacy half carries the old nullable domain column and nothing else,
        // so on its own it answers "domain is null or domain = X" -- the sharing
        // rule the redesign replaced, still running beside the new one. That is
        // invisible while the issue half returns the twin, because the two collide
        // by id and the merge drops the legacy row; it becomes visible exactly when
        // the new rule HIDES the twin, and then the legacy row is what shows the
        // publication that was just hidden.
        //
        // A row with no twin keeps the old rule. It was never imported, so no
        // series states who may cite it, and there is nothing else it could follow.
        Set<String> hidden = new LinkedHashSet<>(publicationSearchAdapter.legacyIdsHiddenFrom(params.getDomain()));
        if (publicTier) {
            hidden.addAll(publicationSearchAdapter.legacyIdsTakenOver());
        }
        return merge(issueVos, issueIds, legacy, page, maxSize, hidden);
    }

    /**
     * The merge itself, without the container.
     *
     * A pure static function so the rules that matter can be asserted directly:
     * issues first, a colliding legacy row dropped, the page taken out of the
     * MERGED order, and a total that counts what matched rather than what fitted.
     * niord-web has no CDI test harness, and the alternative is testing this
     * through two endpoints and a database. Visible because the test that pins it
     * sits with the rest of the publication tests rather than beside this class.
     */
    public static <V> PagedSearchResultVo<V> merge(List<V> issueVos, List<String> issueIds,
                                                   PagedSearchResultVo<V> legacy,
                                                   int page, int maxSize) {
        return merge(issueVos, issueIds, legacy, page, maxSize, Set.of());
    }

    /**
     * The same merge, with the legacy rows whose imported twin is out of scope.
     *
     * `hiddenLegacyIds` is what the visible-from rule decided about publications
     * that have BOTH a legacy row and an imported issue. Dropping them here rather
     * than in the legacy query is what keeps the frozen legacy resource frozen:
     * that query has no availability to consult and nothing to consult it about.
     */
    public static <V> PagedSearchResultVo<V> merge(List<V> issueVos, List<String> issueIds,
                                                   PagedSearchResultVo<V> legacy,
                                                   int page, int maxSize,
                                                   Set<String> hiddenLegacyIds) {
        Set<String> taken = new LinkedHashSet<>(issueIds);
        List<V> merged = new ArrayList<>(issueVos);
        for (V row : legacy.getData()) {
            String id = row instanceof PublicationVo p ? p.getPublicationId() : null;
            // The null id is asked of `taken` and NOT of the hidden set. A row with
            // no id has no twin to follow and survives; asking an immutable set
            // whether it contains null throws, which would take a whole search down
            // over a legacy row that was merely missing a field.
            if (!taken.contains(id) && (id == null || !hiddenLegacyIds.contains(id))) {
                merged.add(row);
            }
        }

        // Long arithmetic: a caller may send any page number, and page * maxSize
        // overflows into a negative index long before it stops being accepted.
        long start = maxSize > 0 ? (long) Math.max(0, page) * maxSize : 0L;
        int from = (int) Math.min(merged.size(), start);
        int to = maxSize > 0 ? (int) Math.min(merged.size(), start + maxSize) : merged.size();
        List<V> rows = new ArrayList<>(merged.subList(from, to));

        PagedSearchResultVo<V> out = new PagedSearchResultVo<>();
        out.setData(rows);
        // What matched, not what fitted. A caller paging on this otherwise stops
        // one page early.
        out.setTotal((long) merged.size());
        out.setSize(rows.size());
        return out;
    }

    /**
     * Returns all publications up to the given limit.
     * <p>
     * The legacy rows only. A caller outside the signed-in tier reads the PUBLIC tier (see
     * {@link #toPublicTier}), without the rows an issue has taken over and within the page-size ceiling
     * (see {@link #publicTierMaxSize}); a signed-in user keeps every row.
     */
    @GetMapping(value = "/all", produces = "application/json;charset=UTF-8")
    public List<PublicationVo> getAllPublications(
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "maxSize", defaultValue = "1000") int maxSize) {

        PublicationSearchParams params = new PublicationSearchParams()
                .language(lang);

        DataFilter dataFilter = DataFilter.get().defaultLanguage(app.getDefaultLanguage()).lang(lang);

        if (!isPublicTier()) {
            params.maxSize(maxSize).page(0);
            return publicationService.searchPublications(params)
                    .map(p -> p.toVo(PublicationVo.class, dataFilter))
                    .getData();
        }

        // Fetched unpaged and cut after the taken-over rows are dropped, so the limit counts
        // what is returned rather than what was dropped.
        toPublicTier(params);
        Set<String> takenOver = publicationSearchAdapter.legacyIdsTakenOver();
        return publicationService.searchPublications(params)
                .map(p -> p.toVo(PublicationVo.class, dataFilter))
                .getData().stream()
                .filter(vo -> vo.getPublicationId() == null || !takenOver.contains(vo.getPublicationId()))
                .limit(publicTierMaxSize(maxSize))
                .collect(Collectors.toList());
    }

    /**
     * Returns the publication with the given ID
     */
    @GetMapping(value = "/publication/{publicationIds}", produces = "application/json;charset=UTF-8")
    public List<PublicationVo> getPublications(@PathVariable("publicationIds") String publicationIds) throws Exception {
        // Through the shared resolver, one id at a time, so a citation into a
        // publication series renders here as well as on the public site. This
        // endpoint is what the editor calls to draw a stored citation, and a
        // citation that resolves in one place and not the other is worse than
        // one that resolves nowhere.
        //
        // The audience is INTERNAL, unconditionally, and is NOT derived from the
        // caller.
        //
        // This endpoint renders stored citations for the editor, and the previous
        // implementation applied no status or category filter at all -- it returned
        // whatever row the id named. Deriving the tier from the caller narrowed it
        // for anonymous callers, so a citation into a DRAFT, RECORDING or INACTIVE
        // publication silently stopped rendering. That is a behaviour change to an
        // endpoint this redesign is not supposed to touch, and it is the opposite
        // of what a citation renderer wants: a citation that resolves nowhere is
        // exactly the case the reader needs to see.
        //
        // The tier gate belongs on the message SEARCH, where it decides what
        // content is served. Here it only decides whether a title renders.
        //
        // Kept at INTERNAL by the owner's ruling on the 2026-09-24 security review
        // (F-X121, cheap mitigation): the anonymous /search and /all now read the
        // public tier, so an id this endpoint would name is no longer discoverable
        // anonymously. Deriving the audience from the caller is the full fix when
        // it is wanted: userService.currentUser() != null ? INTERNAL : PUBLIC.
        //
        // What an anonymous caller is not handed is the ADDRESS of an unreleased
        // document (F-X85, cheap mitigation): the link and file name of an OPEN
        // issue or a DRAFT/RECORDING legacy row, whose files already sit in the
        // served repository. The title still renders.
        boolean withholdUnreleasedFiles = isPublicTier();
        return Arrays.stream(publicationIds.split(","))
                .map(id -> publicationResolver.publicVo(
                        id, null, PublicationMemberSetSource.Audience.INTERNAL, withholdUnreleasedFiles))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }

    /**
     * Returns the system model of the publication with the given ID, with the settings the lists leave out.
     * <p>
     * A read like the others here: the old publications are read-only, so no folder to edit in comes with it.
     */
    @GetMapping(value = "/editable-publication/{publicationId}", produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.ADMIN)
    public SystemPublicationVo getSystemPublication(@PathVariable("publicationId") String publicationId) {
        Publication publication = publicationService.findByPublicationId(publicationId);
        if (publication == null) {
            throw new NiordWebException("No such publication: " + publicationId, 404);
        }
        return publication.toVo(SystemPublicationVo.class, DataFilter.get().defaultLanguage(app.getDefaultLanguage()));
    }

    /**
     * Returns all publications for export purposes
     *
     * If not called via Ajax, pass a ticket request parameter along, which
     * can be requested via Ajax call to /rest/tickets/ticket?role=admin
     */
    @GetMapping(value = "/export", produces = "application/json;charset=UTF-8")
    public List<PublicationVo> exportPublications(
            @RequestParam(name = "lang", required = false) String lang) {

        // If a ticket is defined, check if programmatically
        if (!userService.isCallerInRole(Roles.ADMIN)) {
            throw new NiordWebException(403);
        }

        PublicationSearchParams params = new PublicationSearchParams().language(lang);
        DataFilter dataFilter = DataFilter.get().defaultLanguage(app.getDefaultLanguage()).lang(lang);

        // TODO: Sort templates first - not by title
        return publicationService.searchPublications(params)
                .map(p -> p.toVo(SystemPublicationVo.class, dataFilter))
                .getData()
                .stream()
                .sorted(publicationTitleComparator(lang))
                .collect(Collectors.toList());
    }

    /** Returns a publication name comparator **/
    private Comparator<PublicationVo> publicationTitleComparator(String lang) {
        return (p1, p2) -> {
            String n1 = p1.getDesc(lang) != null ? p1.getDesc(lang).getTitle() : null;
            String n2 = p2.getDesc(lang) != null ? p2.getDesc(lang).getTitle() : null;
            return TextUtils.compareIgnoreCase(n1, n2);
        };
    }
}
