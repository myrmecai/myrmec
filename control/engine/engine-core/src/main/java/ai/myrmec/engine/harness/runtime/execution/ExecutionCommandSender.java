// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.execution;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._protocol.payload.ExecutionCancelPayload;
import ai.myrmec.engine._protocol.payload.ExecutionPolicyUpdatePayload;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.InteractionMessagePayload;
import ai.myrmec.engine._protocol.payload.InteractionRequestPayload;
import ai.myrmec.engine._protocol.payload.OrchestrationExecutionStartPayload;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.SessionPolicyService;
import ai.myrmec.engine.spi.transport.AgentFrame;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Engine→host execution commands (§8.1/§8.8): the frame is serialized once and
 * handed to the pluggable {@link MessageTransport}, which delivers it to the
 * replica holding the session's agent socket (resolving ownership internally
 * from durable session state, or via a broker's consumer group in EE).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ExecutionCommandSender {

    private final MessageTransport transport;
    private final SessionRepository sessionRepository;
    private final ObjectMapper objectMapper;

    @Value("${myrmec.host.execution-start-timeout-seconds:300}")
    private int executionStartTimeoutSeconds;

    /** sessionId → the serialized execution.start frame awaiting channel bind. */
    private final Map<UUID, String> pendingStarts = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> pendingResumeStarts = ConcurrentHashMap.newKeySet();

    /** §8.1: send execution.start for a conversation turn. */
    public boolean startConversation(SessionExecution execution, Session session,
                                     ExecutionStartPayload payload) {
        return sendExecutionStart(execution, session, payload);
    }

    /**
     * §8.1: send execution.start for an ordinary (non-orchestration) workflow
     * step — the same §8.1 input-block shape as a conversation turn, shipped on
     * the WORKFLOW session the allocator gave the task.
     */
    public boolean startExecution(SessionExecution execution, Session session,
                                  ExecutionStartPayload payload) {
        return sendExecutionStart(execution, session, payload);
    }

    /** §8.1: send execution.start for an orchestration attempt (§16.2 shape). */
    public boolean startOrchestration(SessionExecution execution, Session session,
                                      OrchestrationExecutionStartPayload payload) {
        return sendExecutionStart(execution, session, payload);
    }

    /**
     * Shared execution.start arm: serialize, then deliver on the dedicated
     * channel if bound; otherwise queue the frame and deliver it on channel
     * bind (the agent SDK never receives execution.* on the control socket).
     */
    private boolean sendExecutionStart(SessionExecution execution, Session session, Object payload) {
        boolean queuedResume = payload instanceof ExecutionStartPayload start && start.resume() != null
                || session.getPendingUserAction() != null || session.getPendingMessageId() != null;
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(HostProtocol.EXECUTION_START, null, payload, objectMapper);
        envelope.setExecutionId(execution.getId());
        envelope.setSessionId(session.getId());
        envelope.setTurn(execution.getSequenceNo());
        try {
            String json = objectMapper.writeValueAsString(envelope);
            boolean sent = transport.sendToAgent(AgentFrame.raw(session.getId(), json));
            if (!sent) {
                // Channel not bound yet — queue for the bind flush.
                pendingStarts.put(session.getId(), json);
                if (queuedResume) {
                    pendingResumeStarts.add(session.getId());
                }
                log.debug("Queued execution.start for session {} (channel not bound yet)", session.getId());
            } else {
                publishActiveTurn(session, queuedResume, Long.valueOf(execution.getSequenceNo()));
            }
            return sent;
        } catch (Exception e) {
            return false;
        }
    }
    public boolean sendExecutionStart(UUID sessionId, ExecutionStartPayload payload) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return false;
        }
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(HostProtocol.EXECUTION_START, null, payload, objectMapper);
        envelope.setSessionId(sessionId);
        envelope.setTurn(payload.turn().intValue());
        try {
            String json = objectMapper.writeValueAsString(envelope);
            // 037 no-queueing: an unbound channel is a delivery FAILURE the
            // caller surfaces to the sender — the conversation path never
            // parks a start. (The execution-keyed variant above keeps its
            // bind-flush queue for the legacy workflow path.)
            boolean sent = transport.sendToAgent(AgentFrame.raw(sessionId, json));
            if (sent) {
                boolean resumed = payload.resume() != null
                        || session.getPendingUserAction() != null
                        || session.getPendingMessageId() != null;
                publishActiveTurn(session, resumed, payload.turn());
            }
            return sent;
        } catch (Exception e) {
            return false;
        }
    }

    /** Publish the authoritative active-turn identity for UI stale-frame guards. */
    private void publishActiveTurn(Session session, boolean resumed, Long turn) {
        if (!"CONVERSATION".equals(session.getServiceType())
                || session.getRefId() == null || turn == null) {
            return;
        }
        try {
            String type = resumed ? MessageType.EXECUTION_RESUMED : MessageType.TURN_STATE;
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("conversationId", session.getRefId().toString());
            body.put("turnId", Long.toString(turn));
            body.put("active", true);
            if (MessageType.EXECUTION_RESUMED.equals(type)) {
                body.put("terminalKind", "RESUMED");
            }
            String json = objectMapper.writeValueAsString(WebSocketMessage.of(type, body));
            transport.sendToUser(UserFrame.raw(session.getRefId(), json));
        } catch (Exception e) {
            log.warn("Failed to publish active turn {} for conversation {}: {}",
                    turn, session.getRefId(), e.getMessage());
        }
    }

    /** Flush a queued execution.start once the session's channel binds. */
    public void flushPendingStart(UUID sessionId) {
        String json = pendingStarts.remove(sessionId);
        if (json == null) {
            return;
        }
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return;
        }
        boolean sent = transport.sendToAgent(AgentFrame.raw(sessionId, json));
        if (!sent) {
            // Still unbound (shouldn't happen on a bind flush) — re-queue.
            pendingStarts.put(sessionId, json);
        } else {
            boolean resumed = pendingResumeStarts.remove(sessionId);
            long turn = turnOf(json);
            if (turn >= 0) {
                publishActiveTurn(session, resumed, turn);
            }
            log.debug("Flushed queued execution.start for session {}", sessionId);
        }
    }

    private long turnOf(String json) {
        try {
            com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(json).path("turn");
            return node.isNumber() ? node.asLong() : -1L;
        } catch (Exception e) {
            return -1L;
        }
    }

    /** Drop any queued start for a session (reject / close). */
    public void discardPendingStart(UUID sessionId) {
        pendingStarts.remove(sessionId);
        pendingResumeStarts.remove(sessionId);
    }

    /** §8.8: request cancellation. */
    public boolean cancel(SessionExecution execution, Session session, UUID dispatchId,
                          String reasonCode, int gracePeriodSeconds) {
        return send(HostProtocol.EXECUTION_CANCEL,
                null, new ExecutionCancelPayload(execution.getId(), dispatchId, reasonCode,
                        java.time.Instant.now(), gracePeriodSeconds),
                execution.getId(), session.getId(), execution.getSequenceNo());
    }

    /**
     * §8.7: send an tighten-only policy update carrying the engine's durably
     * accounted usage. Called by {@link SessionPolicyService} when a session's
     * accounted usage advances past the last-sent snapshot.
     */
    public boolean policyUpdate(SessionExecution execution, Session session, UUID dispatchId,
                                ExecutionPolicyUpdatePayload payload) {
        return send(HostProtocol.EXECUTION_POLICY_UPDATE,
                null, payload, execution.getId(), session.getId(), execution.getSequenceNo());
    }

    /**
     * Serialize once, then route on the session's dedicated channel (the agent
     * SDK receives all execution.* frames there). Sets the envelope's {@code turn}
     * (the per-session {@code sequenceNo}) — the agent-channel identity model.
     */
    private boolean send(String type, String correlationId,
                         Object payload, UUID executionId, UUID sessionId, Integer turn) {
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(type, correlationId, payload, objectMapper);
        envelope.setExecutionId(executionId);
        envelope.setSessionId(sessionId);
        envelope.setTurn(turn);
        try {
            String json = objectMapper.writeValueAsString(envelope);
            return transport.sendToAgent(AgentFrame.raw(sessionId, json));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * §3.4 (plan 2026-10-03-session-interaction): send an ALREADY-PERSISTED
     * envelope. The outbox row's map IS the wire envelope (its {@code id} is
     * the frame's {@code messageId}); this re-serializes the STORED map and
     * hands the exact bytes to the relay — never a rebuilt envelope, never a
     * reminted messageId. Dedicated-channel first (§22.3/D7: session frames
     * ride the session's bound Agent Channel). Returns false when nothing
     * was delivered; the outbox row stays PENDING for retransmission.
     */
    public boolean sendPersisted(UUID sessionId, UUID hostInstanceId,
                                 Map<String, Object> storedEnvelope) {
        try {
            String json = objectMapper.writeValueAsString(storedEnvelope);
            boolean sent = transport.sendToAgent(AgentFrame.raw(sessionId, json));
            if (!sent) {
                log.debug("Persisted envelope {} undelivered on the dedicated channel "
                        + "(session {}) — outbox row stays PENDING", storedEnvelope.get("messageId"), sessionId);
            }
            return sent;
        } catch (Exception e) {
            log.warn("Persisted-envelope send failed (session {}): {}", sessionId, e.getMessage());
            return false;
        }
    }

    /**
     * §22.6 steering: send {@code interaction.message} — the human's text
     * into the RUNNING turn, on the bound Agent Channel. No queueing: a
     * steering frame is meaningless without a bound channel (the SDK's
     * inbox drains it into the running turn; there is no turn to drain
     * into when unbound). Returns false when the channel is not bound or
     * the send failed — the caller surfaces the failure to the sender.
     */
    /**
     * Send a session-level {@code interaction.request} (workspace tree /
     * search / status). No {@code turn} is stamped: these are between-turn
     * queries, and the SDK's schema makes turn optional for this frame.
     * Returns false when the dedicated channel is unbound.
     */
    public boolean sendInteractionRequest(UUID sessionId, String action,
                                         Map<String, Object> args) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return false;
        }
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(
                HostProtocol.INTERACTION_REQUEST, null,
                new InteractionRequestPayload(action, args), objectMapper);
        envelope.setSessionId(sessionId);
        try {
            String json = objectMapper.writeValueAsString(envelope);
            return transport.sendToAgent(AgentFrame.raw(sessionId, json));
        } catch (Exception e) {
            log.warn("interaction.request send failed (session {}): {}", sessionId, e.getMessage());
            return false;
        }
    }

    public boolean sendInteractionMessage(UUID sessionId, long turn, String text) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return false;
        }
        HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(
                HostProtocol.INTERACTION_MESSAGE, null,
                new InteractionMessagePayload(text, java.time.Instant.now(), "USER"),
                objectMapper);
        envelope.setSessionId(sessionId);
        envelope.setTurn((int) turn);
        try {
            String json = objectMapper.writeValueAsString(envelope);
            return transport.sendToAgent(AgentFrame.raw(sessionId, json));
        } catch (Exception e) {
            log.warn("interaction.message send failed (session {}): {}", sessionId, e.getMessage());
            return false;
        }
    }
}