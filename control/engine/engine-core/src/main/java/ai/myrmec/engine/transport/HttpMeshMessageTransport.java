// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.transport;

import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.node.AgentRelayRequest;
import ai.myrmec.engine.node.EngineNode;
import ai.myrmec.engine.node.EngineNodeRepository;
import ai.myrmec.engine.node.NodeRegistryService;
import ai.myrmec.engine.node.StreamRelayRequest;
import ai.myrmec.engine.spi.transport.AgentFrame;
import ai.myrmec.engine.spi.transport.FramePayload;
import ai.myrmec.engine.spi.transport.HostFrame;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * OSS default {@link MessageTransport}: direct HTTP between replicas with a
 * local-consumer arm for self-owned sockets. Single-node deployments exercise
 * only the local arm (negligible cost).
 *
 * <p><b>Ownership resolution</b> is durable state, the broker-free analogue of
 * a stream's consumer group: {@code sessionId → Session.hostInstanceId →
 * AgentHostInstance.control_node_id}. A local consumer bound via
 * {@link #bindAgentChannel} / {@link #bindHostChannel} is the self-owned fast
 * path; otherwise the frame is relayed to the owning replica's
 * {@code /api/v1/internal/agent-relay}. There is no relay-service lookup/hop —
 * this transport is the single ownership authority.</p>
 */
@Slf4j
public class HttpMeshMessageTransport implements MessageTransport {

    private final EngineNodeRepository nodeRepository;
    private final NodeRegistryService nodeRegistry;
    private final SessionRepository sessionRepository;
    private final AgentHostInstanceRepository instanceRepository;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final boolean relayEnabled;
    private final String relaySecret;

    private final Map<UUID, AgentDelivery> agentChannels = new ConcurrentHashMap<>();
    private final Map<UUID, HostDelivery> hostChannels = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UserDelivery>> userChannels = new ConcurrentHashMap<>();

    public HttpMeshMessageTransport(
            EngineNodeRepository nodeRepository,
            NodeRegistryService nodeRegistry,
            SessionRepository sessionRepository,
            AgentHostInstanceRepository instanceRepository,
            ObjectMapper objectMapper,
            boolean relayEnabled,
            String relaySecret) {
        this.nodeRepository = nodeRepository;
        this.nodeRegistry = nodeRegistry;
        this.sessionRepository = sessionRepository;
        this.instanceRepository = instanceRepository;
        this.objectMapper = objectMapper;
        this.relayEnabled = relayEnabled;
        this.relaySecret = relaySecret;
        this.restClient = RestClient.create();
        log.info("MessageTransport: HTTP mesh active (relay {})", relayEnabled ? "enabled" : "disabled");
    }

    /** Raw payloads forward verbatim; Typed payloads serialize once. */
    private String toWire(FramePayload<?> payload) {
        if (payload instanceof FramePayload.Raw r) {
            return r.serialized();
        }
        FramePayload.Typed<?> t = (FramePayload.Typed<?>) payload;
        try {
            return objectMapper.writeValueAsString(t.value());
        } catch (Exception e) {
            throw new IllegalStateException("Frame serialization failed", e);
        }
    }

    @Override
    public <T> boolean sendToAgent(AgentFrame<T> frame) {
        String json = toWire(frame.payload());
        AgentDelivery local = agentChannels.get(frame.sessionId());
        if (local != null) {
            return local.deliver(json);
        }
        // No local consumer: the socket lives on another replica. Resolve
        // sessionId → hostInstanceId → control_node_id and forward it there.
        String owningReplica = owningReplicaOfSession(frame.sessionId());
        if (owningReplica == null || isSelf(owningReplica)) {
            // Unresolvable, or self-owned but no local consumer — no live socket.
            return false;
        }
        UUID hostInstanceId = hostInstanceIdOfSession(frame.sessionId());
        return forwardAgentFrame(owningReplica, hostInstanceId, frame.sessionId(), json);
    }

    @Override
    public <T> boolean sendToHost(HostFrame<T> frame) {
        String json = toWire(frame.payload());
        HostDelivery local = hostChannels.get(frame.hostInstanceId());
        if (local != null) {
            return local.deliver(json);
        }
        String owningReplica = owningReplicaOfInstance(frame.hostInstanceId());
        if (owningReplica == null || isSelf(owningReplica)) {
            return false;
        }
        return forwardHostFrame(owningReplica, frame.hostInstanceId(), json);
    }

    @Override
    public <T> void sendToUser(UserFrame<T> frame) {
        String json = toWire(frame.payload());
        deliverLocal(frame.conversationId(), json);
        // Cross-replica fan-out: POST to every UP peer (self skipped).
        if (!relayEnabled || relaySecret.isBlank() || nodeRepository == null) {
            return;
        }
        List<EngineNode> peers = nodeRepository.findByStatus(EngineNode.Status.UP);
        for (EngineNode peer : peers) {
            if (nodeRegistry != null && peer.getNodeId().equals(nodeRegistry.getSelfNodeId())) {
                continue;
            }
            try {
                restClient.post()
                        .uri("http://{addr}/api/v1/internal/stream-relay", peer.getAddress())
                        .header("X-Node-Secret", relaySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new StreamRelayRequest(frame.conversationId(), json))
                        .retrieve()
                        .body(Boolean.class);
            } catch (Exception e) {
                // fan-out is best-effort
            }
        }
    }

    @Override
    public void bindAgentChannel(UUID sessionId, AgentDelivery cb) {
        agentChannels.put(sessionId, cb);
    }

    @Override
    public void unbindAgentChannel(UUID sessionId) {
        agentChannels.remove(sessionId);
    }

    @Override
    public void bindHostChannel(UUID hostInstanceId, HostDelivery cb) {
        hostChannels.put(hostInstanceId, cb);
    }

    @Override
    public void unbindHostChannel(UUID hostInstanceId) {
        hostChannels.remove(hostInstanceId);
    }

    @Override
    public void bindUserChannel(UUID conversationId, UserDelivery cb) {
        userChannels.computeIfAbsent(conversationId, k -> new CopyOnWriteArraySet<>()).add(cb);
    }

    @Override
    public void unbindUserChannel(UUID conversationId, UserDelivery cb) {
        Set<UserDelivery> set = userChannels.get(conversationId);
        if (set != null) {
            set.remove(cb);
            if (set.isEmpty()) {
                userChannels.remove(conversationId);
            }
        }
    }

    /** Inbound relay entry (called by StreamRelayController); local-only delivery. */
    @Override
    public void handleInboundUserFrame(UUID conversationId, String frame) {
        deliverLocal(conversationId, frame);
    }

    private void deliverLocal(UUID conversationId, String json) {
        Set<UserDelivery> set = userChannels.get(conversationId);
        if (set == null) {
            return;
        }
        for (UserDelivery cb : set) {
            if (!cb.deliver(json)) {
                set.remove(cb);
            }
        }
    }

    // ── Ownership resolution (durable state, broker-free) ────────────────

    private String owningReplicaOfSession(UUID sessionId) {
        if (sessionRepository == null) {
            return null;
        }
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return null;
        }
        return owningReplicaOfInstance(session.getHostInstanceId());
    }

    private UUID hostInstanceIdOfSession(UUID sessionId) {
        if (sessionRepository == null) {
            return null;
        }
        return sessionRepository.findById(sessionId).map(Session::getHostInstanceId).orElse(null);
    }

    private String owningReplicaOfInstance(UUID hostInstanceId) {
        if (hostInstanceId == null || instanceRepository == null) {
            return null;
        }
        return instanceRepository.findById(hostInstanceId)
                .map(AgentHostInstance::getControlNodeId).orElse(null);
    }

    private boolean isSelf(String nodeId) {
        return nodeRegistry != null && nodeId.equals(nodeRegistry.getSelfNodeId());
    }

    private String addressOf(String nodeId) {
        if (nodeRepository == null) {
            return null;
        }
        return nodeRepository.findById(nodeId)
                .filter(node -> node.getStatus() != EngineNode.Status.DOWN)
                .map(EngineNode::getAddress).orElse(null);
    }

    // ── Forward to the owning replica ───────────────────────────────────────

    private boolean forwardAgentFrame(String owningReplica, UUID hostInstanceId, UUID sessionId, String json) {
        String address = addressOf(owningReplica);
        if (address == null || !relayEnabled || relaySecret.isBlank()) {
            return false;
        }
        try {
            Boolean delivered = restClient.post()
                    .uri("http://{addr}/api/v1/internal/agent-relay", address)
                    .header("X-Node-Secret", relaySecret)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new AgentRelayRequest(hostInstanceId, json, sessionId))
                    .retrieve()
                    .body(Boolean.class);
            return Boolean.TRUE.equals(delivered);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean forwardHostFrame(String owningReplica, UUID hostInstanceId, String json) {
        String address = addressOf(owningReplica);
        if (address == null || !relayEnabled || relaySecret.isBlank()) {
            return false;
        }
        try {
            Boolean delivered = restClient.post()
                    .uri("http://{addr}/api/v1/internal/agent-relay", address)
                    .header("X-Node-Secret", relaySecret)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new AgentRelayRequest(hostInstanceId, json))
                    .retrieve()
                    .body(Boolean.class);
            return Boolean.TRUE.equals(delivered);
        } catch (Exception e) {
            return false;
        }
    }
}
