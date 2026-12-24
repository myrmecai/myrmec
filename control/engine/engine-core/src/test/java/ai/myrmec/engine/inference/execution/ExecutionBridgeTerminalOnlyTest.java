// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.inference.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.payload.ExecutionCompletePayload;
import ai.myrmec.engine._protocol.payload.ExecutionFailedPayload;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.security.scan.SecretLeakService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExecutionBridgeTerminalOnlyTest extends ExecutionBridgeDurableRowsTestSupport {

    @Test
    void missingResultStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();

        support().bridge().onConversationComplete(UUID.randomUUID(), conversationId, null, null, 41L, null);

        assertTerminalOnly("execution.complete", "COMPLETED", conversationId, "41");
    }

    @Test
    void blankResultStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null, null, ExecutionCompletePayload.Result.inline("   ", null, null), null);

        support().bridge().onConversationComplete(UUID.randomUUID(), conversationId, null, null, 42L, payload);

        assertTerminalOnly("execution.complete", "COMPLETED", conversationId, "42");
    }

    @Test
    void descriptorFinalizationFailureStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        when(support().sessions().findById(sessionId))
                .thenReturn(Optional.of(session(conversationId)));
        when(support().conversations().finalizePendingAssistantMessage(
                messageId, sessionId, null, 0)).thenReturn(null);
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null, null, ExecutionCompletePayload.Result.descriptor(messageId), null);

        support().bridge().onConversationComplete(sessionId, conversationId, null, null, 43L, payload);

        assertTerminalOnly("execution.complete", "COMPLETED", conversationId, "43");
    }

    @Test
    void blockedSecretStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        String text = "secret";
        when(support().secrets().inspectOutbound(text, conversationId, null))
                .thenReturn(SecretLeakService.Result.blocked(Map.of("rule", 1)));
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null, null, ExecutionCompletePayload.Result.inline(text, null, null), null);

        support().bridge().onConversationComplete(UUID.randomUUID(), conversationId, null, null, 44L, payload);

        assertTerminalOnly("execution.complete", "COMPLETED", conversationId, "44");
    }

    @Test
    void secretScanFailureStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        String text = "done";
        when(support().secrets().inspectOutbound(text, conversationId, null))
                .thenThrow(new IllegalStateException("scanner unavailable"));
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null, null, ExecutionCompletePayload.Result.inline(text, null, null), null);

        support().bridge().onConversationComplete(UUID.randomUUID(), conversationId, null, null, 47L, payload);

        assertTerminalOnly("execution.complete", "COMPLETED", conversationId, "47");
    }

    @Test
    void projectionFailureStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        ConversationMessage saved = message(conversationId, null, "SYSTEM", "done");
        saved.setConversationId(null);
        when(support().conversations().appendSystemNotice(
                org.mockito.ArgumentMatchers.eq(conversationId),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(saved);
        ExecutionFailedPayload payload = new ExecutionFailedPayload(
                null, null, new ExecutionFailedPayload.Error("BOOM", "broken", null, false, null), null);

        support().bridge().onConversationFailure(conversationId, null, null, 48L, payload);

        assertTerminalOnly("execution.failed", "FAILED", conversationId, "48");
    }

    @Test
    void persistenceReturningNullStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        String text = "done";
        when(support().secrets().inspectOutbound(text, conversationId, null))
                .thenReturn(SecretLeakService.Result.passthrough(text));
        ExecutionCompletePayload payload = new ExecutionCompletePayload(
                null, null, ExecutionCompletePayload.Result.inline(text, null, null), null);

        support().bridge().onConversationComplete(UUID.randomUUID(), conversationId, null, null, 45L, payload);

        assertTerminalOnly("execution.complete", "COMPLETED", conversationId, "45");
    }

    @Test
    void failureNoticePersistenceFailureStillEmitsTerminalCleanup() throws Exception {
        UUID conversationId = UUID.randomUUID();
        when(support().conversations().appendSystemNotice(
                org.mockito.ArgumentMatchers.eq(conversationId),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenThrow(new IllegalStateException("db unavailable"));
        ExecutionFailedPayload payload = new ExecutionFailedPayload(
                null, null, new ExecutionFailedPayload.Error("BOOM", "broken", null, false, null), null);

        support().bridge().onConversationFailure(conversationId, null, null, 46L, payload);

        assertTerminalOnly("execution.failed", "FAILED", conversationId, "46");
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
        message.setCreatedAt(java.time.Instant.parse("2026-12-24T12:00:00Z"));
        return message;
    }

    private void assertTerminalOnly(String type, String terminalKind,
                                     UUID conversationId, String turnId) throws Exception {
        List<JsonNode> frames = support().sentFrames();
        assertEquals(1, frames.size());
        assertEquals(type, frames.get(0).path("type").asText());
        assertEquals(terminalKind, frames.get(0).path("payload").path("terminalKind").asText());
        assertEquals(conversationId.toString(),
                frames.get(0).path("payload").path("conversationId").asText());
        assertEquals(turnId, frames.get(0).path("payload").path("turnId").asText());
        assertFalse(frames.get(0).path("payload").has("messageId"));
        assertFalse(frames.get(0).path("payload").has("message"));
    }
}
