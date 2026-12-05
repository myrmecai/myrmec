// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness;

import ai.myrmec.engine.agent.AgentProfileVersion;
import ai.myrmec.engine.agent.AgentProfileVersionService;
import ai.myrmec.engine.agent.dto.AgentProfileCapabilityInfo;
import ai.myrmec.engine.llm.CommandPolicy;
import ai.myrmec.engine.llm.LlmService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Generates and persists the per-harness command policy — the union of every
 * bound agent profile's translated {@link CommandPolicy}.
 *
 * <p>The policy is denormalized to one {@code harness_command_policy} row per
 * harness. The engine only stores and forwards it (projected into
 * {@code session.open.policy.commandPolicy}); enforcement happens in the Agent
 * SDK per-session.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HarnessCommandPolicyService {

    private final HarnessRepository harnessRepository;
    private final HarnessAgentBindingRepository agentBindingRepository;
    private final HarnessCommandPolicyRepository policyRepository;
    private final AgentProfileVersionService agentProfileVersionService;
    private final LlmService llmService;

    /**
     * Generate (without persisting) the unioned command policy for a harness:
     * each distinct bound profile version's capabilities are translated via
     * the LLM and the four arrays unioned. Read-only — the admin reviews the
     * result before committing it via {@link #persist}.
     *
     * <p>Works for a DRAFT harness too: bindings with no pinned version yet
     * resolve their profile's <em>published</em> version (the enforceable one),
     * so the admin can preview/modify profiles before publish.</p>
     *
     * @param harnessId the harness whose bindings drive the policy
     * @return the unioned policy (camelCase map) — never persisted here
     */
    public Map<String, Object> generate(UUID harnessId) {
        if (harnessRepository.findById(harnessId).isEmpty()) {
            throw new IllegalArgumentException("Harness not found: " + harnessId);
        }
        List<HarnessAgentBinding> bindings = agentBindingRepository.findByHarnessId(harnessId);
        if (bindings.isEmpty()) {
            throw new IllegalArgumentException("Harness " + harnessId + " has no agent bindings");
        }

        CommandPolicy union = new CommandPolicy(List.of(), List.of(), List.of(), List.of());
        Set<UUID> seenVersions = new LinkedHashSet<>();
        for (HarnessAgentBinding binding : bindings) {
            UUID versionId = binding.getAgentProfileVersionId();
            if (versionId == null) {
                versionId = agentProfileVersionService
                        .requirePublished(binding.getAgentProfileId()).getId();
            }
            if (!seenVersions.add(versionId)) {
                continue; // two roles may share one profile version — translate once
            }
            List<AgentProfileCapabilityInfo> capabilities =
                    agentProfileVersionService.getCapabilities(versionId);
            if (capabilities.isEmpty()) {
                continue;
            }
            union = union(union, llmService.translateCapabilities(capabilities));
        }
        return toCamelMap(union);
    }

    /**
     * Persist the admin-reviewed command policy for a harness. The supplied
     * map is stored verbatim as the harness's effective policy (one row).
     *
     * @param harnessId the harness to bind the policy to
     * @param policy    the reviewed policy (camelCase; four string arrays)
     * @return the persisted policy map
     */
    @Transactional
    public Map<String, Object> persist(UUID harnessId, Map<String, Object> policy) {
        if (harnessRepository.findById(harnessId).isEmpty()) {
            throw new IllegalArgumentException("Harness not found: " + harnessId);
        }
        Map<String, Object> normalized = normalize(policy);
        HarnessCommandPolicy row = policyRepository.findById(harnessId).orElseGet(() -> {
            HarnessCommandPolicy p = new HarnessCommandPolicy();
            p.setHarnessId(harnessId);
            return p;
        });
        row.setPolicy(normalized);
        policyRepository.save(row);
        log.info("Persisted command policy for harness {}", harnessId);
        return normalized;
    }

    /**
     * Load the persisted policy as a camelCase map, or an empty policy when
     * none has been generated yet.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> load(UUID harnessId) {
        return policyRepository.findById(harnessId)
                .map(HarnessCommandPolicy::getPolicy)
                .orElseGet(HarnessCommandPolicyService::emptyPolicyMap);
    }

    /** Coerce an admin-supplied policy map to the canonical four-array shape. */
    private static Map<String, Object> normalize(Map<String, Object> policy) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("allowedPathsGlob", strings(policy == null ? null : policy.get("allowedPathsGlob")));
        m.put("deniedPathsGlob", strings(policy == null ? null : policy.get("deniedPathsGlob")));
        m.put("autoApproveCommandRegex",
                strings(policy == null ? null : policy.get("autoApproveCommandRegex")));
        m.put("alwaysBlockCommandRegex",
                strings(policy == null ? null : policy.get("alwaysBlockCommandRegex")));
        return m;
    }

    private static List<String> strings(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    /** Union two policies array-by-array, preserving order and deduping. */
    private CommandPolicy union(CommandPolicy a, CommandPolicy b) {
        return new CommandPolicy(
                unionList(a.allowedPathsGlob(), b.allowedPathsGlob()),
                unionList(a.deniedPathsGlob(), b.deniedPathsGlob()),
                unionList(a.autoApproveCommandRegex(), b.autoApproveCommandRegex()),
                unionList(a.alwaysBlockCommandRegex(), b.alwaysBlockCommandRegex()));
    }

    private List<String> unionList(List<String> x, List<String> y) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (x != null) set.addAll(x);
        if (y != null) set.addAll(y);
        return new ArrayList<>(set);
    }

    /** Serialize a {@link CommandPolicy} into the camelCase wire map. */
    private static Map<String, Object> toCamelMap(CommandPolicy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("allowedPathsGlob", p.allowedPathsGlob() == null ? List.of() : p.allowedPathsGlob());
        m.put("deniedPathsGlob", p.deniedPathsGlob() == null ? List.of() : p.deniedPathsGlob());
        m.put("autoApproveCommandRegex",
                p.autoApproveCommandRegex() == null ? List.of() : p.autoApproveCommandRegex());
        m.put("alwaysBlockCommandRegex",
                p.alwaysBlockCommandRegex() == null ? List.of() : p.alwaysBlockCommandRegex());
        return m;
    }

    private static Map<String, Object> emptyPolicyMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("allowedPathsGlob", List.of());
        m.put("deniedPathsGlob", List.of());
        m.put("autoApproveCommandRegex", List.of());
        m.put("alwaysBlockCommandRegex", List.of());
        return m;
    }
}
