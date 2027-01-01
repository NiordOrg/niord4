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

import org.niord.core.publication.series.resolve.GapDetection;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.Date;
import java.util.function.IntFunction;

/**
 * When the period after a cut-off is planned to close.
 *
 * THE ONE ANSWER to that question: the draft, the shape of a new issue, the issue a release opens, the missing and
 * upcoming rows and the expected public period all ask here, so they cannot name different times for one period.
 *
 * THE OWNER'S RULE. The planned cut-off is the series' next scheduled time after the cut-off just stamped, so an issue
 * released ten hours late does not move every later one. Where that would leave a period shorter than half a normal one,
 * which is what a release shortly BEFORE its scheduled time looks like, it is the scheduled time after it. A series
 * whose schedule is not complete keeps the cut-off plus one period.
 */
public final class CutoffSchedule {

    /** The time of day as the settings store it. */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("H:mm");

    private CutoffSchedule() {
    }

    /** The planned close of the period that opens at this instant; null for a series without a cadence. */
    public static Date nextAfter(PublicationSeries series, Date from) {
        if (series == null || from == null || series.getCadence() == null) {
            return null;
        }
        ZoneId zone = series.cutoffZone();
        IntFunction<LocalDate> days = daysAround(series, from.toInstant().atZone(zone).toLocalDate());
        LocalTime time = timeOf(series);
        if (days == null || time == null) {
            return GapDetection.nextCutoff(from, series.getCadence().name(), zone);
        }

        int next = 0;
        while (!at(days.apply(next), time, zone).after(from)) {
            next++;
        }
        Date close = at(days.apply(next), time, zone);
        long normal = close.getTime() - at(days.apply(next - 1), time, zone).getTime();
        boolean tooShort = 2 * (close.getTime() - from.getTime()) < normal;
        return tooShort ? at(days.apply(next + 1), time, zone) : close;
    }

    /**
     * The scheduled days by number, 0 being the one in the day, week, month or year of the given date.
     *
     * Null where the schedule does not name its day. A day the month does not have is the month's last.
     */
    private static IntFunction<LocalDate> daysAround(PublicationSeries series, LocalDate date) {
        CutoffDay weekday = series.getNominalCutoffDay();
        Integer day = series.getNominalCutoffDayOfMonth();
        Integer month = series.getNominalCutoffMonth();
        boolean hasDay = day != null && day >= 1;
        return switch (series.getCadence()) {
            case DAILY -> date::plusDays;
            case WEEKLY -> weekday == null ? null : n -> date
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.valueOf(weekday.name()))).plusWeeks(n);
            case MONTHLY -> !hasDay ? null : n -> dayOf(YearMonth.from(date).plusMonths(n), day);
            case YEARLY -> !hasDay || month == null || month < 1 || month > 12 ? null
                    : n -> dayOf(YearMonth.of(date.getYear() + n, month), day);
            case NONE -> null;
        };
    }

    private static LocalDate dayOf(YearMonth month, int day) {
        return month.atDay(Math.min(day, month.lengthOfMonth()));
    }

    private static LocalTime timeOf(PublicationSeries series) {
        String time = series.getNominalCutoffTime();
        if (time == null) {
            return null;
        }
        try {
            return LocalTime.parse(time.trim(), TIME);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Date at(LocalDate day, LocalTime time, ZoneId zone) {
        return Date.from(ZonedDateTime.of(day, time, zone).toInstant());
    }
}
