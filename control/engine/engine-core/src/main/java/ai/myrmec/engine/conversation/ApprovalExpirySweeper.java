package ai.myrmec.engine.conversation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._protocol.payload.ApprovalDecisionPayload;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessageRepository;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Phase 7e — flips APPROVAL_REQUEST rows past their {@code expiresAt}
 * from PENDING to EXPIRED in a dedicated transaction per row, then
 * dispatches an {@code approval.decision} frame (with
 * {@code decision = EXPIRED}) so the agent SDK's pending future wakes
 * up.
 *
 * <p>The 7a {@code submitApprovalDecision} path raises a runtime
 * exception when a human tries to decide a past-expiry request — that
 * rollback means the EXPIRED status is never durably written through
 * the REST surface. The sweeper is the *authoritative* writer of the
 * EXPIRED state; once a row has been swept the SDK can no longer be
 * surprised by a late human decision (the row is no longer PENDING).</p>
 *
 * <p>Unified protocol (P6-T6): the agent-side {@code approval.decision}
 * push is gone with the conversation wire — pause is terminal (§8.6);
 * a swept row is durable EXPIRED and the next user turn re-offers a
 * fresh session with {@code conversationContinuation}. Only the UI
 * badge broadcast (SSE) survives here.</p>
 *
 * <p>Each row is processed in its own {@link Propagation#REQUIRES_NEW}
 * transaction so a transient failure (DB hiccup, serialisation error
 * during broadcast) on one row never aborts the whole sweep.</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ApprovalExpirySweeper {

    private final ConversationMessageRepository messageRepository;
    private final MessageTransport transport;
    private final ObjectMapper objectMapper;
    // HITL slice B: the orchestration-review sweep (§17.4/§16.6).
    private final ai.myrmec.engine.workflow.WorkflowTaskRepository workflowTaskRepository;
    private final ai.myrmec.engine.workflow.OrchestrationApprovalService orchestrationApprovalService;

    /** Disabled by default in tests that don't want timing pressure. */
    @Value("${myrmec.hitl.expiry-sweeper.enabled:true}")
    private boolean enabled;

    /**
     * Pulled from configuration so tests can override to a tight cadence
     * without waiting a full minute. Production default is 60s.
     */
    @Scheduled(fixedRateString = "${myrmec.hitl.expiry-sweeper.interval-ms:60000}")
    public void sweep() {
        if (!enabled) {
            return;
        }
        sweepConversationApprovals();
        // §17.4/§16.6 (HITL slice B): orchestration-review tasks past
        // their approval expiry apply the terminal APPROVAL_EXPIRED
        // tuple through the orchestration-aware decide path.
        try {
            sweepOrchestrationReviews();
        } catch (Exception e) {
            log.warn("Orchestration-review sweep failed: {}", e.getMessage(), e);
        }
    }

    /**
     * §17.4/§16.6: sweep {@code pauseState=ORCH_REVIEW} tasks whose
     * {@code approval_expires_at} has passed — each applies the terminal
     * {@code APPROVAL_EXPIRED} tuple (task COMPLETED/FAILURE, request
     * FAILED, no continuation attempt, workspace release). Per-row
     * failures never block the rest.
     */
    private void sweepOrchestrationReviews() {
        Instant cutoff = Instant.now();
        List<ai.myrmec.engine.workflow.WorkflowTask> due;
        try {
            due = workflowTaskRepository
                    .findByPauseStateAndApprovalExpiresAtBefore("ORCH_REVIEW", cutoff);
        } catch (Exception e) {
            log.warn("Orchestration-review sweep query failed: {}", e.getMessage(), e);
            return;
        }
        for (ai.myrmec.engine.workflow.WorkflowTask task : due) {
            if (!"PENDING".equals(task.getApprovalStatus())) {
                continue; // already decided
            }
            try {
                orchestrationApprovalService.expire(task.getId());
                log.info("Orchestration approval for task {} expired by sweeper", task.getId());
            } catch (Exception e) {
                log.warn("Failed to expire orchestration approval for task {}: {}",
                        task.getId(), e.getMessage(), e);
            }
        }
    }

    private void sweepConversationApprovals() {
        Instant cutoff = Instant.now();
        List<ConversationMessage> due;
        try {
            due = messageRepository.findByRoleAndApprovalStatusAndExpiresAtBefore(
                    ConversationMessage.Role.APPROVAL_REQUEST,
                    ConversationMessage.ApprovalStatus.PENDING,
                    cutoff);
        } catch (Exception e) {
            log.warn("Expiry sweeper query failed: {}", e.getMessage(), e);
            return;
        }
        if (due.isEmpty()) {
            return;
        }
        log.debug("Expiry sweeper found {} PENDING approval(s) past cutoff {}", due.size(), cutoff);
        for (ConversationMessage row : due) {
            try {
                expireOne(row.getId());
            } catch (Exception e) {
                log.warn("Failed to expire approval {}: {}", row.getId(), e.getMessage(), e);
            }
        }
    }

    /**
     * Marks one approval row EXPIRED + broadcasts the decision envelope to
     * the chat UI (SSE) so the badge flips without a manual refresh. Each
     * call runs in its own transaction so a single broken row never blocks
     * the rest.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void expireOne(UUID messageId) {
        ConversationMessage row = messageRepository.findById(messageId).orElse(null);
        if (row == null
                || row.getRole() != ConversationMessage.Role.APPROVAL_REQUEST
                || row.getApprovalStatus() != ConversationMessage.ApprovalStatus.PENDING) {
            // Row vanished or someone decided between the query and the
            // per-row transaction — nothing to do.
            return;
        }
        row.setApprovalStatus(ConversationMessage.ApprovalStatus.EXPIRED);
        messageRepository.save(row);
        log.info("Approval {} on conv {} expired by sweeper",
                row.getId(), row.getConversationId());

        // Broadcast a decision envelope so the chat UI flips the badge
        // without a manual refresh. The clientRequestId is recovered from
        // the request row's payloadJson — the chat UI keys its pending-approval
        // widget off it (engine→UI SSE only; the agent-side push is gone
        // with the legacy wire, §8.6 pause-is-terminal).
        ApprovalDecisionPayload payload = ApprovalDecisionPayload.builder()
                .conversationId(row.getConversationId())
                .requestMessageId(row.getId())
                .clientRequestId(extractClientRequestId(row))
                .decision(ConversationMessage.ApprovalStatus.EXPIRED.name())
                .build();
        try {
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.APPROVAL_DECISION, payload));
            transport.sendToUser(UserFrame.raw(row.getConversationId(), json));
        } catch (Exception e) {
            log.warn("Expiry broadcast for approval {} failed: {}", row.getId(), e.getMessage());
        }
    }

    /**
     * UI-envelope helper: the agent SDK stamps a top-level
     * {@code "clientRequestId"} key into the payloadJson when it calls
     * {@code ctx.request_approval}; the chat UI's pending-approval widget
     * keys off it on the SSE broadcast. (The agent-side push that also
     * consumed this is gone with the legacy wire.)
     */
    private UUID extractClientRequestId(ConversationMessage row) {
        String json = row.getPayloadJson();
        if (json == null || json.isBlank()) {
            return null;
        }
        String key = "\"clientRequestId\"";
        int idx = json.indexOf(key);
        if (idx < 0) {
            return null;
        }
        int colon = json.indexOf(':', idx + key.length());
        if (colon < 0) {
            return null;
        }
        int firstQuote = json.indexOf('"', colon + 1);
        if (firstQuote < 0) {
            return null;
        }
        int closingQuote = json.indexOf('"', firstQuote + 1);
        if (closingQuote < 0) {
            return null;
        }
        try {
            return UUID.fromString(json.substring(firstQuote + 1, closingQuote));
        } catch (IllegalArgumentException e) {
            log.debug("Approval request {} has clientRequestId that is not a UUID: {}",
                    row.getId(), json.substring(firstQuote + 1, closingQuote));
            return null;
        }
    }
}
