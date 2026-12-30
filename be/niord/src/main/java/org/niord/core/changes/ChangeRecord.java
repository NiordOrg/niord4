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

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.niord.core.db.JpaJsonAttributeConverter;
import org.niord.core.model.BaseEntity;
import org.niord.core.publication.series.ActorKind;

import java.time.Instant;
import java.util.Map;

/**
 * Who changed what, and when: one row per change of a setting, a mailing list, a contact, a domain, a message series,
 * a user or a firing schedule or period. Written by {@link ChangeRecordService} only, and never changed.
 * <p>
 * The user, the domain and the changed thing are stored as text and not as references, so a row outlives all three.
 * Publications have a trail of their own, {@code IssueAuditEntry}, and messages and script resources their history.
 */
@Entity
@Immutable
@Table(indexes = @Index(name = "ChangeRecord_object_idx", columnList = "kind, objectKey, created"))
public class ChangeRecord extends BaseEntity<Integer> {

    @Column(nullable = false)
    private Instant created;

    /** The login of the person, or null when no person is known */
    private String username;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "varchar(255)")
    private ActorKind actorKind;

    /** The domain the person worked in, or null */
    private String domainId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "varchar(255)")
    private ChangeKind kind;

    /** The id people know the thing by, as it was before the change */
    @Column(nullable = false)
    private String objectKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "varchar(255)")
    private ChangeAction action;

    /** The old and the new value of what changed, or null */
    @Column(columnDefinition = "TEXT")
    @Convert(converter = JpaJsonAttributeConverter.class)
    private Object detail;

    /** For JPA */
    protected ChangeRecord() {
    }

    ChangeRecord(ChangeActors.Actor actor, String domainId, ChangeKind kind, String objectKey, ChangeAction action,
                 Map<String, Object> detail) {
        this.created = Instant.now();
        this.username = actor.username();
        this.actorKind = actor.kind();
        this.domainId = domainId;
        this.kind = kind;
        this.objectKey = objectKey;
        this.action = action;
        this.detail = detail == null || detail.isEmpty() ? null : detail;
    }

    public Instant getCreated() {
        return created;
    }

    public String getUsername() {
        return username;
    }

    public ActorKind getActorKind() {
        return actorKind;
    }

    public String getDomainId() {
        return domainId;
    }

    public ChangeKind getKind() {
        return kind;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public ChangeAction getAction() {
        return action;
    }

    public Object getDetail() {
        return detail;
    }
}
