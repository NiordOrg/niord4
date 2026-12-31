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

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import org.niord.core.changes.ChangeActors;
import org.niord.core.message.Message;
import org.niord.core.message.MessageService;
import org.niord.core.message.batch.BatchMsgArchiveImportProcessor.ExtractedArchiveMessage;
import org.niord.core.message.vo.SystemMessageVo;
import org.niord.model.DataFilter;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.ArrayList;
import java.util.List;

/**
 * Persists the messages to the database and updates the attachments.
 * <p>
 * The batch job file, "msg-archive-import.xml", writes one message at a time. The message, its files and its place on
 * the tag are stored in one transaction, so a message that fails leaves nothing behind, and the job, restarted, goes
 * on with that message.
 */
@Component
@org.springframework.context.annotation.Scope("prototype")
@Named("batchMsgArchiveImportWriter")
public class BatchMsgArchiveImportWriter extends AbstractMessageImportWriter {

    @Inject
    MessageService messageService;

    /** {@inheritDoc} **/
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void writeItems(List<Object> items) throws Exception {
        long t0 = System.currentTimeMillis();

        List<Message> messages = new ArrayList<>();
        for (Object i : items) {
            ExtractedArchiveMessage extractedMsg = (ExtractedArchiveMessage)i;
            Message message = extractedMsg.getMessage();

            // Persist the message
            ChangeActors.asImporter(job, () -> messageService.createMessage(message));

            messages.add(message);

            // Copy the attachments
            DataFilter filter = DataFilter
                    .get()
                    .fields(DataFilter.DETAILS);
            SystemMessageVo systemMessageVo = message.toVo(SystemMessageVo.class, filter);
            systemMessageVo.setEditRepoPath(extractedMsg.getEditRepoPath());
            messageService.updateMessageFromTempRepoFolder(systemMessageVo);
        }

        addMessagesToTag(messages);

        getLog().info(String.format("Persisted %d messages in %d ms", items.size(), System.currentTimeMillis() - t0));
    }
}
