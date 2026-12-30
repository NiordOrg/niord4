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

package org.niord.core.user;

import org.springframework.stereotype.Service;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.changes.ChangeAction;
import org.niord.core.changes.ChangeActors;
import org.niord.core.changes.ChangeKind;
import org.niord.core.changes.ChangeRecordService;
import org.niord.core.db.CriteriaHelper;
import org.niord.core.mailinglist.MailingList;
import org.niord.core.service.BaseService;
import org.niord.core.util.TextUtils;
import org.niord.model.search.PagedSearchResultVo;
import org.slf4j.Logger;

import jakarta.inject.Inject;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Defines the API for accessing contacts
 */
@Service
@SuppressWarnings("unused")
public class ContactService extends BaseService {

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ContactService.class);

    private final ChangeRecordService changeRecordService;

    private final ChangeActors changeActors;

    ContactService(ChangeRecordService changeRecordService, ChangeActors changeActors) {
        this.changeRecordService = changeRecordService;
        this.changeActors = changeActors;
    }

    /**
     * What a change record holds of an update: the old and the new address, which contacts are known by, and of the
     * other fields the names of those that changed. A person's name is not kept past the contact, as it is not past
     * a user's account.
     */
    private static Map<String, Object> changesOf(Contact original, Contact edit) {
        Map<String, Object> changes = new LinkedHashMap<>();
        if (!Objects.equals(original.getEmail(), edit.getEmail())) {
            changes.put("email", ChangeRecordService.change(original.getEmail(), edit.getEmail()));
        }
        List<String> changed = new ArrayList<>();
        if (!Objects.equals(original.getName(), edit.getName())) {
            changed.add("name");
        }
        if (!Objects.equals(original.getLanguage(), edit.getLanguage())) {
            changed.add("language");
        }
        if (!changed.isEmpty()) {
            changes.put("changed", changed);
        }
        return changes;
    }

    /**
     * Searches for contacts matching the search criteria
     * @param params the search params to match
     * @return the matching contacts
     */
    public PagedSearchResultVo<Contact> searchContacts(ContactSearchParams params) {

        long t0 = System.currentTimeMillis();

        PagedSearchResultVo<Contact> result = new PagedSearchResultVo<>();

        CriteriaBuilder cb = em.getCriteriaBuilder();

        // First compute the total number of matching contacts
        CriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
        Root<Contact> countContactRoot = countQuery.from(Contact.class);

        // No ORDER BY on the count query: ordering a single-row aggregate is meaningless, and PostgreSQL
        // rejects an ORDER BY on a non-grouped, non-aggregate column in an aggregate query (the paged query
        // below keeps the email ordering). MySQL tolerated it.
        countQuery.select(cb.count(countContactRoot))
                .where(buildQueryPredicates(cb, countQuery, countContactRoot, params));

        result.setTotal(em.createQuery(countQuery).getSingleResult());

        // Then, extract the current page of matches
        CriteriaQuery<Contact> query = cb.createQuery(Contact.class);
        Root<Contact> contactRoot = query.from(Contact.class);
        query.select(contactRoot)
                .where(buildQueryPredicates(cb, query, contactRoot, params))
                .orderBy(cb.asc(cb.lower(contactRoot.get("email"))));

        List<Contact> contacts = em.createQuery(query)
                .setMaxResults(params.getMaxSize())
                .setFirstResult(params.getPage() * params.getMaxSize())
                .getResultList();
        result.setData(contacts);
        result.updateSize();

        log.info("Search [" + params + "] returned " + result.getSize() + " of " + result.getTotal() + " in "
                + (System.currentTimeMillis() - t0) + " ms");

        return result;
    }

    /** Helper function that translates the search parameters into predicates */
    private <T> Predicate[] buildQueryPredicates(CriteriaBuilder cb, CriteriaQuery<T> query, Root<Contact> contactRoot, ContactSearchParams params) {

        // Build the predicate
        CriteriaHelper<T> criteriaHelper = new CriteriaHelper<>(cb, query);

        // Match name
        if (StringUtils.isNotBlank(params.getName())) {
            String nameMatch = "%" + TextUtils.escapeLike(params.getName().toLowerCase()) + "%";
            // The term is matched as text: its LIKE wildcards are escaped.
            // lower() the columns too: the term is lower-cased, so the columns must be as well for a
            // case-insensitive match. PostgreSQL's LIKE is case-sensitive (MySQL's default collation was not).
            Predicate namePredicate = cb.or(
                    cb.like(cb.lower(contactRoot.get("name")), nameMatch, '!'),
                    cb.like(cb.lower(contactRoot.get("email")), nameMatch, '!')
            );
            criteriaHelper.add(namePredicate);
        }

        // More filter options to come...

        return criteriaHelper.where();
    }

    /** Returns all contacts **/
    public List<Contact> getAllContacts() {
        return getAll(Contact.class);
    }

    /**
     * Returns the contact with the given ID, or null if not found.
     * @param id the ID of the contact
     * @return the contact with the given ID
     */
    public Contact findById(Integer id) {
        return getByPrimaryKey(Contact.class, id);
    }

    /**
     * Returns the contact with the given email address, or null if not found.
     * <p>
     * The address is compared ignoring case, while the schema holds it unique with case: when several contacts have
     * the address in different case (restored data), the one whose address is exactly the given one is returned, as
     * the NAVTEX transmitter and SafetyNET area look-ups do; when none is, none is returned, as when there is none,
     * and a WARN names the address.
     *
     * @param email the email address of the contact
     * @return the contact with the given email address
     * @throws jakarta.persistence.PersistenceException if the look-up fails: a failure is not reported as "not found"
     */
    public Contact findByEmail(String email) {
        List<Contact> matches = em.createNamedQuery("Contact.findByEmail", Contact.class)
                .setParameter("email", email)
                .getResultList();
        if (matches.size() <= 1) {
            return matches.isEmpty() ? null : matches.getFirst();
        }
        Contact exact = matches.stream()
                .filter(c -> Objects.equals(c.getEmail(), email))
                .findFirst()
                .orElse(null);
        if (exact == null) {
            log.warn("Several contacts have the e-mail address '{}' in different case and none has it exactly; "
                    + "the look-up by address answers none of them", email);
        }
        return exact;
    }

    /**
     * The rule the administration's contact form checks an address with: the {@code email()} validator of Angular's
     * signal forms, which is the WHATWG rule for an e-mail input. The backend refuses what the form refuses and
     * nothing more. {@link UserService#EMAIL_PATTERN} is narrower (no hyphen in a later domain label, no apostrophe)
     * and would refuse addresses the form sends.
     */
    static final Pattern FORM_EMAIL_PATTERN = Pattern.compile(
            "^(?=.{1,254}$)(?=.{1,64}@)[a-zA-Z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-zA-Z0-9!#$%&'*+/=?^_`{|}~-]+)*"
                    + "@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$");

    /**
     * Refuses a blank contact address; the address is the contact's required key
     * @param email the address
     */
    private static void checkEmailPresent(String email) {
        if (StringUtils.isBlank(email)) {
            throw new IllegalArgumentException("A contact needs an e-mail address");
        }
    }

    /**
     * Refuses a contact address that is blank or that the contact form would refuse ({@link #FORM_EMAIL_PATTERN})
     * @param email the address
     */
    private static void checkEmail(String email) {
        checkEmailPresent(email);
        if (!FORM_EMAIL_PATTERN.matcher(email).matches()) {
            throw new IllegalArgumentException("'" + email + "' is not an e-mail address");
        }
    }

    /**
     * Creates a new contact from the given template
     * @param contact the Contact template
     * @return the newly created contact
     */
    @Transactional
    public Contact createContact(Contact contact) {
        if (contact.isPersisted()) {
            throw new IllegalArgumentException("Cannot create contact with existing ID "
                    + contact.getId());
        }
        checkEmail(contact.getEmail());

        Contact original = findByEmail(contact.getEmail());
        if (original != null) {
            throw emailTaken(contact.getEmail());
        }

        Contact saved = saveEntity(contact);
        changeRecordService.record(ChangeKind.CONTACT, saved.getEmail(), ChangeAction.CREATED, null);
        return saved;
    }

    private static IllegalArgumentException emailTaken(String email) {
        return new IllegalArgumentException("Contact with email " + email + " already exists");
    }

    /**
     * Imports a new contact from the given template in a new transaction
     * @param contact the Contact template
     * @return the newly created contact
     * @noinspection all
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Contact importContact(Contact contact) {
        return changeActors.asImport(() -> createContact(contact));
    }

    /**
     * Updates an existing contact from the given template
     * @param contact the Contact template
     * @return the newly created contact
     */
    @Transactional
    public Contact updateContact(Contact contact) {
        Contact original = findById(contact.getId());
        if (original == null) {
            throw new IllegalArgumentException("Contact with ID " + contact.getId() + " does not exists");
        }
        // The format is checked only when the address changes, so a contact stored with an address the form would
        // refuse (older data) can still have its name or language edited
        if (Objects.equals(original.getEmail(), contact.getEmail())) {
            checkEmailPresent(contact.getEmail());
        } else {
            checkEmail(contact.getEmail());
            // Asked before the new address is set on the contact: the query would flush it, and the database's unique
            // key would refuse it without a reason. The look-up ignores case, so it can find the contact itself
            Contact taken = findByEmail(contact.getEmail());
            if (taken != null && !taken.getId().equals(original.getId())) {
                throw emailTaken(contact.getEmail());
            }
        }

        Map<String, Object> changes = changesOf(original, contact);
        String emailBefore = original.getEmail();

        original.setEmail(contact.getEmail());
        original.setName(contact.getName());
        original.setLanguage(contact.getLanguage());

        Contact saved = saveEntity(original);
        if (!changes.isEmpty()) {
            changeRecordService.record(ChangeKind.CONTACT, emailBefore, ChangeAction.UPDATED, changes);
        }
        return saved;
    }

    /**
     * Deletes the contact with the given ID and takes it off every mailing list that holds it. The link is kept on
     * the list's side only, so without that the database would refuse the delete.
     * @param id the ID of the contact to delete
     * @return if the contact was deleted
     * @noinspection all
     */
    @Transactional
    public boolean deleteContact(Integer id) {
        Contact original = findById(id);
        if (original != null) {
            List<MailingList> mailingLists = em.createNamedQuery("MailingList.findByContact", MailingList.class)
                    .setParameter("contact", original)
                    .getResultList();
            for (MailingList mailingList : mailingLists) {
                mailingList.getContacts().removeIf(c -> c.getId().equals(original.getId()));
                changeRecordService.record(ChangeKind.MAILING_LIST, mailingList.getMailingListId(),
                        ChangeAction.UPDATED,
                        ChangeRecordService.membership("contacts", List.of(original.getEmail()), List.of()));
            }
            changeRecordService.record(ChangeKind.CONTACT, original.getEmail(), ChangeAction.DELETED, null);
            remove(original);
            log.info("Deleted contact " + original.getId() + ", taken off " + mailingLists.size() + " mailing lists");
            return true;
        }
        return false;
    }

}
