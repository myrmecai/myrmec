// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.inference.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.payload.ExecutionCompletePayload;
import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.assistant.AssistantRepository;
import ai.myrmec.engine.assistant.AssistantVersionRepository;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.harness.HarnessAgentBindingRepository;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.interaction.InteractionUsageService;
import ai.myrmec.engine.security.scan.SecretLeakService;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.workflow.ExecutionApprovalService;
import ai.myrmec.engine.workflow.OrchestrationEventIngestionService;
import ai.myrmec.engine.workflow.OrchestrationOutcomeService;
import ai.myrmec.engine.workflow.TaskAttemptRepository;
import ai.myrmec.engine.workflow.TaskAttemptService;
import ai.myrmec.engine.workflow.WorkflowTaskRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

class ExecutionBridgeLargeResultTest {

    private ConversationService conversations;
    private MessageTransport transport;
    private SecretLeakService secrets;
    private ConversationRepository conversationRepository;
    private QuotaPolicyEngine quota;
    private ObjectMapper objectMapper;
    private ExecutionBridge bridge;

    @BeforeEach
    void setUp() {
        conversations = Mockito.mock(ConversationService.class);
        transport = Mockito.mock(MessageTransport.class);
        secrets = Mockito.mock(SecretLeakService.class);
        conversationRepository = Mockito.mock(ConversationRepository.class);
        quota = Mockito.mock(QuotaPolicyEngine.class);
        objectMapper = new ObjectMapper().findAndRegisterModules();
        bridge = new ExecutionBridge(
                conversations,
                transport,
                secrets,
                quota,
                Mockito.mock(OrchestrationEventIngestionService.class),
                Mockito.mock(OrchestrationOutcomeService.class),
                Mockito.mock(ExecutionApprovalService.class),
                Mockito.mock(InteractionUsageService.class),
                Mockito.mock(SessionExecutionRepository.class),
                Mockito.mock(TaskAttemptRepository.class),
                Mockito.mock(TaskAttemptService.class),
                Mockito.mock(WorkflowTaskRepository.class),
                conversationRepository,
                Mockito.mock(AgentProfileVersionRepository.class),
                Mockito.mock(SessionRepository.class),
                objectMapper,
                new MessageContentProjectionService(8, 4));
    }

    @Test
    void descriptorCompletionFinalizesPendingMessageWithoutAppendingOrBroadcastingContent() {
        UUID conversationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        String largeContent = "x".repeat(100);
        ConversationMessage saved = message(conversationId, sessionId, messageId, largeContent);
        when(conversations.finalizePendingAssistantMessage(
                eq(messageId), eq(sessionId), eq("model-1"), eq(8)))
                .thenReturn(saved);
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null,
                null,
                ExecutionCompletePayload.Result.descriptor(messageId),
                new ExecutionCompletePayload.Usage("model-1", 3L, 5L, null));
        Conversation conversation = new Conversation();
        conversation.setAssistantId(UUID.randomUUID());
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));

        bridge.onConversationComplete(sessionId, conversationId, teamId, null, payload);

        verify(conversations).finalizePendingAssistantMessage(messageId, sessionId, "model-1", 8);
        verify(conversations, never()).appendMessage(any(), any(), any(), any(), any());
        verify(secrets, never()).inspectOutbound(any(), any(), any());
        verify(quota).recordConsumption(any(), eq(conversation.getAssistantId()), any(), eq(8L));
        ArgumentCaptor<UserFrame<String>> frames = ArgumentCaptor.forClass(UserFrame.class);
        verify(transport, org.mockito.Mockito.times(2)).sendToUser(frames.capture());
        String json = ((ai.myrmec.engine.spi.transport.FramePayload.Raw) frames.getAllValues().get(0).payload()).serialized();
        String terminal = ((ai.myrmec.engine.spi.transport.FramePayload.Raw) frames.getAllValues().get(1).payload()).serialized();
        assertTrue(json.contains("\"type\":\"" + MessageType.MESSAGE_DURABLE + "\""));
        assertTrue(json.contains(messageId.toString()));
        assertTrue(terminal.contains("\"type\":\"" + MessageType.EXECUTION_COMPLETE + "\""));
        assertTrue(terminal.contains("\"terminalKind\":\"COMPLETED\""));
        assertTrue(json.contains("\"contentMode\":\"descriptor\""));
        assertTrue(json.contains("\"content\":\"xxxx\""));
        assertTrue(!json.contains(largeContent));
    }

    @Test
    void descriptorCompletionRejectsARowFromAnotherConversation() {
        UUID conversationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        ConversationMessage saved = message(
                UUID.randomUUID(), sessionId, messageId, "x".repeat(100));
        when(conversations.finalizePendingAssistantMessage(
                eq(messageId), eq(sessionId), eq("model-1"), eq(8)))
                .thenReturn(saved);
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null,
                null,
                ExecutionCompletePayload.Result.descriptor(messageId),
                new ExecutionCompletePayload.Usage("model-1", 3L, 5L, null));

        bridge.onConversationComplete(sessionId, conversationId, teamId, null, payload);

        verify(conversations).finalizePendingAssistantMessage(messageId, sessionId, "model-1", 8);
        ArgumentCaptor<UserFrame<String>> frame = ArgumentCaptor.forClass(UserFrame.class);
        verify(transport).sendToUser(frame.capture());
        String terminal = ((ai.myrmec.engine.spi.transport.FramePayload.Raw) frame.getValue().payload()).serialized();
        assertTrue(terminal.contains("\"type\":\"" + MessageType.EXECUTION_COMPLETE + "\""));
        assertTrue(terminal.contains("\"terminalKind\":\"COMPLETED\""));
        assertFalse(terminal.contains(messageId.toString()));
        verify(quota, never()).recordConsumption(any(), any(), any(), Mockito.anyLong());
    }

    @Test
    void inlineCompletionKeepsExistingAppendAndSecretScanPath() {
        UUID conversationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        String text = "small reply";
        ConversationMessage saved = message(conversationId, sessionId, UUID.randomUUID(), text);
        when(secrets.inspectOutbound(text, conversationId, null))
                .thenReturn(SecretLeakService.Result.passthrough(text));
        when(conversations.appendMessage(
                eq(conversationId), eq(ConversationMessage.Role.ASSISTANT), eq(text), eq(null), eq(agentId)))
                .thenReturn(saved);
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null,
                null,
                ExecutionCompletePayload.Result.inline(text, null, null),
                new ExecutionCompletePayload.Usage("model-1", 3L, 5L, null));

        bridge.onConversationComplete(sessionId, conversationId, teamId, agentId, payload);

        verify(secrets).inspectOutbound(text, conversationId, null);
        verify(conversations).appendMessage(
                conversationId, ConversationMessage.Role.ASSISTANT, text, null, agentId);
        verify(conversations, never()).finalizePendingAssistantMessage(any(), any(), any(), any());
        assertEquals("model-1", saved.getModelCode());
        assertEquals(8, saved.getTokenCount());
    }

    private static ConversationMessage message(
            UUID conversationId,
            UUID sessionId,
            UUID messageId,
            String content) {
        ConversationMessage message = new ConversationMessage();
        message.setId(messageId);
        message.setConversationId(conversationId);
        message.setSessionId(sessionId);
        message.setSequenceNo(7L);
        message.setRole(ConversationMessage.Role.ASSISTANT);
        message.setContent(content);
        message.setContentSizeBytes(content.length());
        message.setCreatedAt(java.time.Instant.parse("2026-12-18T22:00:00Z"));
        return message;
    }
}
