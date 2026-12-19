// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workflow;

import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.SessionPolicyService;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import ai.myrmec.engine.spi.quota.QuotaResourceType;
import ai.myrmec.engine.spi.quota.QuotaScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable sink for Agent {@code execution.event} frames on CONVERSATION
 * executions (#139, protocol §8.4/§12.3). Persists the full §8.4 union as
 * {@code execution_events} rows with {@code kind=CONVERSATION}
 * ({@code task_id}/{@code attempt_id} null — conversations have no
 * orchestration attempt tuple), deduped by the Agent's deterministic
 * {@code eventId} ({@code source_event_id}) so the at-least-once §12.3
 * resend never double-inserts.
 *
 * <p>Correlation validates the {@code executionId} against the
 * {@code session_executions} row (the execution knows its session, the
 * session its conversation + Team) — NOT against an attempt.
 * TOKEN_USAGE events additionally feed
 * {@link QuotaPolicyEngine#recordConsumption} per call, so conversation
 * quota attribution no longer depends only on the terminal
 * {@code usage} block.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConversationEventIngestionService {

    private final ExecutionEventRepository eventRepository;
    private final SessionExecutionRepository executionRepository;
    private final SessionRepository sessionRepository;
    private final ConversationRepository conversationRepository;
    private final QuotaPolicyEngine quotaPolicyEngine;
    /** §8.7 (A4): usage advance triggers the tighten-only policy update. */
    private final SessionPolicyService sessionPolicyService;

    public enum IngestResult {
        /** New row inserted; the caller should ack. */
        INSERTED,
        /** Replay of a known {@code source_event_id}; nothing persisted; the caller should ack. */
        REPLAY
    }

    /**
     * Ingest one §8.4 event frame from a conversation execution.
     *
     * @param executionId the CONVERSATION session-execution the event belongs to
     * @param payload     the §8.4 event payload (eventId, eventType, occurredAt, data)
     * @return the outcome of ingestion
     * @throws IllegalArgumentException when the execution is unknown or not a conversation execution
     * @throws IllegalStateException    when a replay carries a conflicting payload
     */
    @Transactional
    public IngestResult ingest(UUID executionId, ExecutionEventPayload payload) {
        if (payload == null || payload.eventId() == null) {
            throw new IllegalArgumentException("execution.event requires an eventId");
        }

        // Correlation: validate against the execution row (NOT the
        // orchestration attempt tuple — conversations have neither task
        // nor attempt).
        SessionExecution execution = executionRepository.findById(executionId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown execution: " + executionId));
        if (!"CONVERSATION".equals(execution.getServiceType())) {
            throw new IllegalArgumentException(
                    "Execution " + executionId + " is not a conversation execution");
        }
        Session sess = sessionRepository.findById(execution.getSessionId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Execution " + executionId + " has no session row"));

        IngestResult result = doIngest(sess, payload);
        if (result == IngestResult.INSERTED
                && EventType.parse(eventTypeOf(payload.eventType())) == EventType.TOKEN_USAGE) {
            notifyPolicyProducer(executionId, payload.data());
        }
        return result;
    }

    /**
     * 037 session-keyed ingestion: the conversation path no longer creates
     * execution rows, so the session row is the correlation root. Same durable
     * semantics as the execution-keyed variant (dedup by {@code sourceEventId},
     * TOKEN_USAGE quota attribution); the §8.7 policy-producer notification is
     * skipped until the producer is re-keyed by session (TODO 037).
     */
    @Transactional
    public IngestResult ingest(Session session, ExecutionEventPayload payload) {
        if (payload == null || payload.eventId() == null) {
            throw new IllegalArgumentException("execution.event requires an eventId");
        }
        if (ExecutionEventDurability.isEphemeral(payload.eventType())) {
            throw new IllegalArgumentException(
                    "Ephemeral event must not be persisted: " + payload.eventType());
        }
        return doIngest(session, payload);
    }

    /** The shared durable persist + dedup + quota attribution. */
    private IngestResult doIngest(Session sess, ExecutionEventPayload payload) {
        UUID sourceEventId = payload.eventId();

        // Idempotency: an existing row with the same source event is a replay…
        var existing = eventRepository.findBySourceEventId(sourceEventId);
        if (existing.isPresent()) {
            ExecutionEvent row = existing.get();
            if (samePayload(row, payload)) {
                return IngestResult.REPLAY;
            }
            log.warn("Conflicting duplicate conversation event {} — rejecting", sourceEventId);
            throw new IllegalStateException(
                    "Conflicting duplicate conversation event: " + sourceEventId);
        }

        ExecutionEvent event = new ExecutionEvent();
        event.setTaskId(null);
        event.setAttemptId(null);
        event.setKind("CONVERSATION");
        event.setSource(LogSource.AGENT);
        event.setSourceEventId(sourceEventId);
        event.setMessage(eventTypeOf(payload.eventType()));
        event.setData(payload.data());
        event.setCreatedAt(payload.occurredAt() != null ? payload.occurredAt() : Instant.now());
        event.setEventType(mapEventType(eventTypeOf(payload.eventType()), event));
        eventRepository.save(event);

        if (event.getEventType() == EventType.TOKEN_USAGE) {
            attributeUsage(sess, payload.data());
        }
        return IngestResult.INSERTED;
    }

    /**
     * §8.7 (A4): a recorded usage advance may emit execution.policy.update —
     * the producer throttles to one frame per accounting batch internally.
     * The §8.4 usage envelope is metadata-only today (orchestration function
     * calls are not carried on conversation events; token totals are), so the
     * function-call axis stays 0 on conversation sessions.
     */
    private void notifyPolicyProducer(UUID executionId, Map<String, Object> data) {
        try {
            long total = tokenCount(data);
            if (total > 0) {
                sessionPolicyService.onUsageRecorded(executionId, 0L, total);
            }
        } catch (Exception e) {
            // The enforcement channel must never break event ingestion.
            log.warn("Policy-update notification failed for execution {}: {}", executionId, e.getMessage());
        }
    }

    /** Tolerant event-type mapping: unknown §8.4 values persist as LOG with a note in data. */
    private EventType mapEventType(String eventType, ExecutionEvent event) {
        EventType mapped = conversationEventType(eventType);
        if (mapped != null) {
            return mapped;
        }
        mapped = EventType.parse(eventType);
        if (mapped != null) {
            return mapped;
        }
        log.warn("Unknown conversation eventType '{}' for event {} — persisting as LOG",
                eventType, event.getSourceEventId());
        Map<String, Object> data = new LinkedHashMap<>();
        if (event.getData() != null) {
            data.putAll(event.getData());
        }
        data.put("unknownEventType", eventType);
        event.setData(data);
        return EventType.LOG;
    }

    /**
     * Map the SDK's conversation event vocabulary (§8.4) onto the canonical
     * {@link EventType} categories. The SDK emits observability names
     * ({@code MODEL_STARTED}, {@code TOOL_COMPLETED}, {@code MODEL_USAGE}, …)
     * that are not part of the legacy workflow {@code EventType} union, so
     * they are recognized here and persisted under a meaningful category
     * instead of spamming the "unknown eventType" warning. Returns {@code null}
     * for values outside the known SDK vocabulary (the caller falls back to
     * the tolerant LOG mapping with the warning).
     *
     * <p>{@code TOOL_STARTED} maps to {@code TOOL_CALL}; the tool outcomes
     * ({@code TOOL_COMPLETED}/{@code TOOL_BLOCKED}) to {@code TOOL_RESULT};
     * the remaining observational events (including {@code MODEL_USAGE}, whose
     * per-call tokens are NOT attributed to quota here — the terminal usage
     * block owns that to avoid double-counting) to {@code LOG}.</p>
     */
    private static EventType conversationEventType(String eventType) {
        if (eventType == null) {
            return null;
        }
        return switch (eventType) {
            case "TOOL_STARTED" -> EventType.TOOL_CALL;
            case "TOOL_COMPLETED", "TOOL_BLOCKED" -> EventType.TOOL_RESULT;
            case "MODEL_STARTED", "MODEL_ERROR", "MODEL_RETRY", "MODEL_USAGE",
                 "TOOL_OUTPUT", "TODOS_UPDATED", "CONVERSATION_COMPACTED",
                 "CONTROL_STATE", "USER_MESSAGE_SENT",
                 "ORCHESTRATION_FUNCTION_STARTED", "ORCHESTRATION_FUNCTION_COMPLETED"
                    -> EventType.LOG;
            default -> null;
        };
    }

    /** The eventType string is kept as the message so ORCHESTRATION-shaped types aren't lost. */
    private String eventTypeOf(String eventType) {
        return eventType == null ? "LOG" : eventType;
    }

    /**
     * §12.3-adjacent usage attribution: a TOKEN_USAGE event feeds the
     * existing quota seam per call. The conversation is the session's
     * {@code refId}; the session row owns {@code teamId}.
     */
    private void attributeUsage(Session sess, Map<String, Object> data) {
        long tokens = tokenCount(data);
        if (tokens <= 0) {
            return;
        }
        try {
            UUID assistantId = assistantOf(sess.getRefId()).orElse(null);
            if (assistantId != null) {
                quotaPolicyEngine.recordConsumption(
                        QuotaScope.SERVICE, assistantId, QuotaResourceType.TOKENS, tokens);
                log.debug("Attributed {} token consumption to assistant {} (conversation {})",
                        tokens, assistantId, sess.getRefId());
            } else {
                quotaPolicyEngine.recordConsumption(
                        QuotaScope.TEAM, sess.getTeamId(), QuotaResourceType.TOKENS, tokens);
                log.debug("Attributed {} token consumption to Team {} (conversation {})",
                        tokens, sess.getTeamId(), sess.getRefId());
            }
        } catch (Exception e) {
            log.warn("Failed to attribute token usage for conversation {}: {}",
                    sess.getRefId(), e.getMessage());
        }
    }

    /**
     * Resolve the conversation's serving assistant id (the SERVICE-scope
     * attribution key). Conversations carry the assistant pin directly.
     */
    private Optional<UUID> assistantOf(UUID conversationId) {
        try {
            return conversationRepository.findById(conversationId)
                    .map(ai.myrmec.engine.conversation.Conversation::getAssistantId)
                    .filter(java.util.Objects::nonNull);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * The §8.4 TOKEN_USAGE data shape, plus the SDK's MODEL_USAGE variant.
     * Accepts both the legacy workflow keys ({@code totalTokens},
     * {@code promptTokens}, {@code completionTokens}) and the SDK's
     * conversation keys ({@code inputTokens}, {@code outputTokens}).
     */
    static long tokenCount(Map<String, Object> data) {
        if (data == null) {
            return 0L;
        }
        Object total = data.get("totalTokens");
        if (total instanceof Number n && n.longValue() > 0) {
            return n.longValue();
        }
        long legacy = longOf(data.get("promptTokens")) + longOf(data.get("completionTokens"));
        if (legacy > 0) {
            return legacy;
        }
        return longOf(data.get("inputTokens")) + longOf(data.get("outputTokens"));
    }

    private static long longOf(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private boolean samePayload(ExecutionEvent row, ExecutionEventPayload payload) {
        if (!java.util.Objects.equals(row.getMessage(), eventTypeOf(payload.eventType()))) {
            return false;
        }
        Map<String, Object> stored = row.getData() == null ? Map.of() : row.getData();
        Map<String, Object> incoming = payload.data() == null ? Map.of() : payload.data();
        return java.util.Objects.equals(stored, incoming);
    }
}