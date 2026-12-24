// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime.websocket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.run.HarnessRunService;
import ai.myrmec.engine.harness.runtime.session.ConversationTurnStateService;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.ExecutionBridge;
import ai.myrmec.engine.spi.transport.FramePayload;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.websocket.ChannelConnectionRegistry;
import ai.myrmec.engine.websocket.ChannelTokenService;
import ai.myrmec.engine.workflow.ConversationEventIngestionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.WebSocketSession;

class AgentChannelWebSocketHandlerTerminalFanoutTest {

    @Test
    void ordinaryPostTerminalAcceptDoesNotClaimResume() throws Exception {
        Fixture fixture = new Fixture();
        fixture.session().setLastTerminalTurn(7);
        fixture.session().setInFlightCount(1);
        HostProtocolEnvelope envelope = envelope(HostProtocol.EXECUTION_ACCEPT, 8);

        invoke(fixture, "handleExecutionAccept", envelope);

        List<JsonNode> frames = fixture.frames();
        assertTrue(frames.isEmpty());
    }

    @Test
    void duplicateAcceptIsIdempotent() throws Exception {
        Fixture fixture = new Fixture();
        HostProtocolEnvelope envelope = envelope(HostProtocol.EXECUTION_ACCEPT, 8);

        invoke(fixture, "handleExecutionAccept", envelope);
        invoke(fixture, "handleExecutionAccept", envelope);

        assertEquals(1, fixture.acceptedTurnCount());
        assertTrue(fixture.frames().isEmpty());
    }

    @Test
    void cancellationEmitsOnlyExecutionCancelled() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.turnStateService().applyTerminal(fixture.session().getId(), 9L)).thenReturn(true);
        HostProtocolEnvelope envelope = envelope(HostProtocol.EXECUTION_CANCELLED, 9);

        invoke(fixture, "handleExecutionCancelled", envelope);

        List<JsonNode> frames = fixture.frames();
        assertEquals(1, frames.size());
        assertEquals(MessageType.EXECUTION_CANCELLED, frames.get(0).path("type").asText());
        assertEquals("CANCELLED", frames.get(0).path("payload").path("terminalKind").asText());
        assertEquals("9", frames.get(0).path("payload").path("turnId").asText());
        assertFalse(frames.toString().contains("task.cancelled"));
    }

    @Test
    void matchingTerminalTurnIdFollowsActiveIdentity() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.turnStateService().applyTerminal(fixture.session().getId(), 11L)).thenReturn(true);
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(
                HostProtocol.EXECUTION_COMPLETE, null,
                Map.of("result", Map.of("mode", "inline", "content", "done")),
                new ObjectMapper().findAndRegisterModules());
        envelope.setMessageId("complete-11");
        envelope.setTurn(11);

        invoke(fixture, "handleExecutionComplete", envelope);

        org.mockito.ArgumentCaptor<Long> terminalTurn =
                org.mockito.ArgumentCaptor.forClass(Long.class);
        org.mockito.Mockito.verify(fixture.bridge()).onConversationComplete(
                org.mockito.ArgumentMatchers.eq(fixture.session().getId()),
                org.mockito.ArgumentMatchers.eq(fixture.conversationId()),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                terminalTurn.capture(),
                org.mockito.ArgumentMatchers.any());
        assertEquals(fixture.activeTurnId(), terminalTurn.getValue());
    }

    private static HostProtocolEnvelope envelope(String type, int turn) {
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(
                type, null, Map.of(), new ObjectMapper().findAndRegisterModules());
        envelope.setMessageId(type + "-" + turn);
        envelope.setTurn(turn);
        return envelope;
    }

    private static void invoke(Fixture fixture, String methodName, HostProtocolEnvelope envelope) throws Exception {
        Method method = AgentChannelWebSocketHandler.class.getDeclaredMethod(
                methodName, WebSocketSession.class, HostProtocolEnvelope.class);
        method.setAccessible(true);
        method.invoke(fixture.handler(), fixture.socket(), envelope);
    }

    private static final class Fixture {
        private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        private final MessageTransport transport = mock(MessageTransport.class);
        private final SessionRepository sessions = mock(SessionRepository.class);
        private final ConversationTurnStateService turnStateService = mock(ConversationTurnStateService.class);
        private final ExecutionBridge bridge = mock(ExecutionBridge.class);
        private final WebSocketSession socket = mock(WebSocketSession.class);
        private final UUID instanceId = UUID.randomUUID();
        private final UUID sessionId = UUID.randomUUID();
        private final UUID conversationId = UUID.randomUUID();
        private final Session session = new Session();
        private final AgentChannelWebSocketHandler handler;

        Fixture() {
            session.setId(sessionId);
            session.setServiceType("CONVERSATION");
            session.setRefId(conversationId);
            session.setHostInstanceId(instanceId);
            when(sessions.findById(sessionId)).thenReturn(java.util.Optional.of(session));
            Map<String, Object> attributes = new HashMap<>();
            attributes.put(AbstractChannel.ATTR_HOST_INSTANCE_ID, instanceId);
            attributes.put(AgentChannelWebSocketHandler.ATTR_BOUND_SESSION_ID, sessionId);
            when(socket.getAttributes()).thenReturn(attributes);
            handler = new AgentChannelWebSocketHandler(
                    mapper, mock(ChannelTokenService.class), mock(ChannelConnectionRegistry.class),
                    sessions, mock(SessionAllocator.class), mock(ExecutionCommandSender.class),
                    mock(HarnessRunService.class), turnStateService, transport,
                    mock(ConversationEventIngestionService.class), bridge,
                    mock(AgentHostInstanceRepository.class));
        }

        Session session() { return session; }
        UUID conversationId() { return conversationId; }
        ConversationTurnStateService turnStateService() { return turnStateService; }
        ExecutionBridge bridge() { return bridge; }
        WebSocketSession socket() { return socket; }
        AgentChannelWebSocketHandler handler() { return handler; }
        long activeTurnId() { return 11L; }
        int acceptedTurnCount() throws Exception {
            java.lang.reflect.Field field = AgentChannelWebSocketHandler.class
                    .getDeclaredField("acceptedTurns");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<UUID, Set<Integer>> turns = (Map<UUID, Set<Integer>>) field.get(handler);
            Set<Integer> sessionTurns = turns.get(sessionId);
            return sessionTurns == null ? 0 : sessionTurns.size();
        }

        List<JsonNode> frames() throws Exception {
            ArgumentCaptor<UserFrame<String>> captor = ArgumentCaptor.forClass(UserFrame.class);
            org.mockito.Mockito.verify(transport, org.mockito.Mockito.atLeast(0)).sendToUser(captor.capture());
            List<JsonNode> frames = new ArrayList<>();
            for (UserFrame<String> frame : captor.getAllValues()) {
                FramePayload<String> payload = frame.payload();
                frames.add(mapper.readTree(((FramePayload.Raw) payload).serialized()));
            }
            return frames;
        }
    }
}
