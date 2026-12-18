// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.conversation.MessageContentService;
import ai.myrmec.engine.conversation.dto.ConversationMessageResponse;
import ai.myrmec.engine.conversation.dto.MessageContentResponse;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class ConversationMessageProjectionTest {

    @Test
    void listsMessagesThroughTheProjectionService() {
        ConversationService conversationService = mock(ConversationService.class);
          MessageContentProjectionService projection = new MessageContentProjectionService(8, 4);
        ConversationController controller = controller(conversationService, projection);
        UUID conversationId = UUID.randomUUID();
        ConversationMessage row = new ConversationMessage();
        row.setId(UUID.randomUUID());
        row.setConversationId(conversationId);
        row.setSequenceNo(1);
        row.setRole(ConversationMessage.Role.ASSISTANT);
        row.setContent("x".repeat(20));
        row.setContentSizeBytes(20);
        when(conversationService.listMessages(conversationId)).thenReturn(List.of(row));

        ResponseEntity<List<ConversationMessageResponse>> response = controller.messages(
                conversationId, null, null);

        assertEquals("descriptor", response.getBody().get(0).contentMode());
        assertEquals("x".repeat(4), response.getBody().get(0).content());
    }

    @Test
    void servesFullContentForADescriptor() {
        ConversationService conversationService = mock(ConversationService.class);
          MessageContentProjectionService projection = new MessageContentProjectionService(8, 4);
        MessageContentService contentService = mock(MessageContentService.class);
        ConversationController controller = controller(
                conversationService, projection, contentService);
        UUID conversationId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        when(contentService.getContent(conversationId, messageId)).thenReturn(
                new MessageContentResponse(messageId, "full content"));

        ResponseEntity<MessageContentResponse> response = controller.messageContent(
                conversationId, messageId);

        assertEquals("full content", response.getBody().content());
    }

    private static ConversationController controller(
            ConversationService conversationService,
            MessageContentProjectionService projection) {
        return controller(conversationService, projection, mock(MessageContentService.class));
    }

    private static ConversationController controller(
            ConversationService conversationService,
            MessageContentProjectionService projection,
            MessageContentService contentService) {
        return new ConversationController(
                conversationService,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                projection,
                contentService);
    }
}
