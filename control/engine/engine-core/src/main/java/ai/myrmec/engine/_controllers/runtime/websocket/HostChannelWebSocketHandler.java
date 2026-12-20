// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime.websocket;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.SessionInteractionCapability;
import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.HostCapacityPayload;
import ai.myrmec.engine._protocol.payload.HostHeartbeatPayload;
import ai.myrmec.engine._protocol.payload.HostOpenPayload;
import ai.myrmec.engine._protocol.payload.HostOpenedPayload;
import ai.myrmec.engine._protocol.payload.HostResumePayload;
import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;
import ai.myrmec.engine._protocol.payload.SessionAcceptPayload;
import ai.myrmec.engine._protocol.payload.SessionClosedPayload;
import ai.myrmec.engine._protocol.payload.SessionInitFailedPayload;
import ai.myrmec.engine._protocol.payload.SessionOfferPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenedPayload;
import ai.myrmec.engine._protocol.payload.SessionRejectPayload;
import ai.myrmec.engine._system.exception.ProtocolException;
import ai.myrmec.engine.agent.AgentHost;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentCheckpointSettings;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.AgentHostRepository;
import ai.myrmec.engine.agent.AgentHostType;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.run.HarnessRunService;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.spi.transport.HostFrame;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.node.NodeRegistryService;
import ai.myrmec.engine.spi.crypto.EncryptionService;
import ai.myrmec.engine.websocket.ChannelConnectionRegistry;
import ai.myrmec.engine.websocket.HostConnectionManager;
import ai.myrmec.engine.websocket.HostResumeReconcileService;
import lombok.extern.slf4j.Slf4j;

/**
 * The host-principal control socket (protocol §4.2/§6). The handshake
 * authenticated the durable host; the first valid host.open creates the
 * agent_host_instances row (the ONLY thing that does, per §4.1). Message
 * handling is boundary-validated (§14): malformed or unknown frames get a
 * protocol.error and the socket stays open.
 */
@Slf4j
@Component
public class HostChannelWebSocketHandler extends AbstractChannel {

	/** Run-key size in bytes (credential-envelope design §6). */
	private static final int PSK_BYTES = 32;

	private static final java.security.SecureRandom PSK_RANDOM = new java.security.SecureRandom();

	private final ObjectMapper objectMapper;
	private final AgentHostRepository agentHostRepository;
	private final HostConnectionManager connectionManager;
	private final ChannelConnectionRegistry channelRegistry;
	private final NodeRegistryService nodeRegistryService;

	private final SessionRepository sessionRepository;
	private final MessageTransport transport;
	private final EncryptionService encryptionService;
	private final HostResumeReconcileService resumeReconcileService;
	private final HarnessRunService harnessRunService;
	private final ExecutionCommandSender executionCommandSender;
	private final AgentHostInstanceRepository instanceRepository;
	private final SessionAllocator sessionAllocator;
	private final AgentCheckpointSettings agentCheckpointSettings;
	
	@Value("${myrmec.host.heartbeat-interval-seconds:15}")
	private int heartbeatIntervalSeconds;
	@Value("${myrmec.host.offer-timeout-seconds:10}")
	private int offerTimeoutSeconds;
	@Value("${myrmec.host.event-replay-window-seconds:3600}")
	private int eventReplayWindowSeconds;
	@Value("${myrmec.host.stream.max-frame-bytes:65536}")
	private int maxFrameBytes;
	@Value("${myrmec.host.stream.max-inline-content-bytes:65536}")
	private int maxInlineContentBytes;
	@Value("${myrmec.host.stream.preview-message-size:1024}")
	private int previewMessageSize;
	@Value("${myrmec.host.stream.max-buffered-delta-bytes:262144}")
	private int maxBufferedDeltaBytes;
	@Value("${myrmec.host.stream.max-unacked-event-bytes:8388608}")
	private int maxUnackedEventBytes;
	@Value("${myrmec.host.stream.event-backpressure-timeout-seconds:30}")
	private int eventBackpressureTimeoutSeconds;
	@Value("${myrmec.host.session-idle-timeout-seconds:1800}")
	private int idleTimeoutSeconds;



	public HostChannelWebSocketHandler(ObjectMapper objectMapper, AgentHostRepository agentHostRepository,
			HostConnectionManager connectionManager, ChannelConnectionRegistry channelRegistry,
			NodeRegistryService nodeRegistryService, SessionRepository sessionRepository,
			MessageTransport transport, EncryptionService encryptionService,
			HostResumeReconcileService resumeReconcileService, HarnessRunService harnessRunService,
			ExecutionCommandSender executionCommandSender, AgentHostInstanceRepository instanceRepository,
			SessionAllocator sessionAllocator, AgentCheckpointSettings agentCheckpointSettings) {
		super();
		this.objectMapper = objectMapper;
		this.agentHostRepository = agentHostRepository;
		this.connectionManager = connectionManager;
		this.channelRegistry = channelRegistry;
		this.nodeRegistryService = nodeRegistryService;
		this.sessionRepository = sessionRepository;

		this.transport = transport;
		this.encryptionService = encryptionService;
		this.resumeReconcileService = resumeReconcileService;
		this.harnessRunService = harnessRunService;
		this.executionCommandSender = executionCommandSender;
		this.instanceRepository = instanceRepository;
		this.sessionAllocator = sessionAllocator;
		this.agentCheckpointSettings = agentCheckpointSettings;
	}

	/** Exposed for handler tests to assert registration. */
	public HostConnectionManager getConnectionManager() {
		return connectionManager;
	}

	/**
	 * Test seam: expose the channel registry so channel-bound tests can construct a
	 * {@link AgentChannelWebSocketHandler} wired to the same registry.
	 */
	public ChannelConnectionRegistry getChannelRegistry() {
		return channelRegistry;
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) {
		final String correlationId;
		final String type;
		HostProtocolEnvelope envelope;
		try {
			envelope = HostProtocolEnvelope.parse(objectMapper, message.getPayload());
		} catch (Exception e) {
			log.warn("Malformed host frame rejected: {}", e.getMessage());
			send(session,
					HostProtocolEnvelope
							.reply(HostProtocol.PROTOCOL_ERROR, null,
									new ProtocolErrorPayload(HostProtocol.INVALID_MESSAGE,
											"Frame is not a valid envelope", false, null, "CONNECTION", null),
									objectMapper));
			return;
		}
		correlationId = envelope.getMessageId();
		type = envelope.getType();

		String shapeError = envelope.validate();
		if (shapeError != null) {
			sendError(session, correlationId, shapeError, "Envelope failed boundary validation", false, "CONNECTION",
					null);
			return;
		}

		switch (type) {
		case HostProtocol.HOST_OPEN -> handleHostOpen(session, envelope);
		case HostProtocol.HOST_RESUME -> handleHostResume(session, envelope);
		case HostProtocol.HOST_HEARTBEAT -> handleHostHeartbeat(session, envelope);
		case HostProtocol.HOST_CAPACITY -> handleHostCapacity(session, envelope);
		case HostProtocol.SESSION_ACCEPT -> handleSessionAccept(session, envelope);
		case HostProtocol.SESSION_REJECT -> handleSessionReject(session, envelope);
		case HostProtocol.SESSION_INIT_FAILED -> handleSessionInitFailed(session, envelope);
		case HostProtocol.SESSION_OPENED -> handleSessionOpened(session, envelope);
		case HostProtocol.SESSION_CLOSED -> handleSessionClosed(session, envelope);
		case HostProtocol.SESSION_OFFER, HostProtocol.SESSION_OPEN, HostProtocol.SESSION_CLOSE ->
			logEngineToHostIgnored(session, envelope);

		default -> sendError(session, correlationId, HostProtocol.UNSUPPORTED_MESSAGE, "Unknown message type: " + type,
				false, "CONNECTION", null);
		}
	}

	@Override
	public void afterConnectionEstablished(WebSocketSession session) throws Exception {
		log.info("Host channel connected: session {}, host {}, node {}",
				session.getId(),
				session.getAttributes().get(HostControlHandshakeInterceptor.ATTR_HOST_ID),
				nodeRegistryService.getSelfNodeId());
		super.afterConnectionEstablished(session);
	}

	/**
	 * §5: engine->host frames echoed back are ignored — they carry no host command.
	 */
	private void logEngineToHostIgnored(WebSocketSession session, HostProtocolEnvelope envelope) {
		log.debug("Ignoring engine->host frame {} on session {}", envelope.getType(), session.getId());
	}

	/** §6.1/§6.2: mint (or idempotently answer) the live supervisor run. */
	private void handleHostOpen(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID hostId = (UUID) session.getAttributes().get(HostControlHandshakeInterceptor.ATTR_HOST_ID);
		if (hostId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
					"Connection is not host-authenticated", false, "CONNECTION", null);
			return;
		}
		AgentHost host = agentHostRepository.findById(hostId).orElse(null);
		if (host == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
					"Authenticated host no longer exists", false, "CONNECTION", null);
			return;
		}

		HostOpenPayload open;
		try {
			open = objectMapper.treeToValue(envelope.getPayload(), HostOpenPayload.class);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"host.open payload failed validation: " + e.getMessage(), false, "CONNECTION", null);
			return;
		}
		if (open.instanceNonce() == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "instanceNonce is required",
					false, "CONNECTION", null);
			return;
		}

		// section 22.2 current-contract validation: the sessionInteraction
		// capability is REQUIRED — missing or unsupported blocks fail host
		// initialization with protocol.error and mint no instance row. This
		// is the cutover contract, not an old-host fallback.
		ai.myrmec.engine._protocol.SessionInteractionCapability sessionInteraction;
		try {
			sessionInteraction = open.sessionInteractionCapability();
		} catch (IllegalArgumentException e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, e.getMessage(), false,
					"CONNECTION", null);
			return;
		}

		// Local-owner model (§3.7/§4.1): the ONLY owner record is
		// agent_host_instances.owner_user_id, stamped from the HOST token's
		// ownerUserId claim (resolved at the handshake — the payload no
		// longer carries owner identity; a MANAGED token can never carry
		// the claim, so the old "owner on a MANAGED host" violation is
		// structurally impossible).
		boolean localHost = host.getHostType() != AgentHostType.MANAGED;
		UUID ownerUserId = (UUID) session.getAttributes().get(HostControlHandshakeInterceptor.ATTR_OWNER_USER_ID);
		if (!localHost && ownerUserId != null) {
			// Defense in depth: the claim exists only on LOCAL-minted tokens;
			// a mismatch would mean a token/host binding corruption.
			sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
					"MANAGED host presented an owner identity", false, "CONNECTION", null);
			return;
		}
		int announced = open.poolSize() > 0 ? open.poolSize() : 1;
		int effective = Math.min(announced, host.getMaxAgents());

		// §6.1 replay-idempotency: same nonce still live -> answer, don't mint.
		Optional<AgentHostInstance> liveSameNonce = instanceRepository.findByAgentHostIdAndInstanceNonceAndStatus(
				hostId, open.instanceNonce().toString(), AgentHostInstance.Status.OPEN);
		boolean replay = liveSameNonce.isPresent();
		String pskBase64;
		UUID pskKeyId;
		AgentHostInstance instance;
		if (replay) {
			// Same-nonce replay: NO new key — re-deliver the existing one
			// (a recovery feature; credential-envelope design §6).
			instance = liveSameNonce.get();
			pskBase64 = encryptionService.decrypt(instance.getPskEncrypted());
			pskKeyId = instance.getPskKeyId();
			// §20 (A3): the socket now lives on THIS replica — re-stamp the
			// routing node so peer relays target the current owner.
			instance.rehomeTo(nodeRegistryService.getSelfNodeId());
			instanceRepository.saveAndFlush(instance);
			log.info("host.open replay for host {} answered with existing instance {}", hostId, instance.getId());
		} else {
			// New run: supersede any previous live instance of THIS host (§2.3).
			instanceRepository.findByAgentHostIdAndStatus(hostId, AgentHostInstance.Status.OPEN).forEach(previous -> {
				previous.close("SUPERSEDED");
				instanceRepository.save(previous);
				log.info("Superseded live instance {} of host {}", previous.getId(), hostId);
			});

			instance = instanceRepository
					.saveAndFlush(AgentHostInstance.open(host, ownerUserId, open.instanceNonce().toString(),
							open.hostname(), effective, open.reportedCapacity(), nodeRegistryService.getSelfNodeId()));

			// Credential-envelope design §6: mint a fresh 32-byte PSK per run.
			// The plaintext crosses the wire exactly once (host.opened); only
			// the EncryptionService-encrypted copy persists on the row.
			byte[] psk = new byte[PSK_BYTES];
			PSK_RANDOM.nextBytes(psk);
			pskKeyId = UUID.randomUUID();
			pskBase64 = java.util.Base64.getEncoder().encodeToString(psk);
			instance.setPsk(pskKeyId, encryptionService.encrypt(pskBase64));
			instanceRepository.saveAndFlush(instance);
			log.info("host.open created instance {} for host {} (pool {}, key {})", instance.getId(), hostId, effective,
					pskKeyId);
		}

		session.getAttributes().put(ATTR_HOST_INSTANCE_ID, instance.getId());
		connectionManager.register(instance.getId(), session, Map.of("sessionInteraction", sessionInteraction));
		transport.bindHostChannel(instance.getId(),
				json -> connectionManager.sendRawMessage(instance.getId(), json));

				send(session, HostProtocolEnvelope.reply(HostProtocol.HOST_OPENED, envelope.getMessageId(),
				hostOpenedPayload(instance.getId(), effective, HostProtocol.SUPPORTED_VERSION,
					nodeRegistryService.getSelfNodeId(), pskBase64, pskKeyId, sessionInteraction),
				objectMapper));
	}

	/**
	 * §13 (A2): a reconnected host reports retained sessions; the engine answers
	 * with authoritative keep/cancel/close decisions. Match by (previousInstanceId,
	 * instanceNonce) — §6.1 nonce identity. No RECOVERING instance (window expired,
	 * never armed, or nonce mismatch) → a §13-shaped error with the reason; the
	 * host falls back to {@code host.open} (fresh instance), today's path.
	 */
	private void handleHostResume(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID hostId = (UUID) session.getAttributes().get(HostControlHandshakeInterceptor.ATTR_HOST_ID);
		if (hostId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
					"Connection is not host-authenticated", false, "CONNECTION", null);
			return;
		}
		HostResumePayload resume;
		try {
			resume = objectMapper.treeToValue(envelope.getPayload(), HostResumePayload.class);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"host.resume payload failed validation: " + e.getMessage(), false, "CONNECTION", null);
			return;
		}

		var match = resumeReconcileService.match(hostId, resume.previousHostInstanceId(), resume.instanceNonce());
		if (!(match instanceof HostResumeReconcileService.MatchResult.Matched matched)) {
			String code = match instanceof HostResumeReconcileService.MatchResult.Expired
					? HostProtocol.SESSION_NOT_FOUND
					: match instanceof HostResumeReconcileService.MatchResult.NonceMismatch
							? HostProtocol.IDENTITY_MISMATCH
							: HostProtocol.SESSION_NOT_FOUND;
			sendError(session, envelope.getMessageId(), code, "host.resume cannot re-adopt an instance — use host.open",
					false, "CONNECTION", null);
			log.info("host.resume from host {} rejected (no RECOVERING match for {})", hostId,
					resume.previousHostInstanceId());
			return;
		}

		AgentHostInstance instance = matched.instance();
		List<HostResumePayload.ReconcilePayload.Decision> decisions = resumeReconcileService.reconcile(instance,
				resume.sessions());

		// The re-adopted instance is this socket's identity from here on.
		session.getAttributes().put(ATTR_HOST_INSTANCE_ID, instance.getId());
		connectionManager.register(instance.getId(), session);
		transport.bindHostChannel(instance.getId(),
				json -> connectionManager.sendRawMessage(instance.getId(), json));

		HostProtocolEnvelope reply = HostProtocolEnvelope.reply(HostProtocol.HOST_RECONCILE, envelope.getMessageId(),
				new HostResumePayload.ReconcilePayload(instance.getId(), decisions), objectMapper);
		reply.setHostInstanceId(instance.getId());
		send(session, reply);
		log.info("host.resume from host {} re-adopted instance {} ({} decisions)", hostId, instance.getId(),
				decisions.size());
	}

	/**
	 * §3.2: disconnect parks the instance in the bounded RECOVERING window (§13,
	 * A2) and unregisters the socket. Retention expiry (the allocation sweep's
	 * {@code expireRecoveredInstances}) later applies the §9 fallback: close the
	 * instance + its sessions with HOST_LOST.
	 */
	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		Object instanceId = session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId instanceof UUID id) {
			transport.unbindHostChannel(id);
		}
		connectionManager.unregister(session);
		if (instanceId instanceof UUID id) {
			String dropReason = CloseStatus.NORMAL.equals(status) ? "DISCONNECT" : "ABNORMAL_DISCONNECT";
			instanceRepository.findById(id).ifPresent(instance -> {
				instance.startRecovery(sessionAllocator.recoveryRetainFor());
				instanceRepository.save(instance);
				log.info("Host instance {} dropped ({}) — RECOVERING until {}", id, dropReason,
						instance.getRecoveryExpiresAt());
			});
			// §13 (A2): the host's control socket is the session's lifeline,
			// but a disconnect no longer fails everything — the sessions stay
			// parked (allocation-state untouched) pending host.resume; the
			// retention sweep closes them HOST_LOST if the window lapses.
			session.getAttributes().remove(ATTR_HOST_INSTANCE_ID);
		}
	}

	/** §6.4: liveness signal — refreshes last_heartbeat_at only. */
	private void handleHostHeartbeat(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"host.heartbeat is not valid before host.opened", false, "CONNECTION", null);
			return;
		}
		if (envelope.getHostInstanceId() != null && !envelope.getHostInstanceId().equals(instanceId)) {
			sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
					"hostInstanceId does not match the connection", false, "CONNECTION", null);
			return;
		}
		try {
			objectMapper.treeToValue(envelope.getPayload(), HostHeartbeatPayload.class);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"host.heartbeat payload failed validation: " + e.getMessage(), false, "CONNECTION", null);
			return;
		}
		instanceRepository.findById(instanceId).ifPresent(instance -> {
			instance.markHeartbeat();
			instanceRepository.save(instance);
		});
	}

	/** §6.5: capacity change — clamps the announced pool to maxAgents. */
	private void handleHostCapacity(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"host.capacity is not valid before host.opened", false, "CONNECTION", null);
			return;
		}
		if (envelope.getHostInstanceId() != null && !envelope.getHostInstanceId().equals(instanceId)) {
			sendError(session, envelope.getMessageId(), HostProtocol.IDENTITY_MISMATCH,
					"hostInstanceId does not match the connection", false, "CONNECTION", null);
			return;
		}
		HostCapacityPayload capacity;
		try {
			capacity = objectMapper.treeToValue(envelope.getPayload(), HostCapacityPayload.class);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"host.capacity payload failed validation: " + e.getMessage(), false, "CONNECTION", null);
			return;
		}
		instanceRepository.findById(instanceId).ifPresent(instance -> {
			AgentHost host = agentHostRepository.findById(instance.getAgentHostId()).orElse(null);
			int ceiling = host != null ? host.getMaxAgents() : 1;
			int effective = Math.min(Math.max(1, capacity.poolSize()), ceiling);
			instance.setPoolSize(effective);
			instanceRepository.save(instance);
			log.info("Host instance {} capacity updated to {}", instanceId, instance.getPoolSize());
		});
	}

	/** §7.2: host committed a local slot for the offered session. */
	private void handleSessionAccept(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE, "session.accept before host.opened",
					false, "SESSION", null);
			return;
		}
		UUID sessionId = envelope.getSessionId();
		if (sessionId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "sessionId is required", false,
					"SESSION", null);
			return;
		}
		try {
			var accept = objectMapper.treeToValue(envelope.getPayload(), SessionAcceptPayload.class);
			SessionOpenPayload reply = harnessRunService.onSessionAccept(sessionId, instanceId, accept);
			//send the session open reply
			HostProtocolEnvelope open = HostProtocolEnvelope.reply(HostProtocol.SESSION_OPEN, null, reply, objectMapper);
			open.setSessionId(sessionId);
			send(session, open);

		} catch (ProtocolException e) {
			sendError(session, envelope.getMessageId(), e.getPayload());
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"session.accept payload invalid: " + e.getMessage(), false, "SESSION", null);
		}
	}

	/** §7.2: host refused the offer — release the reservation. */
	private void handleSessionReject(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE, "session.reject before host.opened",
					false, "SESSION", null);
			return;
		}
		UUID sessionId = envelope.getSessionId();
		if (sessionId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "sessionId is required", false,
					"SESSION", null);
			return;
		}
		try {
			var reject = objectMapper.treeToValue(envelope.getPayload(), SessionRejectPayload.class);
			 harnessRunService.onSessionRejected(sessionId, reject, instanceId);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"session.reject payload invalid: " + e.getMessage(), false, "SESSION", null);
		}
	}

	/** Host-local Agent.init failure for an already-accepted session. */
	private void handleSessionInitFailed(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE,
					"session.init.failed before host.opened", false, "SESSION", null);
			return;
		}
		UUID sessionId = envelope.getSessionId();
		if (sessionId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "sessionId is required", false,
					"SESSION", null);
			return;
		}
		try {
			var failed = objectMapper.treeToValue(envelope.getPayload(), SessionInitFailedPayload.class);
			harnessRunService.onSessionInitFailed(sessionId, failed, instanceId);
			acknowledge(session, envelope.getMessageId(), sessionId, 0L);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"session.init.failed payload invalid: " + e.getMessage(), false, "SESSION", null);
		}
	}

	/** §7.4/§19.1: context installed — mint the Agent row, flip ACTIVE. */
	private void handleSessionOpened(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE, "session.opened before host.opened",
					false, "SESSION", null);
			return;
		}
		UUID sessionId = envelope.getSessionId();
		if (sessionId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "sessionId is required", false,
					"SESSION", null);
			return;
		}
		try {
			var opened = objectMapper.treeToValue(envelope.getPayload(), SessionOpenedPayload.class);
			harnessRunService.onSessionOpened(sessionId, opened, instanceId);

			log.info("Session {} opened on instance {}", sessionId, instanceId);
			// §7.4/§12: ack the durable session.opened so the host instructs its
			// Agent to open the dedicated channel (execution.start rides there).
			acknowledge(session, envelope.getMessageId(), sessionId, 0L);
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"session.opened payload invalid: " + e.getMessage(), false, "SESSION", null);
		}
	}


	/** §9: host confirmed cleanup — terminal close on the engine side. */
	private void handleSessionClosed(WebSocketSession session, HostProtocolEnvelope envelope) {
		UUID instanceId = (UUID) session.getAttributes().get(ATTR_HOST_INSTANCE_ID);
		if (instanceId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_STATE, "session.closed before host.opened",
					false, "SESSION", null);
			return;
		}
		UUID sessionId = envelope.getSessionId();
		if (sessionId == null) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE, "sessionId is required", false,
					"SESSION", null);
			return;
		}
		try {
			var closed = objectMapper.treeToValue(envelope.getPayload(), SessionClosedPayload.class);
			harnessRunService.onSessionClosed(sessionId, closed, instanceId);
			
		} catch (Exception e) {
			sendError(session, envelope.getMessageId(), HostProtocol.INVALID_MESSAGE,
					"session.closed payload invalid: " + e.getMessage(), false, "SESSION", null);
		}
	}

	/**
	 * §7.1: send the offer for a reserved session (Plan 5's dispatcher calls this).
	 */
	public boolean sendSessionOffer(UUID sessionId, String kind, UUID refId) {
		ai.myrmec.engine.harness.runtime.session.Session session = sessionRepository.findById(sessionId).orElse(null);
		if (session == null) {
			return false;
		}
		// An offer precedes any channel binding by definition — control socket.
		HostProtocolEnvelope envelope = HostProtocolEnvelope.reply(HostProtocol.SESSION_OFFER, null,
				new SessionOfferPayload(sessionId, kind, new SessionOfferPayload.Ref(kind, refId),
						new SessionOfferPayload.Requirements(List.of(), List.of(), List.of()),
						new SessionOfferPayload.Lease(session.getOfferExpiresAt(), idleTimeoutSeconds),
						new SessionOfferPayload.Routing(nodeRegistryService.getSelfNodeId(), null)),
				objectMapper);
		// sessionId travels once, on the envelope (the payload carries none) —
		// the NON_NULL envelope drops it otherwise and the host rejects the frame.
		envelope.setSessionId(sessionId);
		try {
			return transport.sendToHost(
					HostFrame.raw(session.getHostInstanceId(), objectMapper.writeValueAsString(envelope)));
		} catch (Exception e) {
			log.warn("Failed sending session.offer to instance {}: {}", session.getHostInstanceId(), e.getMessage());
			return false;
		}
	}

	@Override
	protected ObjectMapper getObjectMapper() {
		return objectMapper;
	}

	/** Package-private behavior seam for §6.3 host.opened payload construction. */
	HostOpenedPayload hostOpenedPayload(
			UUID instanceId,
			int effectivePoolSize,
			int protocolVersion,
			String nodeId,
			String pskBase64,
			UUID pskKeyId,
			SessionInteractionCapability sessionInteraction) {
		return new HostOpenedPayload(
				instanceId,
				protocolVersion,
				effectivePoolSize,
				heartbeatIntervalSeconds,
				offerTimeoutSeconds,
				eventReplayWindowSeconds,
				new HostOpenedPayload.StreamLimits(
						maxFrameBytes,
						maxInlineContentBytes,
						previewMessageSize,
						maxBufferedDeltaBytes,
						maxUnackedEventBytes,
						eventBackpressureTimeoutSeconds),
				nodeId,
				pskBase64,
				pskKeyId,
				new HostOpenedPayload.AcceptedCapabilities(sessionInteraction),
				agentCheckpointSettings.toCapability());
	}
}
