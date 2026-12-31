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

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.area.Area;
import org.niord.core.domain.Domain;
import org.niord.core.message.MessageTag;
import org.niord.core.message.vo.MessageTagVo.MessageTagType;
import org.niord.core.schedule.FiringPeriod;
import org.niord.model.message.Status;
import org.niord.test.DeliveryFixtures;
import org.niord.test.DeliveryFixtures.FiringDomains;
import org.niord.test.ITTest;
import org.niord.test.KeycloakTestTokens;
import org.niord.test.Tx;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.niord.test.DeliveryFixtures.futureDay;

/**
 * Integration tests for {@link FiringScheduleRestService}: the HTTP contract of the
 * {@code /rest/firing-schedules} endpoints, with the emphasis on authorization.
 *
 * <p>The resource class is annotated {@code @PermitAll}, but individual methods narrow access:
 * the list of the schedules ({@code /all}) requires the {@code user} role; the firing periods are
 * read, saved and run by an editor in the domain that owns the firing schedule; the firing-schedule {@code POST}/{@code PUT}/{@code DELETE} methods require the
 * {@code sysadmin} role, and {@code generate-firing-area-messages} requires {@code admin}. Role-based cases use a real Keycloak
 * token (see {@link KeycloakTestTokens}); the negative-security cases need no token and expect 401.
 *
 * <p>The id-mismatch guard in {@code updateFiringSchedule} runs in the JAX-RS layer (it throws
 * {@code NiordWebException(400)} before any service call), so it is exercised with a valid
 * token but a body whose {@code id} differs from the path id.
 *
 * <p>HTTP requests run in the server's own transaction, which {@code @Transactional} cannot roll
 * back, so the create/delete round trip tracks the generated id and deletes it in {@link #cleanup()}. The firing
 * period tests use the first firing area of {@code niord-fa}, with an inactive schedule of the test's own for that
 * domain, on days in May 2032; the schedule and the periods are deleted there too. The tests of who owns a schedule
 * use committed schedules, domains and areas of their own ({@link DeliveryFixtures}).
 *
 * <p>Fixture data (see db/niord-base-data.sql, the sample's rows): domain {@code niord-fa} (id 4) and message
 * series {@code dma-fa} (id 4) exist; the fixture holds no {@code FiringSchedule} row.
 *
 * <p>This is a framework-coupled test — see docs/framework-coupled-tests.md.
 */
class FiringScheduleRestServiceITTest extends ITTest {

    /** Stable seed values used by the create round trip. */
    private static final String SEED_FA_DOMAIN_ID = "niord-fa";
    private static final String SEED_FA_SERIES_ID = "dma-fa";

    /** The zone of {@code niord-fa}, in which the firing period tests' days are */
    private static final ZoneId FA_ZONE = ZoneId.of("Europe/Copenhagen");

    /** The firing period tests' days are from this one on; their periods are deleted after each test */
    private static final LocalDate FIRST_TEST_DAY = LocalDate.of(2032, 5, 1);

    /** A domain of the seed without a firing schedule, in which {@code testdomaineditor} is an editor */
    private static final String NO_SCHEDULE_DOMAIN_ID = "niord-nw";
    private static final String NO_SCHEDULE = "The domain has no firing schedule";

    private final List<Integer> createdScheduleIds = new ArrayList<>();

    private Integer periodArea;

    @PersistenceContext
    EntityManager em;

    @Autowired
    ApplicationContext context;

    private DeliveryFixtures fixtures;

    @BeforeEach
    void newFixtures() {
        fixtures = new DeliveryFixtures(context, em);
    }

    @AfterEach
    void cleanup() {
        fixtures.removeAll();
        for (Integer id : createdScheduleIds) {
            try {
                given().auth().oauth2(accessToken()).delete("/rest/firing-schedules/firing-schedule/" + id);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        createdScheduleIds.clear();
        if (periodArea != null) {
            Integer areaId = periodArea;
            Tx.requiringNew().run(() -> em.createQuery(
                            "delete from FiringPeriod fp where fp.area.id = :area and fp.fromDate >= :from")
                    .setParameter("area", areaId)
                    .setParameter("from", at(FIRST_TEST_DAY, 0))
                    .executeUpdate());
            periodArea = null;
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // Reads
    // ------------------------------------------------------------------------------------------- //

    @Test
    void getAllFiringSchedulesReturnsJsonArray() {
        // With no seeded schedules the array is empty (size >= 0).
        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw")
                .when().get("/rest/firing-schedules/all")
                .then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(0));
    }

    @Test
    void theFiringPeriodsAreReadByAnEditorOfTheDomainThatOwnsTheSchedule() {
        createFaSchedule();
        String search = "/rest/firing-schedules/search-firing-area-periods?inactive=true";

        given().header("NiordDomain", SEED_FA_DOMAIN_ID).when().get(search).then().statusCode(401);
        given().auth().oauth2(accessToken("user")).header("NiordDomain", NO_SCHEDULE_DOMAIN_ID)
                .when().get(search).then().statusCode(403);
        given().auth().oauth2(accessToken("user")).header("NiordDomain", SEED_FA_DOMAIN_ID)
                .when().get(search).then().statusCode(403);
        given().auth().oauth2(accessToken("domainEditor")).header("NiordDomain", NO_SCHEDULE_DOMAIN_ID)
                .when().get(search).then().statusCode(403).body("detail", containsString(NO_SCHEDULE));
        given().auth().oauth2(accessToken("editor"))
                .when().get(search).then().statusCode(403);
        inFiringAreas().when().get(search).then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("size()", greaterThanOrEqualTo(1));
    }

    // ------------------------------------------------------------------------------------------- //
    // Negative security — protected writes without a token return 401
    // ------------------------------------------------------------------------------------------- //

    @Test
    void createFiringScheduleWithoutTokenIsUnauthorized() {
        // @RolesAllowed(SYSADMIN): no token -> 401 before the body is processed.
        given().contentType(ContentType.JSON)
                .body(Map.of(
                        "domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetSeriesId", SEED_FA_SERIES_ID,
                        "scheduleDays", 7,
                        "active", true))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(401);
    }

    @Test
    void updateFiringScheduleWithoutTokenIsUnauthorized() {
        // @RolesAllowed(SYSADMIN): 401 takes precedence over the id-mismatch guard.
        given().contentType(ContentType.JSON)
                .body(Map.of(
                        "id", 1,
                        "domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetSeriesId", SEED_FA_SERIES_ID,
                        "scheduleDays", 7,
                        "active", true))
                .when().put("/rest/firing-schedules/firing-schedule/1")
                .then().statusCode(401);
    }

    @Test
    void deleteFiringScheduleWithoutTokenIsUnauthorized() {
        // @RolesAllowed(SYSADMIN): no token -> 401 (the service is never reached).
        given().when().delete("/rest/firing-schedules/firing-schedule/1")
                .then().statusCode(401);
    }

    @Test
    void updateFiringExercisesWithoutTokenIsUnauthorized() {
        // @RolesAllowed(EDITOR): no token -> 401.
        given().when().put("/rest/firing-schedules/update-firing-exercises")
                .then().statusCode(401);
    }

    @Test
    void generateFiringAreaMessagesWithoutTokenIsUnauthorized() {
        // @RolesAllowed(ADMIN): no token -> 401 before the current-domain / series validation runs.
        given().contentType(ContentType.JSON)
                .body(Map.of("seriesId", SEED_FA_SERIES_ID))
                .when().post("/rest/firing-schedules/generate-firing-area-messages")
                .then().statusCode(401);
    }

    @Test
    void updateFiringAreaPeriodsWithoutTokenIsUnauthorized() {
        // @RolesAllowed(EDITOR): no token -> 401 before the date/area null-checks run.
        given().contentType(ContentType.JSON)
                .queryParam("date", System.currentTimeMillis())
                .body(Map.of("area", Map.of("id", 1)))
                .when().put("/rest/firing-schedules/firing-area-periods")
                .then().statusCode(401);
    }

    // ------------------------------------------------------------------------------------------- //
    // Authenticated — id-mismatch guard in the JAX-RS layer
    // ------------------------------------------------------------------------------------------- //

    @Test
    void updateFiringScheduleWithMismatchedIdReturns400() {
        // The path id (1) differs from the body id (2). updateFiringSchedule throws
        // NiordWebException(400) before delegating to the service, so even a valid sysadmin
        // token yields 400 rather than touching persistence.
        given().auth().oauth2(accessToken())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "id", 2,
                        "domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetSeriesId", SEED_FA_SERIES_ID,
                        "scheduleDays", 7,
                        "active", true))
                .when().put("/rest/firing-schedules/firing-schedule/1")
                .then().statusCode(400);
    }

    // ------------------------------------------------------------------------------------------- //
    // Positive role-based — sysadmin create/delete round trip
    // ------------------------------------------------------------------------------------------- //

    @Test
    void createAndDeleteFiringScheduleAsSysadminRoundTrips() {
        // Create a firing schedule for the (un-scheduled) seeded firing-area domain. The service
        // resolves the domain/target-domain/target-series from the persisted seed rows and assigns
        // the @OneToOne back-reference (domain.firingSchedule), so a generated id is returned.
        int id = given().auth().oauth2(accessToken())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetSeriesId", SEED_FA_SERIES_ID,
                        "scheduleDays", 7,
                        "active", true))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(200)
                .body("id", notNullValue())
                .body("domain.domainId", is(SEED_FA_DOMAIN_ID))
                .body("targetDomain.domainId", is(SEED_FA_DOMAIN_ID))
                .body("targetSeriesId", is(SEED_FA_SERIES_ID))
                .body("scheduleDays", is(7))
                .body("active", is(true))
                .extract().path("id");
        createdScheduleIds.add(id);

        // The new schedule is now visible through the list read.
        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw")
                .when().get("/rest/firing-schedules/all")
                .then().statusCode(200)
                .body("findAll { it.id == " + id + " }.size()", is(1));

        // Delete it as sysadmin; the void DELETE returns 204 No Content.
        given().auth().oauth2(accessToken())
                .when().delete("/rest/firing-schedules/firing-schedule/" + id)
                .then().statusCode(204);

        // It is gone from the list read.
        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw")
                .when().get("/rest/firing-schedules/all")
                .then().statusCode(200)
                .body("findAll { it.id == " + id + " }.size()", is(0));

        // Already deleted — drop it so @AfterEach does not issue a second delete.
        createdScheduleIds.remove((Integer) id);
    }

    // ------------------------------------------------------------------------------------------- //
    // Firing area periods: FIRING2 (a period must end after it starts; "until midnight" is the next
    // day's 00:00; the periods stored backwards before the fix are listed on their start day)
    // ------------------------------------------------------------------------------------------- //

    private static Date at(LocalDate day, int hour) {
        return Date.from(day.atTime(hour, 0).atZone(FA_ZONE).toInstant());
    }

    private static long millisAt(LocalDate day, int hour) {
        return at(day, hour).getTime();
    }

    private static long millis(Object date) {
        return date instanceof Number n ? n.longValue() : Instant.parse((String) date).toEpochMilli();
    }

    private static RequestSpecification inFiringAreas() {
        return given().auth().oauth2(accessToken("editor")).header("NiordDomain", SEED_FA_DOMAIN_ID)
                .contentType(ContentType.JSON);
    }

    /** Creates an inactive schedule for niord-fa, which its editors need to read and save its periods */
    private int createFaSchedule() {
        int id = given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(scheduleBody(null, 30))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(200).extract().path("id");
        createdScheduleIds.add(id);
        return id;
    }

    /**
     * The first firing area of niord-fa, which gets a schedule of its own for the test. The schedule, and the area's
     * periods on the test days, are deleted after the test
     */
    @SuppressWarnings("unchecked")
    private Integer firingArea() {
        createFaSchedule();
        List<Map<String, Object>> areas = inFiringAreas()
                .when().get("/rest/firing-schedules/search-firing-area-periods?inactive=true&date="
                        + millisAt(FIRST_TEST_DAY, 12))
                .then().statusCode(200).extract().jsonPath().getList("");
        assertFalse(areas.isEmpty(), "the firing-area domain has firing areas");
        periodArea = ((Number) ((Map<String, Object>) areas.getFirst().get("area")).get("id")).intValue();
        return periodArea;
    }

    /** The area's periods listed on the day, sorted by their start */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> periods(Integer areaId, LocalDate day) {
        List<Map<String, Object>> areas = inFiringAreas().when()
                .get("/rest/firing-schedules/search-firing-area-periods?inactive=true&area=" + areaId
                        + "&date=" + millisAt(day, 12))
                .then().statusCode(200).extract().jsonPath().getList("");
        return areas.stream()
                .filter(a -> ((Number) ((Map<String, Object>) a.get("area")).get("id")).intValue() == areaId)
                .findFirst()
                .map(a -> (List<Map<String, Object>>) a.get("firingPeriods")).orElseThrow().stream()
                .map(p -> (Map<String, Object>) new LinkedHashMap<>(p))
                .sorted(Comparator.comparingLong(p -> millis(p.get("fromDate"))))
                .toList();
    }

    /** Each period as its id, from and to */
    private static List<List<Long>> rows(List<Map<String, Object>> periods) {
        return periods.stream()
                .map(p -> List.of(((Number) p.get("id")).longValue(), millis(p.get("fromDate")), millis(p.get("toDate"))))
                .toList();
    }

    private static Map<String, Object> period(Integer id, long from, long to) {
        Map<String, Object> period = new LinkedHashMap<>();
        if (id != null) {
            period.put("id", id);
        }
        period.put("fromDate", from);
        period.put("toDate", to);
        return period;
    }

    private static io.restassured.response.ValidatableResponse putPeriods(Integer areaId, LocalDate day,
                                                                          List<Map<String, Object>> periods) {
        return inFiringAreas().body(Map.of("area", Map.of("id", areaId), "firingPeriods", periods))
                .when().put("/rest/firing-schedules/firing-area-periods?date=" + millisAt(day, 12))
                .then();
    }

    @Test
    void aDayWithABackwardPeriodAnswers400AndChangesNothing() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(9);
        putPeriods(areaId, day, List.of(period(null, millisAt(day, 6), millisAt(day, 8)))).statusCode(200);
        List<List<Long>> before = rows(periods(areaId, day));
        assertEquals(1, before.size());

        // The kept period, a good new one, and "09:00 - 00:00" of the same day
        List<Map<String, Object>> save = new ArrayList<>(periods(areaId, day));
        save.add(period(null, millisAt(day, 13), millisAt(day, 15)));
        save.add(period(null, millisAt(day, 9), millisAt(day, 0)));
        putPeriods(areaId, day, save).statusCode(400).body("detail", containsString("must end after it starts"));

        assertEquals(before, rows(periods(areaId, day)), "the day is as it was: the good new period is not stored either");
    }

    @Test
    void aPeriodEndingAtTheNextMidnightIsListedOnItsStartDayOnly() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(11);
        putPeriods(areaId, day, List.of(period(null, millisAt(day, 9), millisAt(day.plusDays(1), 0))))
                .statusCode(200);

        List<Map<String, Object>> listed = periods(areaId, day);
        assertEquals(1, listed.size(), "listed on its start day");
        assertEquals(millisAt(day.plusDays(1), 0), millis(listed.getFirst().get("toDate")));
        assertEquals(List.of(), periods(areaId, day.plusDays(1)), "not listed on the next day");

        // A save of the next day therefore leaves it alone
        putPeriods(areaId, day.plusDays(1), List.of()).statusCode(200);
        assertEquals(rows(listed), rows(periods(areaId, day)), "a save of the next day keeps it");
    }

    @Test
    void aStoredBackwardPeriodIsListedOnItsDayAndSavedWhenCorrected() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(13);
        // "09:00 - 00:00" of one day, as the editor stored "until midnight" before FIRING2 was fixed
        Integer storedId = Tx.requiringNew().call(() -> {
            FiringPeriod fp = new FiringPeriod();
            fp.setArea(em.find(Area.class, areaId));
            fp.setFromDate(at(day, 9));
            fp.setToDate(at(day, 0));
            em.persist(fp);
            em.flush();
            return fp.getId();
        });

        List<Map<String, Object>> listed = periods(areaId, day);
        assertEquals(List.of(List.of((long) storedId, millisAt(day, 9), millisAt(day, 0))), rows(listed),
                "listed on its start day, for the editor to show and correct");
        assertEquals(List.of(), periods(areaId, day.minusDays(1)), "not on the day before");
        assertEquals(List.of(), periods(areaId, day.plusDays(1)), "not on the day after");

        // Saved back unchanged, it is refused: the day is not saved until it is corrected
        putPeriods(areaId, day, listed).statusCode(400);
        assertEquals(rows(listed), rows(periods(areaId, day)), "the row is as it was");

        // Corrected, with its id kept and its end at the next day's 00:00, it is saved
        putPeriods(areaId, day, List.of(period(storedId, millisAt(day, 9), millisAt(day.plusDays(1), 0))))
                .statusCode(200);
        assertEquals(List.of(List.of((long) storedId, millisAt(day, 9), millisAt(day.plusDays(1), 0))),
                rows(periods(areaId, day)), "the same row, ending at the next midnight");
        assertEquals(List.of(), periods(areaId, day.plusDays(1)), "and not listed on the next day");
    }

    // ------------------------------------------------------------------------------------------- //
    // WEB17: incomplete bodies answer 400, a second schedule for a domain 409
    // ------------------------------------------------------------------------------------------- //

    @Test
    void firingAreaPeriodsWithoutADateOrAnAreaAnswer400() {
        createFaSchedule();
        inFiringAreas().body(Map.of("area", Map.of("id", 1), "firingPeriods", List.of()))
                .when().put("/rest/firing-schedules/firing-area-periods")
                .then().statusCode(400).body("detail", containsString("The date must be specified"));
        inFiringAreas().body(Map.of())
                .when().put("/rest/firing-schedules/firing-area-periods?date=" + millisAt(FIRST_TEST_DAY, 12))
                .then().statusCode(400).body("detail", containsString("The firing area must be specified"));
    }

    @Test
    void firingAreaPeriodsWithoutTheListAnswer400AndKeepTheDay() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(17);
        putPeriods(areaId, day, List.of(period(null, millisAt(day, 6), millisAt(day, 8)))).statusCode(200);
        List<List<Long>> before = rows(periods(areaId, day));
        assertEquals(1, before.size());

        // The field left out, and given as null: refused, as an update replaces the day's periods
        inFiringAreas().body(Map.of("area", Map.of("id", areaId)))
                .when().put("/rest/firing-schedules/firing-area-periods?date=" + millisAt(day, 12))
                .then().statusCode(400).body("detail", containsString("The firing periods must be specified"));
        Map<String, Object> explicitNull = new HashMap<>();
        explicitNull.put("area", Map.of("id", areaId));
        explicitNull.put("firingPeriods", null);
        inFiringAreas().body(explicitNull)
                .when().put("/rest/firing-schedules/firing-area-periods?date=" + millisAt(day, 12))
                .then().statusCode(400).body("detail", containsString("The firing periods must be specified"));
        assertEquals(before, rows(periods(areaId, day)), "the day's period is kept");

        // An empty list is "no periods this day": the day is emptied, and the answer carries an empty list
        putPeriods(areaId, day, List.of()).statusCode(200).body("firingPeriods.size()", is(0));
        assertEquals(List.of(), periods(areaId, day));
    }

    // ------------------------------------------------------------------------------------------- //
    // FIRING8: a day's save that names the periods it loaded deletes only those of them it left out, so a
    // period another tab added meanwhile is kept; a body without the list replaces the day, as before
    // ------------------------------------------------------------------------------------------- //

    private static io.restassured.response.ValidatableResponse putPeriods(Integer areaId, LocalDate day,
                                                                          List<Map<String, Object>> periods,
                                                                          List<Integer> loadedPeriodIds) {
        Map<String, Object> body = new HashMap<>();
        body.put("area", Map.of("id", areaId));
        body.put("firingPeriods", periods);
        body.put("loadedPeriodIds", loadedPeriodIds);
        return inFiringAreas().body(body)
                .when().put("/rest/firing-schedules/firing-area-periods?date=" + millisAt(day, 12))
                .then();
    }

    private static List<Integer> ids(List<Map<String, Object>> periods) {
        return periods.stream().map(p -> ((Number) p.get("id")).intValue()).toList();
    }

    @Test
    void aSaveFromAnOlderTabKeepsThePeriodAnotherTabAdded() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(19);
        putPeriods(areaId, day, List.of(period(null, millisAt(day, 6), millisAt(day, 8)))).statusCode(200);
        Integer first = ids(periods(areaId, day)).getFirst();

        // Tabs A and B both load the day: its one period
        List<Integer> loadedByA = ids(periods(areaId, day));
        List<Integer> loadedByB = ids(periods(areaId, day));

        // Tab A adds a period and saves
        putPeriods(areaId, day, List.of(
                        period(first, millisAt(day, 6), millisAt(day, 8)),
                        period(null, millisAt(day, 10), millisAt(day, 12))),
                loadedByA).statusCode(200);
        List<List<Long>> afterA = rows(periods(areaId, day));
        assertEquals(2, afterA.size(), "tab A's period is stored");
        long addedByA = afterA.get(1).getFirst();

        // Tab B, which never saw A's period, moves the first period's start and saves
        putPeriods(areaId, day, List.of(period(first, millisAt(day, 5), millisAt(day, 8))), loadedByB)
                .statusCode(200).body("firingPeriods.size()", is(2));

        assertEquals(List.of(
                        List.of((long) first, millisAt(day, 5), millisAt(day, 8)),
                        List.of(addedByA, millisAt(day, 10), millisAt(day, 12))),
                rows(periods(areaId, day)), "B's change is saved and A's period is kept");
    }

    @Test
    void aLoadedPeriodLeftOutOfTheSaveIsDeleted() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(21);
        putPeriods(areaId, day, List.of(
                period(null, millisAt(day, 6), millisAt(day, 8)),
                period(null, millisAt(day, 10), millisAt(day, 12)))).statusCode(200);
        List<Map<String, Object>> loaded = periods(areaId, day);
        assertEquals(2, loaded.size());
        Integer kept = ids(loaded).get(0);

        // The second loaded period is removed in the editor; the first is saved unchanged
        putPeriods(areaId, day, List.of(period(kept, millisAt(day, 6), millisAt(day, 8))), ids(loaded))
                .statusCode(200).body("firingPeriods.size()", is(1));
        assertEquals(List.of(List.of((long) kept, millisAt(day, 6), millisAt(day, 8))), rows(periods(areaId, day)),
                "the removed period is deleted");

        // Every loaded period removed: the day is emptied
        putPeriods(areaId, day, List.of(), List.of(kept)).statusCode(200).body("firingPeriods.size()", is(0));
        assertEquals(List.of(), periods(areaId, day));
    }

    // ------------------------------------------------------------------------------------------- //
    // A period stored with its end before its start is read as ending the next day, so
    // the next day lists its early hours, and that day's save may send it back as it is stored
    // ------------------------------------------------------------------------------------------- //

    @Test
    void aStoredBackwardPeriodIsListedOnTheNextDayAndThatDaysSaveKeepsIt() {
        Integer areaId = firingArea();
        LocalDate day = FIRST_TEST_DAY.plusDays(23);
        LocalDate nextDay = day.plusDays(1);
        // "22:00 - 02:00" of one day, as the editor stored an overnight period before FIRING2 was fixed
        Integer storedId = Tx.requiringNew().call(() -> {
            FiringPeriod fp = new FiringPeriod();
            fp.setArea(em.find(Area.class, areaId));
            fp.setFromDate(at(day, 22));
            fp.setToDate(at(day, 2));
            em.persist(fp);
            em.flush();
            return fp.getId();
        });
        List<List<Long>> storedRow = List.of(List.of((long) storedId, millisAt(day, 22), millisAt(day, 2)));

        assertEquals(storedRow, rows(periods(areaId, day)), "listed on its start day");
        List<Map<String, Object>> listed = periods(areaId, nextDay);
        assertEquals(storedRow, rows(listed), "listed on the next day, for its early hours");
        assertEquals(List.of(), periods(areaId, nextDay.plusDays(1)), "not on the day after that");

        // The next day's save sends it back as stored, beside a new period: 200, and it is kept
        List<Map<String, Object>> save = new ArrayList<>(listed);
        save.add(period(null, millisAt(nextDay, 10), millisAt(nextDay, 12)));
        putPeriods(areaId, nextDay, save, ids(listed)).statusCode(200).body("firingPeriods.size()", is(2));
        assertEquals(storedRow, rows(periods(areaId, day)), "the backward period is kept as stored");
        assertEquals(2, periods(areaId, nextDay).size(), "the next day's new period is stored");

        // Changed on the next day, it is refused
        putPeriods(areaId, nextDay, List.of(period(storedId, millisAt(day, 22), millisAt(day, 3))), ids(listed))
                .statusCode(400).body("detail", containsString("must end after it starts"));
        assertEquals(storedRow, rows(periods(areaId, day)), "the row is as it was");
    }

    // ------------------------------------------------------------------------------------------- //
    // Only the domain that owns a firing schedule changes its periods and starts its run
    // ------------------------------------------------------------------------------------------- //

    /** An editor's request in the domain */
    private static RequestSpecification editorIn(String domainId) {
        return given().auth().oauth2(accessToken("editor")).header("NiordDomain", domainId)
                .contentType(ContentType.JSON);
    }

    /** The committed periods of the area, each as its id, from and to */
    private List<List<Long>> storedPeriods(Area area) {
        return Tx.requiringNew().call(() -> em.createNamedQuery("FiringPeriod.findByArea", FiringPeriod.class)
                .setParameter("area", em.find(Area.class, area.getId())).getResultList().stream()
                .map(p -> List.of(p.getId().longValue(), p.getFromDate().getTime(), p.getToDate().getTime()))
                .toList());
    }

    private static io.restassured.response.ValidatableResponse savePeriods(RequestSpecification as, Area area,
                                                                           LocalDate day,
                                                                           List<Map<String, Object>> periods) {
        return as.body(Map.of("area", Map.of("id", area.getId()), "firingPeriods", periods))
                .when().put("/rest/firing-schedules/firing-area-periods?date=" + millisAt(day, 12)).then();
    }

    @Test
    void aSaveFromADomainWithoutAScheduleIsRefusedAndTheOwningDomainsIsStored() {
        FiringDomains d = fixtures.firingDomains();
        Area area = fixtures.firingArea("IT owner area " + DeliveryFixtures.uniq());
        fixtures.firingSchedule(d, 30, false);
        LocalDate day = FIRST_TEST_DAY.plusDays(2);
        Integer id = fixtures.firingPeriod(area, at(day, 6), at(day, 8));
        List<List<Long>> before = storedPeriods(area);

        // The stored period changed, a new one beside it, and the day emptied
        for (List<Map<String, Object>> periods : List.of(
                List.of(period(id, millisAt(day, 9), millisAt(day, 10))),
                List.of(period(id, millisAt(day, 6), millisAt(day, 8)),
                        period(null, millisAt(day, 9), millisAt(day, 10))),
                List.<Map<String, Object>>of())) {
            savePeriods(given().auth().oauth2(accessToken("domainEditor")).header("NiordDomain", NO_SCHEDULE_DOMAIN_ID)
                    .contentType(ContentType.JSON), area, day, periods)
                    .statusCode(403).body("detail", containsString(NO_SCHEDULE));
            assertEquals(before, storedPeriods(area), "the stored periods are as before");
        }

        savePeriods(editorIn(d.sourceDomain()), area, day,
                List.of(period(id, millisAt(day, 9), millisAt(day, 10)))).statusCode(200);
        assertEquals(List.of(List.of((long) id, millisAt(day, 9), millisAt(day, 10))), storedPeriods(area),
                "an editor of the domain that owns the schedule saves as before");
    }

    @Test
    void aFiringAreaOutsideTheAreasOfTheOwningDomainIsNeitherReadNorSaved() {
        FiringDomains d = fixtures.firingDomains();
        Area inside = fixtures.firingArea("IT inside " + DeliveryFixtures.uniq());
        Area outside = fixtures.firingArea("IT outside " + DeliveryFixtures.uniq());
        fixtures.limitDomainToAreas(d.sourceDomain(), inside);
        fixtures.firingSchedule(d, 30, false);
        LocalDate day = FIRST_TEST_DAY.plusDays(2);
        Integer id = fixtures.firingPeriod(outside, at(day, 6), at(day, 8));
        List<List<Long>> before = storedPeriods(outside);

        String search = "/rest/firing-schedules/search-firing-area-periods?inactive=true&date=" + millisAt(day, 12);
        editorIn(d.sourceDomain()).when().get(search)
                .then().statusCode(200).body("area.id", is(List.of(inside.getId())));
        editorIn(d.sourceDomain()).when().get(search + "&area=" + outside.getId())
                .then().statusCode(200).body("size()", is(0));

        savePeriods(editorIn(d.sourceDomain()), outside, day,
                List.of(period(id, millisAt(day, 9), millisAt(day, 10))))
                .statusCode(400).body("detail", containsString("No firing area " + outside.getId()));
        assertEquals(before, storedPeriods(outside));
    }

    @Test
    void aSaveWithAPeriodThatIsNotTheAreasAnswers409AndChangesNothing() {
        FiringDomains d = fixtures.firingDomains();
        Area area = fixtures.firingArea("IT own " + DeliveryFixtures.uniq());
        Area other = fixtures.firingArea("IT other " + DeliveryFixtures.uniq());
        fixtures.firingSchedule(d, 30, false);
        LocalDate day = FIRST_TEST_DAY.plusDays(2);
        fixtures.firingPeriod(area, at(day, 6), at(day, 8));
        Integer others = fixtures.firingPeriod(other, at(day, 6), at(day, 8));
        List<List<Long>> areaBefore = storedPeriods(area);
        List<List<Long>> otherBefore = storedPeriods(other);

        for (Integer id : List.of(others, 987_654_321)) {
            savePeriods(editorIn(d.sourceDomain()), area, day, List.of(
                    period(null, millisAt(day, 13), millisAt(day, 14)),
                    period(id, millisAt(day, 9), millisAt(day, 10))))
                    .statusCode(409)
                    .body("detail", is("Firing period " + id + " is not among the periods of area " + area.getId()
                            + "; load the day again"));
            assertEquals(areaBefore, storedPeriods(area), "nothing is added or deleted");
            assertEquals(otherBefore, storedPeriods(other), "the other area's period is as before");
        }
    }

    /** An active schedule over domains of its own, with one area that has a template and a period three days ahead */
    private record OneArea(FiringDomains domains, Area area) {
    }

    private OneArea activeSchedule(String name) {
        FiringDomains d = fixtures.firingDomains();
        Area area = fixtures.firingArea("IT run " + name + " " + DeliveryFixtures.uniq());
        fixtures.firingTemplate(d.sourceSeries(), area, "IT run " + name);
        fixtures.firingPeriod(area, futureDay(3, 8), futureDay(3, 12));
        fixtures.firingSchedule(d, 30, true);
        return new OneArea(d, area);
    }

    private int publishedExercises(OneArea f) {
        return fixtures.firingExercises(f.domains().targetSeries(), f.area(), Status.PUBLISHED).size();
    }

    @Test
    void anEditorStartsTheRunOfTheOwnDomainsScheduleOnly() {
        OneArea own = activeSchedule("own");
        OneArea other = activeSchedule("other");

        given().auth().oauth2(accessToken("domainEditor")).header("NiordDomain", NO_SCHEDULE_DOMAIN_ID)
                .when().put("/rest/firing-schedules/update-firing-exercises")
                .then().statusCode(403).body("detail", containsString(NO_SCHEDULE));
        assertEquals(0, publishedExercises(own), "no run from a domain without a schedule");
        assertEquals(0, publishedExercises(other));

        editorIn(own.domains().sourceDomain())
                .when().put("/rest/firing-schedules/update-firing-exercises")
                .then().statusCode(200)
                .body("failedSchedules", is(0)).body("failedAreas", is(0)).body("failedCancellations", is(0));
        assertEquals(1, publishedExercises(own), "the own schedule is run");
        assertEquals(0, publishedExercises(other), "another domain's schedule is not");
    }

    // ------------------------------------------------------------------------------------------- //
    // The generated firing area messages go into a tag of the own domain only
    // ------------------------------------------------------------------------------------------- //

    @Test
    void generatedMessagesAreNotPutInAPublicTagOfAnotherDomain() {
        String tagId = "it-fa-tag-" + DeliveryFixtures.uniq();
        Tx.requiringNew().run(() -> {
            MessageTag tag = new MessageTag();
            tag.setTagId(tagId);
            tag.setName(tagId);
            tag.setType(MessageTagType.PUBLIC);
            tag.setDomain(em.createQuery("select d from Domain d where d.domainId = 'niord-nm'", Domain.class)
                    .getSingleResult());
            em.persist(tag);
        });
        try {
            long messages = messageCount();
            given().auth().oauth2(accessToken("admin")).header("NiordDomain", "niord-nw")
                    .contentType(ContentType.JSON).body(Map.of("seriesId", "dma-nw", "tagId", tagId))
                    .when().post("/rest/firing-schedules/generate-firing-area-messages")
                    .then().statusCode(403).body("detail", containsString("The tag belongs to another domain"));

            assertEquals(messages, messageCount(), "no draft is made");
            Tx.requiringNew().run(() -> {
                MessageTag tag = storedTag(tagId);
                assertEquals(0, tag.getMessageCount());
                assertTrue(tag.getMessages().isEmpty(), "the tag holds what it held");
            });
        } finally {
            Tx.requiringNew().run(() -> em.remove(storedTag(tagId)));
        }
    }

    private MessageTag storedTag(String tagId) {
        return em.createQuery("select t from MessageTag t where t.tagId = :id", MessageTag.class)
                .setParameter("id", tagId).getSingleResult();
    }

    private long messageCount() {
        return Tx.requiringNew().call(() -> em.createQuery("select count(m) from Message m", Long.class)
                .getSingleResult());
    }

    private int scheduleCount() {
        return given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw").when().get("/rest/firing-schedules/all").then().statusCode(200)
                .extract().jsonPath().getList("").size();
    }

    @Test
    void aFiringScheduleWithoutAKnownDomainOrSeriesAnswers400() {
        int before = scheduleCount();
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(Map.of())
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(400).body("detail", containsString("must name its domain"));
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(Map.of("domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID)))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(400).body("detail", containsString("must name its target message series"));
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(Map.of("domain", Map.of("domainId", "it-no-such-domain"),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetSeriesId", SEED_FA_SERIES_ID))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(400).body("detail", containsString("No domain it-no-such-domain"));
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON)
                .body(Map.of("domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                        "targetSeriesId", "it-no-such-series"))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(400).body("detail", containsString("No message series it-no-such-series"));
        assertEquals(before, scheduleCount(), "no schedule is created");
    }

    @Test
    void aSecondFiringScheduleForADomainAnswers409() {
        Map<String, Object> body = Map.of(
                "domain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                "targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID),
                "targetSeriesId", SEED_FA_SERIES_ID,
                "scheduleDays", 7,
                "active", true);
        int id = given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(body)
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(200).extract().path("id");
        createdScheduleIds.add(id);

        given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(body)
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(409)
                .body("detail", containsString("The domain " + SEED_FA_DOMAIN_ID + " already has a firing schedule"));

        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw").when().get("/rest/firing-schedules/all").then().statusCode(200)
                .body("findAll { it.domain.domainId == '" + SEED_FA_DOMAIN_ID + "' }.size()", is(1));
    }

    @Test
    void movingAFiringScheduleOntoADomainThatHasOneAnswers409AndMovesNothing() {
        createFaSchedule();
        Map<String, Object> other = scheduleBody(null, 7);
        other.put("domain", Map.of("domainId", NO_SCHEDULE_DOMAIN_ID));
        int id = given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(other)
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(200).extract().path("id");
        createdScheduleIds.add(id);

        given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(scheduleBody(id, 9))
                .when().put("/rest/firing-schedules/firing-schedule/" + id)
                .then().statusCode(409)
                .body("detail", containsString("The domain " + SEED_FA_DOMAIN_ID + " already has a firing schedule"));

        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw").when().get("/rest/firing-schedules/all").then().statusCode(200)
                .body("find { it.id == " + id + " }.domain.domainId", is(NO_SCHEDULE_DOMAIN_ID))
                .body("find { it.id == " + id + " }.scheduleDays", is(7))
                .body("findAll { it.domain.domainId == '" + SEED_FA_DOMAIN_ID + "' }.size()", is(1));

        // Saved on the domain it has, it is not refused for being there itself
        other.put("id", id);
        other.put("scheduleDays", 9);
        given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(other)
                .when().put("/rest/firing-schedules/firing-schedule/" + id)
                .then().statusCode(200).body("scheduleDays", is(9));
    }

    @Test
    void aFiringScheduleIsMovedToAFreeDomainAndBack() {
        // Both ways, so that one of them writes the domain it moves to before the one it leaves
        int id = createFaSchedule();
        for (String domainId : List.of(NO_SCHEDULE_DOMAIN_ID, SEED_FA_DOMAIN_ID)) {
            Map<String, Object> body = scheduleBody(id, 7);
            body.put("domain", Map.of("domainId", domainId));
            given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(body)
                    .when().put("/rest/firing-schedules/firing-schedule/" + id)
                    .then().statusCode(200).body("domain.domainId", is(domainId));

            given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw").when().get("/rest/firing-schedules/all").then().statusCode(200)
                    .body("findAll { it.id == " + id + " }.domain.domainId", is(List.of(domainId)));
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // FIRING9: a schedule's days are 1 or more, or empty (the firingExerciseScheduleDays setting). A value
    // below 1 would end the run's window before today, and the next hourly run would cancel every current
    // firing exercise of the schedule.
    // ------------------------------------------------------------------------------------------- //

    private static Map<String, Object> scheduleBody(Integer id, Integer days) {
        Map<String, Object> body = new HashMap<>();
        if (id != null) {
            body.put("id", id);
        }
        body.put("domain", Map.of("domainId", SEED_FA_DOMAIN_ID));
        body.put("targetDomain", Map.of("domainId", SEED_FA_DOMAIN_ID));
        body.put("targetSeriesId", SEED_FA_SERIES_ID);
        body.put("scheduleDays", days);
        body.put("active", false);
        return body;
    }

    @Test
    void aFiringScheduleWithDaysBelowOneIsNotCreated() {
        int before = scheduleCount();
        for (int days : new int[] {-3, 0}) {
            given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(scheduleBody(null, days))
                    .when().post("/rest/firing-schedules/firing-schedule/")
                    .then().statusCode(400).body("detail", containsString("The schedule days must be 1 or more"));
        }
        assertEquals(before, scheduleCount(), "no schedule is created");
    }

    @Test
    void aFiringScheduleWithoutDaysIsCreatedAndItsDaysCannotBeSetBelowOne() {
        // Empty days stay allowed: the schedule then uses the firingExerciseScheduleDays setting
        int id = given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(scheduleBody(null, null))
                .when().post("/rest/firing-schedules/firing-schedule/")
                .then().statusCode(200).body("scheduleDays", nullValue()).extract().path("id");
        createdScheduleIds.add(id);

        for (int days : new int[] {-3, 0}) {
            given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(scheduleBody(id, days))
                    .when().put("/rest/firing-schedules/firing-schedule/" + id)
                    .then().statusCode(400).body("detail", containsString("The schedule days must be 1 or more"));
        }
        given().auth().oauth2(accessToken("user")).header("NiordDomain", "niord-nw").when().get("/rest/firing-schedules/all").then().statusCode(200)
                .body("find { it.id == " + id + " }.scheduleDays", nullValue());

        given().auth().oauth2(accessToken()).contentType(ContentType.JSON).body(scheduleBody(id, 1))
                .when().put("/rest/firing-schedules/firing-schedule/" + id)
                .then().statusCode(200).body("scheduleDays", is(1));
    }
}
