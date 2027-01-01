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

import jakarta.inject.Inject;
import jakarta.inject.Named;
import java.util.ArrayList;
import java.util.List;

/**
 * Persists the messages to the database.
 * <p>
 * The messages of one chunk and their place on the tag are stored in one transaction, so a chunk that fails leaves
 * nothing behind, and the job, restarted, goes on with that chunk.
 */
@Component
@org.springframework.context.annotation.Scope("prototype")
@Named("batchMessageImportWriter")
public class BatchMessageImportWriter extends AbstractMessageImportWriter {

    @Inject
    MessageService messageService;

    /** {@inheritDoc} **/
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void writeItems(List<Object> items) throws Exception {
        long t0 = System.currentTimeMillis();

        List<Message> messages = new ArrayList<>();
        for (Object i : items) {
            Message message = (Message)i;

            if (message.isNew()) {
                ChangeActors.asImporter(job, () -> messageService.createMessage(message));
            } else {
                ChangeActors.asImporter(job, () -> messageService.saveMessage(message));
            }

            messages.add(message);
        }

        addMessagesToTag(messages);

        getLog().info(String.format("Persisted %d messages in %d ms", items.size(), System.currentTimeMillis() - t0));
    }

}
