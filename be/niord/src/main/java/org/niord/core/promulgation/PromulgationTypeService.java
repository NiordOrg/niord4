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

package org.niord.core.promulgation;

import org.springframework.stereotype.Service;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.bootstrap.BootstrapRun;
import org.niord.core.bootstrap.Given;
import org.niord.core.db.CriteriaHelper;
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainService;
import org.niord.core.message.Message;
import org.niord.core.message.MessageSeries;
import org.niord.core.message.vo.SystemMessageVo;
import org.niord.core.service.BaseService;
import org.niord.core.web.NiordWebException;
import org.niord.model.message.Type;
import org.slf4j.Logger;

import jakarta.persistence.NoResultException;
import jakarta.persistence.criteria.*;
import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Manages the promulgation types.
 * <p>
 * Niord sports a plug-in architecture where promulgation services (such as MailingListPromulgationService,
 * NavtexPromulgationService, etc.) all register with the {@linkplain PromulgationManager}.
 * <p>
 * Each promulgation service is associated with a list of promulgation types, as defined by the
 * {@linkplain PromulgationType} class.
 * As an example, there may be "NAVTEX-DK" and "NAVTEX-GL" types managed by NAVTEX promulgation service.
 * <p>
 * In turn, messages are associated with a list of {@linkplain BaseMessagePromulgation}-derived entities that
 * are each tied to a promulgation type.
 */
@Service
public class PromulgationTypeService extends BaseService {

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PromulgationTypeService.class);

    private final DomainService domainService;

    PromulgationTypeService(DomainService domainService) {
        this.domainService = domainService;
    }

    /**
     * Returns all promulgation types
     * @return all promulgation types
     */
    public List<PromulgationType> getAll() {
        return em.createNamedQuery("PromulgationType.findAll", PromulgationType.class)
                .getResultList();
    }

    /**
     * Returns all active promulgation types
     * @return all active promulgation types
     */
    public List<PromulgationType> getActive() {
        return em.createNamedQuery("PromulgationType.findActive", PromulgationType.class)
                .getResultList();
    }

    /**
     * Returns the list of active promulgation types for the current domain
     * @param messageType optionally specify a message type that must be matched by the promulgation types
     * @return the list of active promulgation types
     */
    @SuppressWarnings("all")
    public List<PromulgationType> getActivePromulgationTypes(Type messageType) {

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<PromulgationType> typeQuery = cb.createQuery(PromulgationType.class);
        Root<PromulgationType> typeRoot = typeQuery.from(PromulgationType.class);
        CriteriaHelper<PromulgationType> criteriaHelper = new CriteriaHelper<>(cb, typeQuery);

        // Only active promulgation types
        criteriaHelper.add(cb.equal(typeRoot.get("active"), true));

        // Filter on domain
        Domain domain = domainService.currentDomain();
        if (domain != null) {
            Join<PromulgationType, Domain> domainJoin = typeRoot.join("domains", JoinType.LEFT);
            criteriaHelper.equals(domainJoin.get("domainId"), domain.getDomainId());
        }

        // If specified, filter on message type
        /**
         * Hibernate seems to be buggy in its handling of element-collections, so, we filter in code. See e.g.
         * https://hibernate.atlassian.net/browse/HHH-6686
         *
        if (messageType != null) {
            Expression<Collection<Type>> types = typeRoot.get("messageTypes");
            criteriaHelper.add(cb.or(
                    cb.isEmpty(types),
                    cb.isMember(messageType, types)));
        }
         **/

        // Complete the query
        typeQuery.select(typeRoot)
                .distinct(true)
                .where(criteriaHelper.where())
                .orderBy(cb.asc(typeRoot.get("priority")));

        // Execute the query and update the search result
        return em.createQuery(typeQuery)
                .getResultList().stream()

                // See Hibernate comment above - filter on message types in code for now
                .filter(pt -> messageType == null ||
                        pt.getMessageTypes().isEmpty() ||
                        pt.getMessageTypes().contains(messageType))
                .collect(Collectors.toList());
    }

    /**
     * Returns the list of active promulgation types for the given service ID and message
     * @param serviceId the promulgation service ID
     * @param message the message
     * @return the list of active promulgation types
     */
    @SuppressWarnings("all")
    public List<PromulgationType> getActivePromulgationTypes(String serviceId, Message message) {

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<PromulgationType> typeQuery = cb.createQuery(PromulgationType.class);
        Root<PromulgationType> typeRoot = typeQuery.from(PromulgationType.class);
        CriteriaHelper<PromulgationType> criteriaHelper = new CriteriaHelper<>(cb, typeQuery);

        // Only active promulgation types
        criteriaHelper.add(cb.equal(typeRoot.get("active"), true));

        // Filter on promulgation service ID
        criteriaHelper.add(cb.equal(typeRoot.get("serviceId"), serviceId));

        // Filter on domain and message series
        Join<PromulgationType, Domain> domainJoin = typeRoot.join("domains", JoinType.LEFT);
        Join<PromulgationType, MessageSeries> seriesJoin = domainJoin.join("messageSeries", JoinType.LEFT);
        criteriaHelper.equals(seriesJoin.get("seriesId"), message.getMessageSeries().getSeriesId());

        // If specified, filter on message type
        /**
         * Hibernate seems to be buggy in its handling of element-collections, so, we filter in code. See e.g.
         * https://hibernate.atlassian.net/browse/HHH-6686
         *
        Expression<Collection<Type>> types = typeRoot.get("messageTypes");
        criteriaHelper.add(cb.or(
                cb.isEmpty(types),
                cb.isMember(message.getType(), types)));
         **/

        // Complete the query
        typeQuery.select(typeRoot)
                .distinct(true)
                .where(criteriaHelper.where())
                .orderBy(cb.asc(typeRoot.get("priority")));

        // Execute the query and update the search result
        return em.createQuery(typeQuery)
                .getResultList().stream()

                // See Hibernate comment above - filter on message types in code for now
                .filter(pt -> pt.getMessageTypes().isEmpty() ||
                        pt.getMessageTypes().contains(message.getType()))
                .collect(Collectors.toList());
    }

    /**
     * Returns the list of active promulgation types of the domains that hold the message series, whatever the current
     * domain is: an import and an integration have none.
     * @param series the message series
     * @param messageType optionally specify a message type that must be matched by the promulgation types
     * @return the list of active promulgation types, in priority order
     */
    public List<PromulgationType> getActivePromulgationTypesOfSeries(MessageSeries series, Type messageType) {
        return em.createQuery("select pt from PromulgationType pt where pt.active = true and exists ("
                        + "select 1 from pt.domains d join d.messageSeries ms where ms.seriesId = :seriesId)"
                        + " order by pt.priority", PromulgationType.class)
                .setParameter("seriesId", series.getSeriesId())
                .getResultList().stream()
                .filter(pt -> messageType == null ||
                        pt.getMessageTypes().isEmpty() ||
                        pt.getMessageTypes().contains(messageType))
                .collect(Collectors.toList());
    }

    /**
     * Returns whether the promulgation type is active in a domain that holds the message series. The message types of
     * the promulgation type are not asked about: a draft may change its type while it has promulgations.
     * @param typeId the promulgation type ID
     * @param seriesId the message series ID
     * @return whether the promulgation type is active for the message series
     */
    public boolean isActiveForMessageSeries(String typeId, String seriesId) {
        return em.createQuery("select count(pt) from PromulgationType pt join pt.domains d join d.messageSeries ms"
                        + " where pt.active = true and pt.typeId = :typeId and ms.seriesId = :seriesId", Long.class)
                .setParameter("typeId", typeId)
                .setParameter("seriesId", seriesId)
                .getSingleResult() > 0;
    }

    /**
     * Returns the list of promulgation types for the given message
     * @return the list of promulgation types for the given message
     */
    public List<PromulgationType> getPromulgationTypes(SystemMessageVo message) {
        return getPromulgationTypes(message, false);
    }

    /**
     * Returns the list of promulgation types for the given message
     * @return the list of promulgation types for the given message
     */
    public List<PromulgationType> getPromulgationTypes(SystemMessageVo message, boolean onlyPromulgating) {

        if (message.getPromulgations() == null) {
            return Collections.emptyList();
        }

        Set<String> typeIds = message.getPromulgations().stream()
                .filter(p -> p.isPromulgate() || !onlyPromulgating)
                .map(p -> p.getType().getTypeId())
                .collect(Collectors.toSet());
        if (typeIds.isEmpty()) {
            return Collections.emptyList();
        } else {
            return em.createNamedQuery("PromulgationType.findByTypeIds", PromulgationType.class)
                    .setParameter("typeIds", typeIds)
                    .getResultList();
        }
    }

    /**
     * Returns the promulgation type with the given ID. Returns null if not found.
     * <p>
     * Only "not found" is answered with null. The query flushes the session's pending changes first, and a
     * failure of that flush, or of the query, is thrown to the caller as it is.
     * @param typeId the promulgation type ID
     * @return the promulgation type with the given ID
     */
    public PromulgationType getPromulgationType(String typeId) {
        try {
            return  em.createNamedQuery("PromulgationType.findByTypeId", PromulgationType.class)
                    .setParameter("typeId", typeId)
                    .getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Creates a new promulgation type
     * @param type the template for the new promulgation type
     * @return the newly created promulgation type
     */
    @Transactional
    public PromulgationType createPromulgationType(PromulgationType type) {
        PromulgationType original = getPromulgationType(type.getTypeId());
        if (original != null) {
            throw new IllegalArgumentException("Promulgation type already exists: " + type.getTypeId());
        }

        log.info("Creating new promulgation type " + type.getTypeId());

        // Update the domain references with the persisted ones
        type.setDomains(domainService.persistedDomains(type.getDomains()));

        return saveEntity(type);
    }

    /**
     * Updates the given promulgation type
     * @param type the template for the updated promulgation type
     * @return the updated promulgation type
     */
    @Transactional
    public PromulgationType updatePromulgationType(PromulgationType type) {

        PromulgationType original = getPromulgationType(type.getTypeId());
        if (original == null) {
            throw new IllegalArgumentException("Non-existing promulgation type " + type.getTypeId());
        }

        log.info("Updating promulgation type " + type.getTypeId());

        original.setName(type.getName());
        original.setActive(type.isActive());
        original.setRequirement(type.getRequirement());
        original.setPriority(type.getPriority());
        original.setLanguage(StringUtils.defaultIfBlank(type.getLanguage(), null));

        // Update the domain references with the persisted ones
        original.setDomains(domainService.persistedDomains(type.getDomains()));

        original.getMessageTypes().clear();
        original.getMessageTypes().addAll(type.getMessageTypes());

        original.getScriptResourcePaths().clear();
        original.getScriptResourcePaths().addAll(type.getScriptResourcePaths());

        return saveEntity(original);
    }

    /**
     * Replaces in a promulgation type an earlier archive of the bootstrap run created the values the later archive's
     * type gives, within the first bootstrap's rule (docs/code-data-config-plan.md §7.2): the name, the service, the
     * priority, the active flag, the requirement and the language, when the file gives them ({@code given}: the
     * priority and the active flag cannot tell a value left out from one given) and they differ, a value the earlier
     * archive left empty filled; the message types and the script paths, when the file gives them (an explicit empty
     * list included, which empties them) and they differ; and the domains it is not linked to are added, each once. A
     * value the file leaves out is kept, and no domain link is removed. The type is saved only when something
     * changed. The outcome is returned for the job log: what was added, what was replaced, and each domain no row
     * carries.
     *
     * @param original the promulgation type, as an earlier archive of the run created it
     * @param from     the later archive's promulgation type
     * @param given    which fields the later archive's item gives
     * @return what was added, replaced and kept
     * @throws IllegalStateException when there is no {@code given}: the job fails
     */
    @Transactional
    public BootstrapRun.Additions replaceValues(PromulgationType original, PromulgationType from, Given given) {
        if (given == null) {
            throw new IllegalStateException("Promulgation type " + from.getTypeId() + ": the first bootstrap's rule "
                    + "needs to know which fields the later archive gives, and the reader set none");
        }
        PromulgationType type = getPromulgationType(original.getTypeId());
        if (type == null) {
            throw new IllegalArgumentException("Non-existing promulgation type " + original.getTypeId());
        }
        List<String> added = new ArrayList<>();
        List<String> replaced = new ArrayList<>();
        if (given.has("name") && !Objects.equals(type.getName(), from.getName())) {
            replaced.add(BootstrapRun.Additions.change("the name", type.getName(), from.getName()));
            type.setName(from.getName());
        }
        if (given.has("serviceId") && !Objects.equals(type.getServiceId(), from.getServiceId())) {
            replaced.add(BootstrapRun.Additions.change("the service", type.getServiceId(), from.getServiceId()));
            type.setServiceId(from.getServiceId());
        }
        if (given.has("priority") && type.getPriority() != from.getPriority()) {
            replaced.add(BootstrapRun.Additions.change("the priority", type.getPriority(), from.getPriority()));
            type.setPriority(from.getPriority());
        }
        if (given.has("active") && type.isActive() != from.isActive()) {
            replaced.add(BootstrapRun.Additions.change("the active flag", type.isActive(), from.isActive()));
            type.setActive(from.isActive());
        }
        if (given.has("requirement") && type.getRequirement() != from.getRequirement()) {
            replaced.add(BootstrapRun.Additions.change("the requirement", type.getRequirement(),
                    from.getRequirement()));
            type.setRequirement(from.getRequirement());
        }
        if (given.has("language") && !Objects.equals(type.getLanguage(), from.getLanguage())) {
            replaced.add(BootstrapRun.Additions.change("the language", type.getLanguage(), from.getLanguage()));
            type.setLanguage(from.getLanguage());
        }
        if (given.has("messageTypes")
                && !new HashSet<>(type.getMessageTypes()).equals(new HashSet<>(from.getMessageTypes()))) {
            replaced.add(BootstrapRun.Additions.change("the message types", new TreeSet<>(type.getMessageTypes()),
                    new TreeSet<>(from.getMessageTypes())));
            type.getMessageTypes().retainAll(from.getMessageTypes());
            type.getMessageTypes().addAll(from.getMessageTypes());
        }
        List<String> paths = new ArrayList<>(type.getScriptResourcePaths());
        if (given.has("scriptResourcePaths") && !paths.equals(new ArrayList<>(from.getScriptResourcePaths()))) {
            replaced.add(BootstrapRun.Additions.change("the script paths", paths,
                    new ArrayList<>(from.getScriptResourcePaths())));
            type.getScriptResourcePaths().clear();
            type.getScriptResourcePaths().addAll(from.getScriptResourcePaths());
        }
        // Checked against the links as they grow, so a domain the file lists twice is added once
        for (Domain domain : domainService.persistedDomains(from.getDomains())) {
            if (type.getDomains().stream().noneMatch(o -> Objects.equals(o.getDomainId(), domain.getDomainId()))) {
                type.getDomains().add(domain);
                added.add("domain " + domain.getDomainId());
            }
        }
        List<String> kept = new ArrayList<>();
        domainService.missingDomainIds(from.getDomains()).forEach(id -> kept.add("domain " + id + " not found"));
        if (!added.isEmpty() || !replaced.isEmpty()) {
            saveEntity(type);
        }
        return new BootstrapRun.Additions("Promulgation type " + type.getTypeId(), added, replaced, kept);
    }

    /**
     * Deletes the promulgation type with the given ID.
     * <p>
     * A type in use is refused with a 409 that names the uses: one that messages have a promulgation of, or that has
     * NAVTEX transmitters, SafetyNET areas or Twitter settings. The foreign keys to a type are NO ACTION, so without
     * the check the delete fails at the flush and answers 500 with no reason.
     * @param typeId the ID of the promulgation type to delete
     * @return if the promulgation type was deleted
     * @noinspection all
     */
    @Transactional
    public boolean deletePromulgationType(String typeId) {
        PromulgationType original = getPromulgationType(typeId);
        if (original != null) {
            refuseDeleteOfTypeInUse(original);
            remove(original);
            return true;
        }
        return false;
    }

    /**
     * Refuses the delete of a promulgation type that is in use
     *
     * @param type the promulgation type to delete
     */
    private void refuseDeleteOfTypeInUse(PromulgationType type) {
        long messages = countOfType("SELECT count(DISTINCT p.message) FROM BaseMessagePromulgation p WHERE p.type = :type",
                type);
        long transmitters = countOfType("SELECT count(t) FROM NavtexTransmitter t WHERE t.promulgationType = :type", type);
        long areas = countOfType("SELECT count(a) FROM SafetyNetArea a WHERE a.promulgationType = :type", type);
        long twitterSettings = countOfType("SELECT count(s) FROM TwitterSettings s WHERE s.promulgationType = :type", type);

        List<String> uses = new ArrayList<>();
        if (messages > 0) {
            uses.add(messages + (messages == 1 ? " message" : " messages"));
        }
        if (transmitters > 0) {
            uses.add(transmitters + (transmitters == 1 ? " NAVTEX transmitter" : " NAVTEX transmitters"));
        }
        if (areas > 0) {
            uses.add(areas + (areas == 1 ? " SafetyNET area" : " SafetyNET areas"));
        }
        if (twitterSettings > 0) {
            uses.add("its Twitter settings");
        }
        if (!uses.isEmpty()) {
            // Transmitters and areas can be deleted; a message's promulgation and Twitter settings cannot
            throw new NiordWebException("The promulgation type is in use: " + String.join("; ", uses)
                    + (messages > 0 || twitterSettings > 0
                            ? ". Make it inactive instead."
                            : ". Delete those first, or make it inactive instead."), 409);
        }
    }

    private long countOfType(String query, PromulgationType type) {
        return em.createQuery(query, Long.class).setParameter("type", type).getSingleResult();
    }
}
