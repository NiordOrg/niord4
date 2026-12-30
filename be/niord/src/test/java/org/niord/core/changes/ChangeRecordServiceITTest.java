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
package org.niord.core.changes;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.niord.core.area.Area;
import org.niord.core.area.AreaService;
import org.niord.core.area.AreaType;
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainService;
import org.niord.core.mailinglist.MailingList;
import org.niord.core.mailinglist.MailingListService;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.MessageSeriesService;
import org.niord.core.publication.series.ActorKind;
import org.niord.core.schedule.FiringPeriod;
import org.niord.core.schedule.FiringSchedule;
import org.niord.core.schedule.FiringScheduleService;
import org.niord.core.settings.Setting;
import org.niord.core.settings.SettingsService;
import org.niord.core.user.Contact;
import org.niord.core.user.ContactService;
import org.niord.core.user.User;
import org.niord.core.user.UserDeletionService;
import org.niord.model.message.MainType;
import org.niord.test.DomainTestFactory;
import org.niord.test.ITTest;
import org.niord.test.Tx;
import org.niord.test.UserTestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who changed what: each change of a setting, a mailing list, a contact, a domain, a message series, a firing
 * schedule or a firing period leaves one record with the login, the domain and what changed; a save that changes
 * nothing leaves none, and a change that is taken back takes its record along.
 * <p>
 * The changes are made through the services in the test's own transaction, which is rolled back. Accounts and groups
 * are Keycloak's: {@code UserServiceGroupAccessTest} and {@code KeycloakIntegrationServiceAdminStubTest} have them.
 */
class ChangeRecordServiceITTest extends ITTest {

    private static final String LOGIN = "it-change-editor";
    private static final String DOMAIN = "niord-nw";

    @Autowired
    ChangeRecordService changeRecordService;

    @Autowired
    SettingsService settingsService;

    @Autowired
    MailingListService mailingListService;

    @Autowired
    ContactService contactService;

    @Autowired
    DomainService domainService;

    @Autowired
    MessageSeriesService messageSeriesService;

    @Autowired
    FiringScheduleService firingScheduleService;

    @Autowired
    AreaService areaService;

    @Autowired
    UserDeletionService userDeletionService;

    @PersistenceContext
    EntityManager em;

    /**
     * The records that were there before the test: other classes of the run leave records of the same things in the
     * database. They are told apart by their ids and not by the highest one, since each application context of a run
     * hands out ids from a block of its own, so a later record may have a lower id.
     */
    private Set<Object> recordsBefore;

    @BeforeEach
    void rememberTheRecordsThatAreThere() {
        recordsBefore = new HashSet<>(em.createQuery("select c.id from ChangeRecord c", Object.class).getResultList());
    }

    @BeforeEach
    void signIn() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject("id").claim("preferred_username", LOGIN)
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
        domainService.setDomainForCurrentThread(DOMAIN);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
        domainService.removeDomainForCurrentThread();
    }

    private List<ChangeRecord> records(ChangeKind kind, String objectKey) {
        return em.createQuery("select c from ChangeRecord c where c.kind = :kind and c.objectKey = :key order by c.id",
                        ChangeRecord.class)
                .setParameter("kind", kind).setParameter("key", objectKey).getResultList().stream()
                .filter(record -> !recordsBefore.contains(record.getId())).toList();
    }

    /** The records of the thing have these actions, in this order, and each names the editor and the domain */
    private List<ChangeRecord> assertRecorded(ChangeKind kind, String objectKey, ChangeAction... actions) {
        em.flush();
        em.clear();
        List<ChangeRecord> records = records(kind, objectKey);
        assertEquals(List.of(actions), records.stream().map(ChangeRecord::getAction).toList());
        for (ChangeRecord record : records) {
            assertEquals(LOGIN, record.getUsername());
            assertEquals(ActorKind.USER, record.getActorKind());
            assertEquals(DOMAIN, record.getDomainId());
            assertTrue(Duration.between(record.getCreated(), Instant.now()).abs().toMinutes() < 5, "the time is now");
        }
        return records;
    }

    private static Map<String, Object> fromTo(Object from, Object to) {
        return ChangeRecordService.change(from, to);
    }

    @Test
    @Transactional
    void aSettingIsRecordedWithItsOldAndNewValueAndAnUnchangedSaveIsNot() {
        String key = "mailSender";
        Object before = em.find(Setting.class, key).getValue();
        try {
            settingsService.set(new Setting(key, before));
            assertRecorded(ChangeKind.SETTING, key);

            settingsService.set(new Setting(key, "it-change@example.org"));

            ChangeRecord record = assertRecorded(ChangeKind.SETTING, key, ChangeAction.UPDATED).getFirst();
            assertEquals(Map.of("value", fromTo(before, "it-change@example.org")), record.getDetail());
        } finally {
            settingsService.evictFromCache(key);
        }
    }

    @Test
    @Transactional
    void ofAPasswordSettingOnlyThatItChangedIsRecorded() {
        String key = "wmsPassword";
        try {
            settingsService.set(new Setting(key, "it-first-value"));
            settingsService.set(new Setting(key, "it-second-value"));
            settingsService.set(new Setting(key, "it-second-value"));

            assertRecorded(ChangeKind.SETTING, key, ChangeAction.UPDATED, ChangeAction.UPDATED)
                    .forEach(record -> assertEquals(Map.of("value", "changed"), record.getDetail()));
            Object rows = em.createNativeQuery("select string_agg(cast(c as text), ' ') from public.\"ChangeRecord\" c"
                    + " where \"objectKey\" = 'wmsPassword'").getSingleResult();
            assertFalse(rows.toString().contains("-value"), "no column holds a password: " + rows);
        } finally {
            settingsService.evictFromCache(key);
        }
    }

    private MailingList mailingList(String id, String name, boolean active) {
        MailingList list = new MailingList();
        list.setMailingListId(id);
        list.setActive(active);
        list.createDesc("en").setName(name);
        return list;
    }

    @Test
    @Transactional
    void aMailingListIsRecordedFromItsCreationToItsDeletion() {
        String id = "it-change-list";
        mailingListService.createMailingList(mailingList(id, "First", true));
        em.flush();
        em.clear();
        mailingListService.updateMailingList(mailingList(id, "First", true));
        assertRecorded(ChangeKind.MAILING_LIST, id, ChangeAction.CREATED);

        mailingListService.updateMailingList(mailingList(id, "First", false));
        mailingListService.deleteMailingList(id);

        List<ChangeRecord> records = assertRecorded(ChangeKind.MAILING_LIST, id,
                ChangeAction.CREATED, ChangeAction.UPDATED, ChangeAction.DELETED);
        assertEquals(Map.of("active", fromTo(true, false)), records.get(1).getDetail());
    }

    @Test
    @Transactional
    void ofReceiversOnlyThoseAddedAndRemovedAreRecorded() {
        String id = "it-change-receivers";
        User user = UserTestFactory.user("it-change-receiver");
        em.persist(user);
        Contact first = contactService.createContact(contact("it-change-1@example.org"));
        Contact second = contactService.createContact(contact("it-change-2@example.org"));
        mailingListService.createMailingList(mailingList(id, "Receivers", true));

        receivers(id, List.of(user), List.of(first));
        receivers(id, List.of(user), List.of(first));
        receivers(id, List.of(user), List.of(second));
        contactService.deleteContact(second.getId());

        List<ChangeRecord> records = assertRecorded(ChangeKind.MAILING_LIST, id,
                ChangeAction.CREATED, ChangeAction.UPDATED, ChangeAction.UPDATED, ChangeAction.UPDATED);
        assertEquals(Map.of("users", Map.of("added", List.of("it-change-receiver")),
                "contacts", Map.of("added", List.of("it-change-1@example.org"))), records.get(1).getDetail());
        assertEquals(Map.of("contacts", Map.of("added", List.of("it-change-2@example.org"),
                "removed", List.of("it-change-1@example.org"))), records.get(2).getDetail());
        assertEquals(Map.of("contacts", Map.of("removed", List.of("it-change-2@example.org"))),
                records.get(3).getDetail(), "the deleted contact is off the list");
    }

    private void receivers(String id, List<User> users, List<Contact> contacts) {
        MailingList template = new MailingList();
        template.setMailingListId(id);
        template.setUsers(users);
        template.setContacts(contacts);
        mailingListService.updateMailingListRecipients(template);
        em.flush();
    }

    private static Contact contact(String email) {
        Contact contact = new Contact();
        contact.setEmail(email);
        contact.setName("First name");
        return contact;
    }

    @Test
    @Transactional
    void aContactIsRecordedUnderItsAddress() {
        String email = "it-change-contact@example.org";
        Integer id = contactService.createContact(contact(email)).getId();
        Contact edit = contact(email);
        edit.setId(id);
        contactService.updateContact(edit);
        edit.setName("Second name");
        contactService.updateContact(edit);
        contactService.deleteContact(id);

        List<ChangeRecord> records = assertRecorded(ChangeKind.CONTACT, email,
                ChangeAction.CREATED, ChangeAction.UPDATED, ChangeAction.DELETED);
        assertNull(records.get(0).getDetail(), "the contact's name is not kept");
        assertEquals(Map.of("changed", List.of("name")), records.get(1).getDetail());
        assertNull(records.get(2).getDetail(), "the contact's name is not kept");
    }

    @Test
    @Transactional
    void aContactsNewAddressIsRecordedUnderTheOldOne() {
        String email = "it-change-address-1@example.org";
        String newEmail = "it-change-address-2@example.org";
        Integer id = contactService.createContact(contact(email)).getId();
        Contact edit = contact(newEmail);
        edit.setId(id);
        edit.setLanguage("en");
        contactService.updateContact(edit);

        List<ChangeRecord> records = assertRecorded(ChangeKind.CONTACT, email,
                ChangeAction.CREATED, ChangeAction.UPDATED);
        assertEquals(Map.of("email", fromTo(email, newEmail), "changed", List.of("language")),
                records.get(1).getDetail());
    }

    @Test
    @Transactional
    void aDomainIsRecordedFromItsCreationToItsDeletion() {
        String id = "it-change-domain";
        domainService.createDomain(DomainTestFactory.domain(id, "First"), false);
        domainService.updateDomain(DomainTestFactory.domain(id, "First"));
        domainService.updateDomain(DomainTestFactory.domain(id, "Second"));
        domainService.deleteDomain(id);

        List<ChangeRecord> records = assertRecorded(ChangeKind.DOMAIN, id,
                ChangeAction.CREATED, ChangeAction.UPDATED, ChangeAction.DELETED);
        assertEquals(Map.of("name", fromTo("First", "Second")), records.get(1).getDetail());
    }

    private static MessageSeries series(String id, String shortFormat) {
        MessageSeries series = new MessageSeries(id);
        series.setMainType(MainType.NW);
        series.setShortFormat(shortFormat);
        return series;
    }

    @Test
    @Transactional
    void aMessageSeriesAndItsNextNumberAreRecorded() {
        String id = "it-change-series";
        messageSeriesService.createMessageSeries(series(id, "A"));
        messageSeriesService.updateMessageSeries(series(id, "A"));
        messageSeriesService.updateMessageSeries(series(id, "B"));
        messageSeriesService.setNextMessageNumber(id, 2001, 17);
        messageSeriesService.setNextMessageNumber(id, 2001, 17);
        messageSeriesService.deleteMessageSeries(id);

        List<ChangeRecord> records = assertRecorded(ChangeKind.MESSAGE_SERIES, id, ChangeAction.CREATED,
                ChangeAction.UPDATED, ChangeAction.NEXT_NUMBER, ChangeAction.DELETED);
        assertEquals(Map.of("shortFormat", fromTo("A", "B")), records.get(1).getDetail());
        assertEquals(Map.of("year", 2001, "nextNumber", fromTo(1, 17)), records.get(2).getDetail());
    }

    @Test
    @Transactional
    void aFiringPeriodIsRecordedUnderItsAreaAndDay() {
        Area area = new Area();
        area.setType(AreaType.FIRING_AREA);
        area.checkCreateDesc("en").setName("it-change-area");
        area = areaService.createArea(area, null);
        String key = area.getId() + "/2020-09-13";

        Integer id = firingScheduleService.addFiringPeriod(period(area, null, "2020-09-13T14:00:00Z")).getId();
        firingScheduleService.updateFiringPeriod(period(area, id, "2020-09-13T14:00:00Z"));
        firingScheduleService.updateFiringPeriod(period(area, id, "2020-09-13T15:00:00Z"));
        firingScheduleService.deleteFiringPeriod(id);

        List<ChangeRecord> records = assertRecorded(ChangeKind.FIRING_PERIOD, key,
                ChangeAction.CREATED, ChangeAction.UPDATED, ChangeAction.DELETED);
        assertEquals(Map.of("toDate", fromTo("2020-09-13T14:00:00Z", "2020-09-13T15:00:00Z")),
                records.get(1).getDetail());
    }

    private static FiringPeriod period(Area area, Integer id, String to) {
        FiringPeriod period = new FiringPeriod();
        period.setId(id);
        period.setArea(area);
        period.setFromDate(Date.from(Instant.parse("2020-09-13T12:00:00Z")));
        period.setToDate(Date.from(Instant.parse(to)));
        return period;
    }

    @Test
    @Transactional
    void aFiringScheduleIsRecordedUnderItsDomain() {
        String id = "it-change-firing";
        Domain domain = domainService.createDomain(DomainTestFactory.domain(id, "Firing"), false);

        FiringSchedule created = firingScheduleService.createFiringSchedule(schedule(domain, null, false));
        firingScheduleService.updateFiringSchedule(schedule(domain, created.getId(), false));
        firingScheduleService.updateFiringSchedule(schedule(domain, created.getId(), true));
        firingScheduleService.deleteFiringSchedule(created.getId());

        List<ChangeRecord> records = assertRecorded(ChangeKind.FIRING_SCHEDULE, id,
                ChangeAction.CREATED, ChangeAction.UPDATED, ChangeAction.DELETED);
        assertEquals(Map.of("active", fromTo(false, true)), records.get(1).getDetail());
    }

    private FiringSchedule schedule(Domain domain, Integer id, boolean active) {
        FiringSchedule schedule = new FiringSchedule();
        schedule.setId(id);
        schedule.setDomain(domain);
        schedule.setTargetDomain(domain);
        schedule.setTargetMessageSeries(messageSeriesService.findBySeriesId("dma-nw"));
        schedule.setScheduleDays(3);
        schedule.setActive(active);
        return schedule;
    }

    @Test
    void aChangeThatIsTakenBackLeavesNoRecord() {
        String id = "it-change-taken-back";

        assertThrows(IllegalStateException.class, () -> Tx.requiringNew().run(() -> {
            messageSeriesService.createMessageSeries(series(id, "A"));
            em.flush();
            assertEquals(1, records(ChangeKind.MESSAGE_SERIES, id).size());
            throw new IllegalStateException("taken back");
        }));

        assertEquals(List.of(), Tx.requiringNew().call(() -> records(ChangeKind.MESSAGE_SERIES, id)));
    }

    @Test
    void aRecordOfADatabaseChangeNeedsTheChangesTransaction() {
        assertThrows(IllegalTransactionStateException.class, () -> changeRecordService.record(
                ChangeKind.MESSAGE_SERIES, "it-change-alone", ChangeAction.CREATED, null));
    }

    /** A change made in Keycloak stands whatever becomes of the request, and so does its record */
    @Test
    void theRecordOfAChangeMadeOutsideTheDatabaseOutlivesTheCallersTransaction() {
        String login = "it-change-account";
        try {
            assertThrows(IllegalStateException.class, () -> Tx.requiringNew().run(() -> {
                changeRecordService.recordMade(ChangeKind.USER, login, ChangeAction.CREATED, null);
                throw new IllegalStateException("taken back");
            }));

            ChangeRecord record = Tx.requiringNew().call(() -> records(ChangeKind.USER, login)).getFirst();
            assertEquals(LOGIN, record.getUsername());
            assertNull(record.getDetail());

            // Longer than its column: the record is refused, and the caller is not told that its change failed
            changeRecordService.recordMade(ChangeKind.USER, "x".repeat(300), ChangeAction.CREATED, null);
        } finally {
            Tx.requiringNew().run(() -> em.createNativeQuery("delete from public.\"ChangeRecord\" where \"objectKey\""
                    + " = ?1").setParameter(1, login).executeUpdate());
        }
    }

    @Test
    @Transactional
    void aChangeNoPersonMadeIsTheSystemsWithoutAName() {
        SecurityContextHolder.clearContext();
        domainService.removeDomainForCurrentThread();

        messageSeriesService.createMessageSeries(series("it-change-system", "A"));

        ChangeRecord record = records(ChangeKind.MESSAGE_SERIES, "it-change-system").getFirst();
        assertEquals(ActorKind.SYSTEM, record.getActorKind());
        assertNull(record.getUsername());
        assertNull(record.getDomainId());
    }
}
