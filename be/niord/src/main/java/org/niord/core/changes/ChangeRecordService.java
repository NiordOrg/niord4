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
import jakarta.persistence.FlushModeType;
import org.niord.core.domain.Domain;
import org.niord.core.domain.DomainService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Writes the {@link ChangeRecord}s. It only adds rows: there is no method to change or delete one.
 * <p>
 * The services that make the changes call it, not the REST classes, so an import is recorded too. A caller passes no
 * password, only that one was set.
 */
@Service
public class ChangeRecordService {

    private static final Logger log = LoggerFactory.getLogger(ChangeRecordService.class);

    private static final ObjectMapper JSON = JsonMapper.builderWithJackson2Defaults()
            .configure(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, false)
            .build();

    private final EntityManager em;

    private final ChangeActors changeActors;

    /** Asked for when needed: the domain service itself records its changes here */
    private final ObjectProvider<DomainService> domainService;

    private final TransactionTemplate ownTransaction;

    ChangeRecordService(EntityManager em, ChangeActors changeActors, ObjectProvider<DomainService> domainService,
                        PlatformTransactionManager transactionManager) {
        this.em = em;
        this.changeActors = changeActors;
        this.domainService = domainService;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Records a change in the change's own transaction, which must exist: both are stored, or neither.
     *
     * @param kind      the kind of the changed thing
     * @param objectKey the id people know it by
     * @param action    what was done
     * @param detail    the values, or null
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(ChangeKind kind, String objectKey, ChangeAction action, Map<String, Object> detail) {
        insert(kind, objectKey, action, detail);
    }

    /**
     * Records an update in the change's own transaction, with the old and the new value of each field that differs. An
     * update that changed nothing is not recorded.
     *
     * @param kind      the kind of the changed thing
     * @param objectKey the id people know it by, as it was before the change
     * @param before    the fields before the change
     * @param after     the fields after it
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordUpdate(ChangeKind kind, String objectKey, Map<String, Object> before,
                             Map<String, Object> after) {
        Map<String, Object> changes = changes(valuesOf(before), valuesOf(after));
        if (!changes.isEmpty()) {
            insert(kind, objectKey, ChangeAction.UPDATED, changes);
        }
    }

    /**
     * Records a change that is already made outside the database, in Keycloak, in a transaction of its own: nothing
     * takes the change back, so neither does a failure of the caller's transaction. When the record cannot be stored,
     * the log gets the same facts, and the caller goes on: the change must not be reported as failed.
     *
     * @param kind      the kind of the changed thing
     * @param objectKey the id people know it by
     * @param action    what was done
     * @param detail    the values, or null
     */
    public void recordMade(ChangeKind kind, String objectKey, ChangeAction action, Map<String, Object> detail) {
        try {
            ownTransaction.executeWithoutResult(status -> insert(kind, objectKey, action, detail));
        } catch (RuntimeException e) {
            log.error("The record of a change is not stored: {} {} {} by {}, {}", kind, objectKey, action,
                    changeActors.label(), detail, e);
        }
    }

    private void insert(ChangeKind kind, String objectKey, ChangeAction action, Map<String, Object> detail) {
        ChangeActors.Actor actor = changeActors.current();
        String domainId = actor.domainId() != null ? actor.domainId() : currentDomainId();
        em.persist(new ChangeRecord(actor, domainId, kind, objectKey, action, detail));
    }

    /**
     * The domain the caller works in. The look-up does not flush the change being recorded: what the database refuses
     * is then answered where it was answered without the record.
     */
    private String currentDomainId() {
        FlushModeType flushMode = em.getFlushMode();
        em.setFlushMode(FlushModeType.COMMIT);
        try {
            Domain domain = domainService.getObject().currentDomain();
            return domain == null ? null : domain.getDomainId();
        } finally {
            em.setFlushMode(flushMode);
        }
    }

    /**
     * The fields of a value object, or of a map, as a record's detail holds them: plain JSON values that no later
     * change of the source reaches. Taken before a change, they are the old values of the record.
     *
     * @param source the value object
     * @return its fields, in a new map
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> valuesOf(Object source) {
        return JSON.readValue(JSON.writeValueAsString(source), LinkedHashMap.class);
    }

    /**
     * What a list of receivers got and lost, never the whole list
     *
     * @param field  the name of the list
     * @param before the receivers before the change
     * @param after  the receivers after it
     * @return the change as a detail, empty when there is none
     */
    public static Map<String, Object> membership(String field, Collection<String> before, Collection<String> after) {
        Map<String, Object> change = new LinkedHashMap<>();
        List<String> added = after.stream().filter(member -> !before.contains(member)).distinct().sorted().toList();
        List<String> removed = before.stream().filter(member -> !after.contains(member)).distinct().sorted().toList();
        if (!added.isEmpty()) {
            change.put("added", added);
        }
        if (!removed.isEmpty()) {
            change.put("removed", removed);
        }
        return change.isEmpty() ? Map.of() : Map.of(field, change);
    }

    /** The fields whose value differs, each with its old value as {@code from} and its new one as {@code to} */
    static Map<String, Object> changes(Map<String, Object> before, Map<String, Object> after) {
        Set<String> fields = new LinkedHashSet<>(before.keySet());
        fields.addAll(after.keySet());
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String field : fields) {
            if (!Objects.equals(before.get(field), after.get(field))) {
                changes.put(field, change(before.get(field), after.get(field)));
            }
        }
        return changes;
    }

    /**
     * An old and a new value, as a record's detail holds them
     *
     * @param from the old value, or null
     * @param to   the new value, or null
     * @return the two, named {@code from} and {@code to}
     */
    public static Map<String, Object> change(Object from, Object to) {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("from", from);
        change.put("to", to);
        return change;
    }
}
