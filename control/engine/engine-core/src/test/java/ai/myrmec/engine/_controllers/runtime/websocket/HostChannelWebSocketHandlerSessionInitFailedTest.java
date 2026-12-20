// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime.websocket;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.payload.SessionInitFailedPayload;
import ai.myrmec.engine.agent.AgentCheckpointSettings;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.AgentHostRepository;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.run.HarnessRunService;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.node.NodeRegistryService;
import ai.myrmec.engine.spi.crypto.EncryptionService;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.websocket.ChannelConnectionRegistry;
import ai.myrmec.engine.websocket.HostConnectionManager;
import ai.myrmec.engine.websocket.HostResumeReconcileService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class HostChannelWebSocketHandlerSessionInitFailedTest {

    @Test
    void sessionInitFailedDelegatesAndAcknowledges() throws Exception {
        HarnessRunService runService = mock(HarnessRunService.class);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        HostChannelWebSocketHandler handler = new HostChannelWebSocketHandler(
                mapper,
                mock(AgentHostRepository.class),
                mock(HostConnectionManager.class),
                mock(ChannelConnectionRegistry.class),
                mock(NodeRegistryService.class),
                mock(SessionRepository.class),
                mock(MessageTransport.class),
                mock(EncryptionService.class),
                mock(HostResumeReconcileService.class),
                runService,
                mock(ExecutionCommandSender.class),
                mock(AgentHostInstanceRepository.class),
                mock(SessionAllocator.class),
                mock(AgentCheckpointSettings.class));
        WebSocketSession socket = mock(WebSocketSession.class);
        UUID instanceId = UUID.randomUUID();
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(AbstractChannel.ATTR_HOST_INSTANCE_ID, instanceId);
        when(socket.getAttributes()).thenReturn(attributes);
        UUID sessionId = UUID.randomUUID();
        SessionInitFailedPayload payload = new SessionInitFailedPayload(
                "AGENT_INIT_FAILED", "spawn git ENOENT", true, true, Instant.now());
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(
                HostProtocol.SESSION_INIT_FAILED, null, payload, mapper);
        envelope.setMessageId("msg-init-failed");
        envelope.setSessionId(sessionId);

        Method handleTextMessage = HostChannelWebSocketHandler.class
                .getDeclaredMethod("handleTextMessage", WebSocketSession.class, TextMessage.class);
        handleTextMessage.setAccessible(true);
        handleTextMessage.invoke(handler, socket, new TextMessage(mapper.writeValueAsString(envelope)));

        verify(runService).onSessionInitFailed(eq(sessionId), any(SessionInitFailedPayload.class), eq(instanceId));
        ArgumentCaptor<TextMessage> reply = ArgumentCaptor.forClass(TextMessage.class);
        verify(socket).sendMessage(reply.capture());
        assertTrue(reply.getValue().getPayload().contains("protocol.ack"));
        assertTrue(reply.getValue().getPayload().contains("msg-init-failed"));
    }
}
