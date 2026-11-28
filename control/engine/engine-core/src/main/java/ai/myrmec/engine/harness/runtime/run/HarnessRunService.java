package ai.myrmec.engine.harness.runtime.run;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.SessionCredential;
import ai.myrmec.engine._protocol.payload.ExecutionApprovalRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;
import ai.myrmec.engine._protocol.payload.SessionAcceptPayload;
import ai.myrmec.engine._protocol.payload.SessionClosedPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenedPayload;
import ai.myrmec.engine._protocol.payload.SessionRejectPayload;
import ai.myrmec.engine._system.common.Constants;
import ai.myrmec.engine._system.common.DomainConstants;
import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.exception.CapacityException;
import ai.myrmec.engine._system.exception.ProtocolException;
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.agent.AgentHost;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.AgentProfile;
import ai.myrmec.engine.agent.AgentProfileRepository;
import ai.myrmec.engine.agent.AgentProfileVersion;
import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.agent.AgentProfileVersionService;
import ai.myrmec.engine.agent.HostSelectionService;
import ai.myrmec.engine.assistant.AssistantRepository;
import ai.myrmec.engine.assistant.AssistantVersionRepository;
import ai.myrmec.engine.audit.AuditEventService;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.conversation.ConversationParticipantRepository;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.harness.AgentRoleType;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessAgentBinding;
import ai.myrmec.engine.harness.HarnessAgentBindingRepository;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.harness.runtime.execution.ExecutionRegistry;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.harness.runtime.inference.InferenceMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessageRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.inference.security.CredentialEnvelopeService;
import ai.myrmec.engine.knowledge.KnowledgeSource;
import ai.myrmec.engine.knowledge.KnowledgeSourceRepository;
import ai.myrmec.engine.model.Model;
import ai.myrmec.engine.model.ModelService;
import ai.myrmec.engine.node.NodeRegistryService;
import ai.myrmec.engine.secret.SecretPayload;
import ai.myrmec.engine.secret.SecretResolverService;
import ai.myrmec.engine.team.Team;
import ai.myrmec.engine.team.TeamRepository;
import ai.myrmec.engine.team.TeamService;
import ai.myrmec.engine.tool.RiskClass;
import ai.myrmec.engine.tool.Tool;
import ai.myrmec.engine.tool.ToolStatus;
import ai.myrmec.engine.websocket.ChannelTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Orchestrates the runtime behavior of a harness: resolves the initial
 * {@link SessionOpenPayload} snapshot from a harness's agent bindings, then on
 * session accept completes the payload with a channel offer and sealed
 * credentials.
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
 * is called by the controller to create a new harness run, and
 * {@link #storeInitialPayload(UUID, String, SessionOpenPayload.Task)}} persists
 * the resolved snapshot on the run.
 * </p>
 * </li>
 * <li>
 * <p>
 * Host-specific completion: once a host accepts a session, the snapshot is
 * deserialized and enriched with a channel offer and credentials for that
 * specific host.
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
	private final HarnessAgentBindingRepository harnessAgentBindingRepository;
	private final AgentProfileVersionRepository agentProfileVersionRepository;
	private final ai.myrmec.engine.harness.runtime.session.SessionContextAssembler sessionContextAssembler;
	private final ai.myrmec.engine.governance.GovernancePolicyResolver governancePolicyResolver;
	private final ai.myrmec.engine.harness.runtime.context.InstructionAssetVersionResolver instructionAssetVersionResolver;
	private final HostSelectionService hostSelectionService;
	private final TeamService teamService;
	private final TeamRepository teamRepository;
	private final SessionAllocator sessionAllocator;
	private final ai.myrmec.engine.harness.runtime.session.SessionRepository sessionRepository;
	private final ModelService modelService;
	private final HarnessRunRepository harnessRunRepository;
	private final HarnessRepository harnessRepository;
	private final AgentProfileRepository agentProfileRepository;
	private final AgentProfileVersionService agentProfileVersionService;
	private final KnowledgeSourceRepository knowledgeSourceRepository;
	private final SecretResolverService secretResolverService;
	private final CredentialEnvelopeService credentialEnvelopeService;
	private final ChannelTokenService channelTokenService;
	private final NodeRegistryService nodeRegistryService;
	private final AgentHostInstanceRepository agentHostInstanceRepository;
	private final ObjectMapper objectMapper;
	private final ExecutionRegistry executionRegistry;
	/**
	 * Lazy provider: HostControlWebSocketHandler injects ConversationService, so a
	 * direct field would cycle. Resolved only at the offer call site.
	 */
	private final org.springframework.beans.factory.ObjectProvider<ai.myrmec.engine._controllers.websocket.HostChannelWebSocketHandler> hostControlWebSocketHandler;
	/**
	 * 2026-09-21 close/archive design 5.2: host session.close pushes ride the event
	 * listener (injecting HostControlWebSocketHandler here would cycle with
	 * ConversationService).
	 */
	private final ApplicationEventPublisher eventPublisher;

	@Value("${myrmec.channel.endpoint:}")
	private String channelEndpoint;
	@Value("${myrmec.channel.scheme:ws}")
	private String channelScheme;
	@Value("${myrmec.host.execution-start-timeout-seconds:300}")
	private int executionStartTimeoutSeconds;

	// credentialRef constants (mirrors SessionContextAssembler).
	private static final String MODEL_CREDENTIAL_REF = "model-provider-token";
	private static final String WORKSPACE_CREDENTIAL_REF = "repo-token";
	private static final String PURPOSE_MODEL = "MODEL_PROVIDER";
	private static final String PURPOSE_WORKSPACE = "WORKSPACE_TOKEN";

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

	@Transactional
	public HarnessRun start(UUID runId) {
		HarnessRun run = harnessRunRepository.findById(runId)
				.orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", runId));
		// Resume: an existing session is attached and still open.
		if (run.getCurrentSessionId() != null && isOpenSession(run.getCurrentSessionId())) {
			log.info("Resuming conversation {} with existing session {}", runId.toString(), run.getCurrentSessionId());
			return run;
		}

		startNewSession(run);
		return run;
	}

	/** Whether a session id points at a still-open (not CLOSED) session. */
	private boolean isOpenSession(UUID sessionId) {
		return sessionRepository.findById(sessionId)
				.map(s -> !ai.myrmec.engine.harness.runtime.session.SessionAllocator.ALLOC_STATE_CLOSED
						.equals(s.getAllocationState()))
				.orElse(false);
	}

	/**
	 * Allocate + offer a fresh session for the conversation. The V2
	 * {@code session.open} is assembled later (on the host's
	 * {@code session.accept}) from the conversation's frozen
	 * {@code assistant_version_id} bindings — no profile resolution happens here.
	 */
	private void startNewSession(HarnessRun run) {
		UUID runId = run.getId();

		AgentHost host = hostSelectionService.selectForTeam(run.getTeamId())
				.orElseThrow(() -> new CapacityException("No host with live capacity serves the team"));
		UUID hostId = host.getId();

		UUID sessionId = sessionAllocator
				.offer(run.getServiceType(), runId, run.getServiceType(), run.getTeamId(), hostId).orElseThrow(
						() -> new CapacityException("No allocation capacity on host " + hostId + " for conv " + runId));

		run.setCurrentSessionId(sessionId);
		harnessRunRepository.save(run);

		hostControlWebSocketHandler.getObject().sendSessionOffer(sessionId, run.getServiceType(), runId);

		log.info("Started harness run {} — offered session {} on host {}", runId, sessionId, hostId);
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

	public void onSessionRejected(UUID sessionId, SessionRejectPayload payload, UUID instanceId) {
		sessionAllocator.reject(sessionId, payload.reasonCode(), payload.message(), payload.retryable());

		log.info("Session {} rejected by instance {}", sessionId, instanceId);
	}

	/** Drop a parked dispatch whose session can never resume (reject / close). */
	public void onSessionEnded(UUID sessionId) {
		// TODO: Remove from pending dispatched. Need a pending queue in DB.
		// pendingTaskDispatches.discard(sessionId);
	}

	public void onSessionClosed(UUID sessionId, SessionClosedPayload payload, UUID instanceId) {
		sessionAllocator.close(sessionId, payload.reasonCode());
		onSessionEnded(sessionId);
	}

	public ExecutionStartPayload onChannelOpen(UUID sessionId, String homeNodeId) throws ProtocolException{
		Session session = sessionRepository.findById(sessionId).orElse(null);
		if (session == null) {
			log.warn("Staged dispatch for session {} has no session row", sessionId);
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.opened for a session not found", false, "SESSION", null, null));
		}
		// save home node id for the session, so that we can route messages to the right
		// node
		// session must exist and be open
		boolean ok = sessionAllocator.confirmActiveAndBindHomeNode(sessionId, homeNodeId);
		if (!ok) {
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"session.channel.open for a session not in ACTIVE", false, "SESSION", null, null));
		}
		HarnessRun run = harnessRunRepository.findById(session.getRefId())
				.orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", session.getRefId()));

		Instant deadline = Instant.now().plusSeconds(executionStartTimeoutSeconds);
		Map<String, Object> input = Map.of();

		SessionExecution execution = executionRegistry
				.start(sessionId, run.getId().toString(), run.getId(), deadline, input).orElse(null);
		if (execution == null) {
			log.warn("execution.start refused for staged workflow session {} (task {})", sessionId, run.getId());
			throw new ProtocolException(new ProtocolErrorPayload(HostProtocol.INVALID_STATE,
					"execution.start refused for the serving session", false, "SESSION", null, null));
		}
		Map<String, Object> executionInput = execution.getInputPayload() == null ? Map.of()
				: execution.getInputPayload();

		@SuppressWarnings("unchecked")
		List<InferenceMessage> messages = executionInput.get("messages") instanceof List<?> list
				? list.stream().filter(InferenceMessage.class::isInstance).map(InferenceMessage.class::cast).toList()
				: List.of();

		return new ExecutionStartPayload(new ExecutionStartPayload.Input(messages, null), deadline, null);
	}

	/**
	 * Build the host-independent {@link SessionOpenPayload} snapshot from a
	 * harness's frozen agent bindings. Resolves the full multi-agent ensemble
	 * (PRIMARY + SUB_AGENT), workspace, and policy. The per-instance pieces —
	 * {@code sessionId}, {@code channel}, and {@code credentials} — are left
	 * null/empty and attached later by
	 * {@link #completePayload(UUID, AgentHostInstance)}.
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
		List<HarnessAgentBinding> bindings = harnessAgentBindingRepository.findByHarnessIdOrderByRoleTypeAsc(harnessId);
		if (bindings.isEmpty()) {
			throw new BadRequestException("Harness " + harnessId + " has no agent bindings");
		}
  /*      Map<String, SessionOpenPayload.Policy.CommandTemplate> commandTemplates =
                resolveCommandTemplates(primaryVersion, referencedTemplates);
    */    
		SessionOpenPayload.AgentProfile profileBlock = buildProfile(bindings, teamId);
		SessionOpenPayload.Policy policy = buildPolicy(serviceType);
		SessionOpenPayload.Workspace workspace = resolveWorkspace(teamId);

		return new SessionOpenPayload(
				serviceType, teamId, ref, null, // labels
				null, // resumeOf
				profileBlock, workspace, policy, task, null, // channel — filled on accept
				List.of()); // credentials — filled on accept
	}

	/**
	 * Resolve the fully composed initial payload and store it on the run so it can
	 * be completed later without re-resolving the harness.
	 */
	@Transactional
	private HarnessRun storeInitialPayload(UUID harnessRunId, String ref, SessionOpenPayload.Task task) {
		HarnessRun run = harnessRunRepository.findById(harnessRunId)
				.orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", harnessRunId));
		SessionOpenPayload snapshot = buildInitialPayload(run.getHarnessId(), run.getTeamId(), run.getServiceType(),
				ref, task);
		run.setInitialPayloadJson(writeJson(snapshot));
		return harnessRunRepository.save(run);
	}

	// ------------------------------------------------------------------
	// Stage 2: host-instance-bound completion on session.accept
	// ------------------------------------------------------------------

	/**
	 * Return the complete {@link SessionOpenPayload} for a harness run and the host
	 * instance that accepted its session. Deserializes the stored snapshot and
	 * attaches the per-instance pieces: {@code sessionId}, the dedicated channel
	 * offer (minted token), and the sealed credentials.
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

		SessionOpenPayload.ChannelOffer channel = channelOffer(sessionId, hostInstance.getId());
		List<SessionCredential> credentials = sealCredentials(sessionId, hostInstance, snapshot);

		return new SessionOpenPayload(snapshot.kind(), snapshot.teamId(), snapshot.ref(), snapshot.labels(),
				snapshot.resumeOf(), snapshot.profile(), snapshot.workspace(), snapshot.policy(), snapshot.task(),
				channel, credentials);
	}

	// ------------------------------------------------------------------
	// Ensemble building (host-independent)
	// ------------------------------------------------------------------

	private SessionOpenPayload.AgentProfile buildProfile(List<HarnessAgentBinding> bindings, UUID teamId) {
		HarnessAgentBinding primary = bindings.stream().filter(b -> b.getRoleType() == AgentRoleType.PRIMARY)
				.findFirst().orElseThrow(() -> new BadRequestException("Harness has no PRIMARY agent binding"));

		AgentProfileVersion primaryVersion = resolvePinnedVersion(primary);
		AgentProfile profileRow = agentProfileRepository.findById(primary.getAgentProfileId()).orElse(null);
		String primaryModelCode = primaryVersion.getDefaultModel();

		Map<String, SessionOpenPayload.ModelSpec> models = new LinkedHashMap<>();
		Map<String, String> modelApiKeys = new LinkedHashMap<>();
		addModel(models, modelApiKeys, primaryModelCode);

		List<SessionOpenPayload.ToolGrant> primaryTools = resolveToolGrants(primaryVersion, teamId);
		List<SessionOpenPayload.SubagentSpec> subagents = new ArrayList<>();

		for (HarnessAgentBinding sub : bindings) {
			if (sub.getRoleType() != AgentRoleType.SUB_AGENT) {
				continue;
			}
			AgentProfileVersion subVersion = resolvePinnedVersion(sub);
			String subModelCode = subVersion.getDefaultModel();
			addModel(models, modelApiKeys, subModelCode);
			subagents.add(new SessionOpenPayload.SubagentSpec(sub.getAgentAlias(), sub.getAgentAlias(),
					subVersion.getSystemPrompt(), subModelCode, resolveToolGrants(subVersion, teamId), null));
		}

		String systemPrompt = composeSystemPrompt(primaryVersion.getSystemPrompt(), primary.getPromptAddendum());

		List<SessionOpenPayload.KnowledgeSourceHandle> kbHandles = resolveActiveKnowledgeSources(teamId).stream()
				.map(s -> new SessionOpenPayload.KnowledgeSourceHandle(s.getId(), s.getName(), s.getDescription()))
				.toList();

		return new SessionOpenPayload.AgentProfile(primaryVersion.getId(),
				profileRow != null ? profileRow.getName() : null, systemPrompt, primaryModelCode, models, primaryTools,
				subagents, List.of(), kbHandles, null);
	}

	private void addModel(Map<String, SessionOpenPayload.ModelSpec> models, Map<String, String> apiKeys,
			String modelCode) {
		if (models.containsKey(modelCode)) {
			return;
		}
		Model model = modelService.findByCode(modelCode);
		if (model == null) {
			throw new BadRequestException("Model '" + modelCode + "' not found");
		}
		String endpoint = model.getApiEndpoint();
		if (endpoint == null && model.getProviderConfig() != null) {
			endpoint = model.getProviderConfig().getBaseUrl();
		}
		String apiKey = modelService.getApiKey(modelCode);
		String credentialRef = apiKey == null ? null : "model:" + modelCode;
		models.put(modelCode,
				new SessionOpenPayload.ModelSpec(
						model.getProviderConfig() != null ? model.getProviderConfig().getCode() : "unknown",
						model.getModelId(), model.getName(), endpoint, credentialRef,
						model.getDefaultParams() != null ? model.getDefaultParams() : Map.of()));
		if (apiKey != null) {
			apiKeys.put(modelCode, apiKey);
		}
	}

	private AgentProfileVersion resolvePinnedVersion(HarnessAgentBinding binding) {
		if (binding.getAgentProfileVersionId() == null) {
			return agentProfileVersionService.requirePublished(binding.getAgentProfileId());
		}
		return agentProfileVersionRepository.findByIdWithTools(binding.getAgentProfileVersionId()).orElseThrow(
				() -> new ResourceNotFoundException("AgentProfileVersion", binding.getAgentProfileVersionId()));
	}

	private String composeSystemPrompt(String basePrompt, String addendum) {
		if (addendum == null || addendum.isBlank()) {
			return basePrompt;
		}
		if (basePrompt == null || basePrompt.isBlank()) {
			return addendum;
		}
		return basePrompt + "\n\n" + addendum;
	}

    private List<SessionOpenPayload.ToolGrant> resolveToolGrants(
            AgentProfileVersion version, UUID teamId) {
        var profileTools = version.getTools();
        boolean autoHitl = teamRepository.findById(teamId)
                .map(Team::isAutoHitlOnDestructive)
                .orElse(false);

        if (profileTools == null || profileTools.isEmpty()) {
            return List.of();
        }
        return profileTools.stream()
                .filter(t -> t.getStatus() == ai.myrmec.engine.tool.ToolStatus.ACTIVE)
                .map(t -> {
                    String approval = resolveApproval(t, autoHitl);
                    List<String> allowedCommands = List.of();
                    if (t.getCode().equals("execute_command")) {
                        // SDK requires execute_command to carry at least one
                        // allowedCommands template; skip the grant entirely
                        // when the profile defines none.
                        allowedCommands = resolveAllowedCommands(version, t);
                        if (allowedCommands.isEmpty()) {
                            return null;
                        }
                    }
                    return new SessionOpenPayload.ToolGrant(
                            t.getCode(), approval, allowedCommands);
                })
                .filter(java.util.Objects::nonNull)
                .toList();
    }
    private List<String> resolveAllowedCommands(AgentProfileVersion version, Tool tool) {
        // The profile's command_templates define the allowed set; expose all
        // template names (the referenced-subset refinement happens on the
        // orchestration path via OrchestrationAssignmentAssembler).
        Map<String, Object> templates = parseJsonMap(version.getCommandTemplates());
        return new ArrayList<>(templates.keySet());
    }
    /**
     * Parse the version's {@code command_templates} JSON into the V2
     * {@code CommandTemplate} records, optionally restricted to the
     * {@code referencedNames} subset (empty set = all).
     */
    private Map<String, SessionOpenPayload.Policy.CommandTemplate> resolveCommandTemplates(
            AgentProfileVersion version, Set<String> referencedNames) {
        Map<String, Object> all = parseJsonMap(version.getCommandTemplates());
        Map<String, SessionOpenPayload.Policy.CommandTemplate> out = new TreeMap<>();
        for (Map.Entry<String, Object> e : all.entrySet()) {
            if (!referencedNames.isEmpty() && !referencedNames.contains(e.getKey())) {
                continue;
            }
            out.put(e.getKey(), toCommandTemplate(e.getValue()));
        }
        return out;
    }
    private SessionOpenPayload.Policy.CommandTemplate toCommandTemplate(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) {
            return null;
        }
        String executable = str(m.get("executable"));
        List<Object> args = m.get("args") instanceof List<?> l
                ? List.copyOf(l) : List.of();
        Map<String, SessionOpenPayload.Policy.CommandTemplate.Parameter> parameters =
                parseParameters(m.get("parameters"));
        String cwdPattern = str(m.get("cwdPattern"), "^\\\\.$");
        List<String> env = m.get("environmentAllowlist") instanceof List<?> el
                ? el.stream().map(String::valueOf).toList() : List.of("PATH", "CI");
        Integer timeout = m.get("timeoutSeconds") instanceof Number n ? n.intValue() : 180;
        Integer maxOutput = m.get("maxOutputBytes") instanceof Number n ? n.intValue() : 262144;
        String network = "ALLOW".equalsIgnoreCase(str(m.get("network"))) ? "ALLOW" : "DENY";
        Integer maxCpu = m.get("maxCpuSeconds") instanceof Number n ? n.intValue() : null;
        Integer maxMem = m.get("maxMemoryBytes") instanceof Number n ? n.intValue() : null;
        return new SessionOpenPayload.Policy.CommandTemplate(
                executable, args, parameters, cwdPattern, env, timeout, maxOutput,
                network, maxCpu, maxMem);
    }
    private Map<String, SessionOpenPayload.Policy.CommandTemplate.Parameter> parseParameters(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) {
            return Map.of();
        }
        Map<String, SessionOpenPayload.Policy.CommandTemplate.Parameter> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (!(e.getValue() instanceof Map<?, ?> pm)) {
                continue;
            }
            String type = str(pm.get("type"), "string");
            boolean required = !Boolean.FALSE.equals(pm.get("required"));
            String pattern = str(pm.get("pattern"));
            List<Object> allowed = pm.get("allowedValues") instanceof List<?> al
                    ? List.copyOf(al) : List.of();
            out.put(String.valueOf(e.getKey()),
                    new SessionOpenPayload.Policy.CommandTemplate.Parameter(
                            type, required, pattern, allowed));
        }
        return out;
    }
    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String str(Object o, String dflt) {
        return o == null ? dflt : String.valueOf(o);
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<>() {});
        } catch (Exception e) {
            log.warn("Failed to parse command_templates JSON: {}", e.getMessage());
            return Map.of();
        }
    }

	private String resolveApproval(Tool tool, boolean autoHitl) {
		if (!autoHitl) {
			return "NONE";
		}
		RiskClass rc = tool.getRiskClass();
		if (rc == RiskClass.DESTRUCTIVE || rc == RiskClass.IRREVERSIBLE) {
			return "REQUIRED";
		}
		return "NONE";
	}

	private List<KnowledgeSource> resolveActiveKnowledgeSources(UUID teamId) {
		List<KnowledgeSource> sources = new ArrayList<>();
		sources.addAll(knowledgeSourceRepository.findByScopeAndTeamIdIsNull(DomainConstants.Scope.ORGANIZATION));
		sources.addAll(knowledgeSourceRepository.findByScopeAndTeamId(DomainConstants.Scope.TEAM, teamId));
		return sources.stream().filter(s -> DomainConstants.EntityStatus.ACTIVE.equals(s.getStatus())).toList();
	}

	private SessionOpenPayload.Workspace resolveWorkspace(UUID teamId) {
		Team team = teamRepository.findById(teamId).orElse(null);
		if (team == null || team.getWorkspaceRepoUrl() == null || team.getWorkspaceRepoUrl().isBlank()) {
			return new SessionOpenPayload.Workspace("none", null, null, null, null);
		}
		String branch = team.getWorkspaceRepoBranch() != null ? team.getWorkspaceRepoBranch() : "main";
		return new SessionOpenPayload.Workspace("git", new SessionOpenPayload.Workspace.GitSource(
				team.getWorkspaceRepoUrl(), branch, null, branch, WORKSPACE_CREDENTIAL_REF), null, null, null);
	}

	private SessionOpenPayload.Policy buildPolicy(String serviceType) {
		String isolation = "TRUSTED_PROCESS";
		SessionOpenPayload.Policy.Budget budget = new SessionOpenPayload.Policy.Budget(null, null, null, null, null,
				"FAIL");
		SessionOpenPayload.Policy.HoldPolicy hold = "WORKFLOW".equals(serviceType)
				? new SessionOpenPayload.Policy.HoldPolicy(true, 600, "RESUME")
				: null;
		return new SessionOpenPayload.Policy(budget, Map.of(), isolation,
				new SessionOpenPayload.Policy.CaptureSpec("METADATA", 262144), hold);
	}

	// ------------------------------------------------------------------
	// Stage 2 helpers (host-instance-bound)
	// ------------------------------------------------------------------

	private SessionOpenPayload.ChannelOffer channelOffer(UUID sessionId, UUID hostInstanceId) {
		String token = channelTokenService.mint(sessionId, hostInstanceId);
		String endpoint = (channelEndpoint != null && !channelEndpoint.isBlank()) ? channelEndpoint
				: nodeRegistryService.getSelfAddress();
		String scheme = "wss".equalsIgnoreCase(channelScheme) ? "wss" : "ws";
		return new SessionOpenPayload.ChannelOffer(scheme + "://" + endpoint + Constants.SESSION_CHANNEL_ENDPOINT, token);
	}

	private List<SessionCredential> sealCredentials(UUID sessionId, AgentHostInstance instance,
			SessionOpenPayload snapshot) {
		List<SessionCredential> credentials = new ArrayList<>();
		Map<String, String> apiKeys = collectModelApiKeys(snapshot.profile().models());
		for (Map.Entry<String, String> e : apiKeys.entrySet()) {
			credentials.add(
					new SessionCredential("model:" + e.getKey(), PURPOSE_MODEL, credentialEnvelopeService.buildEnvelope(
							instance.getId(), instance.getAgentHostId(), sessionId, PURPOSE_MODEL, e.getValue())));
		}
		String repoToken = resolveWorkspaceToken(snapshot.teamId());
		if (repoToken != null) {
			credentials.add(new SessionCredential(WORKSPACE_CREDENTIAL_REF, PURPOSE_WORKSPACE,
					credentialEnvelopeService.buildEnvelope(instance.getId(), instance.getAgentHostId(), sessionId,
							PURPOSE_WORKSPACE, repoToken)));
		}
		return credentials;
	}

	private Map<String, String> collectModelApiKeys(Map<String, SessionOpenPayload.ModelSpec> models) {
		Map<String, String> out = new LinkedHashMap<>();
		for (Map.Entry<String, SessionOpenPayload.ModelSpec> e : models.entrySet()) {
			String apiKey = modelService.getApiKey(e.getKey());
			if (apiKey != null) {
				out.put(e.getKey(), apiKey);
			}
		}
		return out;
	}

	private String resolveWorkspaceToken(UUID teamId) {
		Team team = teamRepository.findById(teamId).orElse(null);
		if (team == null || team.getWorkspaceCredentialSecretId() == null) {
			return null;
		}
		try {
			SecretPayload payload = secretResolverService.resolve(team.getWorkspaceCredentialSecretId(), teamId);
			return extractToken(payload);
		} catch (Exception e) {
			log.warn("Failed to resolve workspace credential for team {}: {}", teamId, e.getMessage());
			return null;
		}
	}

	private String extractToken(SecretPayload payload) {
		if (payload instanceof SecretPayload.BearerToken bt)
			return bt.token();
		if (payload instanceof SecretPayload.ApiKey ak)
			return ak.key();
		if (payload instanceof SecretPayload.SecretKey sk)
			return sk.secret();
		if (payload instanceof SecretPayload.UsernamePassword up)
			return up.password();
		return null;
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