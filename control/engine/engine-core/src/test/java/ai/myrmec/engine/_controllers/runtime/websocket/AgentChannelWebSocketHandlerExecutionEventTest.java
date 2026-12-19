// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime.websocket;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.run.HarnessRunService;
import ai.myrmec.engine.harness.runtime.session.ConversationTurnStateService;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.ExecutionBridge;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.websocket.ChannelConnectionRegistry;
import ai.myrmec.engine.websocket.ChannelTokenService;
import ai.myrmec.engine.workflow.ConversationEventIngestionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class AgentChannelWebSocketHandlerExecutionEventTest {
    @Test
    void toolOutputIsBroadcastAndNotPersistedAsDurableEvent() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        SessionRepository sessions = mock(SessionRepository.class);
        ConversationEventIngestionService ingestion = mock(ConversationEventIngestionService.class);
        ExecutionBridge bridge = mock(ExecutionBridge.class);
        WebSocketSession socket = mock(WebSocketSession.class);

        UUID instanceId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        Session session = new Session();
        session.setId(sessionId);
        session.setServiceType("CONVERSATION");
        when(sessions.findById(sessionId)).thenReturn(java.util.Optional.of(session));

        Map<String, Object> attributes = new HashMap<>();
        attributes.put(AbstractChannel.ATTR_HOST_INSTANCE_ID, instanceId);
        attributes.put(AgentChannelWebSocketHandler.ATTR_BOUND_SESSION_ID, sessionId);
        when(socket.getAttributes()).thenReturn(attributes);

        AgentChannelWebSocketHandler handler = new AgentChannelWebSocketHandler(
                mapper,
                mock(ChannelTokenService.class),
                mock(ChannelConnectionRegistry.class),
                sessions,
                mock(SessionAllocator.class),
                mock(ExecutionCommandSender.class),
                mock(HarnessRunService.class),
                mock(ConversationTurnStateService.class),
                mock(MessageTransport.class),
                ingestion,
                bridge,
                mock(AgentHostInstanceRepository.class));

        ExecutionEventPayload payload = new ExecutionEventPayload(
                null,
                UUID.randomUUID(),
                "TOOL_OUTPUT",
                Instant.parse("2026-12-19T12:00:00Z"),
                Map.of("callId", "call-1", "chunk", "bounded output"));
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(
                HostProtocol.EXECUTION_EVENT, null, payload, mapper);
        envelope.setMessageId("msg-tool-output");
        envelope.setTurn(1);

        Method method = AgentChannelWebSocketHandler.class.getDeclaredMethod(
                "handleExecutionEvent", WebSocketSession.class, HostProtocolEnvelope.class);
        method.setAccessible(true);
        method.invoke(handler, socket, envelope);

        verify(ingestion, never()).ingest(any(Session.class), any(ExecutionEventPayload.class));
        verify(bridge).onConversationEvent(any(UUID.class), any(ExecutionEventPayload.class));
        verify(socket, never()).sendMessage(any(TextMessage.class));
        assertTrue(session.getServiceType().equals("CONVERSATION"));
    }
}
