// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.SessionCredential;
import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine._system.common.Constants;
import ai.myrmec.engine._system.common.DomainConstants.EntityStatus;
import ai.myrmec.engine._system.common.DomainConstants.Scope;
import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.AgentProfile;
import ai.myrmec.engine.agent.AgentProfileRepository;
import ai.myrmec.engine.agent.AgentProfileVersion;
import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.agent.AgentProfileVersionService;
import ai.myrmec.engine.harness.AgentRoleType;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessAgentBinding;
import ai.myrmec.engine.harness.HarnessAgentBindingRepository;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.harness.runtime.context.InstructionAssetVersionResolver;
import ai.myrmec.engine.inference.security.CredentialEnvelopeService;
import ai.myrmec.engine.knowledge.KnowledgeSource;
import ai.myrmec.engine.knowledge.KnowledgeSourceRepository;
import ai.myrmec.engine.model.Model;
import ai.myrmec.engine.model.ModelService;
import ai.myrmec.engine.secret.SecretPayload;
import ai.myrmec.engine.secret.SecretResolverService;
import ai.myrmec.engine.team.Team;
import ai.myrmec.engine.team.TeamRepository;
import ai.myrmec.engine.tool.Tool;
import ai.myrmec.engine.websocket.ChannelTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Session context assembler (§6.1) — the single source of truth for
 * {@link SessionOpenPayload} building, driven by
 * {@code HarnessRunService}.
 *
 * <p>Two stages:</p>
 * <ol>
 *   <li>{@link #buildInitialPayload(UUID, UUID, String, String, SessionOpenPayload.Task)}
 *       — the host-independent snapshot resolved from a harness's frozen
 *       agent bindings at run-creation time: the full multi-agent ensemble
 *       (PRIMARY + SUB_AGENT), workspace, and service-type-aware policy.
 *       The channel offer and credentials are left empty.</li>
 *   <li>{@link #completePayload(UUID, AgentHostInstance, SessionOpenPayload)}
 *       — the host-instance-bound completion on {@code session.accept}:
 *       the GATEWAY-mode gate (§13 item 3), the run's context pins
 *       persisted onto the session row, the dedicated-channel offer, and
 *       the sealed per-model + workspace credentials.</li>
 * </ol>
 *
 * <p>Also carries the session-utility surface (active knowledge-source
 * resolution, session lookup/close by ref, pin checks) used by the
 * conversation and retrieval services.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionContextAssembler {

    private final ModelService modelService;
    private final TeamRepository teamRepository;
    private final KnowledgeSourceRepository knowledgeSourceRepository;
    private final AgentProfileRepository agentProfileRepository;
    private final AgentProfileVersionService agentProfileVersionService;
    private final SecretResolverService secretResolverService;
    private final InstructionAssetVersionResolver instructionAssetVersionResolver;
    private final SessionRepository sessionRepository;
    private final AgentHostInstanceRepository agentHostInstanceRepository;
    private final ai.myrmec.engine.agent.AgentHostRepository agentHostRepository;
    private final CredentialEnvelopeService credentialEnvelopeService;
    private final ChannelTokenService channelTokenService;
    private final AgentProfileVersionRepository agentProfileVersionRepository;
    private final HarnessAgentBindingRepository harnessAgentBindingRepository;
    private final ai.myrmec.engine.harness.HarnessCommandPolicyService harnessCommandPolicyService;
    private final HarnessRepository harnessRepository;
    private final HarnessWorkspaceSpecResolver harnessWorkspaceSpecResolver;
    private final HarnessPolicySpecResolver harnessPolicySpecResolver;
    private final ObjectMapper objectMapper;
    private final ai.myrmec.engine.node.NodeRegistryService nodeRegistryService;

    /** credentialRef constants (design §9) — stable across both config blocks. */
    private static final String MODEL_CREDENTIAL_REF = "model-provider-token";
    private static final String WORKSPACE_CREDENTIAL_REF = "repo-token";
    private static final String PURPOSE_MODEL = "MODEL_PROVIDER";
    private static final String PURPOSE_WORKSPACE = "WORKSPACE_TOKEN";

    @Value("${myrmec.channel.endpoint:}")
    private String channelEndpoint;
    /**
     * Task 11 (§22.3/D7): the channel offer's URL scheme. The production
     * default is {@code ws} (plain WebSocket over the engine's HTTP port;
     * the Spring WebSocket endpoint at {@code /api/v1/agent/ws}
     * is not SSL-terminated). {@code wss} is the explicit opt-in for
     * deployments that terminate TLS in front of the engine.
     */
    @Value("${myrmec.channel.scheme:ws}")
    private String channelScheme;

    /**
     * §7.3 (Wave 6, A4): the host-enforced iteration ceiling shipped on
     * session.open. No workflow-layer carrier exists for orchestration
     * iteration limits today, so the platform default applies:
     * {@code myrmec.session.policy.max-iterations} (0 = unset → null on the
     * wire = no host-side limit).
     */
    @Value("${myrmec.session.policy.max-iterations:0}")
    private int policyMaxIterations;

    /**
     * §7.3 (Wave 6, A4): the host-enforced execution timeout shipped on
     * session.open. 0 = unset → null on the wire.
     */
    @Value("${myrmec.session.policy.execution-timeout-seconds:0}")
    private int policyExecutionTimeoutSeconds;

    /** §7.3 (Wave 6, A4): METADATA-only capture is the platform default. */
    @Value("${myrmec.session.capture.level:METADATA}")
    private String captureLevel;
    @Value("${myrmec.session.capture.max-bytes:262144}")
    private int captureMaxBytes;

    /**
     * section 22.2: the effective interaction policy for orchestration
     * (WORKFLOW) sessions. Task 1 ships the InteractionProperties defaults —
     * the Team-policy configuration source is wired in Task 2 with the
     * persistence; until then every orchestration session receives exactly
     * the section 22.2 default policy (validation lives in
     * InteractionProperties; the block is REQUIRED on the wire for WORKFLOW).
     */
    /**
     * §22.2 (option B): the engine-internal 10-field interaction policy for
     * orchestration sessions, consumed by {@code ExecutionRegistry} and
     * persisted onto the execution row. The V2 wire emits only the 3-field
     * {@link #holdPolicy(String)} — the two are deliberately decoupled.
     */
    public ai.myrmec.engine.inference.execution.interaction.InteractionProperties.Policy
            effectiveInteractionPolicy(String kind) {
        if (!"WORKFLOW".equals(kind)) {
            return null;
        }
        // Team-policy tightening (Task 2) not yet wired; ship the §22.2 defaults.
        return ai.myrmec.engine.inference.execution.interaction.InteractionProperties.defaults();
    }

    /**
     * V2 wire {@code policy.interaction} — the 3-field hold policy that
     * replaces the legacy 10-field wire block (§22.2: allowHold / maxHoldSeconds
     * / onHoldTimeout). Null for conversation sessions.
     */
    private SessionOpenPayload.Policy.HoldPolicy holdPolicy(String kind) {
        if (!"WORKFLOW".equals(kind)) {
            return null;
        }
        return new SessionOpenPayload.Policy.HoldPolicy(true, 600, "RESUME");
    }

    // ------------------------------------------------------------------
    // Stage 1: host-independent snapshot built at run-creation time
    // ------------------------------------------------------------------

    /**
     * Build the host-independent {@link SessionOpenPayload} snapshot from a
     * harness's frozen agent bindings. Resolves the full multi-agent ensemble
     * (PRIMARY + SUB_AGENT), workspace, and the service-type-aware policy.
     * The per-instance pieces — the channel offer and sealed credentials —
     * are left null/empty and attached later by
     * {@link #completePayload(UUID, AgentHostInstance, SessionOpenPayload)}.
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
        List<HarnessAgentBinding> bindings = harnessAgentBindingRepository
                .findByHarnessIdOrderByRoleTypeAsc(harnessId);
        if (bindings.isEmpty()) {
            throw new BadRequestException("Harness " + harnessId + " has no agent bindings");
        }
        Ensemble ensemble = buildEnsemble(bindings, teamId);
        return new SessionOpenPayload(
                serviceType,
                teamId,
                ref,
                null,        // labels
                null,        // resumeOf
                ensemble.profile(),
                resolveWorkspace(harnessId, teamId),
                resolvePolicy(serviceType, ensemble, harnessId),
                task,
                null,        // channel — filled on accept
                List.of());  // credentials — filled on accept
    }

    // ------------------------------------------------------------------
    // Stage 2: host-instance-bound completion on session.accept
    // ------------------------------------------------------------------

    /**
     * Complete the stored snapshot for the host instance that accepted the
     * session's offer: applies the GATEWAY-mode gate (§13 item 3), persists
     * the run's context pins onto the session row (active knowledge sources,
     * instruction assets, the pinned profile version — the input to
     * {@link #isKnowledgeSourcePinned}), mints the dedicated-channel offer,
     * and seals the per-model + workspace credentials for the accepting
     * instance.
     *
     * @param sessionId    the accepted session
     * @param hostInstance the instance that committed a slot for the session
     * @param snapshot     the run's stored initial payload
     */
    @Transactional
    public SessionOpenPayload completePayload(UUID sessionId, AgentHostInstance hostInstance,
            SessionOpenPayload snapshot) {
        Session session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Session not found: " + sessionId));
        requireDispatchableModelAccessMode(session);
        session.setContextPins(contextPinsOf(session.getTeamId(), snapshot.profile().versionId()));
        sessionRepository.save(session);
        // resumeOf is authoritative on the session row (stamped by
        // startNewSession's migrate); fall back to the snapshot for sessions
        // minted before the column landed.
        UUID resumeOf = session.getResumeOf() != null ? session.getResumeOf() : snapshot.resumeOf();
        return new SessionOpenPayload(
                snapshot.kind(), snapshot.teamId(), snapshot.ref(), snapshot.labels(),
                resumeOf, snapshot.profile(), snapshot.workspace(), snapshot.policy(),
                snapshot.task(),
                channelOffer(sessionId, hostInstance.getId()),
                sealCredentials(session, hostInstance, credentialRefsOf(snapshot), snapshot.workspace()));
    }

    /**
     * §22.3/D7 dedicated-transport offer. Every session (CONVERSATION and
     * WORKFLOW alike) carries the offer — the Agent SDK requires it at
     * {@code Agent.init} to connect the dedicated channel socket. The
     * configured endpoint + a serving host instance are still required
     * (an offer with no dialable endpoint would strand the session).
     */
    private SessionOpenPayload.ChannelOffer channelOffer(UUID sessionId, UUID hostInstanceId) {
        String endpoint = channelEndpoint;
        if (endpoint == null || endpoint.isBlank()) {
            // Fall back to this replica's own address (host:port) so the
            // Agent SDK always receives a channel offer on session.open,
            // even when MYRMEC_CHANNEL_ENDPOINT is not set (dev phase).
            String self = nodeRegistryService.getSelfAddress();
            if (self == null || self.isBlank()) {
                log.debug("Channel offer skipped for session {} (no endpoint or node address)",
                        sessionId);
                return null;
            }
            endpoint = self;
        }
        String token = channelTokenService.mint(sessionId, hostInstanceId);
        String scheme = "ws".equalsIgnoreCase(channelScheme) ? "ws" : "wss";
        // WebSocketConfig registers the channel handler at
        // /api/v1/agent/ws (the same HOST_JWT handshake
        // interceptor as the control socket); the offer must point at
        // the REAL route or the dial lands on the security chain (403).
        String wsEndpoint = scheme + "://" + endpoint + Constants.SESSION_CHANNEL_ENDPOINT;
        log.debug("Channel offer minted for session {} (endpoint {})", sessionId, wsEndpoint);
        return new SessionOpenPayload.ChannelOffer(wsEndpoint, token);
    }

    /**
     * Intermediate bundle for the multi-model ensemble path: the fully built
     * V2 {@code profile} block plus the per-model credential refs that must
     * be sealed, and the resolved command templates + isolation.
     */
    private record Ensemble(
            SessionOpenPayload.AgentProfile profile,
            Map<String, Object> contextPins,
            Map<String, SessionOpenPayload.Policy.CommandTemplate> commandTemplates,
            String requiredIsolation,
            Map<String, String> credentialRefToApiKey) {
    }

    /**
     * Build the full multi-model ensemble from a harness's frozen agent
     * bindings. PRIMARY → {@code profile.primaryModel} + a {@code models}
     * map entry; each SUB_AGENT → a {@code subagents[]} entry.
     */
    private Ensemble buildEnsemble(List<HarnessAgentBinding> bindings, UUID teamId) {
        HarnessAgentBinding primary = bindings.stream()
                .filter(b -> b.getRoleType() == AgentRoleType.PRIMARY)
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Harness has no PRIMARY agent binding"));

        Map<String, SessionOpenPayload.ModelSpec> models = new LinkedHashMap<>();
        Map<String, String> credentialRefToApiKey = new LinkedHashMap<>();
        List<SessionOpenPayload.SubagentSpec> subagents = new ArrayList<>();
        Set<String> referencedTemplates = new HashSet<>();

        // PRIMARY model
        String primaryModelCode = resolvePrimaryModelCode(primary);
        String primaryApiKey = modelService.getApiKey(primaryModelCode);
        SessionOpenPayload.ModelSpec primarySpec = resolveModelSpecForBinding(primary, primaryModelCode, primaryApiKey);
        String primaryRef = "model:" + primaryModelCode;
        models.put(primaryModelCode, primarySpec);
        credentialRefToApiKey.put(primaryRef, primaryApiKey);

        // Primary tools come from the pinned version of the primary profile.
        AgentProfileVersion primaryVersion = resolveVersion(primary);
        List<SessionOpenPayload.ToolGrant> primaryTools = resolveToolGrants(primaryVersion, teamId);
        referencedTemplates.addAll(collectReferencedTemplates(primaryTools));

        // SUB_AGENT bindings
        for (HarnessAgentBinding sub : bindings) {
            if (sub.getRoleType() != AgentRoleType.SUB_AGENT) {
                continue;
            }
            String modelCode = resolvePrimaryModelCode(sub);
            String subApiKey = modelService.getApiKey(modelCode);
            if (!models.containsKey(modelCode)) {
                models.put(modelCode, resolveModelSpecForBinding(sub, modelCode, subApiKey));
                credentialRefToApiKey.put("model:" + modelCode, subApiKey);
            }
            AgentProfileVersion subVersion = resolveVersion(sub);
            List<SessionOpenPayload.ToolGrant> subTools = resolveToolGrants(subVersion, teamId);
            referencedTemplates.addAll(collectReferencedTemplates(subTools));
            subagents.add(new SessionOpenPayload.SubagentSpec(
                    sub.getAgentAlias(),
                    sub.getAgentAlias(),
                    subVersion.getSystemPrompt(),
                    modelCode,
                    subTools,
                    null));
        }

        String systemPrompt = composeSystemPrompt(primaryVersion.getSystemPrompt(),
                primary.getPromptAddendum());

        List<KnowledgeSource> activeSources = resolveActiveKnowledgeSources(teamId);
        List<SessionOpenPayload.KnowledgeSourceHandle> kbHandles = activeSources.stream()
                .map(s -> new SessionOpenPayload.KnowledgeSourceHandle(
                        s.getId(), s.getName(), s.getDescription()))
                .toList();

        AgentProfile profileRow = agentProfileRepository.findById(primary.getAgentProfileId()).orElse(null);
        SessionOpenPayload.AgentProfile profile = new SessionOpenPayload.AgentProfile(
                primaryVersion.getId(),
                profileRow != null ? profileRow.getName() : null,
                systemPrompt,
                primaryModelCode,
                models,
                primaryTools,
                subagents,
                List.of(),
                kbHandles,
                null);

        Map<String, SessionOpenPayload.Policy.CommandTemplate> commandTemplates =
                resolveCommandTemplates(primaryVersion, referencedTemplates);

        return new Ensemble(profile, contextPinsOf(teamId, primaryVersion.getId()), commandTemplates,
                primaryVersion.getRequiredIsolation() == null
                        ? "TRUSTED_PROCESS" : primaryVersion.getRequiredIsolation().name(),
                credentialRefToApiKey);
    }

    /**
     * Unified policy: budget + command templates + isolation + capture +
     * hold (the 3-field wire hold policy only for WORKFLOW sessions).
     */
    private SessionOpenPayload.Policy resolvePolicy(String serviceType, Ensemble ensemble, UUID harnessId) {
        Integer maxIterations = policyMaxIterations > 0 ? policyMaxIterations : null;
        Harness harness = harnessRepository.findById(harnessId).orElse(null);
        if (harness != null && harness.getPolicySpec() != null && !harness.getPolicySpec().isEmpty()) {
            Map<String, Object> policy = harnessPolicySpecResolver.resolve(harnessId, harness.getPolicySpec());
            Object budget = policy == null ? null : policy.get("budget");
            if (budget instanceof Map<?, ?> budgetMap
                    && budgetMap.get("maxIterations") instanceof Number number) {
                maxIterations = number.intValue();
            }
        }
        return new SessionOpenPayload.Policy(
                new SessionOpenPayload.Policy.Budget(null, null, null,
                        maxIterations,
                        policyExecutionTimeoutSeconds > 0 ? policyExecutionTimeoutSeconds : null,
                        "FAIL"),
                ensemble.commandTemplates(),
                ensemble.requiredIsolation(),
                new SessionOpenPayload.Policy.CaptureSpec(captureLevel, captureMaxBytes),
                holdPolicy(serviceType),
                commandPolicy(harnessId));
    }

    /**
     * The harness's generated command policy (camelCase), or null when none
     * has been generated yet — the Agent SDK falls back to the legacy
     * approval/allow-list posture when absent.
     */
    private SessionOpenPayload.Policy.CommandPolicy commandPolicy(UUID harnessId) {
        Map<String, Object> policy = harnessCommandPolicyService.load(harnessId);
        if (policy == null || policy.isEmpty()) {
            return null;
        }
        return new SessionOpenPayload.Policy.CommandPolicy(
                strings(policy.get("allowedPathsGlob")),
                strings(policy.get("deniedPathsGlob")),
                strings(policy.get("autoApproveCommandRegex")),
                strings(policy.get("alwaysBlockCommandRegex")));
    }

    private static List<String> strings(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    /**
     * The run's context pins: the active knowledge sources, the active
     * instruction-asset versions, and the pinned primary profile version.
     */
    private Map<String, Object> contextPinsOf(UUID teamId, UUID primaryVersionId) {
        Map<String, Object> contextPins = new HashMap<>();
        contextPins.put("knowledgeSourceIds",
                resolveActiveKnowledgeSources(teamId).stream()
                        .map(s -> s.getId().toString()).toList());
        contextPins.put("instructionAssetVersionIds",
                instructionAssetVersionResolver.resolveActiveVersionIdsForTeam(teamId)
                        .stream().map(UUID::toString).toList());
        contextPins.put("agentProfileVersionId", primaryVersionId.toString());
        return contextPins;
    }

    /**
     * The snapshot's declared model credentialRefs → API keys (null keys
     * skipped) — the refs the ensemble build stamped on the models map.
     */
    private Map<String, String> credentialRefsOf(SessionOpenPayload snapshot) {
        Map<String, String> refToApiKey = new LinkedHashMap<>();
        for (Map.Entry<String, SessionOpenPayload.ModelSpec> e : snapshot.profile().models().entrySet()) {
            String ref = e.getValue().credentialRef();
            if (ref == null) {
                continue;
            }
            String apiKey = modelService.getApiKey(e.getKey());
            if (apiKey != null) {
                refToApiKey.put(ref, apiKey);
            }
        }
        return refToApiKey;
    }

    /**
     * Seal the ensemble's per-model API keys plus the workspace token for
     * the accepting instance (design §8/§10). Plaintexts exist only inside
     * this call. Nulls are skipped (keyless model / no repo credential).
     * Empty list when the session needs no credentials at all.
     */
    private List<SessionCredential> sealCredentials(Session session, AgentHostInstance instance,
            Map<String, String> credentialRefToApiKey, SessionOpenPayload.Workspace workspace) {
        requireDispatchableModelAccessMode(session);
        boolean workspaceCredentialRequired = "git".equals(workspace.kind())
                && workspace.source() != null
                && WORKSPACE_CREDENTIAL_REF.equals(workspace.source().credentialRef());
        String repoToken = workspaceCredentialRequired
                ? resolveWorkspaceToken(session.getTeamId()) : null;
        if (credentialRefToApiKey.isEmpty() && repoToken == null) {
            return List.of();
        }
        List<SessionCredential> credentials = new ArrayList<>();
        for (Map.Entry<String, String> e : credentialRefToApiKey.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            credentials.add(new SessionCredential(e.getKey(), PURPOSE_MODEL,
                    credentialEnvelopeService.buildEnvelope(instance.getId(),
                            instance.getAgentHostId(), session.getId(), PURPOSE_MODEL,
                            e.getValue())));
        }
        if (repoToken != null) {
            credentials.add(new SessionCredential(WORKSPACE_CREDENTIAL_REF, PURPOSE_WORKSPACE,
                    credentialEnvelopeService.buildEnvelope(instance.getId(),
                            instance.getAgentHostId(), session.getId(), PURPOSE_WORKSPACE,
                            repoToken)));
        }
        return credentials;
    }

    /**
     * Credential-envelope design §5.1 + §13 item 3: a host in GATEWAY mode
     * cannot be served yet — the model gateway is Phase 2 and does not
     * exist, so assembling a session for it would silently degrade to the
     * Direct path and break the governance guarantee. Fail the dispatch
     * loudly via the engine's standard dispatch-failure path instead.
     */
    private void requireDispatchableModelAccessMode(Session session) {
        if (session.getHostInstanceId() == null) {
            return; // legacy un-allocated session: mode gate not applicable
        }
        AgentHostInstance instance = agentHostInstanceRepository
                .findById(session.getHostInstanceId()).orElse(null);
        if (instance == null) {
            return; // instance already gone: existing session/instance close semantics handle it
        }
        ai.myrmec.engine.agent.AgentHost host = agentHostRepository
                .findById(instance.getAgentHostId()).orElse(null);
        if (host != null
                && host.getModelAccessMode() == ai.myrmec.engine.agent.ModelAccessMode.GATEWAY) {
            log.warn("Session {} dispatch refused: host {} is in GATEWAY model access mode, "
                            + "but the model gateway is not yet implemented (Phase 2) — "
                            + "failing the dispatch instead of silently falling back to Direct",
                    session.getId(), host.getId());
            throw new IllegalStateException(
                    "Dispatch refused: host " + host.getId() + " is in GATEWAY model access mode "
                            + "but the model gateway is not yet implemented (Phase 2)");
        }
    }

    private SessionOpenPayload.ModelSpec resolveModelSpec(String modelCode, String apiKey) {
        if (modelCode == null || modelCode.isBlank()) {
            throw new IllegalStateException("Agent profile has no model configured");
        }
        Model model = modelService.findByCode(modelCode);
        if (model == null) {
            throw new IllegalStateException("Model '" + modelCode + "' not found");
        }
        String endpoint = model.getApiEndpoint();
        if (endpoint == null && model.getProviderConfig() != null) {
            endpoint = model.getProviderConfig().getBaseUrl();
        }
        // credentialRef is only set when an API key is actually delivered —
        // the SDK rejects a declared ref with no matching credential in
        // credentials[].
        String credentialRef = apiKey == null ? null : "model:" + modelCode;
        return new SessionOpenPayload.ModelSpec(
                model.getProviderConfig() != null ? model.getProviderConfig().getCode() : "unknown",
                model.getModelId(),
                model.getName(),
                endpoint,
                credentialRef,
                model.getDefaultParams() != null ? model.getDefaultParams() : Map.of());
    }

    /** The model code a binding runs: its explicit override, else the profile's default. */
    private String resolvePrimaryModelCode(HarnessAgentBinding binding) {
        AgentProfileVersion version = resolveVersion(binding);
        if (version.getDefaultModel() == null || version.getDefaultModel().isBlank()) {
            throw new IllegalStateException("Binding has no model (neither override nor profile default)");
        }
        return version.getDefaultModel();
    }

    private SessionOpenPayload.ModelSpec resolveModelSpecForBinding(
            HarnessAgentBinding binding, String modelCode, String apiKey) {
        return resolveModelSpec(modelCode, apiKey);
    }

    /** Resolve a binding's frozen profile version (pin), else latest published. */
    private AgentProfileVersion resolveVersion(HarnessAgentBinding binding) {
        if (binding.getAgentProfileVersionId() != null) {
            return agentProfileVersionRepository.findByIdWithTools(binding.getAgentProfileVersionId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Pinned agent profile version not found: "
                                    + binding.getAgentProfileVersionId()));
        }
        return agentProfileVersionService.requirePublished(binding.getAgentProfileId());
    }

    /** Compose the effective primary system prompt (profile + binding addendum). */
    private String composeSystemPrompt(String basePrompt, String addendum) {
        if (addendum == null || addendum.isBlank()) {
            return basePrompt;
        }
        if (basePrompt == null || basePrompt.isBlank()) {
            return addendum;
        }
        return basePrompt + "\n\n" + addendum;
    }

    /** Read the workspace repo token for sealing (design §9); null when none. */
    private String resolveWorkspaceToken(UUID teamId) {
        Team team = teamRepository.findById(teamId).orElse(null);
        if (team == null || team.getWorkspaceCredentialSecretId() == null) {
            return null;
        }
        try {
            SecretPayload payload = secretResolverService.resolve(
                    team.getWorkspaceCredentialSecretId(), teamId);
            return extractToken(payload);
        } catch (Exception e) {
            log.warn("Failed to resolve workspace credential for team {}: {}",
                    teamId, e.getMessage());
            return null;
        }
    }

    /** V2 discriminated workspace union: harness override first, Team fallback second. */
    private SessionOpenPayload.Workspace resolveWorkspace(UUID harnessId, UUID teamId) {
        Harness harness = harnessRepository.findById(harnessId)
                .orElseThrow(() -> ResourceNotFoundException.of("Harness", harnessId));
        SessionOpenPayload.Workspace override = harnessWorkspaceSpecResolver.resolve(
                harnessId, harness.getWorkspaceSpec(),
                () -> resolveWorkspaceToken(teamId) != null);
        if (override != null) {
            return override;
        }
        return resolveWorkspaceFromTeam(teamId);
    }

    /** Current Team-derived V2 workspace: none | git. */
    private SessionOpenPayload.Workspace resolveWorkspaceFromTeam(UUID teamId) {
        Team team = teamRepository.findById(teamId).orElse(null);
        if (team == null || team.getWorkspaceRepoUrl() == null
                || team.getWorkspaceRepoUrl().isBlank()) {
            return new SessionOpenPayload.Workspace("none", null, null, null, null);
        }
        String branch = team.getWorkspaceRepoBranch() != null
                ? team.getWorkspaceRepoBranch() : "main";
        String repoToken = resolveWorkspaceToken(teamId);
        SessionOpenPayload.Workspace.GitSource source = new SessionOpenPayload.Workspace.GitSource(
                team.getWorkspaceRepoUrl(),
                branch,
                null,
                null,
                repoToken != null ? WORKSPACE_CREDENTIAL_REF : null);
        return new SessionOpenPayload.Workspace("git", source, null, null, null);
    }

    /** V2 tool grants: name + resolved approval + allowed command-template names. */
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

    /** Approval mode: REQUIRED for destructive/irreversible tools under auto-HITL. */
    private String resolveApproval(Tool tool, boolean autoHitl) {
        if (!autoHitl) {
            return "NONE";
        }
        ai.myrmec.engine.tool.RiskClass rc = tool.getRiskClass();
        if (rc == ai.myrmec.engine.tool.RiskClass.DESTRUCTIVE
                || rc == ai.myrmec.engine.tool.RiskClass.IRREVERSIBLE) {
            return "REQUIRED";
        }
        return "NONE";
    }

    /** Command-template names the execute_command tool is allowed to invoke. */
    private List<String> resolveAllowedCommands(AgentProfileVersion version, Tool tool) {
        // The profile's command_templates define the allowed set; expose all
        // template names (the referenced-subset refinement happens on the
        // orchestration path via OrchestrationAssignmentAssembler).
        Map<String, Object> templates = parseJsonMap(version.getCommandTemplates());
        return new ArrayList<>(templates.keySet());
    }

    /** Collect every template name referenced by a tool's allowedCommands. */
    private Set<String> collectReferencedTemplates(List<SessionOpenPayload.ToolGrant> grants) {
        Set<String> names = new HashSet<>();
        for (SessionOpenPayload.ToolGrant g : grants) {
            names.addAll(g.allowedCommands());
        }
        return names;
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

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String str(Object o, String dflt) {
        return o == null ? dflt : String.valueOf(o);
    }

    private List<KnowledgeSource> resolveActiveKnowledgeSources(UUID teamId) {
        List<KnowledgeSource> sources = new ArrayList<>();
        // Org-scoped
        sources.addAll(knowledgeSourceRepository.findByScopeAndTeamIdIsNull(Scope.ORGANIZATION));
        // Team-scoped
        sources.addAll(knowledgeSourceRepository.findByScopeAndTeamId(Scope.TEAM, teamId));
        // Filter to ACTIVE only
        return sources.stream()
                .filter(s -> EntityStatus.ACTIVE.equals(s.getStatus()))
                .toList();
    }

    /**
     * Return the IDs of active knowledge sources for the Team.
     * Public so {@link ai.myrmec.engine.conversation.ConversationService} can
     * build a {@link ai.myrmec.engine.harness.runtime.context.ContextSnapshot} at creation time.
     */
    public List<UUID> resolveActiveKnowledgeSourceIds(UUID teamId) {
        return resolveActiveKnowledgeSources(teamId).stream()
                .map(KnowledgeSource::getId)
                .toList();
    }

    private String extractToken(SecretPayload payload) {
        if (payload instanceof SecretPayload.BearerToken bt) return bt.token();
        if (payload instanceof SecretPayload.ApiKey ak) return ak.key();
        if (payload instanceof SecretPayload.SecretKey sk) return sk.secret();
        if (payload instanceof SecretPayload.UsernamePassword up) return up.password();
        return null;
    }

    /**
     * Close a session (conversation unbind / execution end).
     */
    @Transactional
    public void closeSession(UUID sessionId) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session != null && EntityStatus.ACTIVE.equals(session.getStatus())) {
            session.setStatus("CLOSED");
            session.setClosedAt(java.time.Instant.now());
            sessionRepository.save(session);
            log.info("Closed session {} for {} refId={}", sessionId, session.getServiceType(), session.getRefId());
        }
    }

    /**
     * Close all active sessions for a given ref_id (conversation_id or
     * workflow_request_id) and service type. Called when a conversation is
     * archived to clean up the multi-turn session that was kept open. Stale
     * duplicates from crashed reconnects are closed too - every ACTIVE row.
     */
    @Transactional
    public void closeSessionsByRefId(UUID refId, String serviceType) {
        sessionRepository.findByRefIdAndServiceType(refId, serviceType)
                .stream()
                .filter(s -> EntityStatus.ACTIVE.equals(s.getStatus()))
                .forEach(session -> {
                    session.setStatus("CLOSED");
                    session.setClosedAt(java.time.Instant.now());
                    sessionRepository.save(session);
                    log.info("Closed session {} for {} refId={} (bulk close on archive)",
                            session.getId(), serviceType, refId);
                });
    }

    /**
     * Find an active session by ref_id (conversation_id or workflow_request_id).
     * With stale duplicates possible, the newest ACTIVE row wins (first in the
     * repository's default order when present; callers pass a stable id, so
     * any ACTIVE row among duplicates is the current session).
     */
    @Transactional(readOnly = true)
    public Session findActiveSession(UUID refId, String serviceType) {
        return sessionRepository.findByRefIdAndServiceType(refId, serviceType)
                .stream()
                .filter(s -> EntityStatus.ACTIVE.equals(s.getStatus()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Check if a knowledge source ID is pinned to the given session.
     */
    @Transactional(readOnly = true)
    public boolean isKnowledgeSourcePinned(UUID sessionId, UUID knowledgeSourceId) {
        Session session = sessionRepository.findByIdAndStatus(sessionId, EntityStatus.ACTIVE).orElse(null);
        if (session == null || session.getContextPins() == null) return false;
        Object sourceIds = session.getContextPins().get("knowledgeSourceIds");
        if (sourceIds instanceof List<?> list) {
            return list.stream().anyMatch(id -> knowledgeSourceId.toString().equals(id));
        }
        return false;
    }
}
