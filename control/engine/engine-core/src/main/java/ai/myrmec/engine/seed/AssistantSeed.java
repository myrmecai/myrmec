// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import java.util.List;
import java.util.Map;

/**
 * Seed DTO for one assistant, read from {@code seed-data/optional/assistants.json}.
 * Mirrors the {@code Assistant} identity fields plus the role bindings
 * (which reference agent profiles by alias).
 */
public record AssistantSeed(
        AssistantIdentity assistant,
        List<AgentRole> agentRoles,
        Map<String, Object> workspaceSpec,
        Map<String, Object> policySpec) {

    /** Identity fields for the {@code assistants} row. */
    public record AssistantIdentity(
            String name,
            String description,
            String team) {
    }

    /** One {@code harness_agent_bindings} row, referencing a profile by alias. */
    public record AgentRole(
            String roleType,
            String agentAlias,
            String profileAlias,
            String promptAddendum) {
    }
}