// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.exception.CapacityException;
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.run.HarnessRun;
import ai.myrmec.engine.harness.runtime.run.HarnessRunRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Originates session-level workspace queries (tree / search) from the UI.
 * The engine resolves the conversation's LIVE session from
 * {@code HarnessRun.currentSessionId} and hands the request to
 * {@link ExecutionCommandSender} → {@code MessageTransport.sendToAgent}.
 * Results arrive asynchronously as {@code interaction.response} and are
 * fanned out to SSE by {@code AgentChannelWebSocketHandler}.
 */
@Service
@RequiredArgsConstructor
public class WorkspaceQueryService {

    private static final int MAX_DEPTH = 3;

    private final HarnessRunRepository harnessRunRepository;
    private final SessionRepository sessionRepository;
    private final ExecutionCommandSender executionCommandSender;

    /** Fire-and-forget: returns the requestId the UI correlates on SSE. */
    public UUID requestTree(UUID conversationId, String parent, int depth,
                            Integer limit, String cursor) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("parent", sanitizeParent(parent));
        args.put("depth", Math.min(Math.max(depth, 1), MAX_DEPTH));
        if (limit != null) args.put("limit", limit);
        if (cursor != null) args.put("cursor", cursor);
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_TREE, args);
    }

    public UUID requestSearch(UUID conversationId, String q, Integer limit, String cursor) {
        if (q == null || q.isBlank()) {
            throw new BadRequestException("Search query 'q' must not be blank");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("q", q);
        if (limit != null) args.put("limit", limit);
        if (cursor != null) args.put("cursor", cursor);
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_SEARCH, args);
    }

    public UUID requestFile(UUID conversationId, String path) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", sanitizeFilePath(path));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_FILE, args);
    }

    public UUID requestReviewList(UUID conversationId) {
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_LIST, new LinkedHashMap<>());
    }

    public UUID requestReviewFile(UUID conversationId, String path) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", sanitizeFilePath(path));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_FILE, args);
    }

    public UUID requestApply(UUID conversationId, List<ReviewCasToken> tokens) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("tokens", validateTokens(tokens));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_APPLY, args);
    }

    public UUID requestUndo(UUID conversationId, List<ReviewCasToken> tokens) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("tokens", validateTokens(tokens));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_UNDO, args);
    }

    private UUID send(UUID conversationId, String action, Map<String, Object> args) {
        HarnessRun run = harnessRunRepository.findById(conversationId)
                .orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", conversationId));
        UUID sessionId = run.getCurrentSessionId();
        if (sessionId == null) {
            throw new ResourceNotFoundException("Session", conversationId);
        }
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null
                || "CLOSED".equals(session.getAllocationState())
                || !"CONVERSATION".equals(session.getServiceType())) {
            throw new ResourceNotFoundException("Session", sessionId);
        }
        UUID requestId = UUID.randomUUID();
        args.put("requestId", requestId.toString());
        boolean sent = executionCommandSender.sendInteractionRequest(sessionId, action, args);
        if (!sent) {
            throw new CapacityException(
                    "The agent's channel is unavailable — workspace query not delivered; retry");
        }
        return requestId;
    }

    private String sanitizeParent(String parent) {
        String p = parent == null ? "" : parent.trim();
        if (p.startsWith("/") || p.startsWith("\\") || p.contains("..")) {
            throw new BadRequestException("parent must be a relative path without '..'");
        }
        return p;
    }

    private String sanitizeFilePath(String path) {
        String p = path == null ? "" : path.trim().replace('\\', '/');
        if (p.isBlank() || p.startsWith("/") || p.contains("..")) {
            throw new BadRequestException("path must be a relative path without '..'");
        }
        return p;
    }

    private List<Map<String, Object>> validateTokens(List<ReviewCasToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new BadRequestException("At least one review token is required");
        }
        if (tokens.size() > 1000) {
            throw new BadRequestException("Too many review tokens");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ReviewCasToken token : tokens) {
            if (token == null || token.path() == null || token.casToken() == null) {
                throw new BadRequestException("Review token path and casToken are required");
            }
            String path = sanitizeFilePath(token.path());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", path);
            item.put("baseHash", token.baseHash());
            item.put("agentHash", token.agentHash());
            item.put("casToken", token.casToken());
            out.add(item);
        }
        return out;
    }
}
