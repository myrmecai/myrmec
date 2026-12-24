// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime.websocket;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._protocol.payload.ChannelOpenPayload;
import ai.myrmec.engine._protocol.payload.ChannelOpenedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionApprovalRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionCompletePayload;
import ai.myrmec.engine._protocol.payload.ExecutionDeltaPayload;
import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine._protocol.payload.ExecutionFailedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionInputRequestedPayload;
import ai.myrmec.engine._protocol.payload.InteractionResponsePayload;
import ai.myrmec.engine._protocol.payload.ExecutionPausedPayload;
import ai.myrmec.engine._protocol.payload.MessageDeltaPayload;
import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;
import ai.myrmec.engine._protocol.payload.SessionCloseReason;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.run.HarnessRunService;
import ai.myrmec.engine.harness.runtime.session.ConversationTurnStateService;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.ExecutionBridge;
import ai.myrmec.engine.spi.transport.HostFrame;
import ai.myrmec.engine.websocket.ChannelConnectionRegistry;
import ai.myrmec.engine.websocket.ChannelTokenService;
import ai.myrmec.engine.workflow.ConversationEventIngestionService;
import ai.myrmec.engine.workflow.ExecutionEventDurability;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The dedicated session-channel socket (protocol §7.5, D7/§22.8). After
 * receiving {@code session.open} a host MAY open this endpoint and bind it
 * to one session with {@code channel.open}; the offer token (single-session,
 * short-lived, single-use, §15 rule 7 transport-binding-only) is consumed on
 * that first frame.
 *
 * <p>The handshake is the same HOST_JWT gate as the control socket; the
 * channel token rides the payload, NOT the auth. Execution traffic on the
 * bound socket takes the SAME inbound arm as the control socket (delegated);
 * control-only frames get INVALID_MESSAGE. <b>Channel loss is FATAL for the
 * bound session (D7, §22.8): the close callback runs the engine's EXISTING
 * close path ({@link SessionAllocator#close}) with the closest existing
 * fatal reason, so capacity returns, durable records stay available for
 * reconciliation, and engine failure/retry policy determines a new attempt.
 * No auto-resume, no control-socket rebind.</b></p>
 */
@Slf4j
@Component
@AllArgsConstructor
public class AgentChannelWebSocketHandler extends AbstractChannel {

    static final String ATTR_BOUND_SESSION_ID = "channelBoundSessionId";

    private final ObjectMapper objectMapper;
    private final ChannelTokenService channelTokenService;
    private final ChannelConnectionRegistry channelRegistry;
    private final SessionRepository sessionRepository;
    private final SessionAllocator sessionAllocator;
    private final ExecutionCommandSender executionCommandSender;
    private final HarnessRunService harnessRunService;
    private final ConversationTurnStateService turnStateService;

	private final MessageTransport transport;
	private final ConversationEventIngestionService conversationEventIngestionService;
	private final ExecutionBridge executionBridge;
	private final AgentHostInstanceRepository instanceRepository;

	/** Terminal states for conversation turns (§8.5/8.6/8.8). */
	private enum TerminalState { COMPLETED, FAILED, PAUSED, CANCELLED }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        final HostProtocolEnvelope envelope;
        try {
            envelope = HostProtocolEnvelope.parse(objectMapper, message.getPayload());
        } catch (Exception e) {
            log.warn("Malformed channel frame rejected: {}", e.getMessage());
            sendError(socket, null, HostProtocol.INVALID_MESSAGE,
                    "Frame is not a valid envelope");
            return;
        }
        String shapeError = envelope.validate();
        if (shapeError != null) {
            sendError(socket, envelope.getMessageId(), shapeError,
                    "Envelope failed boundary validation");
            return;
        }

        UUID boundSession = (UUID) socket.getAttributes().get(ATTR_BOUND_SESSION_ID);
        if (boundSession == null) {
            // First (binding) frame.
            if (!HostProtocol.CHANNEL_OPEN.equals(envelope.getType())) {
                sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_STATE,
                        "The first frame on the channel socket must be channel.open");
                return;
            }
            bind(socket, envelope);
            return;
        }
        // Bound: execution traffic takes the SAME arm as the control socket;
        // everything else (session.*, host.*, another channel.open) is refused.
        handleChannelInbound(socket, envelope);
    }

    /** §7.5: consume the token, bind the socket, answer channel.opened. */
    private void bind(WebSocketSession socket, HostProtocolEnvelope envelope) {
        UUID authenticatedHostId = (UUID) socket.getAttributes()
                .get(HostControlHandshakeInterceptor.ATTR_HOST_ID);
        if (authenticatedHostId == null) {
            sendError(socket, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
                    "Connection is not host-authenticated");
            return;
        }
        ChannelOpenPayload open;
        try {
            open = objectMapper.treeToValue(envelope.getPayload(), ChannelOpenPayload.class);
        } catch (Exception e) {
            sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
                    "channel.open payload failed validation: " + e.getMessage());
            return;
        }
        if (open.sessionId() == null) {
            sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
                    "sessionId is required");
            return;
        }
        String token = extractToken(envelope.getPayload());
        if (token == null) {
            sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
                    "channel token is required");
            return;
        }
        
        // §15 rule 7: the token was minted for a specific (session, instance);
        // consume() enforces single-use, expiry, session binding, and that the
        // minting instance belongs to the handshake-authenticated host.
        ChannelTokenService.ConsumeResult result =
                channelTokenService.consume(token, open.sessionId(), authenticatedHostId);
        if (!result.ok()) {
            sendError(socket, envelope.getMessageId(), result.error(),
                    "channel.open rejected: invalid or misbound token");
            return;
        }
        // The minted binding, not the caller's claim, is authoritative. The
        // minting instance becomes the socket's connection identity so the
        // delegated control-handler arm sees the SAME identity shape it does
        // on the control socket (ATTR_HOST_INSTANCE_ID).
        socket.getAttributes().put(ATTR_BOUND_SESSION_ID, open.sessionId());
        socket.getAttributes().put(HostChannelWebSocketHandler.ATTR_HOST_INSTANCE_ID,
                result.hostInstanceId());
        
        channelRegistry.register(open.sessionId(), socket);

        // Register this replica as the agent-channel consumer so the transport
        // resolves sendToAgent(sessionId) to this socket (socket affinity).
        transport.bindAgentChannel(open.sessionId(), json -> {
            try {
                socket.sendMessage(new org.springframework.web.socket.TextMessage(json));
                return true;
            } catch (Exception e) {
                return false;
            }
        });

        // Flush a queued execution.start now that the channel is bound (the
        // turn is dispatched once the channel is live, mirroring the mock).
        executionCommandSender.flushPendingStart(open.sessionId());

        // The cursor is the engine's current highest contiguous sequence for
        // the session (the §12.3 replay resume point).
        long cursor = sessionRepository.findById(open.sessionId())
                .map(Session::getHighestContiguousSequence)
                .orElse(0L);
        log.info("Channel bound: session {} (resumeFrom {}, cursor {})",
                open.sessionId(), open.resumeFromSequence(), cursor);
        HostProtocolEnvelope reply = HostProtocolEnvelope.reply(
                HostProtocol.CHANNEL_OPENED, envelope.getMessageId(),
                new ChannelOpenedPayload(open.sessionId(), cursor), objectMapper);
        reply.setSessionId(open.sessionId());
        send(socket, reply);
		broadcastSessionLifecycle(open.sessionId(), MessageType.SESSION_ACTIVE, null);
		// Send execution.start to the host (the Agent will receive it on the dedicated channel).
	//	executionCommandSender.sendExecutionStart(open.sessionId(), startPayload);
    }

    /** The token is IN the payload, NOT the auth. */
    private String extractToken(JsonNode payload) {
        JsonNode tokenNode = payload.get("token");
        return tokenNode != null && !tokenNode.isNull() ? tokenNode.asText() : null;
    }

    private void sendError(WebSocketSession socket, String correlationId, String code,
                           String message) {
        send(socket, HostProtocolEnvelope.reply(HostProtocol.PROTOCOL_ERROR, correlationId,
                new ProtocolErrorPayload(code, message, false, correlationId,
                        "CONNECTION", null), objectMapper));
    }


    /** Test seam: direct access to the attribute map used by bind(). */
    java.util.Map<String, Object> getAttributesForTest(WebSocketSession socket) {
        return socket.getAttributes();
    }

    /**
     * Fan a UI-safe terminal frame out to the conversation's SSE viewers.
     * Best effort: an acknowledgement or audit path must never fail because a
     * viewer notification could not be serialized or delivered.
     */
    private void broadcastTerminal(String type, UUID conversationId, long turn,
                                   String terminalKind, ConversationMessage message) {
        broadcastTerminal(type, conversationId, turn, terminalKind, message, false);
    }

    private void broadcastTerminal(String type, UUID conversationId, long turn,
                                    String terminalKind, ConversationMessage message, boolean active) {
        try {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("conversationId", conversationId.toString());
            payload.put("turnId", Long.toString(turn));
            payload.put("terminalKind", terminalKind);
            if (message != null) {
                payload.put("messageId", message.getId().toString());
            }
            if (active) {
                payload.put("active", true);
            }
            String json = objectMapper.writeValueAsString(WebSocketMessage.of(type, payload));
            transport.sendToUser(UserFrame.raw(conversationId, json));
        } catch (Exception e) {
            log.warn("{} terminal fan-out for conversation {} failed: {}",
                    type, conversationId, e.getMessage());
        }
    }

    /**
     * D7 (§22.8): channel loss is FATAL for the bound session — run the
     * engine's EXISTING close path ({@link SessionAllocator#close}) so the
     * slot returns exactly once, durable execution records stay available
     * for reconciliation, and the engine's failure/retry policy (not a
     * channel rebind) determines a new attempt. The reason is the closest
     * existing fatal string ({@code HOST_LOST}): no new vocabulary.
     */
    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        UUID sessionId = (UUID) socket.getAttributes().get(ATTR_BOUND_SESSION_ID);
        if (sessionId == null) {
            return;
        }
        // Only a close of the LIVE binding is fatal: the registry supports
        // re-open replacing a stale binding, and a late close event from a
        // replaced socket must not kill the re-bound live session.
        if (!channelRegistry.unregister(sessionId, socket)) {
            log.debug("Stale channel socket closed for session {} (re-bound to a newer "
                    + "socket) — not fatal", sessionId);
            return;
        }
        transport.unbindAgentChannel(sessionId);
        log.warn("Dedicated channel lost for session {} ({}): FATAL (§22.8/D7) — "
                + "closing the session via the existing close path", sessionId, status);
        try {
            sessionAllocator.close(sessionId, SessionCloseReason.HOST_LOST);
        } catch (Exception e) {
            // The session row is durable engine state; a close-callback
            // failure must never propagate into the socket infra thread.
            log.warn("Fatal channel-close of session {} failed: {}", sessionId, e.getMessage());
        }
    }
	// ====================================================================
	// §7.5 dedicated channel: shared inbound arm for the channel socket
	// ====================================================================

	/**
	 * §7.5/§4.2: the SAME inbound arm as the control socket for
	 * {@code execution.delta} / {@code execution.event} / terminal frames. The
	 * channel socket carries the exact same envelopes and, after binding, the same
	 * {@code ATTR_HOST_INSTANCE_ID} identity attribute — so the private handling
	 * methods behave identically. Control-only frames ({@code session.*},
	 * {@code host.*}, lifecycle) get INVALID_MESSAGE.
	 */
	public void handleChannelInbound(WebSocketSession channelSocket, HostProtocolEnvelope envelope) {
		String type = envelope.getType();
		log.trace("Agent channel: {} session: {} ({})", type, envelope.getSessionId(), envelope.getMessageId());
		switch (type) {
		case HostProtocol.EXECUTION_ACCEPT -> handleExecutionAccept(channelSocket, envelope);
		case HostProtocol.EXECUTION_REJECT -> handleExecutionReject(channelSocket, envelope);
		case HostProtocol.EXECUTION_DELTA -> handleExecutionDelta(channelSocket, envelope);
		case HostProtocol.EXECUTION_EVENT -> handleExecutionEvent(channelSocket, envelope);
		case HostProtocol.EXECUTION_COMPLETE -> handleExecutionComplete(channelSocket, envelope);
		case HostProtocol.EXECUTION_FAILED -> handleExecutionFailed(channelSocket, envelope);
		case HostProtocol.EXECUTION_PAUSED -> handleExecutionPaused(channelSocket, envelope);
		case HostProtocol.EXECUTION_CANCELLED -> handleExecutionCancelled(channelSocket, envelope);
		// §8.7: approval requests ride the channel exactly like the
		// other host→engine execution frames.
		case HostProtocol.EXECUTION_APPROVAL_REQUESTED -> handleExecutionApprovalRequested(channelSocket, envelope);
		case HostProtocol.EXECUTION_INPUT_REQUESTED -> handleExecutionInputRequested(channelSocket, envelope);
		case HostProtocol.INTERACTION_RESPONSE -> handleInteractionResponse(channelSocket, envelope);
		default -> sendError(channelSocket, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
				"Frame type " + type + " is not permitted on the dedicated channel", false, "CONNECTION", null);
		}
	}

	/** §8.2: host durably admitted the execution — STARTING→RUNNING. */
	private void handleExecutionAccept(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.accept before host.opened", false, "EXECUTION", null);
			return;
		}
		try {
			Session sess = boundSession(session, envelope);
			if (sess == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.accept for an unknown session", false, "EXECUTION", null);
				return;
			}
			if (!sessionBelongsToInstance(sess, instanceId)) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"session does not belong to this connection", false, "EXECUTION", null);
				return;
			}
			// No-op: the turn is already marked in-flight at dispatch; the
			// SDK sends accept fire-and-forget (no ack expected).
			if (sess.getPendingUserAction() != null) {
				broadcastTerminal(MessageType.EXECUTION_RESUMED, sess.getRefId(),
						envelope.getTurn() == null ? 0L : envelope.getTurn().longValue(), "RESUMED", null, true);
			} else if (sess.getLastTerminalTurn() != null) {
				broadcastTerminal(MessageType.EXECUTION_RESUMED, sess.getRefId(),
						envelope.getTurn() == null ? 0L : envelope.getTurn().longValue(), "RESUMED", null, true);
				broadcastTerminal(MessageType.TURN_STATE, sess.getRefId(),
						envelope.getTurn() == null ? 0L : envelope.getTurn().longValue(), "ACTIVE", null, true);
			}
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.accept payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}
	/**
	 * Fan a session-lifecycle frame ({@code session.active} /
	 * {@code session.failed}) out to the conversation's SSE viewers. Best effort —
	 * a failed broadcast must never abort the session handshake. Only CONVERSATION
	 * sessions broadcast (workflow sessions have no SSE viewer surface).
	 */
	protected void broadcastSessionLifecycle(UUID sessionId, String type, String reason) {
		try {
			Session sess = sessionRepository.findById(sessionId).orElse(null);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				return;
			}
			Map<String, Object> payload = new java.util.LinkedHashMap<>();
			payload.put("conversationId", sess.getRefId().toString());
			payload.put("sessionId", sessionId.toString());
			if (reason != null) {
				payload.put("reason", reason);
			}
			payload.put("at", Instant.now().toString());
			String jsonFrame = objectMapper.writeValueAsString(WebSocketMessage.of(type, payload));
			transport.sendToUser(UserFrame.raw(sess.getRefId(), jsonFrame));
		} catch (Exception e) {
			log.warn("{} broadcast for session {} failed: {}", type, sessionId, e.getMessage());
		}
	}

	/**
	 * Agent → engine reply to a session-level {@code interaction.request}.
	 * Query results (workspace tree / search) are TRANSIENT: they are fanned
	 * out to the conversation's SSE viewers via {@link MessageTransport} and
	 * deliberately NOT ingested as durable events or conversation rows.
	 * The SDK echoes {@code action} + {@code requestId}, so no pending-request
	 * map is needed to choose the SSE frame type.
	 */
	private void handleInteractionResponse(WebSocketSession socket, HostProtocolEnvelope envelope) {
		try {
			Session sess = boundSession(socket, envelope);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"interaction.response for unknown/non-conversation session", false, "SESSION", null);
				return;
			}
			InteractionResponsePayload payload = objectMapper.treeToValue(
					envelope.getPayload(), InteractionResponsePayload.class);
			if (payload.action() == null) {
				sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
						"interaction.response requires an action", false, "SESSION", null);
				return;
			}

			String type;
			if (!payload.ok()) {
				type = MessageType.WORKTREE_ERROR;
			} else if (HostProtocol.WORKSPACE_ACTION_SEARCH.equals(payload.action())) {
				type = MessageType.WORKTREE_SEARCH;
			} else if (HostProtocol.WORKSPACE_ACTION_FILE.equals(payload.action())) {
				type = MessageType.WORKTREE_FILE;
			} else if (HostProtocol.WORKSPACE_ACTION_REVIEW_LIST.equals(payload.action())) {
				type = MessageType.WORKTREE_REVIEW_LIST;
			} else if (HostProtocol.WORKSPACE_ACTION_REVIEW_FILE.equals(payload.action())) {
				type = MessageType.WORKTREE_REVIEW_FILE;
			} else if (HostProtocol.WORKSPACE_ACTION_REVIEW_APPLY.equals(payload.action())) {
				type = MessageType.WORKTREE_REVIEW_APPLY_RESULT;
			} else if (HostProtocol.WORKSPACE_ACTION_REVIEW_UNDO.equals(payload.action())) {
				type = MessageType.WORKTREE_REVIEW_UNDO_RESULT;
			} else {
				type = MessageType.WORKTREE_TREE;
			}

			Map<String, Object> body = new java.util.LinkedHashMap<>();
			body.put("conversationId", sess.getRefId().toString());
			body.put("sessionId", sess.getId().toString());
			body.put("replyTo", payload.replyTo());
			body.put("requestId", payload.requestId());
			body.put("action", payload.action());
			body.put("ok", payload.ok());
			body.put("result", payload.result());
			if (payload.error() != null && "RESOURCE_IN_USE".equals(payload.error().code())) {
				body.put("errorCode", "RESOURCE_IN_USE");
			} else if (payload.error() != null && "FORBIDDEN".equals(payload.error().code())) {
				body.put("errorCode", "FORBIDDEN");
			}
			body.put("error", payload.error());
			body.put("at", Instant.now().toString());

			String json = objectMapper.writeValueAsString(WebSocketMessage.of(type, body));
			transport.sendToUser(UserFrame.raw(sess.getRefId(), json));
			acknowledge(socket, envelope.getMessageId(), sess.getId(), 0L);
			log.debug("Bridged {} (action {}, requestId {}) to SSE for conversation {}",
					type, payload.action(), payload.requestId(), sess.getRefId());
		} catch (Exception e) {
			log.warn("interaction.response bridge failed: {}", e.getMessage());
			sendError(socket, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"interaction.response payload invalid: " + e.getMessage(), false, "SESSION", null);
		}
	}

	/** §8.2: host refused the dispatched turn — reset in-flight so the next message can dispatch. */
	private void handleExecutionReject(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.reject before host.opened", false, "EXECUTION", null);
			return;
		}
		try {
			Session sess = boundSession(session, envelope);
			if (sess == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.reject for an unknown session", false, "EXECUTION", null);
				return;
			}
			if (!sessionBelongsToInstance(sess, instanceId)) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"session does not belong to this connection", false, "EXECUTION", null);
				return;
			}
			turnStateService.resetInFlight(sess.getId());
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.reject payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/**
	 * 037: the bound session of a channel socket — the conversation path's
	 * correlation root (no execution rows). Null when the socket is not
	 * bound (the control-socket arm passes the envelope's sessionId).
	 */
	private Session boundSession(WebSocketSession socket, HostProtocolEnvelope envelope) {
		UUID sessionId = (UUID) socket.getAttributes().get(ATTR_BOUND_SESSION_ID);
		if (sessionId == null) {
			sessionId = envelope.getSessionId();
		}
		return sessionId == null ? null : sessionRepository.findById(sessionId).orElse(null);
	}

	/**
	 * §14 correlation for the session-keyed conversation arms: the bound
	 * session's serving instance must be the authenticated connection's
	 * instance.
	 */
	private boolean sessionBelongsToInstance(Session session, UUID instanceId) {
		return session != null && instanceId != null && instanceId.equals(session.getHostInstanceId());
	}

	/** §8.3: ephemeral delta — bridge to conversation viewers, no state, no ack. */
	private void handleExecutionDelta(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null)
			return;
		try {
			var payload = objectMapper.treeToValue(envelope.getPayload(), ExecutionDeltaPayload.class);
			Session sess = boundSession(session, envelope);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				log.debug("Dropping execution.delta for unknown/non-conversation session");
				return;
			}
			MessageDeltaPayload legacy = new MessageDeltaPayload();
			legacy.setConversationId(sess.getRefId());
			legacy.setSequenceNo(envelope.getTurn() == null ? 0L : envelope.getTurn().longValue());
			legacy.setDeltaIndex(payload.index());
			legacy.setContent(payload.content());
			String jsonFrame = objectMapper.writeValueAsString(WebSocketMessage.of(MessageType.MESSAGE_DELTA, legacy));
			transport.sendToUser(UserFrame.raw(sess.getRefId(), jsonFrame));
		} catch (Exception e) {
			log.debug("Dropping execution.delta on parse failure: {}", e.getMessage());
		}
	}

	/**
	 * §8.4: durable event — advance cursor + bridge to the matching ingestion sink.
	 */
	private void handleExecutionEvent(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.event before host.opened", false, "EXECUTION", null);
			return;
		}
		try {
			var wirePayload = objectMapper.treeToValue(envelope.getPayload(), ExecutionEventPayload.class);
			// §8.4 / V2: the SDK omits eventId from the payload — the frame's
			// stable identity is its messageId (a UUID on the agent channel).
			// Derive the source-event id from it so dedup stays intact.
			UUID eventId = deriveEventId(envelope, wirePayload);
			// §12.3 at-least-once: ack ONLY after the event is durably
			// recorded — on ingestion failure the frame stays unacked and
			// the host resends.
			long sequence = envelope.getTurn() != null ? envelope.getTurn().longValue()
					: envelope.getSequence() != null ? envelope.getSequence().longValue() : 0L;

			Session sess = boundSession(session, envelope);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.event for unknown session", false, "EXECUTION", null);
				return;
			}
			ExecutionEventPayload payload = new ExecutionEventPayload(null, eventId,
					wirePayload.eventType(), wirePayload.occurredAt(), wirePayload.data());
			boolean ephemeral = ExecutionEventDurability.isEphemeral(payload.eventType());
			if (!ephemeral) {
				conversationEventIngestionService.ingest(sess, payload);
				// #22: forward the frame to SSE viewers (passthrough) and
				// persist TOOL rows / track context tokens, mirroring the mock.
				executionBridge.onConversationEvent(sess.getId(), payload);
				acknowledge(session, envelope.getMessageId(), sess.getId(), sequence);
				return;
			}
			// Ephemeral presentation events are best-effort, broadcast-only,
			// and fire-and-forget: no durable storage and no protocol.ack.
			executionBridge.onConversationEvent(sess.getId(), payload);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.event payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/**
	 * Derive the §8.4 source-event id: the frame's messageId (agent channel) or the
	 * legacy payload.eventId.
	 */
	private UUID deriveEventId(HostProtocolEnvelope envelope, ExecutionEventPayload wirePayload) {
		if (wirePayload.eventId() != null) {
			return wirePayload.eventId();
		}
		try {
			return UUID.fromString(envelope.getMessageId());
		} catch (Exception e) {
			return null;
		}
	}

	/** §8.5: terminal success. */
	private void handleExecutionComplete(WebSocketSession session, HostProtocolEnvelope envelope) {
		handleTerminal(session, envelope, TerminalState.COMPLETED);
	}

	/** §8.5: terminal failure. */
	private void handleExecutionFailed(WebSocketSession session, HostProtocolEnvelope envelope) {
		// A failure frame carries error, not result — the conversation
		// complete-bridge would be a no-op on it, but wiring it there is
		// semantically wrong; ExecutionBridge.onConversationFailure
		// owns the viewer notification.
		handleTerminal(session, envelope, TerminalState.FAILED);
	}

	/** §8.6: terminal pause. */
	private void handleExecutionPaused(WebSocketSession session, HostProtocolEnvelope envelope) {
		handleTerminal(session, envelope, TerminalState.PAUSED);
	}

	/**
	 * §5/§8.7: the host publishes an approval request before its terminal
	 * {@code execution.paused}. Orchestration approvals resolve the task from the
	 * execution's engine-authored {@code dispatchId} and persist on the
	 * WorkflowTask (ExecutionApprovalService); conversation approvals (no
	 * {@code dispatchId}) persist through the same transcript seam the paused arm
	 * uses — {@code ConversationService.appendApprovalRequest} — carrying the §8.7
	 * normalized pending action in the payload marker. Durable frame: acknowledged
	 * after persist (§12.3).
	 */
	private void handleExecutionApprovalRequested(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.approval.requested before host.opened", false, "EXECUTION", null);
			return;
		}
		if (envelope.getExecutionId() == null && envelope.getTurn() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "executionId or turn is required",
					false, "EXECUTION", null);
			return;
		}
		try {
			var payload = objectMapper.treeToValue(envelope.getPayload(), ExecutionApprovalRequestedPayload.class);
			Session sess = boundSession(session, envelope);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.approval.requested for unknown session", false, "EXECUTION", null);
				return;
			}
			if (!sessionBelongsToInstance(sess, instanceId)) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"session does not belong to this connection", false, "EXECUTION", null);
				return;
			}
			ConversationMessage persisted = executionBridge.onConversationApprovalRequested(
					sess.getId(), agentIdOfSession(sess), payload);
			// 037: stamp the session's pending pair — the dispatcher's hot
			// path reads it to route the resume.
			if (persisted != null) {
				turnStateService.markPendingApproval(sess.getId(), persisted.getId());
			}
			// §8.7: the Agent SDK expects a decision-bearing ack (expectedReply ==
			// REPLY). A null reply reproduces a bare protocol.ack (not approved).
			Object reply = harnessRunService.onExecutionApprovalRequest(sess.getId(), agentIdOfSession(sess), payload);
			acknowledge(session, envelope.getMessageId(), sess.getId(), 0L, reply);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.approval.requested payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}
	/**
	 * The durable host serving a session (null when the instance is unresolvable).
	 */
	private UUID agentIdOfSession(Session session) {
		if (session == null || session.getHostInstanceId() == null) {
			return null;
		}
		return instanceRepository.findById(session.getHostInstanceId())
				.map(AgentHostInstance::getAgentHostId).orElse(null);
	}

	/**
	 * §22.6: the host's ask_user tool asks a question before the terminal
	 * {@code execution.paused}. Conversation-only; persists the INPUT_REQUEST row
	 * (read-half) via {@link ExecutionBridge} and stamps the session's pending
	 * pair (037). Durable frame: acknowledged after persist (§12.3). Mirrors the
	 * approval handler.
	 */
	private void handleExecutionInputRequested(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.input.requested before host.opened", false, "EXECUTION", null);
			return;
		}
		if (envelope.getExecutionId() == null && envelope.getTurn() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "executionId or turn is required",
					false, "EXECUTION", null);
			return;
		}
		try {
			var payload = objectMapper.treeToValue(envelope.getPayload(), ExecutionInputRequestedPayload.class);
			Session sess = boundSession(session, envelope);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.input.requested for unknown session", false, "EXECUTION", null);
				return;
			}
			if (!sessionBelongsToInstance(sess, instanceId)) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"session does not belong to this connection", false, "EXECUTION", null);
				return;
			}
			ConversationMessage persisted = executionBridge.onConversationInputRequested(
					sess.getId(), agentIdOfSession(sess), payload);
			// 037: stamp the session's pending pair — the dispatcher's hot
			// path reads it to route the resume.
			if (persisted != null) {
				turnStateService.markPendingInput(sess.getId(), persisted.getId());
			}
			acknowledge(session, envelope.getMessageId(), sess.getId(), 0L);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.input.requested payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/** §8.8: terminal cancellation. */
	private void handleExecutionCancelled(WebSocketSession session, HostProtocolEnvelope envelope) {
		handleTerminal(session, envelope, TerminalState.CANCELLED);
	}

	private void handleTerminal(WebSocketSession session, HostProtocolEnvelope envelope,
			TerminalState terminalState) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.terminal before host.opened", false, "EXECUTION", null);
			return;
		}
		try {
			JsonNode payloadNode = envelope.getPayload();
			long turn = envelope.getTurn() != null ? envelope.getTurn().longValue() : 0L;

			Session sess = boundSession(session, envelope);
			if (sess == null || !"CONVERSATION".equals(sess.getServiceType())) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.terminal for unknown session", false, "EXECUTION", null);
				return;
			}
			if (!sessionBelongsToInstance(sess, instanceId)) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"session does not belong to this connection", false, "EXECUTION", null);
				return;
			}

			// 037 monotonic idempotency: turn <= last is a replay —
			// idempotent ack, no side effects.
			boolean applied = turnStateService.applyTerminal(sess.getId(), turn);
			if (!applied) {
				acknowledge(session, envelope.getMessageId(), sess.getId(), 0L);
				return;
			}

			// The terminal applied: run the conversation bridges (persist the
			// response, broadcast, quota). PAUSED is a terminal frame too —
			// the pending pair (stamped by the approval/input arms) carries
			// the "why"; the session stays open and the idle lease owns
			// closure (037: pause never closes the session).
			UUID conversationId = sess.getRefId();
			UUID teamId = sess.getTeamId();
			UUID agentId = agentIdOfSession(sess);
			switch (terminalState) {
				case COMPLETED -> {
					ExecutionCompletePayload complete = objectMapper.convertValue(payloadNode,
							ExecutionCompletePayload.class);
					executionBridge.onConversationComplete(
							sess.getId(), conversationId, teamId, agentId, turn, complete);
				}
				case PAUSED -> {
					ExecutionPausedPayload paused = objectMapper.convertValue(payloadNode,
							ExecutionPausedPayload.class);
					executionBridge.onConversationPaused(conversationId, agentId, paused);
					broadcastTerminal(MessageType.EXECUTION_PAUSED, conversationId, turn, "PAUSED", null);
				}
				case FAILED -> {
					ExecutionFailedPayload failed = objectMapper.convertValue(payloadNode,
							ExecutionFailedPayload.class);
					executionBridge.onConversationFailure(conversationId, teamId, agentId, turn, failed);
				}
				case CANCELLED -> {
					broadcastTerminal(MessageType.EXECUTION_CANCELLED, conversationId, turn, "CANCELLED", null);
					broadcastTerminal(MessageType.TASK_CANCELLED, conversationId, turn, "TASK_CANCELLED", null);
				}
				default -> {
				}
			}
			acknowledge(session, envelope.getMessageId(), sess.getId(), 0L);
			// §12.2: restart the idle lease from the terminal so the next
			// expiry window measures true idleness. The session stays ACTIVE
			// (PAUSED included — the lease owns closure).
			sessionAllocator.touchIdleLease(sess.getId());
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.terminal payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/**
	 * §9: send session.close to the serving instance (after terminal recording).
	 */
	public void sendSessionClose(UUID sessionId, String reasonCode) {
		ai.myrmec.engine.harness.runtime.session.Session session = sessionRepository.findById(sessionId).orElse(null);
		if (session == null)
			return;
		HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(HostProtocol.SESSION_CLOSE, null,
				Map.of("reasonCode", reasonCode, "gracePeriodSeconds", 5), objectMapper);
		// sessionId travels once, on the envelope (the payload carries none).
		envelope.setSessionId(sessionId);
		relayOrSend(sessionId, session.getHostInstanceId(), envelope);
	}

	/**
	 * §7.5/§22.3: route a fully-built engine→host SESSION frame (session.open /
	 * session.close) to the instance's owning replica channel-first with
	 * control-socket delivery — the same §7.5 routing the other session frames use.
	 */
	private void relayOrSend(UUID sessionId, UUID hostInstanceId, HostProtocolEnvelope envelope) {
		envelope.setSessionId(sessionId);
		try {
			String json = objectMapper.writeValueAsString(envelope);
			boolean delivered = transport.sendToHost(HostFrame.raw(hostInstanceId, json));
			if (!delivered) {
				log.warn(
						"Session frame {} undeliverable for session {} (instance {}) — "
								+ "engine failure/retry classification applies",
						envelope.getType(), sessionId, hostInstanceId);
			}
		} catch (Exception e) {
			log.warn("Failed sending host frame to instance {}: {}", hostInstanceId, e.getMessage());
		}
	}

	@Override
	protected ObjectMapper getObjectMapper() {
		return objectMapper;
	}
}
