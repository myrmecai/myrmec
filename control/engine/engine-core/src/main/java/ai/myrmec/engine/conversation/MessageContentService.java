// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation;

import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.conversation.dto.MessageContentResponse;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessageRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Serves full content for a descriptor row, never hidden PENDING rows. */
@Service
@RequiredArgsConstructor
public class MessageContentService {

    private final ConversationMessageRepository messageRepository;

    @Transactional(readOnly = true)
    public MessageContentResponse getContent(UUID conversationId, UUID messageId) {
        ConversationMessage message = messageRepository.findById(messageId)
                .filter(row -> row.getRole() != ConversationMessage.Role.PENDING)
                .filter(row -> conversationId.equals(row.getConversationId()))
                .orElseThrow(() -> ResourceNotFoundException.of("Message", messageId));
        return new MessageContentResponse(messageId, message.getContent());
    }
}
