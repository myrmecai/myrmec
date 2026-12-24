// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.harness.runtime.session.Session;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConversationStreamControllerActiveTurnTest {

    @Test
    void replaysActiveTurnIdentityForAnInFlightConversation() throws Exception {
        TestFixture fixture = new TestFixture();
        UUID conversationId = UUID.randomUUID();
        fixture.authorize(conversationId);
        fixture.conversationRows(List.of());
        Session activeSession = new Session();
        activeSession.setId(UUID.randomUUID());
        activeSession.setStatus("ACTIVE");
        activeSession.setInFlightCount(1);
        SessionExecution execution = new SessionExecution();
        execution.setSequenceNo(88);
        execution.setState(SessionExecution.State.RUNNING);
        org.mockito.Mockito.when(fixture.sessionContextAssembler()
                .findActiveSession(conversationId, "CONVERSATION")).thenReturn(activeSession);
        org.mockito.Mockito.when(fixture.executions().findBySessionIdOrderBySequenceNoDesc(
                activeSession.getId())).thenReturn(List.of(execution));

        fixture.controller().stream(conversationId, "token");

        List<JsonNode> frames = fixture.deliveredFrames();
        JsonNode active = frames.stream()
                .filter(frame -> MessageType.TURN_STATE.equals(frame.path("type").asText()))
                .findFirst()
                .orElseThrow();
        assertEquals(conversationId.toString(), active.path("payload").path("conversationId").asText());
        assertEquals("88", active.path("payload").path("turnId").asText());
        assertTrue(active.path("payload").path("active").asBoolean());
        assertEquals(MessageType.HISTORY_REPLAY_START, frames.get(0).path("type").asText());
        assertEquals(MessageType.HISTORY_REPLAY_END, frames.get(frames.size() - 1).path("type").asText());
    }
}
