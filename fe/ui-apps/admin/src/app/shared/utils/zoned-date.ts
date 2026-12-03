/**
 * Date utilities that operate in a target IANA timezone (e.g. "America/Halifax",
 * "Europe/Copenhagen") rather than the browser's local timezone. Used to render and
 * interpret message dates in the active session domain's timezone.
 *
 * Pure functions, no DI, no external libraries — everything is built on
 * `Intl.DateTimeFormat.formatToParts` which is widely supported and IANA-correct.
 */

const PARTS_FORMATTER_CACHE = new Map<string, Intl.DateTimeFormat>();

function getPartsFormatter(timeZone: string): Intl.DateTimeFormat {
  let fmt = PARTS_FORMATTER_CACHE.get(timeZone);
  if (!fmt) {
    fmt = new Intl.DateTimeFormat('en-US', {
      timeZone,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hour12: false,
    });
    PARTS_FORMATTER_CACHE.set(timeZone, fmt);
  }
  return fmt;
}

export interface ZonedDateParts {
  readonly year: number;
  /** 0-indexed, matches `Date.getMonth()`. */
  readonly month: number;
  readonly day: number;
  readonly hour: number;
  readonly minute: number;
  readonly second: number;
}

/**
 * Return the wall-clock Y/M/D/h/m/s in `timeZone` for the given UTC instant.
 */
export function getZonedDateParts(instant: Date, timeZone: string): ZonedDateParts {
  const parts = getPartsFormatter(timeZone).formatToParts(instant);
  const map: Record<string, string> = {};
  for (const p of parts) {
    if (p.type !== 'literal') map[p.type] = p.value;
  }
  // Intl can emit '24' for midnight in some locales; normalize to 0.
  const hour = parseInt(map['hour'], 10) % 24;
  return {
    year: parseInt(map['year'], 10),
    month: parseInt(map['month'], 10) - 1,
    day: parseInt(map['day'], 10),
    hour,
    minute: parseInt(map['minute'], 10),
    second: parseInt(map['second'], 10),
  };
}

/**
 * Convert a wall-clock time (Y/M/D/h/m/s) — interpreted as a moment IN `timeZone` —
 * to the corresponding UTC `Date`.
 *
 * A zone changes its offset at most once in two days, so the wall clock can only be read with
 * the offset the zone has a day before it or the one it has a day after it. Each gives a
 * candidate instant, and a candidate holds when the zone has that very offset at that instant.
 * Away from a clock change the two offsets are the same, and so is the answer.
 *
 * Near a clock change the rule is the one Java's `ZonedDateTime.of` applies, so a typed time
 * resolves to the instant the backend and the public site resolve it to: where exactly one
 * candidate holds, it is the answer; otherwise the offset in force before the change is kept.
 *   - A clock in a spring-forward gap does not exist — 02:30 on the day Copenhagen's 02:00
 *     becomes 03:00, 23:30 in a zone whose 23:00 becomes 00:00, as UTC−2 does on the EU rule —
 *     and resolves to the instant the clock reads an hour later (the length of the gap):
 *     03:30 and 00:30. West of UTC too, never an hour earlier.
 *   - A clock in a fall-back hour exists twice and resolves to its first occurrence, the one
 *     before the clocks go back.
 */
export function zonedDateToUtc(
  year: number,
  month: number,
  day: number,
  hour: number,
  minute: number,
  second: number,
  timeZone: string,
): Date {
  const wallClock = Date.UTC(year, month, day, hour, minute, second);
  const offsetBefore = zonedOffsetMs(new Date(wallClock - DAY_MS), timeZone);
  const offsetAfter = zonedOffsetMs(new Date(wallClock + DAY_MS), timeZone);
  const withOffsetBefore = wallClock - offsetBefore;
  if (offsetBefore === offsetAfter) {
    return new Date(withOffsetBefore);
  }
  const withOffsetAfter = wallClock - offsetAfter;
  const beforeHolds = zonedOffsetMs(new Date(withOffsetBefore), timeZone) === offsetBefore;
  const afterHolds = zonedOffsetMs(new Date(withOffsetAfter), timeZone) === offsetAfter;
  return new Date(afterHolds && !beforeHolds ? withOffsetAfter : withOffsetBefore);
}

const DAY_MS = 86_400_000;

/**
 * Start-of-day (00:00:00) in the target zone, as a UTC `Date`, derived from the
 * Y/M/D of `date` as observed in the target zone.
 */
export function startOfDayInZone(date: Date, timeZone: string): Date {
  const parts = getZonedDateParts(date, timeZone);
  return zonedDateToUtc(parts.year, parts.month, parts.day, 0, 0, 0, timeZone);
}

/**
 * End-of-day in the target zone, as a UTC `Date`, derived from the Y/M/D of `date`
 * as observed in the target zone.
 *
 * The instant is the last millisecond of the day (23:59:59.**999** on an ordinary day,
 * the next day's start minus 1 ms on every day), not the last whole second. An inclusive upper bound that stopped at `.000` would exclude the
 * final second of the day, so anything stamped in it would fall outside a range the
 * user asked to include.
 */
export function endOfDayInZone(date: Date, timeZone: string): Date {
  const parts = getZonedDateParts(date, timeZone);
  return lastMillisecondOfZonedDay(parts.year, parts.month, parts.day, timeZone);
}

/**
 * Reinterpret the calendar day a date picker handed us as a day in `timeZone`.
 *
 * A picker Date carries the picked day as a BROWSER-local Y/M/D (that is what the
 * user saw on the calendar grid); its time part is meaningless. This takes that
 * Y/M/D and returns the instant at which the same calendar day starts (`'start'`,
 * 00:00:00.000) or ends (`'end'`, 23:59:59.999) in `timeZone`.
 *
 * Note the difference from {@link startOfDayInZone} / {@link endOfDayInZone}, which
 * decompose the *instant* by the zone's calendar and so re-bucket it — off by one
 * day whenever the zone lies west of the browser's.
 */
export function pickedDayToZone(picked: Date, timeZone: string, edge: 'start' | 'end'): Date {
  const year = picked.getFullYear();
  const month = picked.getMonth();
  const day = picked.getDate();
  return edge === 'start'
    ? zonedDateToUtc(year, month, day, 0, 0, 0, timeZone)
    : lastMillisecondOfZonedDay(year, month, day, timeZone);
}

/**
 * The zone's calendar day for `instant`, as a browser-local `Date` at local midnight.
 *
 * For feeding a calendar grid, which reads `getFullYear`/`getMonth`/`getDate` and so
 * always draws browser-local days: fabricating a browser-local Date with the zone's
 * Y/M/D makes the grid highlight the day the zone is actually on.
 */
export function dayInZoneToLocalDate(instant: Date, timeZone: string): Date {
  const { year, month, day } = getZonedDateParts(instant, timeZone);
  return new Date(year, month, day);
}

/**
 * Shift `instant` by whole days, keeping the same wall clock in `timeZone`.
 *
 * Adding 24h worth of milliseconds is not the same thing: across a DST transition
 * that lands an hour off the wall clock the user reasoned about. This moves the
 * zone's day number and re-resolves the offset, so "same time tomorrow" stays the
 * same time.
 */
export function shiftDaysInZone(instant: Date, days: number, timeZone: string): Date {
  const parts = getZonedDateParts(instant, timeZone);
  return zonedDateToUtc(
    parts.year,
    parts.month,
    parts.day + days,
    parts.hour,
    parts.minute,
    parts.second,
    timeZone,
  );
}

/**
 * The number of calendar days from the day `from` falls on to the day `to` falls on, both days
 * read in `timeZone`: 0 for the same day, 1 when `to` is on the next day, -1 on the day before.
 *
 * Calendar days, not elapsed time: 23:59 to 00:01 the next morning is one day, and a day that a
 * clock change made 23 or 25 hours long is one day too. Each value is an instant in any form it
 * travels in: epoch milliseconds, an ISO string or a `Date`. An absent value, or one that is not
 * a date, yields `undefined` rather than a count.
 */
export function calendarDaysBetweenInZone(
  from: Date | string | number | null | undefined,
  to: Date | string | number | null | undefined,
  timeZone: string,
): number | undefined {
  const fromDay = dayNumberInZone(from, timeZone);
  const toDay = dayNumberInZone(to, timeZone);
  return fromDay === undefined || toDay === undefined ? undefined : toDay - fromDay;
}

/** The calendar day `value` falls on in `timeZone`, as a count of whole days since 1970-01-01. */
function dayNumberInZone(
  value: Date | string | number | null | undefined,
  timeZone: string,
): number | undefined {
  if (value === null || value === undefined) {
    return undefined;
  }
  const instant = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(instant.getTime())) {
    return undefined;
  }
  const { year, month, day } = getZonedDateParts(instant, timeZone);
  return Date.UTC(year, month, day) / DAY_MS;
}

/**
 * A wall clock (`hour`/`minute`/`second`) on the calendar day a picker handed us,
 * resolved as an instant in `timeZone`.
 *
 * The Y/M/D is read browser-locally — it is the day drawn on the picker's grid — and
 * only the time of day is reinterpreted as belonging to `timeZone`.
 */
export function wallClockToInstant(
  picked: Date,
  hour: number,
  minute: number,
  second: number,
  timeZone: string,
): Date {
  return zonedDateToUtc(
    picked.getFullYear(),
    picked.getMonth(),
    picked.getDate(),
    hour,
    minute,
    second,
    timeZone,
  );
}

/**
 * The wall clock `instant` reads at in `timeZone`, as a browser-local `Date` a zone-less
 * `HH:mm` control can display — the inverse of {@link wallClockToInstant}.
 *
 * A time-of-day control carries a bare clock on a `Date` and converts nothing, so an owner
 * of a real instant hands it the clock rather than the instant. Only hours and minutes are
 * meaningful in the result; the date part is the fixed carrier day 2000-01-01, because a
 * real calendar day plus this clock could land in the *browser's* own spring-forward gap,
 * which rolls the `Date` an hour forward and would show a time nobody entered.
 */
export function zonedWallClockAsLocalDate(instant: Date, timeZone: string): Date {
  const { hour, minute } = getZonedDateParts(instant, timeZone);
  return new Date(WALL_CLOCK_CARRIER_YEAR, 0, 1, hour, minute, 0, 0);
}

/** The carrier day every bare-clock `Date` in the app sits on: 1 January 2000. */
const WALL_CLOCK_CARRIER_YEAR = 2000;

/** A time of day with no date and so no zone — hours and minutes, nothing else. */
export interface WallClockTime {
  readonly hour: number;
  readonly minute: number;
}

/**
 * The bare clock a carrier `Date` holds — the reader half of the contract
 * {@link zonedWallClockAsLocalDate} writes.
 *
 * A time-of-day control has no zone and takes none: its value is a browser-local `Date`
 * whose date part is meaningless. Reading its hours and minutes locally is the point, not
 * an oversight; going through this says so.
 */
export function wallClockOf(carrier: Date): WallClockTime {
  return { hour: carrier.getHours(), minute: carrier.getMinutes() };
}

/** Matches a 24-hour `HH:mm`, rejecting anything that is not a whole valid time of day. */
const WALL_CLOCK_TIME = /^([01]?\d|2[0-3]):([0-5]\d)$/;

/**
 * A stored `HH:mm` (24-hour) setting — a cut-off time, a scheduled send time — as the
 * carrier `Date` a time-of-day control binds to.
 *
 * Such a setting is deliberately zone-less: a clock with no date is not an instant, so
 * there is nothing for a zone to resolve, and the value goes to the backend as the same
 * `HH:mm` string it came from. A value the pattern does not recognise yields `null` rather
 * than a guess — a half-typed time is not a time, and inventing one would silently move
 * whatever the setting governs.
 */
export function parseWallClockTime(value: string | null | undefined): Date | null {
  const match = value ? WALL_CLOCK_TIME.exec(value.trim()) : null;
  if (!match) {
    return null;
  }
  return new Date(WALL_CLOCK_CARRIER_YEAR, 0, 1, Number(match[1]), Number(match[2]));
}

/**
 * The inverse of {@link parseWallClockTime}: the clock a carrier `Date` holds, as a
 * zero-padded 24-hour `HH:mm`. An absent or invalid value yields `undefined`, which a
 * caller sending a string field coerces to its own empty form.
 */
export function formatWallClockTime(value: Date | null | undefined): string | undefined {
  if (!value || Number.isNaN(value.getTime())) {
    return undefined;
  }
  const { hour, minute } = wallClockOf(value);
  return `${pad2(hour)}:${pad2(minute)}`;
}

function pad2(n: number): string {
  return String(n).padStart(2, '0');
}

/**
 * The picked day normalised to browser-local 12:00, the deliberate midpoint of a day.
 *
 * For a date that travels to a consumer which resolves the calendar day itself, from
 * a zone that may not be the browser's: noon yields the right day for any offset up
 * to ±12 hours, which covers every zone in use. Midnight would not — an hour of
 * eastward offset already tips it into the previous day.
 *
 * This is a browser-local anchor on purpose. Re-anchoring it to a target zone while
 * the picker still draws browser-local days would make what is displayed and what is
 * meant disagree, which is the subtler bug.
 */
export function noonOfLocalDay(d: Date): Date {
  return new Date(d.getFullYear(), d.getMonth(), d.getDate(), 12, 0, 0, 0);
}

/**
 * The last millisecond of the given calendar day in `timeZone`: the next day's 00:00 in the
 * zone, minus 1 ms.
 *
 * Not the day's own 23:59:59.999. A zone that changes its clock late in the evening
 * (at 23:00 local, as a zone two hours west of UTC on the EU rule does) has no 23:59:59 on
 * its spring day and two of them on its
 * autumn day, and {@link zonedDateToUtc} resolves the second one to its first occurrence,
 * which leaves the repeated hour out of the day. `day + 1` past a month's end is normalised
 * by the `Date.UTC` inside {@link zonedDateToUtc}.
 */
function lastMillisecondOfZonedDay(
  year: number,
  month: number,
  day: number,
  timeZone: string,
): Date {
  return new Date(zonedDateToUtc(year, month, day + 1, 0, 0, 0, timeZone).getTime() - 1);
}

/**
 * The offset in milliseconds: how many ms the target zone's wall-clock is AHEAD of
 * UTC at the given instant. Europe/Copenhagen in winter is +3_600_000 (one hour).
 * America/Halifax in winter is -14_400_000 (negative four hours).
 */
function zonedOffsetMs(instant: Date, timeZone: string): number {
  const parts = getZonedDateParts(instant, timeZone);
  const wallClockAsUtc = Date.UTC(
    parts.year,
    parts.month,
    parts.day,
    parts.hour,
    parts.minute,
    parts.second,
  );
  return wallClockAsUtc - instant.getTime();
}
