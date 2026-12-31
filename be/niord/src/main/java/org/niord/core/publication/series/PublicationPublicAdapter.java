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

import jakarta.inject.Inject;
import jakarta.persistence.TypedQuery;
import org.niord.core.NiordApp;
import org.niord.core.model.DescEntity;
import org.niord.core.publication.Publication;
import org.niord.core.publication.PublicationCategory;
import org.niord.core.publication.PublicationDesc;
import org.niord.core.publication.vo.PublicationMainType;
import org.niord.core.publication.vo.PublicationStatus;
import org.niord.core.service.BaseService;
import org.niord.model.DataFilter;
import org.niord.model.publication.PublicationVo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The public face of publications.
 *
 * THE UNION: the public list is the new-model issues plus the legacy rows no
 * published issue has taken over. A legacy row is served until the issue
 * imported from it has been published; from that publish on, the issue is
 * served in its place and the legacy row is excluded. Nothing switches the two
 * halves on or off -- the union is a fact about the data, and a series whose
 * rows have never been imported keeps being served from the legacy half
 * indefinitely.
 *
 * THE MAPPING IS THE POINT, and it is not the one the field names suggest.
 *
 *   publishDateFrom = issue.publicFrom  (this issue's stamped cut-off)
 *   publishDateTo   = issue.publicTo    (the next issue's stamp, minus 1 ms)
 *
 * NOT intervalFrom and intervalTo. For every series but a compilation (below),
 * the public window is offset from the content
 * interval by one whole period: an issue covering week 33 becomes publicly
 * current when week 33 CLOSES, and stays current until week 34 closes. Map the
 * interval onto the window instead -- the only mapping the names invite -- and
 * every issue carries the previous period's window, so under the default
 * from = to = now the newest issue is never current and the site shows last
 * week's EfS from the first publish on.
 *
 * A COMPILATION IS THE ONE SERIES WHOSE WINDOW IS ITS PERIOD. An issue of a
 * series that compiles another (the year's notices gathered into one edition)
 * records a stretch of time that has ended, so its release writes the window
 * from just after the period opens to its cut-off, and no other issue's release
 * moves it. It is never in the current list, and a range query finds it in the
 * period it covers. This adapter reads the stored window either way and needs no
 * branch for it.
 *
 * The minus one millisecond is required rather than tidy: the legacy overlap
 * helper is closed at both ends, so an exactly-equal boundary makes two issues
 * publicly current for one instant.
 *
 * Three things deliberately NOT in the predicate:
 *
 *   the SERIES lifecycle status -- a dormant or retired series must keep serving
 *   its published issues, or every citation into that back catalogue goes dark;
 *
 *   the series DOMAIN -- this endpoint has never been domain-scoped, and the
 *   seventeen domain-free rows are global rather than orphaned;
 *
 *   PAGING -- the union has to merge before anything is truncated, or the two
 *   halves each truncate independently and the merge is of two wrong lists.
 */
@Service
public class PublicationPublicAdapter extends BaseService {

    private static final Logger log = LoggerFactory.getLogger(PublicationPublicAdapter.class);

    @Inject
    NiordApp app;

    @Inject
    IssueEditions editions;

    /** One row as the public API emits it. */
    public record PublicPublication(
            String publicationId,
            String seriesId,
            Date publishDateFrom,
            Date publishDateTo,
            Integer categoryPriority,
            String source) {
    }

    /**
     * The public list.
     *
     * @param from window start, or null for "now"
     * @param to   window end, or null for "now"
     */
    @Transactional
    public List<PublicPublication> list(Date from, Date to) {
        return ordered(newHalf(from, to), legacyHalf(from, to));
    }

    /**
     * The same list, as the value objects the endpoint emits.
     *
     * Built from the SAME two halves and the SAME order as list(), not from a
     * second pair of queries. Two implementations of one union is two chances
     * for the public site and everything that checks it to disagree.
     */
    @Transactional
    public List<PublicationVo> listVo(Date from, Date to, String lang) {
        List<PublicationIssue> issues = newHalf(from, to);
        List<Publication> legacy = legacyHalf(from, to);

        // putIfAbsent, not put. dedupeThenSort keeps the FIRST row for a duplicate
        // id; a map that kept the last would render row B under row A's window and
        // sort position, which is worse than either row on its own.
        Map<String, PublicationIssue> issuesById = new LinkedHashMap<>();
        issues.forEach(i -> issuesById.putIfAbsent(i.getPublicId(), i));
        Map<String, Publication> legacyById = new LinkedHashMap<>();
        legacy.forEach(l -> legacyById.putIfAbsent(l.getPublicationId(), l));

        DataFilter filter = DataFilter.get().lang(lang);
        IssueEditions.SharedNames sharedNames = editions.sharedNames(issues);
        List<PublicationVo> out = new ArrayList<>();

        for (PublicPublication row : ordered(issues, legacy)) {
            if ("NEW".equals(row.source())) {
                out.add(IssuePublicationMapping.toPublicPublicationVo(
                        issuesById.get(row.publicationId()), lang, sharedNames));
            } else {
                out.add(legacyById.get(row.publicationId()).toVo(PublicationVo.class, filter));
            }
        }
        return out;
    }

    /**
     * The new-model half: every published issue, whatever its series.
     *
     * The eligibility predicate: PUBLISHED only -- a RETIRED ISSUE disappears
     * from the listing, which is what retiring an issue means -- and the window
     * overlaps the requested one. The SERIES status is not consulted.
     */
    private List<PublicationIssue> newHalf(Date from, Date to) {
        // One predicate per NON-NULL bound. A null from or to means no bound on
        // that side; it does not mean now. See legacyHalf for why that matters.
        StringBuilder jpql = new StringBuilder(
                "SELECT i FROM PublicationIssue i JOIN i.series s JOIN s.category c "
                        // The category publish flag applies to BOTH halves.
                        // legacyHalf has always had it; without it here a series
                        // in a non-publishing category puts its issues on the
                        // public site the moment one is published, while the
                        // legacy rows they replace are correctly hidden.
                        + "WHERE c.publish = TRUE "
                        + "AND i.status = :published "
                        + "AND i.publicFrom IS NOT NULL");
        if (to != null) {
            jpql.append(" AND i.publicFrom <= :to");
        }
        if (from != null) {
            jpql.append(" AND (i.publicTo IS NULL OR i.publicTo >= :from)");
        }

        TypedQuery<PublicationIssue> q = em.createQuery(jpql.toString(), PublicationIssue.class)
                .setParameter("published", IssueStatus.PUBLISHED);
        if (to != null) {
            q.setParameter("to", to);
        }
        if (from != null) {
            q.setParameter("from", from);
        }
        return q.getResultList();
    }

    /**
     * Legacy rows, minus anything a published issue has already taken over.
     *
     * The exclusion is by legacyPublicationId and row by row: each legacy row
     * stands until the issue imported from it is published, so a series whose
     * import is partial keeps serving the rest of its back catalogue.
     */
    private List<Publication> legacyHalf(Date from, Date to) {
        // status, mainType and the category publish flag are the filter the public
        // list has always applied. Omitting them would put DRAFT publications and
        // internal categories on the public site the moment the adapter took over
        // the endpoint -- a regression wearing the shape of a new feature.
        //
        // TWO null semantics, and only one of them is about the column:
        //
        //   a null COLUMN is an open-ended window and still matches. A publication
        //   with no publishDateFrom is on the public list today.
        //
        //   a null PARAMETER is no bound on that side at all. Substituting "now"
        //   for the missing side reads like a harmless default and is not one:
        //   ?from=<t> alone would acquire an upper bound of now and hide every
        //   publication whose window starts later.
        StringBuilder jpql = new StringBuilder(
                "SELECT p FROM Publication p JOIN p.category c "
                        + "WHERE p.status = :active "
                        + "AND p.mainType = :mainType "
                        + "AND c.publish = TRUE");
        if (to != null) {
            jpql.append(" AND (p.publishDateFrom IS NULL OR p.publishDateFrom <= :to)");
        }
        if (from != null) {
            jpql.append(" AND (p.publishDateTo IS NULL OR p.publishDateTo >= :from)");
        }

        // The exclusion is gated on PUBLISHED because newHalf only emits PUBLISHED
        // issues. Ungated, an imported issue sitting at OPEN between import and
        // first publish removes its legacy row from the list without putting
        // anything in its place, and the publication vanishes from the public site.
        jpql.append(" AND p.publicationId NOT IN ("
                + "  SELECT i.legacyPublicationId FROM PublicationIssue i "
                + "  WHERE i.legacyPublicationId IS NOT NULL "
                // HAVING BEEN PUBLISHED, not being published now.
                //
                // Gating on the current status gets one case wrong in each
                // direction. An imported issue at OPEN has NOT taken over: exclude
                // on that and the legacy row vanishes with nothing in its place.
                // An issue published and then RETIRED HAS taken over, permanently:
                // gate on status = PUBLISHED and the exclusion lapses on retire,
                // and the ACTIVE legacy row silently returns to the public list
                // carrying its original uncapped window -- so retiring an issue
                // resurrects the document it replaced, with no duplicate id and no
                // ERROR to notice it. publishedAt settles both: set at publish,
                // never cleared, including by retire.
                + "  AND i.publishedAt IS NOT NULL)");

        TypedQuery<Publication> q = em.createQuery(jpql.toString(), Publication.class)
                .setParameter("active", PublicationStatus.ACTIVE)
                .setParameter("mainType", PublicationMainType.PUBLICATION);
        if (to != null) {
            q.setParameter("to", to);
        }
        if (from != null) {
            q.setParameter("from", from);
        }
        return q.getResultList();
    }

    private static final Comparator<String> BY_NAME =
            Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));

    /** Both halves as rows, deduplicated and put in the emitted order. */
    private List<PublicPublication> ordered(List<PublicationIssue> issues, List<Publication> legacy) {
        List<Ranked> merged = new ArrayList<>();
        String lang = app.getDefaultLanguage();

        for (PublicationIssue i : issues) {
            // publicFrom and publicTo, never intervalFrom and intervalTo.
            PublicationSeries series = i.getSeries();
            merged.add(new Ranked(new PublicPublication(i.getPublicId(),
                    series == null ? null : series.getSeriesId(),
                    i.getPublicFrom(), i.getPublicTo(),
                    priorityOf(series == null ? null : series.getCategory()),
                    "NEW"),
                    series == null ? null : series.getSortOrder(),
                    () -> series == null ? null : nameIn(lang, series.getDescs(), PublicationSeriesDesc::getName),
                    () -> nameIn(lang, i.getDescs(), PublicationIssueDesc::getName)));
        }
        for (Publication p : legacy) {
            merged.add(new Ranked(new PublicPublication(p.getPublicationId(), null,
                    p.getPublishDateFrom(), p.getPublishDateTo(),
                    priorityOf(p.getCategory()), "LEGACY"),
                    null,
                    () -> nameIn(lang, p.getDescs(), PublicationDesc::getTitle),
                    () -> null));
        }
        return dedupeThenSort(merged);
    }

    /**
     * A row with what puts it among the rows of the same category and moment: its series' place in the order an
     * administrator gave the series, then its name. The names are looked up only where the comparison comes to them.
     */
    private record Ranked(PublicPublication row, Integer sortOrder, Supplier<String> name,
                          Supplier<String> issueName) {
    }

    /** The name in the default language, else in the first language that has one; null for none. */
    private static <D extends DescEntity<?>> String nameIn(String lang, List<D> descs, Function<D, String> name) {
        return descs.stream()
                .filter(d -> name.apply(d) != null && !name.apply(d).isBlank())
                .min(Comparator.comparing((D d) -> !lang.equals(d.getLang()))
                        .thenComparing(D::getLang, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(name)
                .orElse(null);
    }

    private static Integer priorityOf(PublicationCategory category) {
        return category == null ? Integer.MAX_VALUE : category.getPriority();
    }

    /**
     * Dedup, then sort -- in that order, and after both halves are in hand.
     *
     * An imported issue REUSES the legacy id as its publicId, so a naive union
     * emits the same id twice and the site shows two "EfS uge 33" rows. On a
     * duplicate this logs an ERROR naming both sources and drops the later one:
     * never serve duplicates, and never silently pick one without saying so.
     */
    private List<PublicPublication> dedupeThenSort(List<Ranked> merged) {
        Map<String, Ranked> byId = new LinkedHashMap<>();
        for (Ranked ranked : merged) {
            PublicPublication p = ranked.row();
            PublicPublication existing = byId.containsKey(p.publicationId())
                    ? byId.get(p.publicationId()).row() : null;
            if (existing != null) {
                log.error("duplicate publicationId {} from both {} and {}; dropping the {} row. "
                                + "An imported issue reuses the legacy id, so this means the exclusion "
                                + "subquery missed it.",
                        p.publicationId(), existing.source(), p.source(), p.source());
                continue;
            }
            byId.put(p.publicationId(), ranked);
        }

        // CATEGORY PRIORITY FIRST, then the window, then the series, then the name.
        //
        // The priority is not decoration: the legacy public list has always
        // ordered by category priority ascending and publish date descending, and
        // that is the order the sections of the public page are built from.
        // Sorting by date alone -- which is what this did while the adapter was
        // not yet wired to the endpoint -- reshuffles every section on the page.
        //
        // Two series released together share a window to the millisecond. They come
        // in the order their series are given, a series with none after those that
        // have one, and then by name, so the pair stands the same way every week.
        // The id is random and comes last: it only makes the order total, for two
        // rows that nothing else tells apart.
        return byId.values().stream()
                .sorted(Comparator
                        .comparing((Ranked r) -> r.row().categoryPriority(),
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(r -> r.row().publishDateFrom(),
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Ranked::sortOrder, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(r -> r.name().get(), BY_NAME)
                        .thenComparing(r -> r.issueName().get(), BY_NAME)
                        .thenComparing(r -> r.row().publicationId(),
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .map(Ranked::row)
                .toList();
    }

    /**
     * Resolves a citation.
     *
     * Order matters: a new issue first, then a legacy row. An imported issue
     * carries the legacy id as its own publicId, so checking legacy first would
     * keep serving the old row forever once the issue exists.
     */
    @Transactional
    public PublicPublication resolve(String publicationId) {
        List<Object[]> asIssue = em.createQuery(
                        "SELECT i.publicId, s.seriesId, i.publicFrom, i.publicTo "
                                + "FROM PublicationIssue i JOIN i.series s WHERE i.publicId = :id",
                        Object[].class)
                .setParameter("id", publicationId).setMaxResults(1).getResultList();

        if (!asIssue.isEmpty()) {
            Object[] r = asIssue.get(0);
            return new PublicPublication((String) r[0], (String) r[1], (Date) r[2], (Date) r[3], null, "NEW");
        }

        List<Object[]> asLegacy = em.createQuery(
                        "SELECT p.publicationId, p.publishDateFrom, p.publishDateTo "
                                + "FROM Publication p WHERE p.publicationId = :id",
                        Object[].class)
                .setParameter("id", publicationId).setMaxResults(1).getResultList();

        if (!asLegacy.isEmpty()) {
            Object[] r = asLegacy.get(0);
            return new PublicPublication((String) r[0], null, (Date) r[1], (Date) r[2], null, "LEGACY");
        }
        return null;
    }
}
