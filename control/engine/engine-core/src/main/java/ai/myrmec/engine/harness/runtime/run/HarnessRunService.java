// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._protocol.payload.ExecutionApprovalRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;
import ai.myrmec.engine._protocol.payload.SessionAcceptPayload;
import ai.myrmec.engine._protocol.payload.SessionCloseReason;
import ai.myrmec.engine._protocol.payload.SessionClosedPayload;
import ai.myrmec.engine._protocol.payload.SessionInitFailedPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenedPayload;
import ai.myrmec.engine._protocol.payload.SessionRejectPayload;
import ai.myrmec.engine._system.common.Constants;
import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.exception.CapacityException;
import ai.myrmec.engine._system.exception.ProtocolException;
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.agent.AgentHost;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.HostSelectionService;
import ai.myrmec.engine.assistant.AssistantRepository;
import ai.myrmec.engine.assistant.AssistantVersionRepository;
import ai.myrmec.engine.audit.AuditEventService;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.conversation.ConversationParticipantRepository;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.harness.runtime.execution.ExecutionRegistry;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.harness.runtime.inference.InferenceMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessageRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Orchestrates the runtime lifecycle of a harness run: creation, session
 * allocation/offer, and the host-handshake continuations. All
 * {@link SessionOpenPayload} building is delegated to
 * {@link ai.myrmec.engine.harness.runtime.session.SessionContextAssembler}
 * — the single source of truth for the ensemble, workspace, policy,
 * channel offer, and credential sealing.
 *
 * <p>
 * The flow is divided into two stages:
 * </p>
 *
 * <ol>
 * <li>
 * <p>
 * Host-independent snapshot build: the initial payload is resolved from the
 * harness configuration, without knowledge of where it will run.
 * </p>
 * <p>
 * {@link #buildInitialPayload(UUID, UUID, String, String, SessionOpenPayload.Task)}
 * delegates to the assembler and the result is persisted on the run at
 * {@link #createRun(UUID, UUID, UUID, String)}.
 * </p>
 * </li>
 * <li>
 * <p>
 * Host-specific completion: once a host accepts a session, the snapshot is
 * deserialized and the assembler attaches the channel offer, context pins,
 * and sealed credentials for that specific host.
 * </p>
 * <p>
 * This is handled by {@link #completePayload(UUID, AgentHostInstance)}.
 * </p>
 * </li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class HarnessRunService {
	private final ConversationRepository conversationRepository;
	private final ConversationMessageRepository messageRepository;
	private final ConversationParticipantRepository participantRepository;
	private final AuditEventService auditEventService;
	private final AssistantRepository assistantRepository;
	private final AssistantVersionRepository assistantVersionRepository;
	private final ai.myrmec.engine.harness.runtime.session.SessionContextAssembler sessionContextAssembler;
	private final ai.myrmec.engine.governance.GovernancePolicyResolver governancePolicyResolver;
	private final ai.myrmec.engine.harness.runtime.context.InstructionAssetVersionResolver instructionAssetVersionResolver;
	private final HostSelectionService hostSelectionService;
	private final ai.myrmec.engine.team.TeamService teamService;
	private final SessionAllocator sessionAllocator;
	private final ai.myrmec.engine.harness.runtime.session.SessionRepository sessionRepository;
	private final HarnessRunRepository harnessRunRepository;
	private final HarnessRepository harnessRepository;
	private final AgentHostInstanceRepository agentHostInstanceRepository;
	private final ObjectMapper objectMapper;
	private final ExecutionRegistry executionRegistry;
	private final ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender executionCommandSender;
	private final MessageTransport transport;
	/**
	 * Lazy provider: HostControlWebSocketHandler injects ConversationService, so a
	 * direct field would cycle. Resolved only at the offer call site.
	 */
	private final org.springframework.beans.factory.ObjectProvider<ai.myrmec.engine._controllers.runtime.websocket.HostChannelWebSocketHandler> hostControlWebSocketHandler;
	/**
	 * 2026-09-21 close/archive design 5.2: host session.close pushes ride the event
	 * listener (injecting HostControlWebSocketHandler here would cycle with
	 * ConversationService).
	 */
	private final ApplicationEventPublisher eventPublisher;

	@Value("${myrmec.host.execution-start-timeout-seconds:300}")
	private int executionStartTimeoutSeconds;

	// ------------------------------------------------------------------
	// Stage 1: host-independent snapshot built at run-creation time
	// ------------------------------------------------------------------
	@Transactional
	public HarnessRun createRun(Conversation conversation) {
		return createRun(conversation.getId(), conversation.getAssistantVersionId(), conversation.getTeamId(),
				Constants.SERVICE_TYPE_CONVERSATION);
	}

	@Transactional
	public HarnessRun createRun(UUID runId, UUID harnessId, UUID teamId, String serviceType) {
		// read harness
		Harness harness = harnessRepository.findById(harnessId).orElse(null);
		if (harness == null) {
			throw new ResourceNotFoundException("Harness", harnessId);
		}
		SessionOpenPayload initialPayload = buildInitialPayload(harnessId, teamId, serviceType, runId.toString(), null);
		HarnessRun run = new HarnessRun();
		run.setId(runId);
		run.setHarnessId(harnessId);
		run.setServiceType(serviceType);
		run.setTeamId(teamId);
		run.setCurrentSessionId(null);
		run.setInitialPayloadJson(writeJson(initialPayload));
		harnessRunRepository.save(run);

		return run;
	}

	@Transactional
	public HarnessRun start(Conversation conversation) {
		return start(conversation.getId());
	}

	/**
	 * 037 no-queueing: the dispatcher calls this from its own transaction
	 * and then throws on the start-send failure — REQUIRES_NEW keeps the
	 * allocation + offer committed independently of that rollback, so the
	 * sender's retry finds the offered session instead of re-offering.
	 * (The Conversation overload above self-invokes and bypasses the
	 * proxy; its caller — ConversationService.start — commits normally.)
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public HarnessRun start(UUID runId) {
		HarnessRun run = harnessRunRepository.findById(runId)
				.orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", runId));
		// Resume: an existing session is attached and still open. The client
		// re-asserted its intent to talk (the Continue path calls start()
		// exactly like create); since no fresh session.open/channel.open will
		// arrive, the engine re-emits session.active so the client unlocks the
		// composer — the same "ready" signal the fresh path broadcasts.
		if (run.getCurrentSessionId() != null && isOpenSession(run.getCurrentSessionId())) {
			log.info("Resuming conversation {} with existing session {}", runId.toString(), run.getCurrentSessionId());
			publishSessionActive(run, run.getCurrentSessionId());
			return run;
		}

		startNewSession(run);
		return run;
	}

	/**
	 * Broadcast the {@code session.active} frame for a live conversation
	 * session. Idempotent on resume: the client treats a duplicate
	 * session.active as a no-op (it only flips STARTING/undefined → READY).
	 */
	private void publishSessionActive(HarnessRun run, UUID sessionId) {
		if (!Constants.SERVICE_TYPE_CONVERSATION.equals(run.getServiceType())) {
			return;
		}
		Session session = sessionRepository.findById(sessionId).orElse(null);
		if (session == null) {
			return;
		}
		try {
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("conversationId", run.getId().toString());
			payload.put("sessionId", sessionId.toString());
			payload.put("at", Instant.now().toString());
			String jsonFrame = objectMapper.writeValueAsString(
					WebSocketMessage.of(MessageType.SESSION_ACTIVE, payload));
			transport.sendToUser(UserFrame.raw(run.getId(), jsonFrame));
		} catch (Exception e) {
			log.warn("session.active broadcast for session {} failed: {}", sessionId, e.getMessage());
		}
	}

	/** Whether a session id points at a still-open (not CLOSED) session. */
	private boolean isOpenSession(UUID sessionId) {
		return sessionRepository.findById(sessionId)
				.map(s -> !ai.myrmec.engine.harness.runtime.session.SessionAllocator.ALLOC_STATE_CLOSED
						.equals(s.getAllocationState()))
				.orElse(false);
	}

	/**
	 * Allocate + offer a fresh session for the run. The V2
	 * {@code session.open} is assembled later (on the host's
	 * {@code session.accept}) from the run's stored snapshot.
	 *
	 * <p>037 resumeOf threading: the previous session id is read BEFORE
	 * the {@code currentSessionId} overwrite. When that session actually
	 * reached ACTIVE (it carries agent state to resume), it is stamped
	 * into the stored snapshot as {@code resumeOf}, so the new
	 * {@code session.open} tells the SDK which checkpoint to continue. A
	 * previous session that never reached ACTIVE (rejected / never
	 * opened) does NOT overwrite the stamp — the snapshot keeps pointing
	 * at the last session that had agent state.</p>
	 */
	private void startNewSession(HarnessRun run) {
		UUID runId = run.getId();
		// resumeOf source: read BEFORE the currentSessionId overwrite.
		UUID previousSessionId = run.getCurrentSessionId();

		AgentHost host = hostSelectionService.selectForTeam(run.getTeamId())
				.orElseThrow(() -> new CapacityException("No host with live capacity serves the team"));
		UUID hostId = host.getId();

		UUID sessionId = sessionAllocator
				.offer(run.getServiceType(), runId, run.getServiceType(), run.getTeamId(), hostId).orElseThrow(
						() -> new CapacityException("No allocation capacity on host " + hostId + " for conv " + runId));

		// Hand the resumable state from the closed previous session to the new
		// one (resumeOf + the pending turn triple). Runs here so the migration
		// is atomic with the run's currentSessionId overwrite.
		migrateSessionState(previousSessionId, sessionId);

		run.setCurrentSessionId(sessionId);
		run.setInitAttemptCount(1);
		run.setInitTriedHostIds(List.of(hostId.toString()));
		run.setInitAttemptUpdatedAt(Instant.now());
		harnessRunRepository.save(run);

		afterCommit(() -> hostControlWebSocketHandler.getObject()
				.sendSessionOffer(sessionId, run.getServiceType(), runId));

		log.info("Started harness run {} — offered session {} on host {} (resumeOf {})",
				runId, sessionId, hostId, previousSessionId);
	}

	/**
	 * Migrate the resumable turn state from a closed previous session to a
	 * freshly-offered one, then null it on the source. This is the explicit
	 * create/start hand-off: the previous session was closed (idle / host
	 * lost / …) WITHOUT clearing its pending pair; the new session adopts it
	 * so the pending approval/ask can still be resumed across the replace.
	 *
	 * <ul>
	 *   <li>{@code resumeOf} — stamped on the new session only when the previous
	 *       actually reached ACTIVE (it carried a resumable checkpoint thread).</li>
	 *   <li>{@code pendingMessageId}/{@code pendingUserAction}/{@code lastTerminalTurn}
	 *       — copied verbatim (the message id is durable — it references the
	 *       conversation_messages row, whose marker holds the resume digest).</li>
	 * </ul>
	 */
	private void migrateSessionState(UUID previousSessionId, UUID newSessionId) {
		if (previousSessionId == null || previousSessionId.equals(newSessionId)) {
			return;
		}
		Session previous = sessionRepository.findById(previousSessionId).orElse(null);
		if (previous == null) {
			return;
		}
		Session fresh = sessionRepository.findById(newSessionId).orElse(null);
		if (fresh == null) {
			return;
		}
		boolean resumable = reachedActive(previousSessionId);
		if (resumable) {
			fresh.setResumeOf(previousSessionId);
		}
		if (previous.getPendingMessageId() != null) {
			fresh.setPendingMessageId(previous.getPendingMessageId());
			fresh.setPendingUserAction(previous.getPendingUserAction());
			fresh.setLastTerminalTurn(previous.getLastTerminalTurn());
			previous.setPendingMessageId(null);
			previous.setPendingUserAction(null);
			previous.setLastTerminalTurn(null);
			sessionRepository.save(previous);
			log.info("Migrated pending {} from session {} to {}",
					fresh.getPendingUserAction(), previousSessionId, newSessionId);
		}
		sessionRepository.save(fresh);
	}

	/**
	 * Whether the previous session actually reached ACTIVE — the only
	 * sessions that carry resumable agent state. The idle lease is armed
	 * exclusively in {@code confirmOpened} (INITIALIZING → ACTIVE), so a
	 * non-null lease is the durable "this session was a live occupancy"
	 * signal; a rejected or never-opened session never gets one.
	 */
	private boolean reachedActive(UUID sessionId) {
		if (sessionId == null) {
			return false;
		}
		Session previous = sessionRepository.findById(sessionId).orElse(null);
		return previous != null
				&& SessionAllocator.ALLOC_STATE_CLOSED.equals(previous.getAllocationState())
				&& previous.getIdleLeaseExpiresAt() != null;
	}

	/**
	 * Handle a host's {@code session.accept} for a run's offered session
	 * 
	 * @param sessionId
	 * @param instanceId
	 * @param payload
	 * @return the complete {@link SessionOpenPayload} which will be sent back to
	 *         the host in {@code session.open}
	 * @throws ProtocolException
	 */
	@Transactional
	public SessionOpenPayload onSessionAccept(UUID sessionId, UUID instanceId, SessionAcceptPayload payload)
			throws ProtocolException {
		boolean ok = sessionAllocator.accept(sessionId);
		if (!ok) {
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.accept for a session not in OFFERED", false, "SESSION", null, null));
		}
		log.info("Session {} accepted by instance {}", sessionId, instanceId);

		Session session = sessionRepository.findById(sessionId).orElse(null);
		if (session == null) {
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.accept for a session not found", false, "SESSION", null, null));
		}
		AgentHostInstance instance = agentHostInstanceRepository.findById(instanceId).orElse(null);
		if (instance == null) {
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.accept for host instance not found", false, "SESSION", null, null));
		}
		// read partial session from run
		UUID runId = session.getRefId();
		SessionOpenPayload snapshot = completePayload(runId, instance);

		log.info("Continued staged conversation turn for session {} (conv {}) — session.open sent", sessionId,
				session.getRefId());

		return snapshot;
	}
	@Transactional
	public void onSessionOpened(UUID sessionId, SessionOpenedPayload payload, UUID instanceId)
			throws ProtocolException {
		boolean ok = sessionAllocator.confirmOpened(sessionId, payload.channelMode());
		if (!ok) {
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.opened for a session not in INITIALIZING", false, "SESSION", null, null));
		}
		log.info("Session {} opened on instance {}", sessionId, instanceId);

		Session session = sessionRepository.findById(sessionId).orElse(null);
		if (session == null) {
			log.warn("Staged dispatch for session {} has no session row", sessionId);
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.opened for a session not found", false, "SESSION", null, null));
		}

	}
	@Transactional
	public void onSessionRejected(UUID sessionId, SessionRejectPayload payload, UUID instanceId) {
		sessionAllocator.reject(sessionId, payload.reasonCode(), payload.message(), payload.retryable());
		// A rejected session can never bind — drop any queued start so it
		// does not leak in the bind-flush map.
		executionCommandSender.discardPendingStart(sessionId);

		log.info("Session {} rejected by instance {}", sessionId, instanceId);
	}

	/**
	 * A host accepted a session but its Agent.init failed. Treat this as a
	 * host-local failure: close only the failed allocation, then re-offer on
	 * an untried host up to the 3-attempt cap. Terminal session.failed is
	 * emitted only when the cap is reached or no untried host exists.
	 */
	@Transactional
	public void onSessionInitFailed(UUID sessionId, SessionInitFailedPayload payload, UUID instanceId) {
		Session failedSession = sessionRepository.findById(sessionId).orElse(null);
		if (failedSession == null || !SessionAllocator.ALLOC_STATE_INITIALIZING
				.equals(failedSession.getAllocationState())) {
			log.info("Ignoring stale session.init.failed for session {}", sessionId);
			return;
		}
		UUID runId = failedSession.getRefId();
		HarnessRun run = harnessRunRepository.findWithLockById(runId).orElse(null);
		if (run == null || !sessionId.equals(run.getCurrentSessionId())) {
			log.info("Ignoring session.init.failed for non-current session {}", sessionId);
			return;
		}

		sessionAllocator.close(sessionId, SessionCloseReason.INITIALIZATION_FAILED);
		executionCommandSender.discardPendingStart(sessionId);

		List<String> triedHostIds = new ArrayList<>(
				run.getInitTriedHostIds() == null ? List.of() : run.getInitTriedHostIds());
		String failedHostId = resolveHostId(instanceId, failedSession.getHostInstanceId());
		if (failedHostId != null && !triedHostIds.contains(failedHostId)) {
			triedHostIds.add(failedHostId);
		}
		run.setInitTriedHostIds(List.copyOf(triedHostIds));
		run.setInitAttemptUpdatedAt(Instant.now());
		harnessRunRepository.save(run);

		AgentHost nextHost = hostSelectionService.selectCandidatesForTeam(run.getTeamId()).stream()
				.filter(host -> host.getId() != null && !triedHostIds.contains(host.getId().toString()))
				.findFirst()
				.orElse(null);
		boolean exhausted = run.getInitAttemptCount() >= SessionInitFailurePolicy.MAX_INIT_ATTEMPTS
				|| nextHost == null;
		if (exhausted) {
			run.setCurrentSessionId(null);
			harnessRunRepository.save(run);
			afterCommit(() -> publishSessionFailed(run, sessionId, payload.message()));
			log.warn("Session {} failed after {} host init attempts", sessionId, run.getInitAttemptCount());
			return;
		}

		UUID newSessionId = sessionAllocator
				.offer(run.getServiceType(), runId, run.getServiceType(), run.getTeamId(), nextHost.getId())
				.orElse(null);
		if (newSessionId == null) {
			run.setCurrentSessionId(null);
			harnessRunRepository.save(run);
			afterCommit(() -> publishSessionFailed(run, sessionId, payload.message()));
			log.warn("No allocation capacity while retrying session {} on host {}", sessionId, nextHost.getId());
			return;
		}
		migrateSessionState(sessionId, newSessionId);

		int attempts = run.getInitAttemptCount() + 1;
		if (!triedHostIds.contains(nextHost.getId().toString())) {
			triedHostIds.add(nextHost.getId().toString());
		}
		run.setCurrentSessionId(newSessionId);
		run.setInitAttemptCount(attempts);
		run.setInitTriedHostIds(List.copyOf(triedHostIds));
		run.setInitAttemptUpdatedAt(Instant.now());
		harnessRunRepository.save(run);
		afterCommit(() -> hostControlWebSocketHandler.getObject()
				.sendSessionOffer(newSessionId, run.getServiceType(), runId));
		log.info("Re-offered session {} as {} on host {} after init failure (attempt {})",
				sessionId, newSessionId, nextHost.getId(), attempts);
	}

	private void afterCommit(Runnable action) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			action.run();
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				action.run();
			}
		});
	}

	private String resolveHostId(UUID instanceId, UUID fallbackInstanceId) {
		UUID lookup = instanceId != null ? instanceId : fallbackInstanceId;
		if (lookup == null) {
			return null;
		}
		AgentHostInstance instance = agentHostInstanceRepository.findById(lookup).orElse(null);
		return instance == null ? null : instance.getAgentHostId().toString();
	}

	private void publishSessionFailed(HarnessRun run, UUID sessionId, String cause) {
		if (!Constants.SERVICE_TYPE_CONVERSATION.equals(run.getServiceType())) {
			return;
		}
		try {
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("conversationId", run.getId().toString());
			payload.put("sessionId", sessionId.toString());
			payload.put("reason", SessionInitFailurePolicy.terminalReason(cause));
			payload.put("at", Instant.now().toString());
			String jsonFrame = objectMapper.writeValueAsString(
					WebSocketMessage.of(MessageType.SESSION_FAILED, payload));
			transport.sendToUser(UserFrame.raw(run.getId(), jsonFrame));
		} catch (Exception e) {
			log.warn("session.failed broadcast for session {} failed: {}", sessionId, e.getMessage());
		}
	}

	/**
	 * Drop a parked dispatch whose session can never resume (reject / close).
	 * The session can never bind again, so any queued execution.start is
	 * dead weight in the bind-flush map — discard it.
	 */
	@Transactional
	public void onSessionEnded(UUID sessionId) {
		executionCommandSender.discardPendingStart(sessionId);
	}
	@Transactional
	public void onSessionClosed(UUID sessionId, SessionClosedPayload payload, UUID instanceId) {
		sessionAllocator.close(sessionId, payload.reasonCode());
		onSessionEnded(sessionId);
	}

	/**
	 * Build the host-independent {@link SessionOpenPayload} snapshot from a
	 * harness's frozen agent bindings. Delegates to the assembler — the single
	 * source of truth for the multi-agent ensemble (PRIMARY + SUB_AGENT),
	 * workspace, and service-type-aware policy. The per-instance pieces — the
	 * channel offer and sealed credentials — are left null/empty and attached
	 * later by {@link #completePayload(UUID, AgentHostInstance)}.
	 *
	 * @param harnessId   the published harness whose bindings drive the ensemble
	 * @param teamId      the team the run serves
	 * @param serviceType "CONVERSATION" or "WORKFLOW"
	 * @param ref         conversation id / workflow request id (nullable)
	 * @param task        workflow task block, or null for CONVERSATION
	 */
	@Transactional(readOnly = true)
	public SessionOpenPayload buildInitialPayload(UUID harnessId, UUID teamId, String serviceType, String ref,
			SessionOpenPayload.Task task) {
		return sessionContextAssembler.buildInitialPayload(harnessId, teamId, serviceType, ref, task);
	}

	// ------------------------------------------------------------------
	// Stage 2: host-instance-bound completion on session.accept
	// ------------------------------------------------------------------

	/**
	 * Return the complete {@link SessionOpenPayload} for a harness run and the host
	 * instance that accepted its session. Deserializes the stored snapshot and
	 * delegates the host-instance-bound completion to the assembler: the
	 * GATEWAY-mode gate, the context pins persisted onto the session row, the
	 * dedicated-channel offer, and the sealed credentials.
	 *
	 * @param harnessRunId the run whose snapshot was stored at creation
	 * @param hostInstance the instance that committed a slot for the session
	 */
	@Transactional
	public SessionOpenPayload completePayload(UUID harnessRunId, AgentHostInstance hostInstance) {
		HarnessRun run = harnessRunRepository.findById(harnessRunId)
				.orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", harnessRunId));
		if (run.getInitialPayloadJson() == null) {
			log.error("Harness run {} has no initial payload snapshot", harnessRunId);
			throw new BadRequestException("Harness run " + harnessRunId + " has no initial payload snapshot");
		}
		UUID sessionId = run.getCurrentSessionId();
		if (sessionId == null) {
			log.error("Harness run {} has no active session", harnessRunId);
			throw new BadRequestException("Harness run " + harnessRunId + " has no active session");
		}
		SessionOpenPayload snapshot = readJson(run.getInitialPayloadJson());
		return sessionContextAssembler.completePayload(sessionId, hostInstance, snapshot);
	}

	// ------------------------------------------------------------------
	// Snapshot storage (the run's concern)
	// ------------------------------------------------------------------

	/**
	 * The run's stored host-independent snapshot (the one built at
	 * run-creation time and re-stamped with {@code resumeOf} on session
	 * re-offer). Read-only seam for dispatch-time consumers — the
	 * attachment delivery split reads the primary model's parameters
	 * (vision) from here.
	 *
	 * @param harnessRunId the run whose snapshot to read
	 * @throws BadRequestException when the run has no stored snapshot
	 */
	@Transactional(readOnly = true)
	public SessionOpenPayload readSnapshot(UUID harnessRunId) {
		HarnessRun run = harnessRunRepository.findById(harnessRunId)
				.orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", harnessRunId));
		if (run.getInitialPayloadJson() == null) {
			log.error("Harness run {} has no initial payload snapshot", harnessRunId);
			throw new BadRequestException("Harness run " + harnessRunId + " has no initial payload snapshot");
		}
		return readJson(run.getInitialPayloadJson());
	}

	private String writeJson(SessionOpenPayload payload) {
		try {
			return objectMapper.writeValueAsString(payload);
		} catch (Exception e) {
			throw new BadRequestException("Failed to serialize initial payload: " + e.getMessage());
		}
	}

	private SessionOpenPayload readJson(String json) {
		try {
			return objectMapper.readValue(json, SessionOpenPayload.class);
		} catch (Exception e) {
			throw new BadRequestException("Failed to deserialize initial payload: " + e.getMessage());
		}
	}

	/**
	 * §8.7 approval decision seam. Answers an
	 * {@code execution.approval.requested} frame that the Agent SDK sent with
	 * {@code expectedReply == REPLY} (auto-approve grant path).
	 *
	 * <p>
	 * The returned value is carried back to the host in the {@code protocol.ack}
	 * reply field. A {@code null} return reproduces the current behaviour
	 * exactly — a bare {@code protocol.ack} with no {@code reply} key, which the
	 * SDK treats as "not auto-approved" and falls through to
	 * {@code execution.paused}.
	 * </p>
	 *
	 * @param sessionId the execution's serving session
	 * @param agentId   the serving host's agent id
	 * @param payload   the inbound {@code execution.approval.requested} payload
	 * @return the decision-to-reply value ({@code Map.of("kind", "APPROVED")}
	 *         once the auto-approve grant matcher is in place), or {@code null}
	 *         to ack without a decision
	 */
	public Object onExecutionApprovalRequest(UUID sessionId, UUID agentId,
			ExecutionApprovalRequestedPayload payload) {
		// TODO: resolve the conversation's active auto-approve grant and match it
		// against the requested action; when matched return Map.of("kind", "APPROVED")
		// so the SDK resumes inline without pausing.
		return null;
	}

}