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

import ai.myrmec.engine._protocol.payload.ExecutionCompletePayload;
import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine._protocol.payload.ExecutionFailedPayload;
import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.interaction.InteractionUsageService;
import ai.myrmec.engine.security.scan.SecretLeakService;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import ai.myrmec.engine.spi.transport.FramePayload;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.workflow.ExecutionApprovalService;
import ai.myrmec.engine.workflow.OrchestrationEventIngestionService;
import ai.myrmec.engine.workflow.OrchestrationOutcomeService;
import ai.myrmec.engine.workflow.TaskAttemptRepository;
import ai.myrmec.engine.workflow.TaskAttemptService;
import ai.myrmec.engine.workflow.WorkflowTaskRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

class ExecutionBridgeDurableRowsTest {

    private static final String MESSAGE_DURABLE = "message.durable";
    private static final String EXECUTION_COMPLETE = "execution.complete";
    private static final String EXECUTION_FAILED = "execution.failed";

    private ConversationService conversations;
    private MessageTransport transport;
    private SecretLeakService secrets;
    private SessionRepository sessions;
    private ObjectMapper objectMapper;
    private ExecutionBridge bridge;

    @BeforeEach
    void setUp() {
        conversations = Mockito.mock(ConversationService.class);
        transport = Mockito.mock(MessageTransport.class);
        secrets = Mockito.mock(SecretLeakService.class);
        sessions = Mockito.mock(SessionRepository.class);
        objectMapper = new ObjectMapper().findAndRegisterModules();
        bridge = new ExecutionBridge(
                conversations,
                transport,
                secrets,
                Mockito.mock(QuotaPolicyEngine.class),
                Mockito.mock(OrchestrationEventIngestionService.class),
                Mockito.mock(OrchestrationOutcomeService.class),
                Mockito.mock(ExecutionApprovalService.class),
                Mockito.mock(InteractionUsageService.class),
                Mockito.mock(SessionExecutionRepository.class),
                Mockito.mock(TaskAttemptRepository.class),
                Mockito.mock(TaskAttemptService.class),
                Mockito.mock(WorkflowTaskRepository.class),
                Mockito.mock(ConversationRepository.class),
                Mockito.mock(AgentProfileVersionRepository.class),
                sessions,
                objectMapper,
                new MessageContentProjectionService(65536, 1024));
    }

    @Test
    void toolCompletedForwardsProgressButDoesNotAppendDurableToolRow() throws Exception {
        assertToolEventDoesNotAppendToolRow("TOOL_COMPLETED");
    }

    @Test
    void toolBlockedForwardsProgressButDoesNotAppendDurableToolRow() throws Exception {
        assertToolEventDoesNotAppendToolRow("TOOL_BLOCKED");
    }

    @Test
    void completionEmitsDurableRowAndTerminalWithProjectedMessage() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        String text = "done";
        ConversationMessage saved = message(conversationId, sessionId, "ASSISTANT", text);
        when(sessions.findById(sessionId)).thenReturn(Optional.of(session(conversationId)));
        when(secrets.inspectOutbound(text, conversationId, null))
                .thenReturn(SecretLeakService.Result.passthrough(text));
        when(conversations.appendMessage(
                eq(conversationId), eq(ConversationMessage.Role.ASSISTANT), eq(text), eq(null), eq(agentId)))
                .thenReturn(saved);
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null, null, ExecutionCompletePayload.Result.inline(text, null, null), null);

        bridge.onConversationComplete(sessionId, conversationId, null, agentId, 17L, payload);

        List<JsonNode> frames = sentFrames();
        assertEquals(2, frames.size());
        assertEquals(MESSAGE_DURABLE, frames.get(0).path("type").asText());
        assertEquals(saved.getId().toString(),
                frames.get(0).path("payload").path("messageId").asText());
        assertEquals(text, frames.get(0).path("payload").path("content").asText());
        assertEquals(EXECUTION_COMPLETE, frames.get(1).path("type").asText());
        assertEquals("COMPLETED", frames.get(1).path("payload").path("terminalKind").asText());
        assertEquals(conversationId.toString(),
                frames.get(1).path("payload").path("conversationId").asText());
        assertEquals("17", frames.get(1).path("payload").path("turnId").asText());
        assertEquals(saved.getId().toString(),
                frames.get(1).path("payload").path("messageId").asText());
        assertEquals(text, frames.get(1).path("payload").path("message").path("content").asText());
        assertFalse(frames.toString().contains("\"message.complete\""));
    }

    @Test
    void failureEmitsDurableSystemRowAndTerminalWithProjectedMessage() throws Exception {
        UUID conversationId = UUID.randomUUID();
        ConversationMessage saved = message(conversationId, null, "SYSTEM", "Execution failed (BOOM): broken");
        when(conversations.appendSystemNotice(eq(conversationId), any(), any()))
                .thenReturn(saved);
        ExecutionFailedPayload payload = new ExecutionFailedPayload(
                null, null, new ExecutionFailedPayload.Error("BOOM", "broken", null, false, null), null);

        bridge.onConversationFailure(conversationId, null, null, 23L, payload);

        List<JsonNode> frames = sentFrames();
        assertEquals(2, frames.size());
        assertEquals(MESSAGE_DURABLE, frames.get(0).path("type").asText());
        assertEquals("SYSTEM", frames.get(0).path("payload").path("role").asText());
        assertEquals(EXECUTION_FAILED, frames.get(1).path("type").asText());
        assertEquals("FAILED", frames.get(1).path("payload").path("terminalKind").asText());
        assertEquals("23", frames.get(1).path("payload").path("turnId").asText());
        assertEquals(saved.getId().toString(),
                frames.get(1).path("payload").path("messageId").asText());
        assertEquals("SYSTEM", frames.get(1).path("payload").path("message").path("role").asText());
        assertFalse(frames.toString().contains("\"message.complete\""));
    }

    private void assertToolEventDoesNotAppendToolRow(String eventType) throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        when(sessions.findById(sessionId)).thenReturn(Optional.of(session(conversationId)));
        ExecutionEventPayload payload = new ExecutionEventPayload(
                null, UUID.randomUUID(), eventType, Instant.parse("2026-12-24T12:00:00Z"),
                Map.of("toolName", "execute_command", "callId", "call-1", "resultPreview", "ok"));

        bridge.onConversationEvent(sessionId, payload);

        verify(conversations, never()).appendToolRow(any(), any(), any(), any());
        List<JsonNode> frames = sentFrames();
        assertEquals(1, frames.size());
        assertEquals("execution.event", frames.get(0).path("type").asText());
        assertEquals(eventType, frames.get(0).path("payload").path("eventType").asText());
        assertFalse(frames.toString().contains("\"message.complete\""));
        assertFalse(frames.toString().contains("\"message.durable\""));
    }

    private List<JsonNode> sentFrames() throws Exception {
        ArgumentCaptor<UserFrame<String>> captor = ArgumentCaptor.forClass(UserFrame.class);
        verify(transport, Mockito.atLeastOnce()).sendToUser(captor.capture());
        List<JsonNode> frames = new ArrayList<>();
        for (UserFrame<String> frame : captor.getAllValues()) {
            FramePayload<String> framePayload = frame.payload();
            assertTrue(framePayload instanceof FramePayload.Raw);
            frames.add(objectMapper.readTree(((FramePayload.Raw) framePayload).serialized()));
        }
        return frames;
    }

    private static Session session(UUID conversationId) {
        Session session = new Session();
        session.setServiceType("CONVERSATION");
        session.setRefId(conversationId);
        return session;
    }

    private static ConversationMessage message(
            UUID conversationId, UUID sessionId, String role, String content) {
        ConversationMessage message = new ConversationMessage();
        message.setId(UUID.randomUUID());
        message.setConversationId(conversationId);
        message.setSessionId(sessionId);
        message.setSequenceNo(42L);
        message.setRole(ConversationMessage.Role.valueOf(role));
        message.setContent(content);
        message.setCreatedAt(Instant.parse("2026-12-24T12:00:00Z"));
        return message;
    }
}
