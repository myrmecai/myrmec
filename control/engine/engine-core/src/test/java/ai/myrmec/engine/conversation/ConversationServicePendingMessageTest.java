// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessageRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;

class ConversationServicePendingMessageTest {

    private ConversationRepository conversations;
    private ConversationMessageRepository messages;
    private ConversationService service;

    @BeforeEach
    void setUp() {
        conversations = Mockito.mock(ConversationRepository.class);
        messages = Mockito.mock(ConversationMessageRepository.class);
        service = new ConversationService(
                conversations,
                messages,
                Mockito.mock(ConversationParticipantRepository.class),
                Mockito.mock(ai.myrmec.engine.audit.AuditEventService.class),
                Mockito.mock(ai.myrmec.engine.assistant.AssistantRepository.class),
                Mockito.mock(ai.myrmec.engine.assistant.AssistantVersionRepository.class),
                Mockito.mock(ai.myrmec.engine.harness.HarnessAgentBindingRepository.class),
                Mockito.mock(ai.myrmec.engine.agent.AgentProfileVersionRepository.class),
                Mockito.mock(ai.myrmec.engine.harness.runtime.session.SessionContextAssembler.class),
                Mockito.mock(ai.myrmec.engine.governance.GovernancePolicyResolver.class),
                Mockito.mock(ai.myrmec.engine.harness.runtime.context.InstructionAssetVersionResolver.class),
                Mockito.mock(ai.myrmec.engine.team.TeamService.class),
                Mockito.mock(ai.myrmec.engine.model.ModelService.class),
                Mockito.mock(ai.myrmec.engine.harness.runtime.run.HarnessRunService.class),
                Mockito.mock(ApplicationEventPublisher.class));
    }

    @Test
    void pendingLargeMessageIsHiddenUntilFinalized() {
        UUID conversationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        String content = "😀".repeat(10);
        Conversation conversation = new Conversation();
        conversation.setStatus(Conversation.Status.ACTIVE);
        Mockito.when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        Mockito.when(messages.findFirstByConversationIdOrderBySequenceNoDesc(conversationId))
                .thenReturn(Optional.empty());
        AtomicReference<ConversationMessage> saved = new AtomicReference<>();
        Mockito.when(messages.save(Mockito.any(ConversationMessage.class)))
                .thenAnswer(invocation -> {
                    ConversationMessage value = invocation.getArgument(0);
                    saved.set(value);
                    return value;
                });
        Mockito.when(messages.findById(messageId))
                .thenAnswer(invocation -> Optional.ofNullable(saved.get()));
        Mockito.when(messages.findByConversationIdAndRoleNotOrderBySequenceNoAsc(
                conversationId, ConversationMessage.Role.PENDING)).thenReturn(List.of());

        ConversationMessage pending = service.appendPendingAssistantMessage(
                messageId, conversationId, sessionId, agentId, content);

        assertEquals(messageId, pending.getId());
        assertEquals(ConversationMessage.Role.PENDING, pending.getRole());
        assertEquals(content.getBytes(StandardCharsets.UTF_8).length, pending.getContentSizeBytes());
        assertTrue(service.listMessages(conversationId).isEmpty());

        ConversationMessage finalized = service.finalizePendingAssistantMessage(
                messageId, sessionId, "model-1", 42);

        assertEquals(ConversationMessage.Role.ASSISTANT, finalized.getRole());
        assertEquals("model-1", finalized.getModelCode());
        assertEquals(42, finalized.getTokenCount());
    }

    @Test
    void retryWithDifferentContentFails() {
        UUID conversationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        ConversationMessage existing = new ConversationMessage();
        existing.setId(messageId);
        existing.setConversationId(conversationId);
        existing.setSessionId(sessionId);
        existing.setRole(ConversationMessage.Role.PENDING);
        existing.setContent("original");
        existing.setContentSizeBytes(8);
        Mockito.when(messages.findById(messageId)).thenReturn(Optional.of(existing));

        assertThrows(BadRequestException.class, () -> service.appendPendingAssistantMessage(
                messageId, conversationId, sessionId, agentId, "different"));
    }
}
