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
import org.niord.core.publication.series.resolve.IssueNaming;
import org.niord.core.publication.series.resolve.TimeRelation;
import org.niord.core.service.BaseService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The shape a new issue is born with, and the shape a published one settles into.
 *
 * FOUR THINGS AN ISSUE HAS TO CARRY, and every one of them was missing on a
 * natively created issue: the nominal end of its period, where that end came
 * from, the week and year it is numbered by, and the name each language calls it.
 * Without the first two an open issue has no effective cut-off at all, so it
 * sorts below every dated issue in its own series and the gap detector proposes
 * a "missing" period for exactly the weeks it covers. Without the numbers the
 * report header prints "Uge , " and the wire serves nulls.
 *
 * ONE PLACE, because the alternative was four. The create path, the retro-create,
 * the new edition and the successor the publish transaction mints each built an
 * issue by hand, and they disagreed: three set no upper bound and the fourth set
 * one the numbers were never derived from. The draft (S12) answers the same
 * question for an issue that does not exist yet, and it must give the same
 * answer -- an admin who is shown "EfS uge 30, 1 Jul - 8 Jul" in the create form
 * and then gets "EfS uge 29" on the row has been told two different things about
 * one decision.
 *
 * THE NAME COMES FROM THE CUT-OFF, never from the interval start. An ordinary
 * weekly window runs Wednesday to Wednesday and therefore spans two ISO weeks, so
 * naming from the start calls every issue after the week before the one it
 * closes: "EfS uge 26" on the issue production knows as uge 27.
 */
@Service
public class IssueShape extends BaseService {

    /**
     * Gives a newly built issue its nominal close, its edition, its numbers and its names.
     *
     * Called with the issue still detached, before it is persisted, so a refusal
     * further along leaves nothing behind. Everything it reads about the series'
     * other issues is read here rather than passed in, because the four callers
     * would otherwise each have to work out which neighbour anchors the period --
     * and that is the derivation they were already getting different answers to.
     *
     * @param now the moment the issue is made; the period is measured from its bounds and its neighbours alone
     */
    public void apply(PublicationIssue issue, PublicationSeries series, Date now) {
        apply(issue, series, once(() -> siblings(series, issue)));
    }

    /**
     * The same, for an issue that would follow a release which has not been made.
     *
     * The series' other issues are read with the issue being released taken out and
     * {@code released}, its copy as the release would leave it, put in its place, so the
     * neighbours are the ones the release itself would find.
     */
    void applyAfter(PublicationIssue issue, PublicationSeries series, PublicationIssue released) {
        apply(issue, series, once(() -> siblingsAfter(series, released)));
    }

    private void apply(PublicationIssue issue, PublicationSeries series, Supplier<List<PublicationIssue>> siblings) {
        shapeInterval(issue, series, siblings);
        // After the close, which says which issue comes before this one, and before
        // the names, which may print the edition.
        issue.setEdition(String.valueOf(nextEdition(series, issue.effectiveCutoff(), siblings)));
        number(issue, series, false, siblings);
    }

    /**
     * A copy of the issue as a release at this cut-off would leave it: stamped, numbered and named.
     *
     * Never persisted, and the issue itself is not touched, so a screen can be told what a release would do
     * before anybody makes it. It holds what the numbers, the names and the neighbours are read from and
     * nothing else, and it goes through the same derivation the release goes through.
     */
    PublicationIssue asReleasedAt(PublicationIssue issue, PublicationSeries series, Date cutoff) {
        PublicationIssue released = new PublicationIssue();
        released.setId(issue.getId());
        released.setPublicId(issue.getPublicId());
        released.setSeries(series);
        released.setSupersedes(issue.getSupersedes());
        released.setIntervalFrom(issue.getIntervalFrom());
        released.setIntervalTo(issue.getIntervalTo());
        released.setEdition(issue.getEdition());
        released.setWeekLabel(issue.getWeekLabel());
        released.setYearLabel(issue.getYearLabel());
        released.setCutoffStampedAt(cutoff);
        for (PublicationIssueDesc desc : issue.getDescs()) {
            released.createDesc(desc.getLang()).copyDesc(desc);
        }
        restamp(released, series);
        return released;
    }

    /**
     * Re-derives the numbers and the suggested names from the stamped cut-off.
     *
     * Run at publish, after the stamp and before anything is frozen. Until the
     * stamp exists the issue is numbered by its NOMINAL close, which is a
     * prediction: a week released five days late closes five days late, and the
     * document, its file name and the citation format all have to say so.
     *
     * A name somebody TYPED is left alone. It is a decision rather than a
     * rendering of the period, and re-deriving over it would discard it with
     * nothing to say it had ever been made.
     */
    public void restamp(PublicationIssue issue, PublicationSeries series) {
        number(issue, series, true, once(() -> siblings(series, issue)));
    }

    /**
     * Re-derives the numbers and the suggested names after the period moved.
     *
     * The edit path's half of {@link #restamp}. It differs in exactly one way, and
     * the difference is the right one for an edit: whether a name is a decision or
     * a rendering is asked per LANGUAGE here, off the flag the rename itself sets,
     * rather than issue-wide off the trail. An admin renaming the Danish row has
     * said nothing about the English one, and the English one should still follow
     * the period it renders.
     */
    public void renumber(PublicationIssue issue, PublicationSeries series) {
        number(issue, series, false, once(() -> siblings(series, issue)));
    }

    /**
     * Which year ${year} means for this publication.
     *
     * A week-numbered publication takes the ISO week-based year, because that is
     * the year an ISO week belongs to. Everything else takes the calendar year the
     * cut-off falls in: an annual edition closing at 31 December 23:59 is the
     * edition for the year it closes, and the week-based answer would name it for
     * the January after it -- in its title, in its file name, and therefore in the
     * public download link it is cited by.
     *
     * The cut-off default is consulted as well as the scheme, and deliberately
     * first: a series whose cut-off falls on a period boundary is by definition
     * numbered by that period rather than by the week the boundary happens to
     * land in.
     */
    public static IssueNaming.YearBasis yearBasisOf(PublicationSeries series) {
        if (series == null) {
            return IssueNaming.YearBasis.ISO_WEEK_YEAR;
        }
        CutoffDefault cutoffDefault = series.getCutoffDefault();
        if (cutoffDefault != null && cutoffDefault != CutoffDefault.RELEASE_MOMENT) {
            return IssueNaming.YearBasis.CALENDAR_YEAR;
        }
        NumberingScheme scheme = series.getNumberingScheme();
        return scheme == null || scheme == NumberingScheme.ISO_WEEK_YEAR
                ? IssueNaming.YearBasis.ISO_WEEK_YEAR
                : IssueNaming.YearBasis.CALENDAR_YEAR;
    }

    // ------------------------------------------------------------------ interval

    /**
     * Where the period closes, and how firm that bound is.
     *
     * The close is {@link CutoffSchedule}'s, as the draft's is, because a gap row,
     * the form it opens and the issue that form creates are three renderings of one
     * interval. A caller that already decided the close -- a retro-creation
     * recovering a known period -- keeps it; this only fills a bound nobody set.
     */
    private static void shapeInterval(PublicationIssue issue, PublicationSeries series,
                                      Supplier<List<PublicationIssue>> siblings) {
        boolean tiles = series != null && series.getTimeRelation() != null
                && series.getTimeRelation().tiles();

        // The instant the period hangs off: the bound the caller supplied, else
        // the close of the previous issue, else the series' declared first start.
        Date anchor = issue.getIntervalFrom();
        PublicationIssue chained = anchor == null
                ? previousIssue(siblings.get())
                : issueClosingAt(siblings.get(), anchor);
        if (anchor == null) {
            anchor = chained != null ? chained.effectiveCutoff()
                    : series == null ? null : series.getFirstIssueStartsAt();
        }

        if (!tiles) {
            // ONE BOUND, and that is a fact rather than an omission. An in-force
            // issue says what stood at an instant, so the instant IS its period:
            // 531 production issues carry no lower bound at all, and a lower bound
            // here would make the resolver ask for messages published in a window
            // this publication does not have.
            issue.setIntervalFrom(null);
            issue.setIntervalFromSource(null);
        }

        if (issue.getIntervalTo() == null && series != null && anchor != null) {
            // The first edition of an in-force publication closes AT its declared
            // boundary: that instant is the validity date the edition describes,
            // not a period before it.
            Date close = !tiles && chained == null ? anchor : CutoffSchedule.nextAfter(series, anchor);
            // A publication with no cadence has no nominal close to propose, and
            // inventing one would put a cut-off on the row that nothing decided.
            if (close != null) {
                issue.setIntervalTo(close);
                issue.setIntervalToSource(IntervalBoundSource.NOMINAL);
            }
        }

        // Each bound says where it came from, and only where there is a bound to
        // say it about: a source beside a null bound describes a decision about
        // nothing, and a bound with no source loses the stamped-versus-nominal
        // marker the issue list puts on every interval it shows.
        if (issue.getIntervalTo() == null) {
            issue.setIntervalToSource(null);
        } else if (issue.getIntervalToSource() == null) {
            issue.setIntervalToSource(IntervalBoundSource.NOMINAL);
        }
        if (issue.getIntervalFrom() == null) {
            issue.setIntervalFromSource(null);
        }
    }

    // ------------------------------------------------------------------- numbers

    /**
     * The week, the weeks and the year, from the issue's own cut-off. No names.
     *
     * Silent about the numbers when there is no cut-off to derive them from -- an
     * issue with neither a stamp nor a nominal close has no week yet, and reading
     * the interval START instead would name it for the wrong end of its own
     * window.
     *
     * STATIC AND SEPARATE, because there is a second caller that must reach the
     * numbers WITHOUT reaching the names. An issue recovered from the archive
     * carries the title the archive gave it, and that title is a fact rather than
     * a rendering of the period -- so it takes the numbers from here and nothing
     * else. Two derivations would drift the moment one of them was corrected, and
     * an issue whose stored week disagrees with the week its own cut-off falls in
     * is unfindable by either.
     *
     * The span comes from the issue's own lower bound, AND ONLY WHERE THE
     * PUBLICATION IS NUMBERED BY WEEK -- the same scope {@link #spanStart} draws,
     * for the same reason. A year-long window handed over as a span reads as
     * fifty-two seven-day periods, and the annual compilation then stored a week
     * RANGE running from the January its period opened in to the December it
     * closed in: "Accumulated NtM - 2016" as weeks 1 to 52. That range is not a
     * fact about an annual edition, and it reached the title, the file name and
     * the link the edition is cited by.
     *
     * @return the numbers, or null where the issue has no cut-off to number by
     */
    public static IssueNaming.Numbers applyNumbers(PublicationIssue issue, PublicationSeries series) {
        return applyNumbers(issue, series, defaultSpanStart(issue, series));
    }

    /**
     * The span a caller with no view of the series' other issues can supply.
     *
     * The first two answers {@link #spanStart} gives, and deliberately not the
     * third: finding the period a non-tiling weekly hangs off means asking the
     * series for its predecessor, which needs a persistence context this path does
     * not have. A caller reaching the numbers statically -- the legacy import,
     * numbering a chain it has just built in memory -- already carries that
     * predecessor's close as the issue's own lower bound, so the two answers
     * coincide where it matters.
     *
     * WEEKLY OR NOTHING. Only a weekly publication expresses a skipped period as a
     * pair of week numbers; every other cadence is numbered for the single week
     * its cut-off falls in, and a span offered to one of those is a range nobody
     * meant.
     */
    private static Date defaultSpanStart(PublicationIssue issue, PublicationSeries series) {
        if (series == null || series.getCadence() != SeriesCadence.WEEKLY) {
            return null;
        }
        return issue.getIntervalFrom();
    }

    /**
     * The same, told where the period this issue covers began.
     *
     * SEPARATE FROM THE ISSUE'S OWN LOWER BOUND, because for half the estate
     * there is no such bound to read. A double week is one whose window swallowed
     * a period no issue closed -- "uge 36 og 37", the week that went out late --
     * and an in-force publication expresses exactly the same fact while carrying
     * only ONE bound: its own instant. Reading the span off intervalFrom therefore
     * asked a question the row can never answer, and 503 issues of the largest
     * in-force weekly in the estate were numbered for the week they closed in
     * while their titles, typed by hand every time it happened, said two weeks.
     *
     * The span start is the caller's, not this method's, because working out
     * which neighbour a period hangs off needs the series' other issues -- and
     * this method is deliberately reachable without a persistence context.
     *
     * @param spanStart when the period covered began, or null where nothing says
     */
    public static IssueNaming.Numbers applyNumbers(PublicationIssue issue, PublicationSeries series,
                                                   Date spanStart) {
        IssueNaming.Numbers numbers = null;
        Date cutoff = issue.effectiveCutoff();
        if (cutoff != null && series != null) {
            try {
                numbers = IssueNaming.derive(cutoff, spanStart, series.cutoffZone(),
                        editionOf(issue), yearBasisOf(series));
            } catch (RuntimeException e) {
                // An instant that cannot be read as a cut-off leaves the numbers
                // unset rather than refusing the issue outright.
                numbers = null;
            }
        }
        if (numbers != null) {
            issue.setWeek(numbers.week());
            issue.setWeekTo(numbers.weekTo());
            issue.setYear(numbers.year());
        }
        return numbers;
    }

    /**
     * The numbers, and then the per-language names.
     *
     * The names are set regardless of whether the numbers came out: the column is
     * NOT NULL precisely because a nameless issue is unfindable in every list that
     * shows it, and the suggestion falls back through the series name to the
     * series id rather than to a placeholder.
     */
    private void number(PublicationIssue issue, PublicationSeries series, boolean keepChangedNames,
                        Supplier<List<PublicationIssue>> siblings) {
        IssueNaming.Numbers numbers = applyNumbers(issue, series, spanStart(issue, series, siblings));
        if (series == null) {
            return;
        }

        // A name an admin typed is kept, and the per-language flag is the record of
        // that. The trail is consulted only where NO language carries the flag: it
        // exists for issues renamed before the flag did, and asking it issue-wide
        // would make one corrected language freeze all the others -- correct the
        // Danish name in the create dialog and the English one would keep the
        // nominal week forever, while the numbers beside it restamped to the week
        // that actually went out.
        boolean renamedByHand = keepChangedNames
                && issue.getDescs().stream().noneMatch(PublicationIssueDesc::isNameOverridden)
                && wasRenamedByHand(issue);
        for (PublicationIssueDesc desc : issue.getDescs()) {
            if (desc.isNameOverridden() || renamedByHand) {
                continue;
            }
            // A new edition with no cut-off has nothing to render its pattern from yet.
            String suggested = numbers == null ? patternedNameBefore(issue, series, desc.getLang()) : null;
            if (suggested == null) {
                suggested = IssueLifecycleService.suggestName(series, desc.getLang(), numbers,
                        PrintedNumbering.labelsOf(issue));
            }
            if (suggested != null && !suggested.isBlank()) {
                desc.setName(suggested);
            }
        }
    }

    /**
     * What an issue is called in a language its series was given after the issue was made.
     *
     * From the numbers the issue has, as its other names were, and the others are not made again.
     */
    static String nameInNewLanguage(PublicationIssue issue, PublicationSeries series, String lang) {
        IssueNaming.Numbers numbers = issue.effectiveCutoff() == null
                ? null : IssuePublicationMapping.numbersOf(issue);
        String lent = numbers == null ? patternedNameBefore(issue, series, lang) : null;
        return lent != null ? lent
                : IssueLifecycleService.suggestName(series, lang, numbers, PrintedNumbering.labelsOf(issue));
    }

    // ------------------------------------------------------------------ edition

    /**
     * The edition a FRESH period's issue carries.
     *
     * ONE for every series that is not numbered by a running edition number, because
     * the first issue of a period IS its first edition -- and a period that has only
     * ever had one edition should say so rather than say nothing. The column was
     * write-once at import: 1,048 of the
     * 1,077 archived rows carry it because the previous system defaulted it on
     * every create, while every issue created here was born with no edition at
     * all. A publication whose file-name pattern names the edition then published
     * as "EfS-A-v-2027.pdf": the token expanded to the empty string, which is not
     * an unresolved token, so nothing refused it.
     *
     * {@link #nextEdition} is what the draft proposes and every new issue is given.
     */
    public static final Integer FIRST_EDITION = 1;

    /** The same, as the free text the column stores. */
    public static final String FIRST_EDITION_TEXT = String.valueOf(FIRST_EDITION);

    /**
     * The edition that SUCCEEDS one: the predecessor's number plus one.
     *
     * The new-edition action exists precisely because two issues share a period,
     * and the edition is the column that tells them apart -- so a successor left
     * with the predecessor's number, or with none, is the one row the action was
     * taken to distinguish showing nothing.
     *
     * A predecessor whose edition is absent or is not a number counts as the
     * first: there is nothing to count from, and the successor is the second
     * edition of that period whatever the first one was called.
     */
    public static String editionAfter(PublicationIssue predecessor) {
        Integer previous = predecessor == null ? null : editionOf(predecessor);
        return String.valueOf(previous == null ? FIRST_EDITION + 1 : previous + 1);
    }

    /**
     * The edition a fresh period's issue is given: the first, or the next running number.
     *
     * ONLY A SERIES NUMBERED BY A RUNNING EDITION NUMBER COUNTS. On any other series
     * the number says how many times ONE period went out, so counting on from the
     * issue before would answer a different question: a year somebody typed in the
     * edition box would make the next period's first issue its 2027th edition.
     *
     * It counts from the issue before this one by cut-off, whatever became of that
     * issue: a withdrawn one was published under its number. For the same reason an
     * issue that takes over the period of a withdrawn one at the end of the series
     * is numbered after it as well. An issue released in the place of a withdrawn
     * one can have the earlier cut-off and the later number, so the latest issue
     * before this one that stands is counted too. Where there is no such
     * issue, or its edition is not a number, it goes on from the highest number in
     * the series, and starts at one where there is none.
     *
     * The draft asks this too, so the number on the form is the number that lands.
     *
     * @param issue  the issue being shaped, or null for a draft, which has none
     * @param cutoff where the issue's period closes, or null where nothing says
     */
    public Integer nextEdition(PublicationSeries series, PublicationIssue issue, Date cutoff) {
        return nextEdition(series, cutoff, once(() -> siblings(series, issue)));
    }

    private static Integer nextEdition(PublicationSeries series, Date cutoff,
                                       Supplier<List<PublicationIssue>> siblings) {
        if (series == null || series.getNumberingScheme() != NumberingScheme.EDITION_SEQUENCE) {
            return FIRST_EDITION;
        }
        PublicationIssue previous = cutoff == null
                ? newestDated(siblings.get()) : newestDatedBefore(siblings.get(), cutoff);
        PublicationIssue standing = newestDatedBefore(siblings.get().stream()
                .filter(i -> i.getStatus() != IssueStatus.RETIRED).toList(), cutoff);
        boolean last = cutoff != null && siblings.get().stream().noneMatch(i ->
                i.getStatus() != IssueStatus.RETIRED && closesFrom(i, cutoff));
        // An issue and its new edition can close at the same instant, and the later number is the one to go on from.
        // The last issue of a series also goes on from the withdrawn ones that closed where it does, or later.
        Integer counted = siblings.get().stream()
                .filter(i -> closesWith(i, previous) || closesWith(i, standing)
                        || last && closesFrom(i, cutoff))
                .map(IssueShape::editionOf)
                .filter(Objects::nonNull)
                .max(Integer::compare)
                .orElse(null);
        if (counted == null) {
            counted = siblings.get().stream()
                    .map(IssueShape::editionOf)
                    .filter(Objects::nonNull)
                    .max(Integer::compare)
                    .orElse(null);
        }
        return counted == null ? FIRST_EDITION : counted + 1;
    }

    private static boolean closesWith(PublicationIssue issue, PublicationIssue other) {
        return other != null && issue.effectiveCutoff() != null
                && issue.effectiveCutoff().getTime() == other.effectiveCutoff().getTime();
    }

    private static boolean closesFrom(PublicationIssue issue, Date instant) {
        return issue.effectiveCutoff() != null && !issue.effectiveCutoff().before(instant);
    }

    /** The edition as a number, where somebody wrote one. Free text otherwise. */
    public static Integer editionOf(PublicationIssue issue) {
        String edition = issue.getEdition();
        if (edition == null || !edition.trim().matches("\\d+")) {
            return null;
        }
        try {
            return Integer.valueOf(edition.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Gives a new edition the name of the issue it supersedes, in a series without a fixed frequency.
     *
     * Such an edition is the same document again: there is no period of its own for a
     * name to render, and without this it was called what the series is called. A
     * series WITH a frequency is left alone: its issues are named for their period,
     * and the name follows the period the edition ends up with.
     *
     * PER LANGUAGE, and two kinds of name are carried over. One an admin typed is
     * copied with its mark. One without a mark is copied where the series has no name
     * pattern, and is then marked as well: publishing makes every unmarked name again,
     * and without a pattern what it makes is the series' name. A name that is the
     * series' own is nothing to carry over. A name the series' PATTERN made is not
     * this method's: {@link #patternedNameBefore} lends it until the publish.
     *
     * Run after {@link #renumber}, which writes over every name that has no mark.
     */
    public void keepNamesOf(PublicationIssue predecessor, PublicationIssue edition, PublicationSeries series) {
        if (series == null || !isUnscheduled(series)) {
            return;
        }
        for (PublicationIssueDesc desc : edition.getDescs()) {
            PublicationIssueDesc earlier = namedDesc(predecessor, desc.getLang());
            if (earlier == null) {
                continue;
            }
            if (earlier.isNameOverridden() || (!hasNamePattern(series, desc.getLang())
                    && !earlier.getName().equals(desc.getName()))) {
                desc.setName(earlier.getName());
                desc.setNameOverridden(true);
            }
        }
    }

    /**
     * What an edition without a cut-off is called where the series has a name pattern: what the issue it
     * supersedes is called.
     *
     * Asked each time the names are made, so an edit of the open edition keeps the
     * name too, and never marked, so the publish, which has a cut-off, renders the
     * pattern. A name somebody typed is not lent here: {@link #keepNamesOf} copied it
     * with its mark, and an admin who takes the mark off again wants the series' name.
     *
     * @return the name, or null where there is none to lend
     */
    private static String patternedNameBefore(PublicationIssue issue, PublicationSeries series, String lang) {
        if (issue.getSupersedes() == null || !isUnscheduled(series) || !hasNamePattern(series, lang)) {
            return null;
        }
        PublicationIssueDesc earlier = namedDesc(issue.getSupersedes(), lang);
        return earlier == null || earlier.isNameOverridden() ? null : earlier.getName();
    }

    private static boolean isUnscheduled(PublicationSeries series) {
        return series.getCadence() == null || series.getCadence() == SeriesCadence.NONE;
    }

    private static boolean hasNamePattern(PublicationSeries series, String lang) {
        return series.getDescs().stream()
                .anyMatch(d -> lang.equals(d.getLang()) && d.getNameSuggestionPattern() != null
                        && !d.getNameSuggestionPattern().isBlank());
    }

    /** The issue's row in this language, or null where it has none or the row has no name. */
    private static PublicationIssueDesc namedDesc(PublicationIssue issue, String lang) {
        return issue.getDescs().stream()
                .filter(d -> lang.equals(d.getLang()) && d.getName() != null && !d.getName().isBlank())
                .findFirst().orElse(null);
    }

    private boolean wasRenamedByHand(PublicationIssue issue) {
        if (issue.getId() == null) {
            return false;
        }
        return em.createQuery(
                        "SELECT COUNT(a) FROM IssueAuditEntry a WHERE a.issue.id = :i AND a.action = :action",
                        Long.class)
                .setParameter("i", issue.getId())
                .setParameter("action", AuditAction.NAME_CHANGED)
                .getSingleResult() > 0;
    }

    /**
     * When the period this issue covers began -- the span a double week is read
     * from -- and only where the publication is numbered by week.
     *
     * TWO ANSWERS, one question, and the WEEKLY cadence is the scope of both.
     * Where the periods TILE the issue carries its own lower bound and that bound
     * IS the span. Where they do not, the issue has one instant and no window, and
     * the period it covers is nevertheless real: it runs from wherever the
     * previous issue closed. That is the same instant {@link #shapeInterval}
     * anchors the nominal close on, and until now it was computed and thrown away
     * -- which is why a publication that skipped a week had to be renamed by hand,
     * in every language, every time. A tiling series answered with its lower bound
     * whatever it was numbered by, and a year-long window read as fifty-two
     * seven-day periods is how an annual edition came to carry a week range at all
     * -- numbered from a week in the January its period opened in rather than for
     * the week it closes, in its title, its file name and the link it is cited by.
     *
     * ONLY FOR A WEEKLY CADENCE, and that is the scope of the rule rather than a
     * limitation of this method. A double week is expressed as a pair of WEEK
     * numbers -- there is no column that could hold "two months" or "two years" --
     * and the multi-period test downstream counts weeks accordingly. Handing it a
     * yearly or monthly predecessor would report an ordinary annual edition as
     * spanning fifty-two periods and renumber it for the week before the one it
     * closes in, in its title, its file name and therefore the link it is cited
     * by. A weekly series is the only one whose period and whose counting unit are
     * the same thing, so a publication on any other cadence carries a single
     * number and nothing is lost: widening this means first counting in the
     * series' own period, which moves the threshold's unit and is a separate
     * question about every publication in the estate.
     */
    private static Date spanStart(PublicationIssue issue, PublicationSeries series,
                                  Supplier<List<PublicationIssue>> siblings) {
        return spanStart(series, issue.getIntervalFrom(), issue.effectiveCutoff(), siblings);
    }

    /** The same for a period no issue has yet, so a draft is numbered as the issue created from it will be. */
    Date spanStart(PublicationSeries series, Date from, Date close) {
        return spanStart(series, from, close, once(() -> siblings(series, null)));
    }

    private static Date spanStart(PublicationSeries series, Date from, Date close,
                                  Supplier<List<PublicationIssue>> siblings) {
        if (series == null || series.getCadence() != SeriesCadence.WEEKLY) {
            return null;
        }
        if (series.getTimeRelation() != null && series.getTimeRelation().tiles()) {
            return from;
        }
        PublicationIssue predecessor = newestDatedBefore(siblings.get(), close);
        return predecessor == null ? null : predecessor.effectiveCutoff();
    }

    // ----------------------------------------------------------------- neighbours

    /**
     * The newest sibling that closed BEFORE this instant, or null.
     *
     * Strictly before, because "the previous issue" is the question: the newest
     * dated sibling of an issue recovered into the middle of an archive is a row
     * years AFTER it, and measuring a span backwards from that would be a
     * negative period rather than a predecessor.
     */
    private static PublicationIssue newestDatedBefore(List<PublicationIssue> siblings, Date instant) {
        if (instant == null) {
            return null;
        }
        for (PublicationIssue sibling : siblings) {
            Date close = sibling.effectiveCutoff();
            if (close != null && close.before(instant)) {
                return sibling;
            }
        }
        return null;
    }

    /**
     * The issue a new one follows, or null at the head of the chain.
     *
     * The newest by cut-off that STANDS. A withdrawn issue does not: its period is free again, as it is for the
     * missing rows of the list and for the checklist of a release, and an issue that started at its cut-off would
     * leave the messages before it in no issue. An issue in preparation counts by its planned cut-off, and one
     * without any cut-off does not, because a period cannot start at an instant that does not exist yet.
     *
     * The draft asks this too, so the form and the issue it creates follow the same issue.
     *
     * @param newestFirst the series' issues, newest close first
     */
    static PublicationIssue previousIssue(List<PublicationIssue> newestFirst) {
        return previousIssue(newestFirst, null);
    }

    /** The same among the issues that closed no later than an instant; null is no limit. */
    static PublicationIssue previousIssue(List<PublicationIssue> newestFirst, Date latest) {
        return newestFirst.stream()
                .filter(i -> i.getStatus() != IssueStatus.RETIRED && i.effectiveCutoff() != null
                        && (latest == null || !i.effectiveCutoff().after(latest)))
                .findFirst()
                .map(i -> issueClosingAt(newestFirst, i.effectiveCutoff()))
                .orElse(null);
    }

    /**
     * The issue that stands and closed exactly at this instant, or null.
     *
     * An issue and its new edition can close at the same instant. A released one goes before one in preparation,
     * and of two released ones the edition goes before the issue it replaces, directly or in turn.
     */
    static PublicationIssue issueClosingAt(List<PublicationIssue> issues, Date instant) {
        List<PublicationIssue> closing = issues.stream()
                .filter(i -> i.getStatus() != IssueStatus.RETIRED && i.effectiveCutoff() != null
                        && i.effectiveCutoff().getTime() == instant.getTime())
                .toList();
        List<PublicationIssue> released = closing.stream()
                .filter(i -> i.getStatus() == IssueStatus.PUBLISHED).toList();
        List<PublicationIssue> candidates = released.isEmpty() ? closing : released;
        return candidates.stream()
                .filter(i -> candidates.stream().noneMatch(other -> other != i
                        && IssueLifecycleService.withTheIssuesItReplaces(other).contains(i.getId())))
                .findFirst().orElse(null);
    }

    /** The newest sibling that has a close, or null: a withdrawn issue's number was used too. */
    private static PublicationIssue newestDated(List<PublicationIssue> siblings) {
        for (PublicationIssue sibling : siblings) {
            if (sibling.effectiveCutoff() != null) {
                return sibling;
            }
        }
        return null;
    }

    /**
     * The series' other issues, newest close first -- the order the list shows.
     *
     * The issue being shaped is excluded by identity rather than by id, because it
     * usually has none yet: this runs before the row is persisted, which is what
     * lets a refusal further along leave nothing behind.
     */
    private List<PublicationIssue> siblings(PublicationSeries series, PublicationIssue issue) {
        if (series == null || series.getId() == null) {
            return List.of();
        }
        return em.createNamedQuery("PublicationIssue.findBySeriesNewestFirst", PublicationIssue.class)
                .setParameter("series", series)
                .getResultList()
                .stream()
                .filter(other -> other != issue
                        && (issue == null || issue.getId() == null || !issue.getId().equals(other.getId())))
                .toList();
    }

    /** The same order as the query's: the newest close first, one without a close last. */
    private static final Comparator<PublicationIssue> NEWEST_FIRST = Comparator
            .comparing(PublicationIssue::effectiveCutoff, Comparator.nullsFirst(Comparator.<Date>naturalOrder()))
            .thenComparing(PublicationIssue::getPublicId, Comparator.nullsFirst(Comparator.<String>naturalOrder()))
            .reversed();

    /** The series' issues once this one has been released, which is where its own copy stands among them. */
    private List<PublicationIssue> siblingsAfter(PublicationSeries series, PublicationIssue released) {
        List<PublicationIssue> out = new ArrayList<>(siblings(series, released));
        out.add(released);
        out.sort(NEWEST_FIRST);
        return out;
    }

    /** The list, read when it is first asked for and once: most shapes ask several times and some never do. */
    private static Supplier<List<PublicationIssue>> once(Supplier<List<PublicationIssue>> read) {
        return new Supplier<>() {
            private List<PublicationIssue> siblings;

            @Override
            public List<PublicationIssue> get() {
                if (siblings == null) {
                    siblings = read.get();
                }
                return siblings;
            }
        };
    }
}
