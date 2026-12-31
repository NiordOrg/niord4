/*
 * Copyright 2017 Danish Maritime Authority.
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
package org.niord.core.mailinglist;

import org.springframework.stereotype.Service;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecordService;
import org.niord.core.db.CriteriaHelper;
import org.niord.core.service.BaseService;
import org.niord.core.user.Contact;
import org.niord.core.user.ContactService;
import org.niord.core.user.User;
import org.niord.core.user.UserService;
import org.niord.model.DataFilter;
import org.niord.model.message.Status;
import org.slf4j.Logger;

import jakarta.persistence.NoResultException;
import jakarta.persistence.criteria.*;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Business interface for accessing Niord mailingLists
 */
@Service
@SuppressWarnings("unused")
public class MailingListService extends BaseService {

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MailingListService.class);

    private final UserService userService;

    private final ContactService contactService;

    private final ChangeRecordService changeRecordService;

    MailingListService(UserService userService, ContactService contactService,
                       ChangeRecordService changeRecordService) {
        this.userService = userService;
        this.contactService = contactService;
        this.changeRecordService = changeRecordService;
    }

    /**
     * Returns the mailing list with the given mailing list id
     *
     * @param mailingListId the mailing list id of the mailingList
     * @return the mailing list with the given id or null if not found
     * @throws jakarta.persistence.PersistenceException if the look-up fails: a failure is not reported as "not found"
     */
    public MailingList findByMailingListId(String mailingListId) {
        try {
            return em.createNamedQuery("MailingList.findByMailingListId", MailingList.class)
                    .setParameter("mailingListId", mailingListId)
                    .getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Searches for mailing lists matching the given search params
     *
     * @param params the search params
     * @return the search result
     */
    @SuppressWarnings("all")
    public List<MailingList> searchMailingLists(MailingListSearchParams params) {

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<MailingList> mailingListQuery = cb.createQuery(MailingList.class);

        Root<MailingList> mailingListRoot = mailingListQuery.from(MailingList.class);

        // Build the predicate
        CriteriaHelper<MailingList> criteriaHelper = new CriteriaHelper<>(cb, mailingListQuery);

        // Match ID
        criteriaHelper.equals(mailingListRoot.get("mailingListId"), params.getMailingListId());

        // Match the name
        if (StringUtils.isNotBlank(params.getName())) {
            Join<MailingList, MailingListDesc> descs = mailingListRoot.join("descs", JoinType.LEFT);
            criteriaHelper.like(descs.get("name"), params.getName());
            criteriaHelper.equals(descs.get("lang"), params.getLanguage());
        }

        // Filter by the username associated with the mailing list
        if (StringUtils.isNotBlank(params.getUsername())) {
            Join<MailingList, User> userJoin = mailingListRoot.join("users", JoinType.LEFT);
            criteriaHelper.equalsIgnoreCase(userJoin.get("username"), params.getUsername());
        }

        // Filter by the contact associated with the mailing list
        if (StringUtils.isNotBlank(params.getContactEmail())) {
            Join<MailingList, Contact> contactJoin = mailingListRoot.join("contacts", JoinType.LEFT);
            criteriaHelper.equalsIgnoreCase(contactJoin.get("email"), params.getContactEmail());
        }
        
        // Complete the query
        mailingListQuery.select(mailingListRoot)
                .distinct(true)
                .where(criteriaHelper.where())
                .orderBy(cb.asc(mailingListRoot.get("mailingListId")));

        // Execute the query and update the search result
        return em.createQuery(mailingListQuery)
                .setMaxResults(params.getMaxSize())
                .getResultList();
    }

    /**
     * Looks up a mailing list
     *
     * @param id the id of the mailing list
     * @return the mailing list
     */
    public MailingList getMailingList(Integer id) {
        return getByPrimaryKey(MailingList.class, id);
    }

    /**
     * Updates the mailing list from the mailing list template.
     *
     * Important: the list of recipients (users and contacts) are not updated. Use {@code updateMailingListRecipients}
     * for this.
     * <p>
     * The triggers are replaced by the template's. On a list that was active before the save, a new scheduled trigger
     * whose schedule type, time and time zone are those of a stored scheduled trigger takes that trigger's next
     * execution, also one already due (the scheduler's next run executes it) and one a failed run postponed; each
     * stored trigger is taken at most once. Any other scheduled trigger has its next execution computed from now.
     * So a save in the minute of a trigger, before the scheduler's run, no longer moves that day's run to the next
     * day (MAILLIST8). An inactive list's stored times are not kept: the scheduler did not run them, so they may lie
     * far in the past.
     *
     * @param mailingList the mailing list to update
     * @return the updated mailing list
     */
    @Transactional
    public MailingList updateMailingList(MailingList mailingList) {
        final MailingList original = findByMailingListId(mailingList.getMailingListId());
        if (original == null) {
            throw new IllegalArgumentException("Mailing list " + mailingList.getMailingListId() + " does not exists");
        }

        Map<String, Object> before = valuesOf(original);

        // The stored scheduled triggers whose next execution the scheduler was watching
        List<MailingListTrigger> storedSchedules = original.isActive()
                ? original.getTriggers().stream()
                        .filter(t -> t.getType() == TriggerType.SCHEDULED && t.getNextScheduledExecution() != null)
                        .collect(Collectors.toCollection(ArrayList::new))
                : new ArrayList<>();

        original.setActive(mailingList.isActive());
        original.copyDescsAndRemoveBlanks(mailingList.getDescs());
        original.getTriggers().clear();
        mailingList.getTriggers().forEach(original::addTrigger);

        // Keep the next execution of a scheduled trigger whose schedule did not change, compute the others'
        for (MailingListTrigger trigger : original.getTriggers()) {
            MailingListTrigger stored = trigger.getType() == TriggerType.SCHEDULED
                    ? storedSchedules.stream().filter(s -> sameSchedule(s, trigger)).findFirst().orElse(null)
                    : null;
            if (stored != null) {
                storedSchedules.remove(stored);
                trigger.setNextScheduledExecution(stored.getNextScheduledExecution());
            } else {
                trigger.checkComputeNextScheduledExecution();
            }
        }

        MailingList saved = saveEntity(original);
        changeRecordService.recordUpdate(ChangeKind.MAILING_LIST, saved.getMailingListId(), before, valuesOf(saved));
        return saved;
    }

    /** What a change record holds of a mailing list; the receivers are recorded apart, see {@link #receivers} */
    private static Map<String, Object> valuesOf(MailingList mailingList) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("active", mailingList.isActive());
        values.put("descs", sorted(mailingList.getDescs().stream().map(MailingListDesc::toVo).toList()));
        values.put("triggers", sorted(mailingList.getTriggers().stream()
                .map(trigger -> {
                    Map<String, Object> value = ChangeRecordService.valuesOf(trigger.toVo(DataFilter.get()));
                    value.put("descs", sorted(trigger.getDescs().stream().map(MailingListTriggerDesc::toVo).toList()));
                    value.put("statusChanges",
                            trigger.getStatusChanges().stream().map(Status::name).sorted().toList());
                    return value;
                })
                .toList()));
        return values;
    }

    /** The values in an order that does not depend on the one the database gave them in */
    private static List<Map<String, Object>> sorted(List<?> values) {
        return values.stream()
                .map(ChangeRecordService::valuesOf)
                .sorted(Comparator.comparing(Map::toString))
                .toList();
    }

    /** The receivers a mailing list got and lost, users by login and contacts by e-mail address */
    private static Map<String, Object> receivers(List<User> usersBefore, List<User> usersAfter,
                                                 List<Contact> contactsBefore, List<Contact> contactsAfter) {
        Map<String, Object> receivers = new LinkedHashMap<>();
        receivers.putAll(ChangeRecordService.membership("users", logins(usersBefore), logins(usersAfter)));
        receivers.putAll(ChangeRecordService.membership("contacts", addresses(contactsBefore),
                addresses(contactsAfter)));
        return receivers;
    }

    private static List<String> logins(List<User> users) {
        return users.stream().map(User::getUsername).toList();
    }

    private static List<String> addresses(List<Contact> contacts) {
        return contacts.stream().map(Contact::getEmail).toList();
    }

    /**
     * Whether two scheduled triggers run on the same schedule: the same schedule type, time and time zone, compared
     * as the next-execution computation reads them (ScheduledExecutionTimeUtil): the time with white space around it
     * trimmed, and a blank zone as no zone.
     */
    private static boolean sameSchedule(MailingListTrigger a, MailingListTrigger b) {
        return a.getScheduleType() != null
                && a.getScheduleType() == b.getScheduleType()
                && StringUtils.isNotBlank(a.getScheduledExecutionTime())
                && Objects.equals(StringUtils.trimToNull(a.getScheduledExecutionTime()),
                        StringUtils.trimToNull(b.getScheduledExecutionTime()))
                && Objects.equals(blankToNull(a.getScheduledExecutionTimeZone()),
                        blankToNull(b.getScheduledExecutionTimeZone()));
    }

    private static String blankToNull(String value) {
        return StringUtils.isBlank(value) ? null : value;
    }

    /**
     * Niord's records of the given users, those with an e-mail address only: the record of a deleted user stays, with
     * the address cleared, and nobody can be mailed without one.
     */
    private List<User> mailableUsers(List<User> users) {
        return userService.persistedUsers(users).stream()
                .filter(user -> StringUtils.isNotBlank(user.getEmail()))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Updates the mailing list recipients from the mailing list template. A user or contact that does not exist, and
     * a user without an e-mail address, is left out.
     *
     * @param mailingList the mailing list to update
     * @return the updated mailing list
     * @noinspection all
     */
    @Transactional
    public MailingList updateMailingListRecipients(MailingList mailingList) {
        MailingList original = findByMailingListId(mailingList.getMailingListId());
        if (original == null) {
            throw new IllegalArgumentException("Mailing list " + mailingList.getMailingListId() + " does not exists");
        }

        List<User> usersBefore = List.copyOf(original.getUsers());
        List<Contact> contactsBefore = List.copyOf(original.getContacts());

        // Replace related entities with persisted ones
        original.setUsers(mailableUsers(mailingList.getUsers()));
        original.setContacts(persistedList(Contact.class, mailingList.getContacts()));

        original = saveEntity(original);

        Map<String, Object> receivers = receivers(usersBefore, original.getUsers(),
                contactsBefore, original.getContacts());
        if (!receivers.isEmpty()) {
            changeRecordService.record(ChangeKind.MAILING_LIST, original.getMailingListId(), ChangeAction.UPDATED,
                    receivers);
        }
        return original;
    }

    /**
     * Creates a new mailing list based on the mailing list template, its recipients as in
     * {@link #updateMailingListRecipients}
     * @param mailingList the mailing list to create
     * @return the created mailing list
     */
    @Transactional
    public MailingList createMailingList(MailingList mailingList) {
        MailingList original = findByMailingListId(mailingList.getMailingListId());
        if (original != null) {
            throw new IllegalArgumentException("Mailing list " + mailingList.getMailingListId() + " already exists");
        }

        // Replace related entities with persisted ones
        mailingList.setUsers(mailableUsers(mailingList.getUsers()));
        mailingList.setContacts(persistedList(Contact.class, mailingList.getContacts()));

        // Compute next execution for scheduled triggers
        mailingList.checkComputeNextScheduledExecutions();

        MailingList saved = saveEntity(mailingList);
        Map<String, Object> values = valuesOf(saved);
        values.putAll(receivers(List.of(), saved.getUsers(), List.of(), saved.getContacts()));
        changeRecordService.record(ChangeKind.MAILING_LIST, saved.getMailingListId(), ChangeAction.CREATED, values);
        return saved;
    }

    /**
     * Deletes the mailing list
     * @param mailingListId the id of the mailing list to delete
     * @noinspection all
     */
    @Transactional
    public boolean deleteMailingList(String mailingListId) {

        MailingList mailingList = findByMailingListId(mailingListId);
        if (mailingList != null) {
            Map<String, Object> values = valuesOf(mailingList);
            values.putAll(receivers(mailingList.getUsers(), List.of(), mailingList.getContacts(), List.of()));
            changeRecordService.record(ChangeKind.MAILING_LIST, mailingListId, ChangeAction.DELETED, values);
            remove(mailingList);
            log.debug("Removed mailingList " + mailingListId);
            return true;
        }
        return false;
    }

    /**
     * Returns the list of pending scheduled mailing list triggers
     * @return the list of pending scheduled mailing list triggers
     */
    public List<MailingListTrigger> findPendingScheduledTriggers() {
        return em.createNamedQuery("MailingListTrigger.findPendingScheduledTriggers", MailingListTrigger.class)
                .setParameter("time", new Date())
                .getResultList();
    }

    /**
     * Returns the list of status change mailing list triggers matching the given status
     * @param status the status to find triggers for
     * @return the list of status change mailing list triggers
     */
    public List<MailingListTrigger> findStatusChangeTriggers(Status status) {
        return em.createNamedQuery("MailingListTrigger.findStatusChangeTriggers", MailingListTrigger.class)
                .setParameter("status", status)
                .getResultList();
    }

}
