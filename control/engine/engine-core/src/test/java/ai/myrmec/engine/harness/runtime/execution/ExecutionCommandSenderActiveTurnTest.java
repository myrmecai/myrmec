// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.spi.transport.FramePayload;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ExecutionCommandSenderActiveTurnTest {

    @Test
    void conversationStartPublishesActiveTurnIdentity() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        MessageTransport transport = mock(MessageTransport.class);
        SessionRepository sessions = mock(SessionRepository.class);
        UUID sessionId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        Session session = new Session();
        session.setId(sessionId);
        session.setServiceType("CONVERSATION");
        session.setRefId(conversationId);
        when(sessions.findById(sessionId)).thenReturn(Optional.of(session));
        when(transport.sendToAgent(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        ExecutionCommandSender sender = new ExecutionCommandSender(transport, sessions, mapper);
        ExecutionStartPayload start = new ExecutionStartPayload(
                77L, new ExecutionStartPayload.Input(java.util.List.of(), null),
                Instant.parse("2026-12-24T23:00:00Z"), null);

        assertTrue(sender.sendExecutionStart(sessionId, start));

        ArgumentCaptor<UserFrame<String>> captor = ArgumentCaptor.forClass(UserFrame.class);
        org.mockito.Mockito.verify(transport).sendToUser(captor.capture());
        FramePayload<String> payload = captor.getValue().payload();
        assertTrue(payload instanceof FramePayload.Raw);
        JsonNode frame = mapper.readTree(((FramePayload.Raw) payload).serialized());
        assertEquals(MessageType.TURN_STATE, frame.path("type").asText());
        assertEquals(conversationId.toString(), frame.path("payload").path("conversationId").asText());
        assertEquals("77", frame.path("payload").path("turnId").asText());
        assertTrue(frame.path("payload").path("active").asBoolean());
        assertTrue(frame.path("payload").path("resumed").isMissingNode());
    }
}
