// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.inference.execution;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._protocol.payload.ApprovalRequestPayload;
import ai.myrmec.engine._protocol.payload.ExecutionApprovalRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionCompletePayload;
import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine._protocol.payload.ExecutionFailedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionInputRequestedPayload;
import ai.myrmec.engine._protocol.payload.ExecutionPausedPayload;
import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.inference.execution.interaction.InteractionUsageService;
import ai.myrmec.engine.security.scan.SecretLeakService;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import ai.myrmec.engine.spi.quota.QuotaResourceType;
import ai.myrmec.engine.spi.quota.QuotaScope;
import ai.myrmec.engine.workflow.ExecutionApprovalService;
import ai.myrmec.engine.workflow.OrchestrationEventIngestionService;
import ai.myrmec.engine.workflow.OrchestrationIds;
import ai.myrmec.engine.workflow.OrchestrationOutcomeService;
import ai.myrmec.engine.workflow.TaskAttempt;
import ai.myrmec.engine.workflow.TaskAttemptRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Host→engine execution outcome bridging (§16 mapping): the SAME downstream
 * sinks the legacy adapters use, so Plan 8's cutover is a path switch.
 * Conversation: ASSISTANT row + SSE fan-out + quota + secret-leak scan
 * (secret scan runs via SecretLeakService like InboundInferenceHandler).
 * Orchestration: OrchestrationEventIngestionService (events) and
 * OrchestrationOutcomeService.applyResult (terminal).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExecutionBridge {

    private final ConversationService conversationService;
    private final MessageTransport transport;
    private final SecretLeakService secretLeakService;
    private final QuotaPolicyEngine quotaPolicyEngine;
    private final OrchestrationEventIngestionService eventIngestionService;
    private final OrchestrationOutcomeService outcomeService;
    private final ExecutionApprovalService executionApprovalService;
    private final InteractionUsageService usageService;
    private final SessionExecutionRepository sessionExecutionRepository;
    private final TaskAttemptRepository attemptRepository;
    private final ai.myrmec.engine.workflow.TaskAttemptService taskAttemptService;
    private final ai.myrmec.engine.workflow.WorkflowTaskRepository workflowTaskRepository;
    private final ConversationRepository conversationRepository;
    private final AgentProfileVersionRepository agentProfileVersionRepository;
    private final ai.myrmec.engine.harness.runtime.session.SessionRepository sessionRepository;
    private final ObjectMapper objectMapper;
    private final MessageContentProjectionService projectionService;

    /**
     * Conversation complete: mirror InboundInferenceHandler.handleConversationComplete.
     * Secret scan → persist ASSISTANT row → quota recording → enriched message.complete broadcast.
     */
    @Transactional
    public void onConversationComplete(UUID sessionId, UUID conversationId, UUID teamId, UUID agentId,
                                       ExecutionCompletePayload payload) {
        if (payload == null || payload.result() == null) {
            return;
        }
        ConversationMessage saved = payload.result().isDescriptor()
                ? finalizeDescriptorResult(sessionId, conversationId, payload)
                : persistInlineResult(conversationId, agentId, payload);
        if (saved == null) {
            return;
        }

        Long totalTokens = payload.usage() == null ? null
                : longTokenCount(payload.usage().outputTokens()) + longTokenCount(payload.usage().inputTokens());
        if (totalTokens != null && totalTokens > 0) {
            recordTokenConsumption(conversationId, teamId, totalTokens);
        }

        try {
            String mcFrame = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.MESSAGE_COMPLETE,
                            projectionService.toFramePayload(saved)));
            transport.sendToUser(UserFrame.raw(conversationId, mcFrame));
            log.info("Bridged execution.complete to SSE viewers for conv {} (seq {})",
                    conversationId, saved.getSequenceNo());
        } catch (Exception ex) {
            log.warn("Failed to build message.complete bridge for conv {}: {}", conversationId, ex.getMessage());
        }
    }

    private ConversationMessage finalizeDescriptorResult(UUID sessionId, UUID conversationId,
                                                           ExecutionCompletePayload payload) {
        UUID messageId = payload.result().messageId();
        if (messageId == null || sessionId == null) {
            log.warn("Discarding descriptor execution.complete — missing messageId or sessionId");
            return null;
        }
        try {
            ConversationMessage saved = conversationService.finalizePendingAssistantMessage(
                    messageId,
                    sessionId,
                    payload.usage() == null ? null : payload.usage().modelId(),
                    intTokenCount(payload.usage() == null ? null : payload.usage().outputTokens())
                            + intTokenCount(payload.usage() == null ? null : payload.usage().inputTokens()));
            if (saved == null || !conversationId.equals(saved.getConversationId())) {
                log.warn("Discarding descriptor execution.complete — message {} belongs to another conversation",
                        messageId);
                return null;
            }
            return saved;
        } catch (Exception e) {
            log.error("Failed to finalize pending assistant message {} for session {}: {}",
                    messageId, sessionId, e.getMessage(), e);
            return null;
        }
    }

    private ConversationMessage persistInlineResult(UUID conversationId, UUID agentId,
                                                     ExecutionCompletePayload payload) {
        String text = payload.result().content();
        if (text == null || text.isBlank()) {
            return null;
        }
        SecretLeakService.Result scan = secretLeakService.inspectOutbound(text, conversationId, null);
        if (scan.isBlocked()) {
            log.warn("BLOCKED execution.complete (conversation {}) — secret leak detected", conversationId);
            return null;
        }
        ConversationMessage saved;
        try {
            saved = conversationService.appendMessage(
                    conversationId, ConversationMessage.Role.ASSISTANT, scan.getText(), null, agentId);
        } catch (Exception e) {
            log.error("Failed to persist assistant message for conv {}: {}", conversationId, e.getMessage(), e);
            return null;
        }
        if (payload.usage() != null && payload.usage().modelId() != null) {
            saved.setModelCode(payload.usage().modelId());
            saved.setTokenCount(intTokenCount(payload.usage().outputTokens())
                    + intTokenCount(payload.usage().inputTokens()));
        }
        return saved;
    }

    /**
     * Conversation pause: §8.6/§8.7 — append approval request row carrying the
     * pending action, broadcast approval envelope + bridged message.complete.
     * The caller (handler) owns session close.
     */
    @Transactional
    public void onConversationPaused(UUID conversationId, UUID agentId, ExecutionPausedPayload payload) {
        if (payload == null || payload.conversationContinuation() == null) {
            return;
        }
        String approvalRequestId = payload.conversationContinuation().approvalRequestId();
        String pendingActionId = payload.conversationContinuation().pendingActionId();
        String digest = payload.conversationContinuation().pendingActionDigest();
        if (approvalRequestId == null || pendingActionId == null) {
            log.warn("Discarding execution.paused conversation continuation — missing identity fields");
            return;
        }

        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("approvalRequestId", approvalRequestId);
        marker.put("pendingActionId", pendingActionId);
        marker.put("pendingActionDigest", digest);
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(marker);
        } catch (Exception e) {
            payloadJson = "{}";
        }

        ConversationMessage persisted;
        try {
            Instant expiresAt = approvalExpiryOf(conversationId, payload);
            persisted = conversationService.appendApprovalRequest(
                    conversationId, agentId,
                    "Approval required before continuing execution: " + pendingActionId,
                    payloadJson, expiresAt);
        } catch (Exception e) {
            log.warn("Failed to persist approval request for conv {}: {}", conversationId, e.getMessage(), e);
            return;
        }

        ApprovalRequestPayload broadcast = ApprovalRequestPayload.builder()
                .conversationId(conversationId)
                .clientRequestId(UUID.fromString(approvalRequestId))
                .messageId(persisted.getId())
                .content(persisted.getContent())
                .payloadJson(persisted.getPayloadJson())
                .expiresAt(persisted.getExpiresAt())
                .sequenceNo(persisted.getSequenceNo())
                .build();
        try {
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.APPROVAL_REQUEST, broadcast));
            transport.sendToUser(UserFrame.raw(conversationId, json));
        } catch (Exception e) {
            log.warn("Failed to serialise approval.request envelope for conv {}: {}", conversationId, e.getMessage());
        }

        try {
            String mcFrame = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.MESSAGE_COMPLETE, buildHistoryEnvelope(persisted)));
            transport.sendToUser(UserFrame.raw(conversationId, mcFrame));
            log.info("Bridged execution.paused approval to message.complete for conv {} (seq {})",
                    conversationId, persisted.getSequenceNo());
        } catch (Exception e) {
            log.warn("Failed to build message.complete bridge for approval conv {}: {}", conversationId, e.getMessage());
        }
    }

    /**
     * Ordinary (non-orchestration) workflow completion: mirror
     * InboundInferenceHandler.handleWorkflowComplete — the attempt's content /
     * usage output folds into the task-attempt sink, which completes the task
     * row and drives workflow progression.
     */
    @Transactional
    public void onWorkflowComplete(UUID attemptId, ExecutionCompletePayload payload) {
        if (payload == null || payload.result() == null) {
            return;
        }
        if (payload.result().content() == null || payload.result().content().isBlank()) {
            return;
        }
        Map<String, Object> output = new HashMap<>();
        output.put("content", payload.result().content());
        if (payload.result().structured() != null) {
            output.put("structured", payload.result().structured());
        }
        if (payload.usage() != null) {
            if (payload.usage().modelId() != null) output.put("modelCode", payload.usage().modelId());
            Long tokens = longTokenCount(payload.usage().inputTokens())
                    + longTokenCount(payload.usage().outputTokens());
            if (tokens > 0) output.put("tokenCount", tokens);
        }
        try {
            taskAttemptService.completeSuccess(attemptId, output);
        } catch (Exception e) {
            log.error("Failed to complete task attempt {}: {}", attemptId, e.getMessage(), e);
            try {
                taskAttemptService.completeFailed(attemptId,
                        "Inference completed but result could not be saved: " + e.getMessage(),
                        "RESULT_PERSIST_ERROR");
            } catch (Exception e2) {
                log.error("Failed to mark attempt {} as failed after completion error: {}",
                        attemptId, e2.getMessage(), e2);
            }
        }
    }

    /**
     * Ordinary workflow failure: mirror InboundInferenceHandler.onInferenceFailed
     * — the attempt fails with the agent's error code, honouring a retry hint.
     */
    @Transactional
    public void onWorkflowFailure(UUID attemptId, Map<String, Object> payload) {
        if (payload == null) {
            return;
        }
        Object error = payload.get("error");
        String code = "WORKFLOW_EXECUTION_FAILED";
        String message = "Workflow execution failed";
        Integer retryAfterSeconds = null;
        if (error instanceof Map<?, ?> errorMap) {
            if (errorMap.get("code") != null) code = String.valueOf(errorMap.get("code"));
            if (errorMap.get("message") != null) message = String.valueOf(errorMap.get("message"));
            Object retryAfter = errorMap.get("retryAfterSeconds");
            if (retryAfter instanceof Number n) {
                retryAfterSeconds = n.intValue();
            }
        }
        try {
            taskAttemptService.completeFailed(attemptId, message, code, retryAfterSeconds);
        } catch (Exception e) {
            log.error("Failed to record task failure for attempt {}: {}", attemptId, e.getMessage(), e);
        }
    }

    /** Ordinary workflow cancellation: the attempt is abandoned, the task cancelled. */
    @Transactional
    public void onWorkflowCancelled(UUID attemptId) {
        try {
            taskAttemptService.markAbandoned(attemptId, "Cancelled");
        } catch (Exception e) {
            log.warn("Failed to abandon attempt {} on cancellation: {}", attemptId, e.getMessage());
        }
        attemptRepository.findById(attemptId).ifPresent(attempt -> {
            var task = attempt.getTask();
            if (task != null && task.getStatus() != ai.myrmec.engine.workflow.TaskStatus.CANCELLED) {
                task.setStatus(ai.myrmec.engine.workflow.TaskStatus.CANCELLED);
                task.setCompletedAt(Instant.now());
                workflowTaskRepository.save(task);
            }
        });
    }

    /**
     * Orchestration event: bridge execution.event to orchestration ingestion
     * (the unified wire carries orchestration progress as execution.event;
     * D3/D8).
     */
    public void onOrchestrationEvent(UUID dispatchId, ExecutionEventPayload payload, long sequence) {
        if (payload == null || payload.eventId() == null) {
            log.warn("Discarding orchestration event — missing eventId");
            return;
        }
        try {
            eventIngestionService.ingest(
                    dispatchId, payload.eventId(), sequence, payload.eventType(), payload.data());
        } catch (IllegalStateException conflict) {
            log.warn("execution.event {} rejected: {}", payload.eventId(), conflict.getMessage());
        } catch (IllegalArgumentException unknown) {
            log.warn("execution.event {} for unknown dispatch {} — dropped", payload.eventId(), dispatchId);
        }
    }

    /**
     * Conversation execution.event bridge (#22): forward the frame to SSE
     * viewers EXACTLY as the agent emitted it (the client derives activity /
     * tool / todo display), plus the two durable side-effects the mock also
     * performs — a TOOL row for {@code TOOL_COMPLETED}, and live context-token
     * tracking for the main model's {@code MODEL_USAGE}.
     *
     * <p>Best-effort on the broadcast; never rethrows (durability of the event
     * itself is the handler's concern, already acked).</p>
     */
    public void onConversationEvent(UUID sessionId, ExecutionEventPayload payload) {
        if (payload == null || payload.eventType() == null) {
            return;
        }
        UUID conversationId = sessionRefIdOf(sessionId);
        if (conversationId == null) {
            log.warn("Discarding conversation event — no conversation for session {}", sessionId);
            return;
        }
        String type = payload.eventType();
        Map<String, Object> data = payload.data() == null ? Map.of() : payload.data();

        // 1. Passthrough: forward the exact frame to SSE viewers (type + data).
        try {
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("eventType", type);
            frame.put("occurredAt", payload.occurredAt() == null
                    ? Instant.now().toString() : payload.occurredAt().toString());
            frame.put("data", data);
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.EXECUTION_EVENT, frame));
            transport.sendToUser(UserFrame.raw(conversationId, json));
        } catch (Exception e) {
            log.warn("execution.event passthrough broadcast failed for conv {}: {}",
                    conversationId, e.getMessage());
        }

        // 2. TOOL_COMPLETED / TOOL_BLOCKED → durable TOOL row + message.complete.
        if ("TOOL_COMPLETED".equals(type) || "TOOL_BLOCKED".equals(type)) {
            bridgeToolRow(conversationId, type, data);
        }

        // 3. MODEL_USAGE (main agent) → live context-token tracking.
        if ("MODEL_USAGE".equals(type)) {
            trackContextTokens(conversationId, data);
        }
    }

    /** Persist a TOOL row for a completed (or policy-blocked) tool call and fan it out (#22). */
    private void bridgeToolRow(UUID conversationId, String eventType, Map<String, Object> data) {
        try {
            String toolName = data.get("toolName") instanceof String s ? s : "tool";
            String callId = data.get("callId") instanceof String s ? s : "";
            boolean failed = Boolean.TRUE.equals(data.get("error"));
            String preview = data.get("resultPreview") instanceof String s ? s : "";
            String command = data.get("command") instanceof String s ? s : null;
            String decision = data.get("decision") instanceof String s ? s : null;
            String content = failed ? "Error: " + (preview.isBlank() ? "tool failed" : preview) : preview;

            Map<String, Object> card = new LinkedHashMap<>();
            card.put("toolName", toolName);
            if (data.get("durationMs") instanceof Number n) {
                card.put("durationMs", n.longValue());
            }
            card.put("error", failed);
            if (command != null) {
                card.put("command", command);
            }
            if (decision != null) {
                card.put("decision", decision);
            }
            ConversationMessage row = conversationService.appendToolRow(
                    conversationId, callId, objectMapper.writeValueAsString(card), content);

            Map<String, Object> mc = buildHistoryEnvelope(row);
            mc.put("toolCallId", row.getToolCallId());
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.MESSAGE_COMPLETE, mc));
            transport.sendToUser(UserFrame.raw(conversationId, json));
            log.info("Bridged {} {} to TOOL row + message.complete for conv {} (seq {})",
                    eventType, toolName, conversationId, row.getSequenceNo());
        } catch (Exception e) {
            log.warn("Failed to bridge {} for conv {}: {}", eventType, conversationId, e.getMessage());
        }
    }

    /** Record the main model's prompt size as the live context-token count. */
    private void trackContextTokens(UUID conversationId, Map<String, Object> data) {
        try {
            String agentName = data.get("agentName") instanceof String s ? s : null;
            if (!"main".equals(agentName)) {
                return; // subagent calls measure a different thread
            }
            if (data.get("inputTokens") instanceof Number n) {
                conversationRepository.findById(conversationId).ifPresent(c -> {
                    c.setContextTokens(n.intValue());
                    conversationRepository.save(c);
                });
            }
        } catch (Exception e) {
            log.warn("Failed to track context tokens for conv {}: {}", conversationId, e.getMessage());
        }
    }

    /**
     * Conversation ask_user interrupt (execution.input.requested): persist the
     * INPUT_REQUEST row (payload verbatim + TTL), then broadcast both
     * {@code input.request} and a {@code message.complete} history envelope so
     * live viewers render the card immediately. Mirrors the approval read-half
     * and the mock. An ask is OPTIONAL — nothing gates on it.
     *
     * @return the persisted INPUT_REQUEST row (the session's pending pair
     *         points at it), or null when the ask could not be persisted
     */
    @Transactional
    public ConversationMessage onConversationInputRequested(UUID sessionId, UUID agentId,
                                             ExecutionInputRequestedPayload payload) {
        UUID conversationId = sessionRefIdOf(sessionId);
        if (conversationId == null) {
            log.warn("Discarding conversation input.requested — no conversation for session {}",
                    sessionId);
            return null;
        }
        if (payload == null || payload.question() == null) {
            log.warn("Discarding conversation input.requested — missing question");
            return null;
        }

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("question", payload.question());
        if (payload.options() != null) {
            card.put("options", payload.options());
        }
        card.put("multiple", payload.multiple());
        card.put("agentName", payload.agentName());
        card.put("digest", payload.digest());
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(card);
        } catch (Exception e) {
            payloadJson = "{}";
        }

        Instant expiresAt = payload.expiresAt() != null
                ? payload.expiresAt()
                : Instant.now().plus(24, java.time.temporal.ChronoUnit.HOURS);

        ConversationMessage persisted;
        try {
            persisted = conversationService.appendInputRequest(conversationId, payloadJson, expiresAt);
        } catch (Exception e) {
            log.warn("Failed to persist input.request for conv {}: {}", conversationId, e.getMessage());
            return null;
        }

        // input.request frame (the canonical signal the client keys on).
        try {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("conversationId", conversationId.toString());
            req.put("messageId", persisted.getId().toString());
            req.put("sequenceNo", persisted.getSequenceNo());
            req.put("payloadJson", persisted.getPayloadJson());
            req.put("expiresAt", persisted.getExpiresAt() == null ? null : persisted.getExpiresAt().toString());
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.INPUT_REQUEST, req));
            transport.sendToUser(UserFrame.raw(conversationId, json));
        } catch (Exception e) {
            log.warn("input.request broadcast failed for conv {}: {}", conversationId, e.getMessage());
        }

        // message.complete bridge (durable row for history replay).
        try {
            String mcFrame = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.MESSAGE_COMPLETE, buildHistoryEnvelope(persisted)));
            transport.sendToUser(UserFrame.raw(conversationId, mcFrame));
        } catch (Exception e) {
            log.warn("input.request message.complete bridge failed for conv {}: {}",
                    conversationId, e.getMessage());
        }
        log.info("Persisted INPUT_REQUEST {} for conv {} (execution {})",
                persisted.getId(), conversationId, sessionId);
        return persisted;
    }

    /**
     * Orchestration terminal: map §8.5/8.6/8.8 to OutcomeStatus and apply the
     * result under the attempt row lock. resultId = executionId; digest over
     * canonical payload bytes for deterministic replay.
     *
     * <p>§22.8 aggregate settlement: after the terminal is recorded, the
     * frame's CUMULATIVE usage block settles through the accounting rule
     * (source ORCHESTRATION, settlementId derived from the terminal frame's
     * messageId — replay idempotent). Guard: only executions of THIS
     * feature's orchestration family (an interaction policy present). A
     * replayed outcome never double-charges (the settlementId dedup).
     *
     * <p>Deliberately NOT @Transactional: applyResult owns its transaction
     * boundary (exactly like the legacy InboundOrchestrationHandler). A
     * joined outer tx would be poisoned when the dedup/digest conflict throws
     * and the bridge catches it — the commit would fail with
     * UnexpectedRollbackException instead of the conflict being audited and
     * dropped.</p>
     */
    public void onOrchestrationOutcome(UUID dispatchId, UUID executionId,
                                       SessionExecution.State state, Map<String, Object> payload) {
        if (state == null || payload == null) {
            return;
        }
        OrchestrationOutcomeService.OutcomeStatus status = toOutcomeStatus(state);
        if (status == null) {
            log.warn("execution.terminal state {} cannot be mapped to an orchestration outcome", state);
            return;
        }

        OrchestrationOutcomeService.RetryDisposition disposition;
        String errorCode = null;
        if (status == OrchestrationOutcomeService.OutcomeStatus.FAILED) {
            Object error = payload.get("error");
            boolean retryable = false;
            Long retryAfterSeconds = null;
            if (error instanceof Map<?, ?> errorMap) {
                Object rb = errorMap.get("retryable");
                retryable = Boolean.TRUE.equals(rb) || "true".equals(String.valueOf(rb));
                Object ra = errorMap.get("retryAfterSeconds");
                if (ra instanceof Number n) {
                    retryAfterSeconds = n.longValue();
                }
                errorCode = String.valueOf(errorMap.get("code"));
            }
            disposition = retryable
                    ? OrchestrationOutcomeService.RetryDisposition.RETRYABLE
                    : OrchestrationOutcomeService.RetryDisposition.TERMINAL;
            // The stored attempt/task output keeps a TOP-LEVEL errorCode
            // (the 16.6 engine-tuple convention the observation surfaces
            // read); the unified 8.5 failure frame nests it under
            // error.code.
            payload.put("errorCode", errorCode);
            if (retryable && retryAfterSeconds != null) {
                payload.put("retryAfterSeconds", retryAfterSeconds);
            }
        } else {
            disposition = OrchestrationOutcomeService.RetryDisposition.NONE;
        }

        String resultDigest;
        try {
            byte[] canonical = objectMapper.writeValueAsBytes(payload);
            resultDigest = OrchestrationIds.sha256Hex(canonical);
        } catch (Exception e) {
            log.warn("Failed to compute result digest for execution {}: {}", executionId, e.getMessage());
            return;
        }

        try {
            var applied = outcomeService.applyResult(
                    dispatchId, executionId, resultDigest, status, disposition, errorCode, payload);
            log.info("execution.terminal {} for dispatch {} → {} (replay={})",
                    executionId, dispatchId, applied.status(), applied.replay());
            // §22.8 aggregate settlement — AFTER the terminal is durably
            // recorded, for TERMINAL outcomes only (PAUSED is a suspension,
            // not terminal; its later outcome re-bridges here). The
            // settlementId derives from the terminal's resultId (= the
            // executionId, applyResult's dedup key): replay-safe by the
            // usage service's settled-set dedup.
            if (status != OrchestrationOutcomeService.OutcomeStatus.PAUSED) {
                settleAggregateUsage(dispatchId, executionId, payload);
            }
        } catch (IllegalStateException conflict) {
            log.error("execution.terminal {} for dispatch {} REJECTED: {}",
                    executionId, dispatchId, conflict.getMessage());
        } catch (IllegalArgumentException unknown) {
            log.warn("execution.terminal {} for unknown dispatch {} — dropped", executionId, dispatchId);
        }
    }

    /**
     * §22.8: the ORCHESTRATION-source aggregate settlement at terminal. The
     * terminal payload's usage block is the authoritative CUMULATIVE attempt
     * usage; the accounting rule charges only the unaccounted delta (the
     * interaction subtotals already accounted ride inside it — no double
     * billing). Guards: only when the execution row exists for dispatch +
     * carries an interaction policy (THIS feature's orchestration family),
     * and only when a usage block is present. Failures never break the
     * terminal outcome (the accounting seam tolerates late reconciliation).
     *
     * <p>Settlement identity: {@code orchestration-terminal-<executionId>}
     * — the terminal replays through applyResult's resultId dedup, so a
     * replayed outcome re-settles the SAME settlementId, which the usage
     * service's settled-set dedup turns into a no-op (no double charge).</p>
     */
    private void settleAggregateUsage(UUID dispatchId, UUID executionId,
                                      Map<String, Object> payload) {
        try {
            var execution = sessionExecutionRepository.findByDispatchId(dispatchId)
                    .filter(e -> executionId.equals(e.getId()))
                    .orElse(null);
            if (execution == null || execution.getInteractionPolicy() == null) {
                return;   // not THIS feature's orchestration family
            }
            Map<String, Object> usage = usageBlockOf(payload);
            boolean known = !usage.isEmpty();
            usageService.settleUsage(executionId,
                    "orchestration-terminal-" + executionId,
                    InteractionUsageService.Source.ORCHESTRATION, null,
                    known ? usage : null, known ? "KNOWN" : "UNKNOWN");
        } catch (Exception e) {
            log.warn("Aggregate usage settlement for execution {} failed (terminal outcome "
                    + "stands): {}", executionId, e.getMessage());
        }
    }

    /** The terminal payload's usage block (§8.5 frame usage), as a token map. */
    private Map<String, Object> usageBlockOf(Map<String, Object> payload) {
        if (!(payload.get("usage") instanceof Map<?, ?> usage)) {
            return Map.of();
        }
        Map<String, Object> tokens = new LinkedHashMap<>();
        copyToken(usage, tokens, "inputTokens");
        copyToken(usage, tokens, "outputTokens");
        copyToken(usage, tokens, "totalTokens");
        if (usage.get("modelId") instanceof String modelId) {
            tokens.put("modelId", modelId);
        }
        return tokens;
    }

    private void copyToken(Map<?, ?> from, Map<String, Object> to, String key) {
        if (from.get(key) instanceof Number n) {
            to.put(key, n.longValue());
        }
    }

    /**
     * §8.7 conversation approval: the same message with NO {@code dispatchId}
     * (§8.7). Persists through the SAME seam the paused arm uses —
     * {@link ConversationService#appendApprovalRequest} — with the §8.7
     * normalized pending action (stable action/call ID, tool name, digest) in
     * the encrypted-at-rest payload marker. Expiry comes from the §8.7 frame's
     * {@code expiresAt}; when absent the profile TTL default applies (the same
     * engine-owned expiry rule the paused path enforces).
     *
     * @return the persisted APPROVAL_REQUEST row (the session's pending pair
     *         points at it), or null when the approval could not be persisted
     */
    @Transactional
    public ConversationMessage onConversationApprovalRequested(UUID sessionId, UUID agentId,
                                                ExecutionApprovalRequestedPayload payload) {
        UUID conversationId = conversationRepository.findById(sessionId)
                .map(ai.myrmec.engine.conversation.Conversation::getId)
                .orElse(null);
        // The session's refId IS the conversation id for CONVERSATION sessions;
        // resolve it defensively for a direct session-row lookup.
        if (conversationId == null) {
            conversationId = sessionRefIdOf(sessionId);
        }
        if (conversationId == null) {
            log.warn("Discarding conversation approval.requested — no conversation for session {}",
                    sessionId);
            return null;
        }
        if (payload == null) {
            log.warn("Discarding conversation approval.requested — null payload for session {}",
                    sessionId);
            return null;
        }

        Map<String, Object> marker = new LinkedHashMap<>();
        if (payload.approvalRequestId() != null) {
            marker.put("approvalRequestId", payload.approvalRequestId());
        }
        if (payload.action() != null) {
            marker.put("pendingActionId", payload.action().actionId());
            marker.put("pendingActionType", payload.action().type());
            marker.put("pendingActionRiskClass", payload.action().riskClass());
            marker.put("pendingActionSummary", payload.action().summary());
            marker.put("pendingActionDigest", payload.action().digest());
        }
        if (payload.snapshotTreeHash() != null) {
            marker.put("snapshotTreeHash", payload.snapshotTreeHash());
        }
        if (payload.stateDigest() != null) {
            marker.put("stateDigest", payload.stateDigest());
        }
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(marker);
        } catch (Exception e) {
            payloadJson = "{}";
        }

        try {
            Instant expiresAt = payload.expiresAt() != null
                    ? payload.expiresAt() : defaultConversationApprovalExpiry(sessionId);
            String actionLabel = payload.action() != null && payload.action().actionId() != null
                    ? payload.action().actionId()
                    : payload.approvalRequestId() != null
                        ? payload.approvalRequestId()
                        : "unknown";
            ConversationMessage persisted = conversationService.appendApprovalRequest(
                    conversationId, agentId,
                    "Approval required before continuing execution: " + actionLabel,
                    payloadJson, expiresAt);
            log.info("Conversation approval {} persisted for conv {} (execution {})",
                    actionLabel, conversationId, sessionId);

            // §8.7: broadcast the approval.request envelope + bridged
            // message.complete so live SSE viewers render the ApprovalCard
            // immediately (mirrors the mock and onConversationPaused). The
            // SDK omits approvalRequestId, so clientRequestId is omitted too.
            try {
                ApprovalRequestPayload broadcast = ApprovalRequestPayload.builder()
                        .conversationId(conversationId)
                        .messageId(persisted.getId())
                        .content(persisted.getContent())
                        .payloadJson(persisted.getPayloadJson())
                        .expiresAt(persisted.getExpiresAt())
                        .sequenceNo(persisted.getSequenceNo())
                        .build();
                String json = objectMapper.writeValueAsString(
                        WebSocketMessage.of(MessageType.APPROVAL_REQUEST, broadcast));
                transport.sendToUser(UserFrame.raw(conversationId, json));
            } catch (Exception e) {
                log.warn("Failed to serialise approval.request envelope for conv {}: {}",
                        conversationId, e.getMessage());
            }
            try {
                String mcFrame = objectMapper.writeValueAsString(
                        WebSocketMessage.of(MessageType.MESSAGE_COMPLETE, buildHistoryEnvelope(persisted)));
                transport.sendToUser(UserFrame.raw(conversationId, mcFrame));
            } catch (Exception e) {
                log.warn("Failed to build message.complete bridge for approval conv {}: {}",
                        conversationId, e.getMessage());
            }
            return persisted;
        } catch (Exception e) {
            log.warn("Failed to persist conversation approval.requested for conv {}: {}",
                    conversationId, e.getMessage(), e);
            return null;
        }
    }

    /** The conversation id behind a session row (refId), null when unknown. */
    private UUID sessionRefIdOf(UUID sessionId) {
        return sessionRepository.findById(sessionId)
                .map(ai.myrmec.engine.harness.runtime.session.Session::getRefId)
                .orElse(null);
    }

    /**
     * §8.7: when the approval frame carries no expiry, the engine stamps its
     * own — the serving profile's TTL, else the platform default (the paused
     * arm's rule, so both approval surfaces expire identically).
     */
    private Instant defaultConversationApprovalExpiry(UUID conversationId) {
        Long ttl = profileApprovalTtlSeconds(conversationId);
        long ttlSeconds = ttl != null && ttl > 0 ? ttl : DEFAULT_APPROVAL_TTL_SECONDS;
        return Instant.now().plusSeconds(ttlSeconds);
    }

    /**
     * Orchestration approval request: resolve the task from the dispatch and
     * persist a bounded approval payload on the WorkflowTask.
     */
    @Transactional
    public void onOrchestrationApprovalRequested(UUID dispatchId, ExecutionApprovalRequestedPayload payload) {
        if (payload == null || payload.approvalRequestId() == null) {
            log.warn("Discarding execution.approval.requested — missing identity fields");
            return;
        }
        TaskAttempt attempt = attemptRepository.findById(dispatchId).orElse(null);
        if (attempt == null) {
            log.warn("execution.approval.requested for unknown dispatch {} — dropped", dispatchId);
            return;
        }

        Map<String, Object> boundedPayload = new LinkedHashMap<>();
        boundedPayload.put("approvalRequestId", payload.approvalRequestId());
        if (payload.action() != null) {
            // Protocol 8.7 action block, nested: the decide path
            // (OrchestrationApprovalService.actionDigestOf) and the My Work
            // queue read payload.action.digest - the flat key form is a
            // legacy shape no consumer reads.
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("actionId", payload.action().actionId());
            action.put("type", payload.action().type());
            action.put("riskClass", payload.action().riskClass());
            action.put("summary", payload.action().summary());
            action.put("digest", payload.action().digest());
            boundedPayload.put("action", action);
        }
        boundedPayload.put("snapshotTreeHash", payload.snapshotTreeHash());
        boundedPayload.put("stateDigest", payload.stateDigest());
        boundedPayload.put("expiresAt", payload.expiresAt() == null ? null : payload.expiresAt().toString());

        executionApprovalService.requestApproval(
                attempt.getTask().getId(),
                "Execution approval " + payload.approvalRequestId(),
                boundedPayload,
                payload.expiresAt());
        log.info("Execution approval {} persisted for task {} (dispatch {})",
                payload.approvalRequestId(), attempt.getTask().getId(), dispatchId);
    }

    // ── helpers ────────────────────────────────────────────────────

    /** Platform default when the serving profile carries no TTL (§8.7). */
    static final long DEFAULT_APPROVAL_TTL_SECONDS = 900;

    /**
     * §8.6/§8.7: a CONVERSATION paused payload carries NO suspension block —
     * expiry is engine-owned, stamped on the approval request row from the
     * serving profile's {@code approval_request_ttl_seconds}. Orchestration
     * pauses (a suspension block present) keep the host-supplied expiry.
     *
     * @return host-supplied expiry when a suspension exists, otherwise
     *         now + TTL (profile TTL, platform default 900s when unset)
     */
    private Instant approvalExpiryOf(UUID conversationId, ExecutionPausedPayload payload) {
        if (payload.suspension() != null && payload.suspension().expiresAt() != null) {
            return payload.suspension().expiresAt();
        }
        Long ttl = profileApprovalTtlSeconds(conversationId);
        long ttlSeconds = ttl != null && ttl > 0 ? ttl : DEFAULT_APPROVAL_TTL_SECONDS;
        return Instant.now().plusSeconds(ttlSeconds);
    }

    /**
     * The serving agent's published profile TTL, or null when the conversation
     * has no pinned version, the profile is unpublished, or the TTL column is
     * null. Never throws — a lookup failure must not block the pause bridge.
     */
    private Long profileApprovalTtlSeconds(UUID conversationId) {
        try {
            UUID assistantVersionId = conversationRepository.findById(conversationId)
                    .map(Conversation::getAssistantVersionId)
                    .orElse(null);
            if (assistantVersionId == null) {
                return null;
            }
            /*
            return assistantAgentBindingRepository
                    .findByAssistantVersionIdAndRoleType(
                            assistantVersionId, AssistantAgentBinding.RoleType.PRIMARY)
                    .stream().findFirst()
                    .map(AssistantAgentBinding::getAgentProfileVersionId)
                    .flatMap(agentProfileVersionRepository::findById)
                    .map(AgentProfileVersion::getApprovalRequestTtlSeconds)
                    .map(Integer::longValue)
                    .orElse(null);
                    */
            return null; // TODO: re-enable when the profile TTL is implemented
        } catch (Exception e) {
            log.warn("Failed to resolve approval-request TTL for conv {}: {}",
                    conversationId, e.getMessage());
            return null;
        }
    }

    /**
     * Conversation failure surface (#136, §14): a failed turn must be visible
     * in the transcript, not a silent stall. Mirrors {@link #onConversationComplete}:
     * persist a SYSTEM error row → broadcast an enriched {@code message.complete}-
     * shaped envelope (NOT the raw host frame).
     */
    public void onConversationFailure(UUID conversationId, UUID teamId, UUID agentId,
                                      ExecutionFailedPayload payload) {
        if (conversationId == null) {
            return;
        }
        String code = payload == null || payload.error() == null
                || payload.error().code() == null ? "EXECUTION_FAILED" : payload.error().code();
        String message = payload == null || payload.error() == null
                || payload.error().message() == null
                ? "Execution failed." : payload.error().message();

        Map<String, Object> errorEnvelope = new LinkedHashMap<>();
        errorEnvelope.put("errorCode", code);
        errorEnvelope.put("message", message);
        if (payload != null && payload.error() != null && payload.error().category() != null) {
            errorEnvelope.put("category", payload.error().category());
        }
        if (payload != null && payload.error() != null && payload.error().retryable()) {
            errorEnvelope.put("retryable", true);
            if (payload.error().retryAfterSeconds() != null) {
                errorEnvelope.put("retryAfterSeconds", payload.error().retryAfterSeconds());
            }
        }
        String content = "Execution failed (" + code + "): " + message;
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(errorEnvelope);
        } catch (Exception e) {
            payloadJson = null;
        }

        ConversationMessage persisted;
        try {
            persisted = conversationService.appendSystemNotice(conversationId, content, payloadJson);
        } catch (Exception e) {
            log.error("Failed to persist failure notice for conv {}: {}", conversationId, e.getMessage(), e);
            return;
        }

        try {
            String mcFrame = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.MESSAGE_COMPLETE, buildHistoryEnvelope(persisted)));
            transport.sendToUser(UserFrame.raw(conversationId, mcFrame));
            log.info("Bridged execution.failed to SYSTEM row + message.complete for conv {} (seq {})",
                    conversationId, persisted.getSequenceNo());
        } catch (Exception ex) {
            log.warn("Failed to build message.complete bridge for conv {}: {}", conversationId, ex.getMessage());
        }
        log.debug("Conversation failure surface (teamId={}, agentId={})", teamId, agentId);
    }

    private Long longTokenCount(Long value) {
        return value == null ? 0L : value;
    }

    private int intTokenCount(Long value) {
        return value == null ? 0 : value.intValue();
    }

    private void recordTokenConsumption(UUID conversationId, UUID teamId, long totalTokens) {
        try {
            UUID assistantId = conversationRepository.findById(conversationId)
                    .map(Conversation::getAssistantId).orElse(null);
            if (assistantId != null) {
                quotaPolicyEngine.recordConsumption(
                        QuotaScope.SERVICE, assistantId, QuotaResourceType.TOKENS, totalTokens);
                log.debug("Recorded {} token consumption for assistant {} (conv {})",
                        totalTokens, assistantId, conversationId);
            } else if (teamId != null) {
                quotaPolicyEngine.recordConsumption(
                        QuotaScope.TEAM, teamId, QuotaResourceType.TOKENS, totalTokens);
                log.debug("Recorded {} token consumption for Team {} (conv {})",
                        totalTokens, teamId, conversationId);
            }
        } catch (Exception e) {
            log.warn("Failed to record token consumption for conv {}: {}", conversationId, e.getMessage());
        }
    }

    private Map<String, Object> buildHistoryEnvelope(ConversationMessage msg) {
        return buildHistoryEnvelope(msg, msg.getContent());
    }

    private Map<String, Object> buildHistoryEnvelope(ConversationMessage msg, String content) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("conversationId", msg.getConversationId().toString());
        payload.put("messageId", msg.getId().toString());
        payload.put("sequenceNo", msg.getSequenceNo());
        payload.put("role", msg.getRole() == null ? null : msg.getRole().name());
        payload.put("content", content);
        if (msg.getAuthorUserId() != null) {
            payload.put("authorUserId", msg.getAuthorUserId().toString());
        }
        if (msg.getAuthorAgentId() != null) {
            payload.put("authorAgentId", msg.getAuthorAgentId().toString());
        }
        if (msg.getModelCode() != null) {
            payload.put("modelCode", msg.getModelCode());
        }
        if (msg.getTokenCount() != null) {
            payload.put("tokenCount", msg.getTokenCount());
        }
        if (msg.getPayloadJson() != null) {
            payload.put("payloadJson", msg.getPayloadJson());
        }
        if (msg.getApprovalStatus() != null) {
            payload.put("approvalStatus", msg.getApprovalStatus().name());
        }
        if (msg.getApproverId() != null) {
            payload.put("approverId", msg.getApproverId().toString());
        }
        if (msg.getExpiresAt() != null) {
            payload.put("expiresAt", msg.getExpiresAt().toString());
        }
        payload.put("pinned", msg.isPinned());
        if (msg.getCreatedAt() != null) {
            payload.put("createdAt", msg.getCreatedAt().toString());
        }
        return payload;
    }

    private OrchestrationOutcomeService.OutcomeStatus toOutcomeStatus(SessionExecution.State state) {
        return switch (state) {
            case COMPLETED -> OrchestrationOutcomeService.OutcomeStatus.COMPLETED;
            case FAILED -> OrchestrationOutcomeService.OutcomeStatus.FAILED;
            case PAUSED -> OrchestrationOutcomeService.OutcomeStatus.PAUSED;
            case CANCELLED -> OrchestrationOutcomeService.OutcomeStatus.CANCELLED;
            default -> null;
        };
    }
}
