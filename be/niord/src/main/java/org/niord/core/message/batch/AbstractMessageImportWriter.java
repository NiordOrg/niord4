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

package org.niord.core.message.batch;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.batch.AbstractItemHandler;
import org.niord.core.message.Message;
import org.niord.core.message.MessageTag;
import org.niord.core.message.MessageTagService;

import jakarta.inject.Inject;
import java.io.Serializable;
import java.util.List;
import java.util.Objects;

/**
 * Base class for message import writers. Adds support for adding messages to tags based on the
 * "tagId" batch property
 */
public abstract class AbstractMessageImportWriter extends AbstractItemHandler {

    @Inject
    MessageTagService messageTagService;

    /**
     * Fails the job, before it reads a message, when it names a tag that the person who started it cannot use.
     */
    @Override
    public void open(Serializable checkpoint) throws Exception {
        String tagId = tagId();
        if (tagId != null) {
            messageTagService.requireTagForImport(job.getUser(), job.getDomain(), tagId);
        }
    }

    /**
     * If the message is not already added to the tag, add it.
     * @param message the message to add
     * @param tag the tag, or null if undefined.
     */
    protected MessageTag checkAddMessageToTag(Message message, MessageTag tag) {
        if (tag != null && !tag.getMessages().stream().anyMatch(m -> Objects.equals(m.getId(), message.getId()))) {
            tag.getMessages().add(message);
            message.getTags().add(tag);
        }
        return tag;
    }

    /**
     * Adds the messages, which are stored already, to the tag the batch job names, if it names one. Called in the
     * transaction that stored them, so that a message is never left behind without its tag.
     * @param messages the messages to add
     */
    protected void addMessagesToTag(List<Message> messages) {
        String tagId = tagId();
        if (tagId == null || messages.isEmpty()) {
            return;
        }
        MessageTag tag = messageTagService.lockTagForImport(job.getUser(), job.getDomain(), tagId);
        for (Message message : messages) {
            checkAddMessageToTag(message, tag);
        }
        tag.updateMessageCount();
        messageTagService.saveEntity(tag);
        getLog().info(String.format("Updated tag '%s' with messages", tagId));
    }

    /** The ID of the tag the batch job names, or null when it names none */
    private String tagId() {
        return StringUtils.trimToNull((String) job.getProperties().get("tagId"));
    }
}
