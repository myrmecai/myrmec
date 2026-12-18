// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.conversation.dto.MessageContentResponse;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessageRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MessageContentServiceTest {

    @Test
    void returnsFullContentForAVisibleMessageInTheConversation() {
        ConversationMessageRepository repository = mock(ConversationMessageRepository.class);
        MessageContentService service = new MessageContentService(repository);
        UUID conversationId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        ConversationMessage row = new ConversationMessage();
        row.setId(messageId);
        row.setConversationId(conversationId);
        row.setRole(ConversationMessage.Role.ASSISTANT);
        row.setContent("full large content");
        when(repository.findById(messageId)).thenReturn(Optional.of(row));

        MessageContentResponse response = service.getContent(conversationId, messageId);

        assertEquals(messageId, response.messageId());
        assertEquals("full large content", response.content());
    }

    @Test
    void rejectsAPendingMessage() {
        ConversationMessageRepository repository = mock(ConversationMessageRepository.class);
        MessageContentService service = new MessageContentService(repository);
        UUID conversationId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        ConversationMessage row = new ConversationMessage();
        row.setId(messageId);
        row.setConversationId(conversationId);
        row.setRole(ConversationMessage.Role.PENDING);
        row.setContent("not published");
        when(repository.findById(messageId)).thenReturn(Optional.of(row));

        assertThrows(ResourceNotFoundException.class,
                () -> service.getContent(conversationId, messageId));
    }

    @Test
    void rejectsAMessageFromAnotherConversation() {
        ConversationMessageRepository repository = mock(ConversationMessageRepository.class);
        MessageContentService service = new MessageContentService(repository);
        UUID messageId = UUID.randomUUID();
        ConversationMessage row = new ConversationMessage();
        row.setId(messageId);
        row.setConversationId(UUID.randomUUID());
        row.setRole(ConversationMessage.Role.ASSISTANT);
        row.setContent("other");
        when(repository.findById(messageId)).thenReturn(Optional.of(row));

        assertThrows(ResourceNotFoundException.class,
                () -> service.getContent(UUID.randomUUID(), messageId));
    }
}
