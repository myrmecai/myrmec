// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._system.security;

import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * SpEL access evaluator for agent-session-scoped endpoints
 * ({@code /api/v1/agent/sessions/{sessionId}/...}).
 *
 * <p>The HOST_JWT subject is a durable {@code agent_hosts.id}; a session is
 * served by a runtime {@code agent_host_instances.id}. {@link #canServe}
 * therefore performs the two-step hop: resolve the session's serving instance,
 * read its owning host, and require it to match the caller's host id. This
 * grants access at <em>host</em> granularity — any live instance of the
 * serving host may address the session (the same boundary the agent-channel
 * WebSocket enforces).</p>
 */
@Component("sessionAccess")
@RequiredArgsConstructor
public class SessionAccessEvaluator {

    private final SessionRepository sessionRepository;
    private final AgentHostInstanceRepository agentHostInstanceRepository;

    /**
     * True when the authenticated principal is an Agent Host and that host is
     * the one serving the given session.
     */
    public boolean canServe(UUID sessionId, Authentication authentication) {
        AgentHostPrincipal principal = principalOf(authentication);
        if (principal == null || sessionId == null) {
            return false;
        }

        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null || session.getHostInstanceId() == null) {
            return false;
        }

        UUID servingHostId = agentHostInstanceRepository.findById(session.getHostInstanceId())
                .map(AgentHostInstance::getAgentHostId)
                .orElse(null);

        return servingHostId != null && servingHostId.equals(principal.getHostId());
    }

    private static AgentHostPrincipal principalOf(Authentication authentication) {
        if (authentication == null) {
            return null;
        }
        Object principal = authentication.getPrincipal();
        return principal instanceof AgentHostPrincipal agentHostPrincipal
                ? agentHostPrincipal
                : null;
    }
}
