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
package org.niord.core.message;

import org.apache.commons.lang3.StringUtils;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.Generated;
import org.niord.core.model.BaseEntity;
import org.niord.core.model.IndexedEntity;
import org.niord.model.DataFilter;
import org.niord.model.ILocalizable;
import org.niord.model.message.ReferenceDescVo;
import org.niord.model.message.ReferenceType;
import org.niord.model.message.ReferenceVo;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Defines a reference from one Message to another
 */
@Entity
@Table(indexes = {
        @Index(name = "reference_message_id_k", columnList="messageId")
})
@SuppressWarnings("unused")
public class Reference extends BaseEntity<Integer> implements ILocalizable<ReferenceDesc>, IndexedEntity {

    @NotNull
    @ManyToOne
    Message message;

    // The list order is owned by Message.references' @OrderColumn(name = "indexNo"); this property maps the same
    // column read-only, as Feature.indexNo does (see there): a writable copy shadows the order column under
    // Hibernate ORM 7, every reference was stored with 0 and a reload kept one per message. Hibernate leaves the
    // column out of the INSERT and writes the list position by a following UPDATE; the column's DEFAULT 0
    // (Liquibase V010) fills it in between.
    @Column(name = "indexNo", insertable = false, updatable = false, columnDefinition = "integer default 0 not null")
    int indexNo;

    // Weak message ID reference, i.e. either a UID or a short ID of another message
    @NotNull
    String messageId;

    @NotNull
    ReferenceType type;

    // The short ID of the message whose UID messageId is. Read by the database with each reference, and after a
    // reference is stored, so that whatever gives a reference out has it. It is told to every reader, so only for a
    // message of a public status (Status.isPublic()); uid has no unique constraint, hence the min
    @Generated
    @Formula("(select min(m.\"shortId\") from public.\"Message\" m where m.uid = \"messageId\""
            + " and m.status in ('PUBLISHED', 'EXPIRED', 'CANCELLED'))")
    String shortIdOfUid;

    @OneToMany(cascade = CascadeType.ALL, mappedBy = "entity", orphanRemoval = true)
    List<ReferenceDesc> descs = new ArrayList<>();

    /** Constructor */
    public Reference() {
    }

    /** Constructor */
    public Reference(ReferenceVo reference) {
        this.messageId = reference.getMessageId();
        this.type = reference.getType();

        if (reference.getDescs() != null) {
            reference.getDescs().stream()
                    .filter(ReferenceDescVo::descDefined)
                    .forEach(desc -> createDesc(desc.getLang()).setDescription(desc.getDescription()));
        }
    }

    /** Updates this reference from another reference */
    public void updateReference(Reference reference) {
        // NB: not the index: the position in the message's list is the order (indexNo is read-only)
        this.messageId = reference.getMessageId();
        this.type = reference.getType();
        copyDescsAndRemoveBlanks(reference.getDescs());
    }

    /** Converts this entity to a value object */
    public ReferenceVo toVo(DataFilter filter) {
        ReferenceVo reference = new ReferenceVo();
        reference.setMessageId(messageId);
        reference.setType(type);
        reference.setShortId(getCancelledShortId());
        if (!descs.isEmpty()) {
            reference.setDescs(getDescs(filter).stream()
                    .map(ReferenceDesc::toVo)
                    .collect(Collectors.toList()));
        }
        return reference;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ReferenceDesc createDesc(String lang) {
        ReferenceDesc desc = new ReferenceDesc();
        desc.setLang(lang);
        desc.setEntity(this);
        getDescs().add(desc);
        return desc;
    }

    /*************************/
    /** Getters and Setters **/
    /*************************/

    public Message getMessage() {
        return message;
    }

    public void setMessage(Message message) {
        this.message = message;
    }

    @Override
    public int getIndexNo() {
        return indexNo;
    }

    @Override
    public void setIndexNo(int indexNo) {
        this.indexNo = indexNo;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    /**
     * The short ID to show for a reference that cancels a message and holds its UID, as the reference of a
     * cancellation warning does: the UID leads to the one message, and the short ID is what its readers know it by.
     *
     * @return the short ID; null for any other type of reference, for one that holds a short ID itself, and when the
     *         message has none, is not public or is not found, so that {@link #getMessageId()} is shown
     */
    public String getCancelledShortId() {
        return type == ReferenceType.CANCELLATION ? StringUtils.trimToNull(shortIdOfUid) : null;
    }

    public ReferenceType getType() {
        return type;
    }

    public void setType(ReferenceType type) {
        this.type = type;
    }

    @Override
    public List<ReferenceDesc> getDescs() {
        return descs;
    }

    @Override
    public void setDescs(List<ReferenceDesc> descs) {
        this.descs = descs;
    }

}
