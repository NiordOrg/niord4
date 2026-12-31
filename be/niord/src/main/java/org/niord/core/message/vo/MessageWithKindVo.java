/*
 * Copyright 2026 Danish Maritime Authority.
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
package org.niord.core.message.vo;

import org.niord.core.message.Message;
import org.niord.core.message.MessageKind;
import org.niord.model.DataFilter;
import org.niord.model.message.MessageVo;

/**
 * The public message model with the message's {@link MessageKind} beside it, for the message lists and the message
 * window of the administration application, which offer no copy of a cancellation warning.
 * <p>
 * The kind is told to the users of the current domain only. Everybody else gets the message as the public API gives it.
 */
public class MessageWithKindVo extends MessageVo {

    private MessageKind kind;

    /**
     * The value object of a message, with its kind when the caller is a user of the current domain.
     *
     * @param message the message
     * @param filter what to include of the message
     * @param staff whether the caller is a user of the current domain
     * @return the value object
     */
    public static MessageVo of(Message message, DataFilter filter, boolean staff) {
        if (!staff) {
            return message.toVo(MessageVo.class, filter);
        }
        MessageWithKindVo vo = message.toVo(MessageWithKindVo.class, filter);
        vo.setKind(message.getKind());
        return vo;
    }

    public MessageKind getKind() {
        return kind;
    }

    public void setKind(MessageKind kind) {
        this.kind = kind;
    }
}
