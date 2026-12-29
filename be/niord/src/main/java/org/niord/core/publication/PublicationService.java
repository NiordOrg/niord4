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

package org.niord.core.publication;

import org.springframework.stereotype.Service;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.db.CriteriaHelper;
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainLookupService;
import org.niord.core.message.*;
import org.niord.core.service.BaseService;
import org.niord.model.message.Status;
import org.niord.model.search.PagedSearchResultVo;
import org.slf4j.Logger;

import jakarta.persistence.NoResultException;
import jakarta.inject.Inject;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.*;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.stream.Collectors;

import static org.niord.core.publication.vo.PublicationMainType.PUBLICATION;
import static org.niord.core.publication.vo.PublicationMainType.TEMPLATE;
import static org.niord.model.message.Status.PUBLISHED;

/**
 * Business interface for accessing the publications of the old model.
 * <p>
 * The rows are read, and {@link #updateRecordingPublications} keeps the message tag of one that is still recording.
 * {@link #createPublication} and {@link #updatePublication} serve the {@code publication-import} batch job alone: no
 * REST address makes or changes an old publication.
 */
@Service
@SuppressWarnings("unused")
public class PublicationService extends BaseService {

    private static final String PHASE_MESSAGE_STATUS_CHANGE = "msg-status-change";

    /**
     * The message tag filter is only ever evaluated for messages that is PUBLISHED or was PUBLISHED (status changes),
     * hence, the filter below will add all messages that gets published after recording starts, but not remove
     * them again.
     */
    private static final String DEFAULT_MESSAGE_TAG_FILTER
            = "data.phase == 'msg-status-change' && (msg.status == Status.PUBLISHED || data.isIncluded)";

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PublicationService.class);

    @Inject
    PublicationCategoryService publicationCategoryService;

    @Inject
    DomainLookupService domainLookupService;

    @Inject
    MessageTagService messageTagService;

    @Inject
    MessageScriptFilterService messageScriptFilterService;

    /**
     * Returns the publication with the given publication ID
     *
     * @param publicationId the publication ID
     * @return the publication with the given publication ID or null if not found
     * @throws jakarta.persistence.PersistenceException if the look-up fails: a failure is not reported as "not found"
     */
    public Publication findByPublicationId(String publicationId) {
        try {
            return em.createNamedQuery("Publication.findByPublicationId", Publication.class)
                    .setParameter("publicationId", publicationId)
                    .getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Returns the publications with the given database IDs
     *
     * @param ids the database IDs
     * @return the publications with the database IDs
     */
    public List<Publication> findByIds(List<Integer> ids) {

        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }

        List<Publication> publications = em.createNamedQuery("Publication.findByIds", Publication.class)
                .setParameter("ids", ids)
                .getResultList();

        // Sort the result according to the order of the publications in the ID list
        publications.sort(Comparator.comparingInt(m -> ids.indexOf(m.getId())));

        return publications;
    }

    /**
     * Returns the publications with the database IDs
     *
     * @param publicationIds the database IDs
     * @return the publications with the IDs
     */
    public List<Publication> findByPublicationIds(String... publicationIds) {

        if (publicationIds == null || publicationIds.length == 0) {
            return Collections.emptyList();
        }

        Set<String> idSet = new HashSet<>(Arrays.asList(publicationIds));
        return em.createNamedQuery("Publication.findByPublicationIds", Publication.class)
                .setParameter("publicationIds", idSet)
                .getResultList();
    }

    /**
     * Returns the publications with the given template
     *
     * @param templateId the template publication ID
     * @return the publications with the given template
     */
    public List<Publication> findByTemplateId(String templateId) {
        return em.createNamedQuery("Publication.findByTemplateId", Publication.class)
                .setParameter("templateId", templateId)
                .getResultList();
    }

    /**
     * Returns the message-recording publications
     *
     * @param series the message series to find recording publications fro
     * @return the message-recording publications
     */
    public List<Publication> findRecordingPublications(MessageSeries series) {
        return em.createNamedQuery("Publication.findRecordingPublications", Publication.class)
                .setParameter("series", series)
                .getResultList();
    }

    /**
     * Searches for publications matching the given search parameters
     *
     * @param params the search parameters
     * @return the search result
     */
    public PagedSearchResultVo<Publication> searchPublications(PublicationSearchParams params) {

        PagedSearchResultVo<Publication> result = new PagedSearchResultVo<>();

        try {

            List<Integer> pagedPublicationIds = searchPagedPublicationIds(params, result);

            // Fetch the publications
            List<Publication> publications = findByIds(pagedPublicationIds);
            result.setData(publications);
            result.updateSize();

        } catch (Exception e) {
            log.error("Error performing search " + params + ": " + e, e);
        }

        return result;
    }

    /**
     * Searches for a page of publication IDs matching the given search parameters
     * Will also update the search result with the total number of matches
     *
     * @param params the search parameters
     * @param result the result structure to update with the total number of matches
     * @return a page of publication IDs matching the given search parameters
     */
    @SuppressWarnings("all")
    public List<Integer> searchPagedPublicationIds(
            PublicationSearchParams params,
            PagedSearchResultVo<Publication> result) {

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Tuple> tupleQuery = cb.createTupleQuery();

        Root<Publication> publicationRoot = tupleQuery.from(Publication.class);

        // Build the predicate
        CriteriaHelper<Tuple> criteriaHelper = CriteriaHelper.initWithTupleQuery(em);

        // Match the main type
        criteriaHelper.equals(publicationRoot.get("mainType"), params.getMainType());

        // Match the file type
        criteriaHelper.equals(publicationRoot.get("type"), params.getType());

        // Match the status
        if (params.getStatuses() != null && !params.getStatuses().isEmpty()) {
            criteriaHelper.in(publicationRoot.get("status"), params.getStatuses());
        }

        // Match the title
        if (StringUtils.isNotBlank(params.getTitle())) {
            Join<Publication, PublicationDesc> descs = publicationRoot.join("descs", JoinType.LEFT);
            criteriaHelper.like(descs.get("title"), params.getTitle());

            // Optionally, match the language
            if (StringUtils.isNotBlank(params.getLanguage())) {
                criteriaHelper.equals(descs.get("lang"), params.getLanguage());
            }
        }

        // Match the category
        Join<Publication, PublicationCategory> typeJoin = publicationRoot.join("category", JoinType.LEFT);
        if (StringUtils.isNotBlank(params.getCategory())) {
            criteriaHelper.equals(typeJoin.get("categoryId"), params.getCategory());
        }

        // Match the publish flag of the category
        if (params.getPublished() != null) {
            criteriaHelper.equals(typeJoin.get("publish"), params.getPublished());
        }

        // Match the domain
        if (StringUtils.isNotBlank(params.getDomain())) {
            Join<Publication, Domain> domainJoin = publicationRoot.join("domain", JoinType.LEFT);
            criteriaHelper.add(cb.or(
                    cb.isNull(publicationRoot.get("domain")),
                    cb.equal(domainJoin.get("domainId"), params.getDomain()))
            );
        }

        // Match the message publication category
        criteriaHelper.equals(publicationRoot.get("messagePublication"), params.getMessagePublication());

        // Filter by dates
        if (params.getFrom() != null || params.getTo() != null) {
            Date from = params.getFrom(); //TimeUtils.resetTime(params.getFrom());
            Date to = params.getTo(); //TimeUtils.endOfDay(params.getTo());
            criteriaHelper.overlaps(publicationRoot.get("publishDateFrom"), publicationRoot.get("publishDateTo"), from, to);
        }

        // Compute the sort order
        List<Order> sortOrders = new ArrayList<>();
        sortOrders.add(cb.asc(typeJoin.get("priority")));
        sortOrders.add(cb.desc(publicationRoot.get("publishDateFrom")));

        // Select ID field + fields used for sorting
        List<Selection<?>> fields = new ArrayList<>();
        fields.add(publicationRoot.get("id"));
        fields.add(typeJoin.get("priority"));
        fields.add(publicationRoot.get("publishDateFrom"));
        Selection[] f = fields.toArray(new Selection<?>[fields.size()]);

        // Complete the query
        tupleQuery.multiselect(f)
                .distinct(true)
                .where(criteriaHelper.where())
                .orderBy(sortOrders);

        // Execute the query
        List<Tuple> totalResult = em
                .createQuery(tupleQuery)
                .getResultList();

        // Register the total result
        result.setTotal(totalResult.size());

        List<Integer> publicationIds = totalResult.stream()
                .map(t -> (Integer) t.get(0))
                .collect(Collectors.toList());

        // Extract and return the paged sub-list
        int startIndex = Math.min(publicationIds.size(), params.getPage() * params.getMaxSize());
        int endIndex = Math.min(publicationIds.size(), startIndex + params.getMaxSize());
        return publicationIds.subList(startIndex, endIndex);
    }

    /**
     * Returns the list of publications
     * @return the list of publications
     */
    public List<Publication> getPublications() {
        return getAll(Publication.class);
    }

    /**
     * Saves the publication and returns the persisted publication
     * @param publication the publication to save
     * @return the persisted publication
     */
    private Publication savePublication(Publication publication) {

        // Update the publication ID and repoPath
        publication.checkPublicationId();

        return saveEntity(publication);
    }

    /**
     * Updates the publication data from the publication template
     * @param publication the publication to update
     * @return the updated publication
     */
    @Transactional
    public Publication updatePublication(Publication publication) {
        Publication original = findByPublicationId(publication.getPublicationId());
        if (original == null) {
            throw new IllegalArgumentException("Cannot update non-existing publication "
                    + publication.getPublicationId());
        }

        // Substitute related entities with the persisted ones
        updateRelatedEntities(publication);

        // Copy the publication data
        original.updatePublication(publication);

        // If this is a template, update all publications based on this template
        if (original.getMainType() == TEMPLATE) {
            findByTemplateId(original.getPublicationId()).forEach(this::updateFromTemplate);
        } else if (original.getTemplate() != null) {
            // Let the template override any changes
            updateFromTemplate(original);
        }

        return savePublication(original);
    }

    /**
     * Creates a new publication based on the publication template
     * @param publication the publication to create
     * @return the created publication
     */
    @Transactional
    public Publication createPublication(Publication publication) {
        if (!publication.isNew()) {
            throw new IllegalArgumentException("Cannot create publication with existing ID "
                    + publication.getId());
        }

        // The publication ID names the publication's repository folder. An ID that is already taken is refused
        // here, with a sentence, and not at the commit, where the unique constraint would first fire.
        if (StringUtils.isNotBlank(publication.getPublicationId())
                && findByPublicationId(publication.getPublicationId()) != null) {
            throw new IllegalArgumentException("A publication with this publication ID already exists");
        }

        // Substitute related entities with the persisted ones
        updateRelatedEntities(publication);

        // If the publication has an associated template, update from the template
        if (publication.getMainType() == PUBLICATION && publication.getTemplate() != null) {
            updateFromTemplate(publication);
        }

        return savePublication(publication);
    }

    /** Substitute related entities with the persisted ones **/
    private void updateRelatedEntities(Publication publication) {
        // Substitute the template with the persisted on
        if (publication.getTemplate() != null) {
            publication.setTemplate(findByPublicationId(publication.getTemplate().getPublicationId()));
        }

        // Substitute the publication category with the persisted on
        if (publication.getCategory() != null) {
            publication.setCategory(publicationCategoryService.findByCategoryId(publication.getCategory().getCategoryId()));
        }

        // Substitute the domain with the persisted on
        if (publication.getDomain() != null) {
            publication.setDomain(domainLookupService.findByDomainId(publication.getDomain().getDomainId()));
        }

        // Substitute the message tag with the persisted on
        if (publication.getMessageTag() != null) {
            publication.setMessageTag(messageTagService.findTag(publication.getMessageTag().getTagId()));
        }
    }

    /** Updates the publication from its template */
    private void updateFromTemplate(Publication publication) {
        if (publication.getMainType() == PUBLICATION && publication.getTemplate() != null) {
            PublicationTemplateUpdateCtx ctx = new PublicationTemplateUpdateCtx(publication, messageTagService);
            publication.updateFromTemplate(ctx);
        }
    }

    /**
     * Check if the message should be assigned to the associated message tag of the recording publication
     * @param publication the publication
     * @param message the message
     * @param phase the phase
     */
    private void checkMessageForRecordingPublication(Publication publication, Message message, String phase) {

        MessageTag tag = publication.getMessageTag();
        boolean isIncluded = tag.getMessages().contains(message);

        // "data" parameter for the message tag filter function
        Map<String, Object> data = new HashMap<>();
        data.put("phase", phase);
        data.put("isIncluded", isIncluded);

        // Determine the message tag filter to test
        String messageTagFilter = StringUtils.defaultIfBlank(
                publication.getMessageTagFilter(),
                DEFAULT_MESSAGE_TAG_FILTER);

        // Check if the message should be included in the associated message tag
        boolean includeMessage = messageScriptFilterService.includeMessage(messageTagFilter, message, data);

        if (includeMessage && !isIncluded) {
            tag.getMessages().add(message);
            tag.updateMessageCount();
            log.info("Added message " + message.getUid() + " to tag: " + tag.getName());
        } else if (!includeMessage && isIncluded) {
            tag.getMessages().remove(message);
            tag.updateMessageCount();
            log.info("Removed message " + message.getUid() + " from tag: " + tag.getName());
        }
    }

    /**
     * Will update all message tags for publications in the RECORDING status
     * @param message the message to update recording publications for
     * @param prevStatus the previous status
     */
    public void updateRecordingPublications(Message message, Status prevStatus) {

        // Only process message that either enters or leaves the PUBLISHED status
        if (message.getStatus() != PUBLISHED && prevStatus != PUBLISHED) {
            return;
        }

        // Find publications that are recording messages, and check them against their filter
        for (Publication publication : findRecordingPublications(message.getMessageSeries())) {
            checkMessageForRecordingPublication(publication, message, PHASE_MESSAGE_STATUS_CHANGE);
        }
    }
}
