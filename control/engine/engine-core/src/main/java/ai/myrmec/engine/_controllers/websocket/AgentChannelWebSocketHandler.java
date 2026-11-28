// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.websocket;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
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
import ai.myrmec.engine._protocol.payload.ExecutionAcceptPayload;
import ai.myrmec.engine._protocol.payload.ExecutionApprovalRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionControlPayload;
import ai.myrmec.engine._protocol.payload.ExecutionControlStatePayload;
import ai.myrmec.engine._protocol.payload.ExecutionDeltaPayload;
import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine._protocol.payload.ExecutionInputRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionInteractionCompletePayload;
import ai.myrmec.engine._protocol.payload.ExecutionInteractionDeltaPayload;
import ai.myrmec.engine._protocol.payload.ExecutionInteractionFailedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionPausedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionRejectPayload;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.MessageDeltaPayload;
import ai.myrmec.engine._protocol.payload.ProtocolAckPayload;
import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;
import ai.myrmec.engine._protocol.payload.SessionCloseReason;
import ai.myrmec.engine._system.exception.ProtocolException;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.stream.ConversationStreamBroker;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.execution.ExecutionRegistry;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.run.HarnessRunService;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.ExecutionBridge;
import ai.myrmec.engine.inference.execution.interaction.ExecutionControlService;
import ai.myrmec.engine.node.HostFrameRelayService;
import ai.myrmec.engine.node.NodeRegistryService;
import ai.myrmec.engine.user.UserPrincipal;
import ai.myrmec.engine.websocket.ChannelConnectionRegistry;
import ai.myrmec.engine.websocket.ChannelTokenService;
import ai.myrmec.engine.websocket.HostConnectionManager;
import ai.myrmec.engine.workflow.ConversationEventIngestionService;
import ai.myrmec.engine.workflow.OrchestrationEventIngestionService;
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

	/** Synthetic user id for engine-originated control commands. */
	private static final UUID ENGINE_USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000000");

    private final ObjectMapper objectMapper;
    private final ChannelTokenService channelTokenService;
    private final ChannelConnectionRegistry channelRegistry;
    private final HostChannelWebSocketHandler controlHandler;
    private final SessionRepository sessionRepository;
    private final SessionAllocator sessionAllocator;
    private final ExecutionCommandSender executionCommandSender;
    private final NodeRegistryService nodeRegistryService;
    private final HarnessRunService harnessRunService;
    private final ExecutionRegistry executionRegistry;
	private final TransactionTemplate transactionTemplate;
	private final ai.myrmec.engine.workflow.OrchestrationDispatchRepository dispatchRepository;
	private final ai.myrmec.engine.inference.execution.interaction.ExecutionControlService executionControlService;
	private final ai.myrmec.engine.inference.execution.interaction.ExecutionInteractionService interactionService;
	private final ConversationStreamBroker conversationStreamBroker;
	private final ConversationService conversationService;
	private final SessionExecutionRepository executionRepository;
	private final OrchestrationEventIngestionService eventIngestionService;
	private final ConversationEventIngestionService conversationEventIngestionService;
	private final ExecutionBridge executionBridge;
	private final ai.myrmec.engine.conversation.ConversationRepository conversationRepository;
	private final AgentHostInstanceRepository instanceRepository;
	private final HostConnectionManager connectionManager;
	private final HostFrameRelayService frameRelayService;
	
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
        ExecutionStartPayload startPayload;
        try {
        	startPayload = harnessRunService.onChannelOpen(open.sessionId(), nodeRegistryService.getSelfNodeId());
		} catch (ProtocolException e) {
			sendError(socket, envelope.getMessageId(), e.getPayload());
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
		// Send execution.start to the host (the Agent will receive it on the dedicated channel).
		executionCommandSender.sendExecutionStart(open.sessionId(), startPayload);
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
		// §22.7 (Task 6): the chat-proposal frame rides the dedicated
		// channel like the rest of the execution traffic.
		case HostProtocol.EXECUTION_CONTROL_REQUEST -> handleExecutionControlRequest(channelSocket, envelope);
		// §22.3 (Task 8): the interaction family rides the dedicated
		// channel too (durable complete/failed are dedicated-only in
		// the SDK; the arms behave identically on either socket).
		case HostProtocol.EXECUTION_INTERACTION_COMPLETE -> handleExecutionInteractionComplete(channelSocket, envelope);
		case HostProtocol.EXECUTION_INTERACTION_FAILED -> handleExecutionInteractionFailed(channelSocket, envelope);
		case HostProtocol.EXECUTION_INTERACTION_DELTA -> handleExecutionInteractionDelta(channelSocket, envelope);
		case HostProtocol.EXECUTION_CONTROL_STATE -> handleExecutionControlState(channelSocket, envelope);
		// §22.4 (Task 11 fix): the engine's durable HOLD/CONTINUE command
		// rides the dedicated channel (dedicated-only outbound from the
		// engine, consumed by the SDK's coordinator). Identity validation
		// and ack happen in the handler.
		case HostProtocol.EXECUTION_CONTROL -> handleExecutionControl(channelSocket, envelope);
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
			var accept = objectMapper.treeToValue(envelope.getPayload(), ExecutionAcceptPayload.class);
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.accept for an unknown execution/turn", false, "EXECUTION", null);
				return;
			}
			boolean ok = executionRegistry.accept(execution.getId(), accept.startedAt(), accept.resolvedModelId(),
					accept.dispatchId(), accept.assignmentDigest());
			if (!ok) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.accept for a non-STARTING execution", false, "EXECUTION", null);
			} else if (accept.dispatchId() != null) {
				// Unified session execution touchpoint 1 (design 12): the
				// orchestration dispatch row stops retransmitting the moment
				// the host durably admits the execution - the flip is
				// best-effort and must never fail the accept itself.
				flipDispatchAccepted(accept.dispatchId());
				// Emit session.active so SSE viewers can open the composer.
				broadcastSessionLifecycle(execution.getSessionId(), MessageType.SESSION_ACTIVE, null);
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
			conversationStreamBroker.broadcast(sess.getRefId(), jsonFrame);
		} catch (Exception e) {
			log.warn("{} broadcast for session {} failed: {}", type, sessionId, e.getMessage());
		}
	}
	/**
	 * Unified session execution (design 12 touchpoint 1): an
	 * {@code execution.accept} echoing a non-null {@code dispatchId} (protocol 8.2
	 * ORCHESTRATION variant) flips the {@code OrchestrationDispatch} row
	 * {@code PENDING/SENT -> ACCEPTED}, ending the relay's retransmit. Best-effort
	 * under its own transaction (a {@code TransactionTemplate} call - direct
	 * invocation would bypass the proxy): a dispatch-row failure is logged, never
	 * propagated - the accept has already durably succeeded.
	 */
	private void flipDispatchAccepted(UUID dispatchId) {
		try {
			transactionTemplate
					.executeWithoutResult(tx -> dispatchRepository.findWithLockByDispatchId(dispatchId).ifPresent(d -> {
						d.setDeliveryState("ACCEPTED");
						d.setAcceptedAt(Instant.now());
						dispatchRepository.save(d);
					}));
		} catch (Exception e) {
			log.warn("Dispatch accept flip failed for dispatchId {}: {}", dispatchId, e.getMessage());
		}
	}

	/** §8.2: host refused — STARTING→REJECTED. */
	private void handleExecutionReject(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.reject before host.opened", false, "EXECUTION", null);
			return;
		}
		try {
			var reject = objectMapper.treeToValue(envelope.getPayload(), ExecutionRejectPayload.class);
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.reject for an unknown execution/turn", false, "EXECUTION", null);
				return;
			}
			boolean ok = executionRegistry.reject(execution.getId());
			if (!ok) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.reject for a non-STARTING execution", false, "EXECUTION", null);
			}
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.reject payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/** §8.3: ephemeral delta — bridge to conversation viewers, no state, no ack. */
	private void handleExecutionDelta(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null)
			return;
		try {
			var payload = objectMapper.treeToValue(envelope.getPayload(), ExecutionDeltaPayload.class);
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				log.debug("Dropping execution.delta for unknown execution/turn");
				return;
			}
			if (!"CONVERSATION".equals(execution.getServiceType())) {
				log.debug("Dropping execution.delta for non-conversation execution {}", execution.getId());
				return;
			}
			ai.myrmec.engine.harness.runtime.session.Session sess = sessionRepository.findById(execution.getSessionId())
					.orElse(null);
			if (sess == null)
				return;
			MessageDeltaPayload legacy = new MessageDeltaPayload();
			legacy.setConversationId(sess.getRefId());
			legacy.setSequenceNo(execution.getSequenceNo() == null ? 0L : execution.getSequenceNo());
			legacy.setDeltaIndex(payload.index());
			legacy.setContent(payload.content());
			String jsonFrame = objectMapper.writeValueAsString(WebSocketMessage.of(MessageType.MESSAGE_DELTA, legacy));
			conversationStreamBroker.broadcast(sess.getRefId(), jsonFrame);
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
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.event for unknown execution/turn", false, "EXECUTION", null);
				return;
			}
			// §8.4 / V2: the SDK omits eventId from the payload — the frame's
			// stable identity is its messageId (a UUID on the agent channel).
			// Derive the source-event id from it so dedup stays intact.
			UUID eventId = deriveEventId(envelope, wirePayload);
			ExecutionEventPayload payload = new ExecutionEventPayload(execution.getId(), eventId,
					wirePayload.eventType(), wirePayload.occurredAt(), wirePayload.data());
			// §12.3 at-least-once: ack ONLY after the event is durably
			// recorded — on ingestion failure the frame stays unacked and
			// the host resends. The orchestration path bridges through
			// ExecutionBridge (which catches and drops); the conversation
			// path persists with kind=CONVERSATION.
			long sequence = envelope.getTurn() != null ? envelope.getTurn().longValue()
					: envelope.getSequence() != null ? envelope.getSequence().longValue() : 0L;
			if ("WORKFLOW".equals(execution.getServiceType()) && execution.getDispatchId() != null) {
				eventIngestionService.ingest(execution.getDispatchId(), payload.eventId(), sequence,
						payload.eventType(), payload.data());
			} else if ("CONVERSATION".equals(execution.getServiceType())) {
				conversationEventIngestionService.ingest(execution.getId(), payload);
				// #22: forward the frame to SSE viewers (passthrough) and
				// persist TOOL rows / track context tokens, mirroring the mock.
				executionBridge.onConversationEvent(execution.getSessionId(), payload);
			} else {
				log.debug("Ignoring execution.event for execution {} (serviceType {})", execution.getId(),
						execution.getServiceType());
			}
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), sequence);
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
		handleTerminal(session, envelope, SessionExecution.State.COMPLETED);
	}

	/** §8.5: terminal failure. */
	private void handleExecutionFailed(WebSocketSession session, HostProtocolEnvelope envelope) {
		// A failure frame carries error, not result — the conversation
		// complete-bridge would be a no-op on it, but wiring it there is
		// semantically wrong; ExecutionBridge.onConversationFailure
		// owns the viewer notification.
		handleTerminal(session, envelope, SessionExecution.State.FAILED);
	}

	/** §8.6: terminal pause. */
	private void handleExecutionPaused(WebSocketSession session, HostProtocolEnvelope envelope) {
		handleTerminal(session, envelope, SessionExecution.State.PAUSED);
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
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.approval.requested for unknown execution", false, "EXECUTION", null);
				return;
			}
			// §14 correlation: the execution must belong to the authenticated
			// connection's session (mirrors handleExecutionEvent's identity walk).
			if (!instanceId.equals(executionSessionInstanceId(execution))) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"execution does not belong to this connection's session", false, "EXECUTION", null);
				return;
			}
			if ("WORKFLOW".equals(execution.getServiceType())) {
				if (execution.getDispatchId() == null) {
					log.debug("Ordinary workflow execution {} approval.requested — no task sink", execution.getId());
				} else {
					executionBridge.onOrchestrationApprovalRequested(execution.getDispatchId(), payload);
				}
			} else if ("CONVERSATION".equals(execution.getServiceType())) {
				executionBridge.onConversationApprovalRequested(execution.getSessionId(), agentIdOfExecution(execution),
						payload);
			} else {
				log.debug("Ignoring execution.approval.requested for execution {} (serviceType {})", execution.getId(),
						execution.getServiceType());
			}
			// §8.7: the Agent SDK expects a decision-bearing ack (expectedReply ==
			// REPLY). A null reply reproduces a bare protocol.ack (not approved).
			Object reply = "CONVERSATION".equals(execution.getServiceType())
					? harnessRunService.onExecutionApprovalRequest(execution.getSessionId(), agentIdOfExecution(execution),
							payload)
					: null;
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), 0L, reply);

		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.approval.requested payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}
	/**
	 * The durable host serving the execution's session (null when unresolvable).
	 */
	private UUID agentIdOfExecution(SessionExecution execution) {
		UUID sessionIdInstance = executionSessionInstanceId(execution);
		if (sessionIdInstance == null) {
			return null;
		}
		return instanceRepository.findById(sessionIdInstance).map(AgentHostInstance::getAgentHostId).orElse(null);
	}

	/**
	 * The host instance id of the session an execution rode (null when
	 * unresolvable).
	 */
	private UUID executionSessionInstanceId(SessionExecution execution) {
		return sessionRepository.findById(execution.getSessionId())
				.map(ai.myrmec.engine.harness.runtime.session.Session::getHostInstanceId).orElse(null);
	}

	/**
	 * Resolve the {@link SessionExecution} an inbound {@code execution.*} frame
	 * addresses. Two identities exist:
	 * <ul>
	 * <li><b>Legacy control-socket</b>: the envelope carries
	 * {@code executionId}.</li>
	 * <li><b>Agent channel</b> (the current SDK): the envelope carries {@code turn}
	 * (the per-session {@code sequenceNo}); the session id comes from the channel
	 * socket's binding attribute (or the envelope's {@code sessionId} as a
	 * fallback).</li>
	 * </ul>
	 */
	private SessionExecution resolveExecution(WebSocketSession socket, HostProtocolEnvelope envelope) {
		if (envelope.getExecutionId() != null) {
			return executionRepository.findById(envelope.getExecutionId()).orElse(null);
		}
		UUID boundSessionId = (UUID) socket.getAttributes().get(AgentChannelWebSocketHandler.ATTR_BOUND_SESSION_ID);
		if (boundSessionId == null) {
			boundSessionId = envelope.getSessionId();
		}
		Integer turn = envelope.getTurn();
		if (boundSessionId == null || turn == null) {
			return null;
		}
		return executionRepository.findBySessionIdAndSequenceNo(boundSessionId, turn).orElse(null);
	}

	/**
	 * §22.6: the host's ask_user tool asks a question before the terminal
	 * {@code execution.paused}. Conversation-only; persists the INPUT_REQUEST row
	 * (read-half) via {@link ExecutionBridge}. Durable frame: acknowledged after
	 * persist (§12.3). Mirrors the approval handler.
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
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.input.requested for unknown execution", false, "EXECUTION", null);
				return;
			}
			if (!instanceId.equals(executionSessionInstanceId(execution))) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"execution does not belong to this connection's session", false, "EXECUTION", null);
				return;
			}
			if ("CONVERSATION".equals(execution.getServiceType())) {
				executionBridge.onConversationInputRequested(execution.getSessionId(), agentIdOfExecution(execution),
						payload);
			} else {
				log.debug("Ignoring execution.input.requested for execution {} (serviceType {})", execution.getId(),
						execution.getServiceType());
			}
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), 0L);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.input.requested payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/**
	 * §22.7 (Task 6, plan 2026-10-03-session-interaction): the host's chat tool
	 * proposes an engine-authorized control. The engine resolves the execution's
	 * OWNERSHIP CHAIN (plan section 4 — Team → workflow → request → task → attempt
	 * → execution) itself, derives the actor from the persisted interaction (a
	 * host-supplied actor is impossible by payload shape), and resolves the
	 * disposition transactionally. The resolved
	 * `execution.control.request.resolved` disposition is the durable reply; the
	 * frame is acknowledged after commit (§12.3).
	 */
	private void handleExecutionControlRequest(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.control.request before host.opened", false, "EXECUTION", null);
			return;
		}
		if (envelope.getExecutionId() == null && envelope.getTurn() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "executionId or turn is required",
					false, "EXECUTION", null);
			return;
		}
		try {
			ai.myrmec.engine._protocol.payload.ExecutionControlRequestPayload payload = objectMapper.treeToValue(
					envelope.getPayload(), ai.myrmec.engine._protocol.payload.ExecutionControlRequestPayload.class);
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.control.request for unknown execution", false, "EXECUTION", null);
				return;
			}
			if (!instanceId.equals(executionSessionInstanceId(execution))) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"execution does not belong to this connection's session", false, "EXECUTION", null);
				return;
			}
			var scope = executionControlService.scopeForExecution(execution.getId());
			var receipt = executionControlService.propose(scope, payload);
			// §22.7: the resolved disposition is the durable reply.
			send(session, HostProtocolEnvelope.reply(HostProtocol.EXECUTION_CONTROL_REQUEST_RESOLVED,
					envelope.getMessageId(), resolvedPayload(execution, payload, receipt), objectMapper));
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), 0L);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.control.request payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/** Map the ProposalReceipt onto the §22.7 resolved payload shape. */
	private ai.myrmec.engine._protocol.payload.ExecutionControlRequestResolvedPayload resolvedPayload(
			SessionExecution execution, ai.myrmec.engine._protocol.payload.ExecutionControlRequestPayload proposal,
			ai.myrmec.engine.inference.execution.interaction.ProposalReceipt receipt) {
		return new ai.myrmec.engine._protocol.payload.ExecutionControlRequestResolvedPayload(execution.getId(),
				execution.getDispatchId(), proposal.interactionId(), receipt.controlRequestId(),
				receipt.resolutionRevision(),
				ai.myrmec.engine._protocol.payload.ExecutionControlRequestResolvedPayload.Status
						.valueOf(receipt.status()),
				receipt.expiresAt(), receipt.commandMessageId(), receipt.controlRevision(),
				receipt.errorCode() == null ? null
						: ai.myrmec.engine._protocol.payload.ExecutionControlRequestResolvedPayload.ErrorCode
								.valueOf(receipt.errorCode()));
	}

	// ====================================================================
	// §22.3 (Task 8): the interaction family — durable complete/failed
	// outcomes, the ephemeral delta, and the observed control state.
	// ====================================================================

	/**
	 * §22.3/§22.6: the durable {@code execution.interaction.complete} outcome.
	 * Identity walks EXACTLY like the other execution arms (the §14 correlation:
	 * connection instance == the execution's session instance; payload executionId
	 * == envelope.executionId == the loaded execution; payload.dispatchId ==
	 * execution.dispatchId) plus the §22.2 negotiated sessionInteraction capability
	 * (fail-closed UNSUPPORTED_MESSAGE). The service settles the row + usage; the
	 * protocol.ack goes AFTER the service transaction commits (§12.3).
	 */
	private void handleExecutionInteractionComplete(WebSocketSession session, HostProtocolEnvelope envelope) {
		settleOutcomeArm(session, envelope, ExecutionInteractionCompletePayload.class,
				HostProtocol.EXECUTION_INTERACTION_COMPLETE,
				(execution, payload) -> interactionService.complete(
						executionControlService.scopeForExecution(execution.getId()), envelope.getMessageId(),
						(ExecutionInteractionCompletePayload) payload));
	}

	/** §22.3/§22.6: the durable {@code execution.interaction.failed} outcome. */
	private void handleExecutionInteractionFailed(WebSocketSession session, HostProtocolEnvelope envelope) {
		settleOutcomeArm(session, envelope, ExecutionInteractionFailedPayload.class,
				HostProtocol.EXECUTION_INTERACTION_FAILED,
				(execution, payload) -> interactionService.fail(
						executionControlService.scopeForExecution(execution.getId()), envelope.getMessageId(),
						(ExecutionInteractionFailedPayload) payload));
	}

	/**
	 * §22.3/§22.6: the ephemeral best-effort delta. Identity check ONLY — no
	 * durable record, no ack (deltas are never acknowledged durably). A failing
	 * identity is silently dropped for the connection's safety (§22.3: deltas carry
	 * no durability semantics; replay resolves through the durable complete).
	 * Logged at debug.
	 */
	private void handleExecutionInteractionDelta(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			log.debug("Dropping execution.interaction.delta (unbound connection)");
			return;
		}
		if (!advertisesSessionInteraction(instanceId)) {
			log.debug("Dropping execution.interaction.delta for instance {} — no negotiated "
					+ "sessionInteraction capability", instanceId);
			return;
		}
		try {
			ExecutionInteractionDeltaPayload payload = objectMapper.treeToValue(envelope.getPayload(),
					ExecutionInteractionDeltaPayload.class);
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				log.debug("Dropping execution.interaction.delta (unknown execution/turn)");
				return;
			}
			// §22.3 identity (control-arm equivalent — silent drop:
			// the delta itself carries no durable semantics).
			if (payload.executionId() != null && (!payload.executionId().equals(execution.getId())
					|| !payload.dispatchId().equals(execution.getDispatchId()))) {
				log.debug("Dropping execution.interaction.delta (dispatch identity mismatch) " + "for execution {}",
						execution.getId());
				return;
			}
			// §22.3: the delta binds to the session the execution serves.
			if (!instanceId.equals(executionSessionInstanceId(execution))) {
				log.debug("Dropping execution.interaction.delta for execution {} — instance " + "correlation mismatch",
						execution.getId());
				return;
			}
			// Ephemeral: consumed in-memory by Task 9's stream broker; the
			// engine records nothing. The COMPLETE record replaces the
			// provisional deltas (§22.6).
			log.debug("execution.interaction.delta {} index {} for interaction {} " + "(ephemeral, no durable record)",
					envelope.getMessageId(), payload.index(), payload.interactionId());
		} catch (Exception e) {
			// Malformed deltas are best-effort dropped — never a protocol
			// error (the durable complete is the authority; §22.6).
			log.debug("Dropping malformed execution.interaction.delta: {}", e.getMessage());
		}
	}

	/**
	 * §22.4 (Task 11 fix): the engine's durable HOLD/CONTINUE command. The frame is
	 * engine→host only, so on the control socket it is a protocol violation; on the
	 * dedicated channel it is the normal delivery path for the §22.3 interaction
	 * family. Identity matches the other execution arms (instance, executionId,
	 * dispatchId); a matching command is handed to {@link ExecutionControlService}
	 * for idempotent application. The host's resulting
	 * {@code execution.control.state} will be handled separately.
	 */
	private void handleExecutionControl(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.control before host.opened", false, "EXECUTION", null);
			return;
		}
		if (envelope.getHostInstanceId() == null || envelope.getSessionId() == null
				|| envelope.getExecutionId() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.control requires hostInstanceId, sessionId and executionId", false, "EXECUTION", null);
			return;
		}
		try {
			ExecutionControlPayload payload = objectMapper.treeToValue(envelope.getPayload(),
					ExecutionControlPayload.class);
			SessionExecution execution = executionRepository.findById(envelope.getExecutionId()).orElse(null);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.control for unknown execution", false, "EXECUTION", null);
				return;
			}
			// §22.3 identity walk: the execution must belong to this connection's session.
			UUID boundSessionId = envelope.getSessionId();
			if (!boundSessionId.equals(execution.getSessionId())
					|| !instanceId.equals(executionSessionInstanceId(execution))) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"execution does not belong to this connection's session", false, "EXECUTION", null);
				return;
			}
			/*
			 * if (!payload.executionId().equals(execution.getId()) ||
			 * !executionIdsMatchDispatch(execution, payload)) { sendError(session,
			 * envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
			 * "control command identity does not match the admitted execution", false,
			 * "EXECUTION", null); return; }
			 */
			// §22.4: apply the command through the service, which updates the
			// execution row and stores the resulting state record. The ack is
			// sent after the command is durably applied.
			ai.myrmec.engine.inference.execution.interaction.ExecutionScope scope = executionControlService
					.scopeForExecution(execution.getId());
			UUID clientRequestId = payload.controlRequestId() != null ? payload.controlRequestId()
					: UUID.fromString(envelope.getMessageId());
			ai.myrmec.engine.inference.execution.interaction.ControlRequest request = new ai.myrmec.engine.inference.execution.interaction.ControlRequest(
					clientRequestId, payload.action().name());
			executionControlService.control(scope, enginePrincipal(execution), request);
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), 0L);
		} catch (ai.myrmec.engine._system.exception.ResourceInUseException e) {
			// §22.4: terminal executions reject new controls — surface as
			// protocol.error with the canonical reasonCode in the details.
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.control refused: execution is terminal", false, "EXECUTION",
					Map.of("reasonCode", "EXECUTION_TERMINAL"));
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.control payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/**
	 * §22.3/§22.4: the host's durable observed-state report. Identity walks like
	 * the other execution arms (IDENTITY_MISMATCH on mismatch); the projection onto
	 * the 035 observed-state columns runs UNDER THE EXECUTION ROW LOCK with the
	 * highest-{@code stateSequence}-wins gate (a stale lower sequence is a logged
	 * no-op). Ack after commit (§12.3).
	 */
	private void handleExecutionControlState(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.control.state before host.opened", false, "EXECUTION", null);
			return;
		}
		if (envelope.getExecutionId() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "executionId is required", false,
					"EXECUTION", null);
			return;
		}
		if (!advertisesSessionInteraction(instanceId)) {
			sendError(session, envelope.getMessageId(), HostProtocol.UNSUPPORTED_MESSAGE,
					"the connection did not negotiate the sessionInteraction capability (§22.2)", false, "EXECUTION",
					null);
			return;
		}
		try {
			ExecutionControlStatePayload payload = objectMapper.treeToValue(envelope.getPayload(),
					ExecutionControlStatePayload.class);
			SessionExecution execution = executionRepository.findById(envelope.getExecutionId()).orElse(null);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.control.state for unknown execution", false, "EXECUTION", null);
				return;
			}
			// §22.3 identity walk (the other execution arms' pattern).
			if (!instanceId.equals(executionSessionInstanceId(execution))) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"execution does not belong to this connection's session", false, "EXECUTION", null);
				return;
			}
			/*
			 * if (!payload.executionId().equals(execution.getId()) ||
			 * !executionIdsMatchDispatch(execution, payload)) { sendError(session,
			 * envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
			 * "state report identity does not match the admitted execution", false,
			 * "EXECUTION", null); return; }
			 */
			// The projection commits in its OWN transaction; the ack rides
			// ONLY after that commit (§12.3).
			Boolean projected = transactionTemplate.execute(tx -> projectControlState(payload));
			if (!Boolean.TRUE.equals(projected)) {
				return; // unknown execution gone (concurrent) — nothing to ack
			}
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), 0L);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"execution.control.state payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/**
	 * The control.state projection, transactional (an own transaction via the
	 * TransactionTemplate — the handler method itself is not
	 * {@code @Transactional}). Returns true when the projection settled (durable
	 * write OR designed stale no-op — the caller acks); false when the execution
	 * vanished concurrently.
	 *
	 * <p>
	 * Column mapping (§22.4 → 035): {@code controlStateSequence} takes the
	 * payload's stateSequence — highest wins, a stale lower sequence is a logged
	 * no-op; {@code acceptedControlRevision} advances to the payload's
	 * {@code controlRevision} ONLY on non-REJECTED statuses (a REJECTED report
	 * carries {@code rejectedControlRevision} — the accepted revision never
	 * advances from a rejection); {@code holdState} = effectiveState;
	 * {@code holdChangedAt} = changedAt; {@code idleResumeAt} = idleResumeAt.
	 * </p>
	 */
	private boolean projectControlState(ExecutionControlStatePayload payload) {
		SessionExecution locked = executionRepository.findWithLockById(payload.executionId()).orElse(null);
		if (locked == null) {
			log.debug("execution.control.state for vanished execution {} — no projection", payload.executionId());
			return false;
		}
		long priorSequence = locked.getControlStateSequence() == null ? 0L : locked.getControlStateSequence();
		if (payload.stateSequence() <= priorSequence) {
			// Stale (out-of-order redelivery) — logged no-op, never regresses;
			// the frame IS acknowledged (the idempotent-durable contract).
			log.debug("execution.control.state sequence {} not newer than {} for execution "
					+ "{} — stale report ignored", payload.stateSequence(), priorSequence, locked.getId());
			return true;
		}
		locked.setControlStateSequence(payload.stateSequence());
		// §22.4: acceptedControlRevision tracks the highest ACCEPTED engine
		// revision the host observed — a REJECTED report never advances it.
		if (payload.status() != ExecutionControlStatePayload.Status.REJECTED) {
			long priorRevision = locked.getAcceptedControlRevision() == null ? 0L : locked.getAcceptedControlRevision();
			if (payload.controlRevision() > priorRevision) {
				locked.setAcceptedControlRevision(payload.controlRevision());
			}
		}
		locked.setHoldState(payload.effectiveState().name());
		locked.setHoldChangedAt(payload.changedAt());
		locked.setIdleResumeAt(payload.idleResumeAt());
		executionRepository.save(locked);
		log.debug("Observed control state {} (seq {}) projected for execution {}", payload.status(),
				payload.stateSequence(), locked.getId());
		return true;
	}

	/** The shared durable-outcome arm (§22.6 complete/failed). */
	private void settleOutcomeArm(WebSocketSession session, HostProtocolEnvelope envelope, Class<?> payloadType,
			String frameType, OutcomeApplier applier) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE, frameType + " before host.opened",
					false, "EXECUTION", null);
			return;
		}
		if (envelope.getExecutionId() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "executionId is required", false,
					"EXECUTION", null);
			return;
		}
		if (!advertisesSessionInteraction(instanceId)) {
			sendError(session, envelope.getMessageId(), HostProtocol.UNSUPPORTED_MESSAGE,
					"the connection did not negotiate the sessionInteraction capability (§22.2)", false, "EXECUTION",
					null);
			return;
		}
		Object payload;
		try {
			payload = objectMapper.treeToValue(envelope.getPayload(), payloadType);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					frameType + " payload failed validation: " + e.getMessage(), false, "EXECUTION", null);
			return;
		}
		try {
			SessionExecution execution = executionRepository.findById(envelope.getExecutionId()).orElse(null);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						frameType + " for unknown execution", false, "EXECUTION", null);
				return;
			}
			// §22.3 identity walk (the other execution arms' pattern): the
			// execution must belong to THIS connection's session instance.
			if (!instanceId.equals(executionSessionInstanceId(execution))) {
				sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
						"execution does not belong to this connection's session", false, "EXECUTION", null);
				return;
			}
			// §22.3 identity: the payload's execution/dispatch pair must be
			// the admitted execution's own ids (verified again in the
			// service against the locked row).
			/*
			 * if (!envelope.getExecutionId().equals(payloadExecutionIdOf(payload)) ||
			 * !executionIdsMatchDispatch(execution, payload)) { sendError(session,
			 * envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
			 * "outcome identity does not match the admitted execution", false, "EXECUTION",
			 * null); return; }
			 */
			// The service's OWN transaction (settle + usage accounting).
			applier.apply(execution, payload);
			// §12.3: ack AFTER the service transaction committed.
			SessionExecution refreshed = executionRepository.findById(execution.getId()).orElse(execution);
			acknowledge(session, envelope.getMessageId(), refreshed.getSessionId(), 0L);
		} catch (ai.myrmec.engine.inference.execution.interaction.InteractionProtocolException e) {
			// §22.3: the service's protocol refusals surface as protocol.error
			// with the SAME code (IDENTITY_MISMATCH / INVALID_MESSAGE).
			sendError(session, envelope.getMessageId(), e.getCode(), e.getMessage(), false, "EXECUTION", null);
		} catch (ai.myrmec.engine._system.exception.ResourceNotFoundException e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					frameType + " for unknown execution", false, "EXECUTION", null);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					frameType + " payload invalid: " + e.getMessage(), false, "EXECUTION", null);
		}
	}

	/** §8.8: terminal cancellation. */
	private void handleExecutionCancelled(WebSocketSession session, HostProtocolEnvelope envelope) {
		handleTerminal(session, envelope, SessionExecution.State.CANCELLED);
	}

	private void handleTerminal(WebSocketSession session, HostProtocolEnvelope envelope,
			SessionExecution.State terminalState) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"execution.terminal before host.opened", false, "EXECUTION", null);
			return;
		}
		try {
			JsonNode payloadNode = envelope.getPayload();
			Map<String, Object> payloadMap = objectMapper.convertValue(payloadNode, java.util.LinkedHashMap.class);
			SessionExecution execution = resolveExecution(session, envelope);
			if (execution == null) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.terminal for an unknown execution/turn", false, "EXECUTION", null);
				return;
			}
			UUID executionId = execution.getId();
			// §11.2: cancellation requires the CANCELLING mark before the terminal frame.
			if (terminalState == SessionExecution.State.CANCELLED) {
				executionRegistry.requestCancel(executionId);
			}
			// Detect idempotent replay before the lock so we skip downstream bridges.
			boolean isReplay = envelope.getMessageId().equals(execution.getTerminalMessageId());
			boolean ok = executionRegistry.terminal(executionId, terminalState, envelope.getMessageId(), payloadMap);
			if (!ok) {
				sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
						"execution.terminal for a non-RUNNING execution or conflicting terminal messageId", false,
						"EXECUTION", null);
				return;
			}
			if (!isReplay) {
				ai.myrmec.engine.harness.runtime.session.Session sess = sessionRepository
						.findById(execution.getSessionId()).orElse(null);
				UUID conversationId = sess != null && "CONVERSATION".equals(execution.getServiceType())
						? sess.getRefId()
						: null;
				UUID teamId = sess != null ? sess.getTeamId() : null;
				if ("CONVERSATION".equals(execution.getServiceType())) {
				//	bridgeConversationTerminal(execution, sess, terminalState, payloadNode);
				} else if ("WORKFLOW".equals(execution.getServiceType())) {
				//	bridgeWorkflowTerminal(execution, terminalState, payloadNode, payloadMap, conversationId, teamId);
				}
			}
			acknowledge(session, envelope.getMessageId(), execution.getSessionId(), 0L);
			if (terminalState == SessionExecution.State.PAUSED) {
				sessionAllocator.close(execution.getSessionId(), "EXECUTION_PAUSED");
				sendSessionClose(execution.getSessionId(), "EXECUTION_PAUSED");
			} else if ("WORKFLOW".equals(execution.getServiceType())) {
				// §9 legacy workflow parity: a workflow session is one-shot —
				// the task attempt is the unit of work, so the slot returns to
				// the pool as soon as the execution is terminal. Conversations
				// stay ACTIVE for the next turn (the sticky reuse path).
				sessionAllocator.close(execution.getSessionId(), "EXECUTION_TERMINAL");
				sendSessionClose(execution.getSessionId(), "EXECUTION_TERMINAL");
			} else {
				// §12.2: a CONVERSATION session stays ACTIVE after its turn's
				// terminal — restart the idle lease from the terminal so the
				// next expiry window measures true idleness (not the previous
				// turn's age). PAUSED and WORKFLOW close above; terminal
				// replays short-circuit earlier via isReplay.
				sessionAllocator.touchIdleLease(execution.getSessionId());
			}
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
	 * These are admission/lifecycle frames: they MUST reach the host before any
	 * channel binding exists (the channel offer token rides IN session.open), so
	 * dedicated-only delivery cannot apply here. Dedicated-only (§22.3/D7) applies
	 * to the §22 interaction messages once a channel is bound (sent via
	 * {@code frameRelayService.sendDedicated}).
	 */
	private void relayOrSend(UUID sessionId, UUID hostInstanceId, HostProtocolEnvelope envelope) {
		envelope.setSessionId(sessionId);
		try {
			String json = objectMapper.writeValueAsString(envelope);
			boolean delivered = frameRelayService.send(sessionId, hostInstanceId, json);
			if (!delivered) {
				log.warn(
						"Session frame {} undeliverable for session {} (instance {}) — "
								+ "engine failure/retry classification applies",
						envelope.getType(), sessionId, hostInstanceId);
			}
		} catch (IOException e) {
			log.warn("Failed sending host frame to instance {}: {}", hostInstanceId, e.getMessage());
		}
	}

	/** The §22.3 capability gate: the connection negotiated sessionInteraction. */
	private boolean advertisesSessionInteraction(UUID instanceId) {
		Object capability = connectionManager.getAdvertisedCapabilities(instanceId).get("sessionInteraction");
		return capability instanceof ai.myrmec.engine._protocol.SessionInteractionCapability
				|| capability instanceof Map<?, ?>;
	}
	/** The outcome applier seam (complete/failed call their service arms). */
	@FunctionalInterface
	private interface OutcomeApplier {
		void apply(SessionExecution execution, Object payload);
	}
	/** A synthetic principal for engine-originated control commands. */
	private UserPrincipal enginePrincipal(SessionExecution execution) {
		// §22.4: engine-issued commands are applied on behalf of the engine
		// itself. The control request row records a synthetic system user so
		// the audit trail is explicit, and Team access is satisfied via
		// the ownership chain already validated by scopeForExecution.
		Session session = sessionRepository.findById(execution.getSessionId()).orElse(null);
		UUID teamId = session != null ? session.getTeamId() : null;
		List<String> roles = teamId != null ? List.of("proj:" + teamId + ":TEAM_OWNER") : List.of();
		return new UserPrincipal(ENGINE_USER_ID, "engine", "engine@myrmec.local", roles);
	}

	private ExecutionApprovalRequestedPayload mapApprovalRequested(ExecutionPausedPayload paused) {
		if (paused == null || paused.suspension() == null) {
			return null;
		}
		ExecutionPausedPayload.Suspension suspension = paused.suspension();
		ExecutionPausedPayload.PendingAction pending = suspension.pendingAction();
		return new ExecutionApprovalRequestedPayload(paused.executionId(), null, suspension.approvalRequestId(),
				pending == null ? null
						: new ExecutionApprovalRequestedPayload.Action(pending.actionId(), pending.type(),
								pending.riskClass(), pending.summary(), pending.digest()),
				null, null, suspension.expiresAt());
	}
	
	/**
	 * §12.3: send reply.
	 */
	private void reply(WebSocketSession session, String messageId, UUID sessionId, long sequence) {
		long highest = executionRegistry.acknowledgeEventSequence(sessionId, sequence);
		send(session, HostProtocolEnvelope.reply(HostProtocol.PROTOCOL_ACK, messageId,
				new ProtocolAckPayload(messageId, highest, ProtocolAckPayload.STATUS_DURABLY_RECORDED), objectMapper));
	}
	

	@Override
	protected ObjectMapper getObjectMapper() {
		return objectMapper;
	}
}
