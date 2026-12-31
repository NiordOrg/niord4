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

import org.junit.jupiter.api.Test;
import org.niord.core.domain.Domain;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The planned cut-off of the period after another: the schedule, half a period of slack, and no schedule at all. */
class CutoffScheduleTest {

    private static final ZoneId CPH = ZoneId.of("Europe/Copenhagen");

    private static PublicationSeries series(SeriesCadence cadence, CutoffDay day, Integer dayOfMonth, Integer month,
                                            String time) {
        Domain domain = new Domain();
        domain.setTimeZone(CPH.getId());
        PublicationSeries s = new PublicationSeries();
        s.setDomain(domain);
        s.setCadence(cadence);
        s.setNominalCutoffDay(day);
        s.setNominalCutoffDayOfMonth(dayOfMonth);
        s.setNominalCutoffMonth(month);
        s.setNominalCutoffTime(time);
        return s;
    }

    private static LocalDateTime next(PublicationSeries s, String from) {
        Date close = CutoffSchedule.nextAfter(s, Date.from(LocalDateTime.parse(from).atZone(CPH).toInstant()));
        return LocalDateTime.ofInstant(close.toInstant(), CPH);
    }

    private static void assertNext(PublicationSeries s, String from, String expected) {
        assertEquals(LocalDateTime.parse(expected), next(s, from), s.getCadence() + " after " + from);
    }

    @Test
    void aWeekly() {
        PublicationSeries s = series(SeriesCadence.WEEKLY, CutoffDay.WEDNESDAY, null, null, "12:00");
        assertNext(s, "2026-06-10T12:00", "2026-06-17T12:00");
        assertNext(s, "2026-06-10T21:58", "2026-06-17T12:00");
        // Half a week before Wednesday noon is Sunday at midnight: a period of just half is long enough
        assertNext(s, "2026-06-14T00:00", "2026-06-17T12:00");
        assertNext(s, "2026-06-14T00:01", "2026-06-24T12:00");
        assertNext(s, "2026-06-17T11:59", "2026-06-24T12:00");
        // The clock changes, and the turn of the year
        assertNext(s, "2026-03-25T12:00", "2026-04-01T12:00");
        assertNext(s, "2026-10-21T21:58", "2026-10-28T12:00");
        assertNext(s, "2026-12-30T21:58", "2027-01-06T12:00");
    }

    @Test
    void aDaily() {
        PublicationSeries s = series(SeriesCadence.DAILY, null, null, null, "12:00");
        assertNext(s, "2026-06-10T23:59", "2026-06-11T12:00");
        assertNext(s, "2026-06-11T00:01", "2026-06-12T12:00");
        assertNext(s, "2026-03-28T12:00", "2026-03-29T12:00");
    }

    /** A day the month does not have is the month's last. */
    @Test
    void aMonthly() {
        PublicationSeries last = series(SeriesCadence.MONTHLY, null, 31, null, "12:00");
        assertNext(last, "2026-01-31T12:00", "2026-02-28T12:00");
        assertNext(last, "2026-02-28T12:00", "2026-03-31T12:00");
        assertNext(last, "2026-04-29T12:00", "2026-05-31T12:00");
        PublicationSeries first = series(SeriesCadence.MONTHLY, null, 1, null, "00:00");
        assertNext(first, "2026-12-01T10:00", "2027-01-01T00:00");
        assertNext(first, "2026-12-30T22:13", "2027-02-01T00:00");
    }

    @Test
    void aYearly() {
        PublicationSeries newYear = series(SeriesCadence.YEARLY, null, 1, 1, "00:00");
        assertNext(newYear, "2026-12-30T22:16", "2028-01-01T00:00");
        assertNext(newYear, "2027-02-07T11:28", "2028-01-01T00:00");
        assertNext(newYear, "2027-01-01T00:00", "2028-01-01T00:00");
        PublicationSeries leapDay = series(SeriesCadence.YEARLY, null, 29, 2, "12:00");
        assertNext(leapDay, "2027-02-28T12:00", "2028-02-29T12:00");
        assertNext(leapDay, "2028-02-29T12:00", "2029-02-28T12:00");
        PublicationSeries december = series(SeriesCadence.YEARLY, null, 31, 12, "23:59");
        assertNext(december, "2026-01-01T00:00", "2026-12-31T23:59");
    }

    /** What is missing or unreadable is not guessed: one period after the cut-off, in the series' zone. */
    @Test
    void anIncompleteSchedule() {
        assertNext(series(SeriesCadence.WEEKLY, null, null, null, "12:00"), "2026-10-21T21:58", "2026-10-28T21:58");
        assertNext(series(SeriesCadence.WEEKLY, CutoffDay.WEDNESDAY, null, null, "noon"),
                "2026-06-10T21:58", "2026-06-17T21:58");
        assertNext(series(SeriesCadence.MONTHLY, null, null, null, "12:00"), "2026-06-10T21:58", "2026-07-10T21:58");
        assertNext(series(SeriesCadence.YEARLY, null, 1, null, "12:00"), "2026-06-10T21:58", "2027-06-10T21:58");
        assertNext(series(SeriesCadence.DAILY, null, null, null, null), "2026-06-10T21:58", "2026-06-11T21:58");
    }

    @Test
    void noFrequencyHasNoPlan() {
        assertNull(CutoffSchedule.nextAfter(series(SeriesCadence.NONE, null, null, null, null), new Date()));
        assertNull(CutoffSchedule.nextAfter(series(null, null, null, null, null), new Date()));
        assertNull(CutoffSchedule.nextAfter(series(SeriesCadence.DAILY, null, null, null, "12:00"), null));
    }
}
