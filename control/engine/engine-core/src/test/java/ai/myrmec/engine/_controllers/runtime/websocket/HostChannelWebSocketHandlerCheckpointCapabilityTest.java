// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.SessionInteractionCapability;
import ai.myrmec.engine._protocol.payload.HostOpenedPayload;
import ai.myrmec.engine.agent.AgentCheckpointSettings;
import ai.myrmec.engine.agent.AgentHost;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.AgentHostRepository;
import ai.myrmec.engine.agent.AgentHostType;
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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class HostChannelWebSocketHandlerCheckpointCapabilityTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void hostOpenedCarriesCapabilityFromAgentCheckpointSettings() throws Exception {
        UUID hostId = UUID.randomUUID();
        AgentHost host = mock(AgentHost.class);
        lenient().when(host.getId()).thenReturn(hostId);
        lenient().when(host.getHostType()).thenReturn(AgentHostType.MANAGED);
        lenient().when(host.getMaxAgents()).thenReturn(4);

        AgentHostRepository hosts = mock(AgentHostRepository.class);
        when(hosts.findById(hostId)).thenReturn(Optional.of(host));

        AgentHostInstanceRepository instances = mock(AgentHostInstanceRepository.class);
        when(instances.findByAgentHostIdAndInstanceNonceAndStatus(any(), any(), any()))
                .thenReturn(Optional.empty());
        when(instances.findByAgentHostIdAndStatus(any(), any())).thenReturn(java.util.List.of());
        when(instances.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        EncryptionService encryption = mock(EncryptionService.class);
        when(encryption.encrypt(any(String.class))).thenAnswer(invocation ->
                ("enc:" + invocation.getArgument(0)).getBytes());

        NodeRegistryService nodes = mock(NodeRegistryService.class);
        when(nodes.getSelfNodeId()).thenReturn("node-1");

        AgentCheckpointSettings settings = mock(AgentCheckpointSettings.class);
        when(settings.toCapability()).thenReturn(new HostOpenedPayload.AgentCheckpointCapability(
                true,
                "remote",
                "https://checkpoints.example.test/api/v1/agent/checkpoints",
                1));

        HostChannelWebSocketHandler handler = handler(hosts, instances, encryption, nodes, settings);
        WebSocketSession socket = socket(hostId);

        String open = """
                { "protocolVersion": 1, "messageId": "checkpoint-open", "type": "host.open",
                  "sentAt": "%s", "payload": { "instanceNonce": "%s", "hostname": "laptop",
                  "runtimeVersion": "1.8.0", "supportedProtocolVersions": [1], "poolSize": 2,
                  "capabilities": { "sessionInteraction": { "version": 1, "temporaryHold": true } },
                  "reportedCapacity": {} } }
                """.formatted(Instant.now(), UUID.randomUUID());
        HostProtocolEnvelope envelope = mapper.treeToValue(
                mapper.readTree(open), HostProtocolEnvelope.class);

        Method handleHostOpen = HostChannelWebSocketHandler.class.getDeclaredMethod(
                "handleHostOpen", WebSocketSession.class, HostProtocolEnvelope.class);
        handleHostOpen.setAccessible(true);
        handleHostOpen.invoke(handler, socket, envelope);

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(socket).sendMessage(captor.capture());
        JsonNode frame = mapper.readTree(captor.getValue().getPayload());
        JsonNode payload = frame.path("payload");
        assertThat(frame.path("type").asText()).isEqualTo(HostProtocol.HOST_OPENED);
        assertThat(payload.path("agentCheckpoints").path("enabled").asBoolean()).isTrue();
        assertThat(payload.path("agentCheckpoints").path("mode").asText()).isEqualTo("remote");
        assertThat(payload.path("agentCheckpoints").path("baseUrl").asText())
                .isEqualTo("https://checkpoints.example.test/api/v1/agent/checkpoints");
        assertThat(payload.path("agentCheckpoints").path("version").asInt()).isEqualTo(1);
    }

    @Test
    void helperOmitsCapabilityWhenSettingsReturnNull() {
        AgentCheckpointSettings settings = mock(AgentCheckpointSettings.class);
        when(settings.toCapability()).thenReturn(null);
        HostChannelWebSocketHandler handler = handler(
                mock(AgentHostRepository.class),
                mock(AgentHostInstanceRepository.class),
                mock(EncryptionService.class),
                mock(NodeRegistryService.class),
                settings);

        HostOpenedPayload payload = handler.hostOpenedPayload(
                UUID.randomUUID(),
                1,
                1,
                "node-1",
                "psk",
                UUID.randomUUID(),
                SessionInteractionCapability.required());

        assertThat(payload.agentCheckpoints()).isNull();
    }

    private HostChannelWebSocketHandler handler(
            AgentHostRepository hosts,
            AgentHostInstanceRepository instances,
            EncryptionService encryption,
            NodeRegistryService nodes,
            AgentCheckpointSettings settings) {
        return new HostChannelWebSocketHandler(
                mapper,
                hosts,
                mock(HostConnectionManager.class),
                mock(ChannelConnectionRegistry.class),
                nodes,
                mock(SessionRepository.class),
                mock(MessageTransport.class),
                encryption,
                mock(HostResumeReconcileService.class),
                mock(HarnessRunService.class),
                mock(ExecutionCommandSender.class),
                instances,
                mock(SessionAllocator.class),
                settings);
    }

    private WebSocketSession socket(UUID hostId) {
        WebSocketSession socket = mock(WebSocketSession.class);
        lenient().when(socket.getId()).thenReturn("checkpoint-host-socket");
        lenient().when(socket.isOpen()).thenReturn(true);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(HostControlHandshakeInterceptor.ATTR_HOST_ID, hostId);
        lenient().when(socket.getAttributes()).thenReturn(attributes);
        return socket;
    }
}
