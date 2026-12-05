// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.exception.CapacityException;
import ai.myrmec.engine._system.exception.QuotaExceededException;
import ai.myrmec.engine._system.exception.ResourceInUseDetail;
import ai.myrmec.engine._system.exception.ResourceInUseException;
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
import ai.myrmec.engine.attachment.ConversationMessageAttachment;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.inference.AttachmentDeliverySplitter;
import ai.myrmec.engine.harness.runtime.inference.InferenceMessage;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.Session.PendingUserAction;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.spi.quota.QuotaDecision;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import ai.myrmec.engine.spi.quota.QuotaResourceType;
import ai.myrmec.engine.spi.quota.QuotaScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The session-level conversation dispatcher (037).
 *
 * <p>A message is NEVER accumulated and NEVER queued: every message leaves
 * the engine immediately, in exactly one frame, and the session row alone
 * decides which — {@code inFlightCount} is the entire routing state:</p>
 *
 * <pre>
 *   no live session      -> harnessRunService.start (REQUIRES_NEW: the
 *                           allocation+offer commits), then throw 503 —
 *                           the sender resends once the handshake binds
 *   PAUSED on APPROVAL   -> reject 409 — decide POST /approvals/{id} first
 *   PAUSED on INPUT      -> submitInputAnswer, then
 *                           execution.start { turn: ++, resume { turn:
 *                           pausedTurn, answer, digest } }
 *   IDLE    (count == 0) -> execution.start { turn: ++, input: [the row] }
 *   RUNNING (count >= 1) -> interaction.message { turn: running, text }
 *                           (steer — text-only by protocol; attachments or
 *                           text over 8000 chars are rejected)
 *   send failure         -> throw — the sender learns the message did not
 *                           reach the agent; the USER row stays (the
 *                           transcript is append-only). The dispatcher's
 *                           transaction rolls back with it, so the mint,
 *                           the count, and the ask answer all revert —
 *                           the retry re-runs the same arm cleanly.
 * </pre>
 *
 * <p>The turn number is the run-scoped {@code HarnessRun.messageSequenceNo}
 * (atomic increment) — it survives session re-offers, so the SDK's
 * resume/frame correlation never restarts. The count increments on every
 * start (fresh or resume), resets on the agent's terminal frame, and is
 * untouched by steering — the steered text rides the running turn's
 * context via the SDK's inbox/drain machinery.</p>
 *
 * <p>Attachment delivery (037): the fresh-turn row carries the split —
 * inline image parts (vision model, ≤4 images, ≤5MB each) plus the full
 * attachment manifest as refs. The ask-answer resume start carries no
 * input rows, so attachments on an ask answer are rejected (the ask's
 * answer is the typed text, not files).</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserMessageDispatcher {

    /** The SDK's interaction.message zod bound on the steering text. */
    private static final int STEER_TEXT_MAX = 8_000;

    private final HarnessRunRepository harnessRunRepository;
    private final HarnessRunService harnessRunService;
    private final SessionRepository sessionRepository;
    private final ConversationService conversationService;
    private final ExecutionCommandSender executionCommandSender;
    private final AttachmentDeliverySplitter attachmentDeliverySplitter;
    private final QuotaPolicyEngine quotaPolicyEngine;
    private final ObjectMapper objectMapper;

    @Value("${myrmec.host.execution-start-timeout-seconds:300}")
    private int executionStartTimeoutSeconds;

    /**
     * The dispatch outcome the controller broadcasts: the resolved ask
     * when the message auto-answered a pending INPUT (viewers' ask cards
     * collapse on the message.complete frame), null for every other arm.
     */
    public record DispatchResult(ConversationService.InputDecisionResult askAnswered) {
        public static DispatchResult none() {
            return new DispatchResult(null);
        }
    }

    /**
     * Dispatch a just-appended USER row. The caller (controller) has already
     * persisted the row and bound its attachments; this decides the frame —
     * {@code execution.start} (fresh turn or ask resume) or {@code
     * interaction.message} (steer the running turn) — and throws on every
     * failure so the sender knows the message did not reach the agent.
     *
     * <p>Quota (429) is checked on every post — a steered message is still
     * a user message consuming the team's budget — before any state
     * changes, so a blocked post leaves no trace.</p>
     *
     * @param conversationId the conversation's harness run id (1:1)
     * @param message        the just-appended USER row
     * @param attachments    the row's bound attachments (empty when none)
     * @param userId         the posting user (ask-answer audit)
     */
    @Transactional
    public DispatchResult dispatch(UUID conversationId, ConversationMessage message,
            List<ConversationMessageAttachment> attachments, UUID userId) {
        HarnessRun run = harnessRunRepository.findById(conversationId)
                .orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", conversationId));

        checkQuota(conversationId);

        Session session = liveSessionOf(run);
        if (session == null) {
            // No live occupancy: allocate + offer one (REQUIRES_NEW — the
            // allocation commits even though this dispatch then throws).
            // The offer/accept/open handshake is asynchronous, so the
            // channel cannot be bound within this request: no-queueing
            // means the message is NOT delivered now — the sender resends
            // once the handshake completes (typically sub-seconds).
            log.info("Dispatch for run {} has no live session — starting one", conversationId);
            harnessRunService.start(conversationId);
            throw new CapacityException(
                    "The agent session is starting — resend the message in a moment");
        }

        if (session.getPendingMessageId() != null) {
            return dispatchPaused(run, session, message, attachments, userId);
        }
        if (session.getInFlightCount() == 0) {
            dispatchFreshTurn(run, session, message, attachments);
            return DispatchResult.none();
        }
        dispatchSteer(run, session, message, attachments);
        return DispatchResult.none();
    }

    /**
     * PAUSED: the pending pair routes the message. A pending INPUT (the
     * ask_user tool) takes the typed text as the ask's answer and resumes
     * the paused turn; a pending APPROVAL rejects — the decision arrives
     * via its own endpoint, never as a chat message.
     */
    private DispatchResult dispatchPaused(HarnessRun run, Session session, ConversationMessage message,
            List<ConversationMessageAttachment> attachments, UUID userId) {
        if (session.getPendingUserAction() != PendingUserAction.INPUT) {
            throw new ResourceInUseException(
                    "An approval decision is pending for this conversation — "
                            + "decide it before sending new messages",
                    List.of(ResourceInUseDetail.of("APPROVAL_REQUEST", true, 1)));
        }
        if (attachments != null && !attachments.isEmpty()) {
            // The resume start carries no input rows — the ask's answer is
            // the typed text, not files.
            throw new BadRequestException(
                    "The agent asked a question; attachments cannot ride the answer — "
                            + "send them as a new message after the agent responds");
        }
        UUID conversationId = run.getId();
        UUID askMessageId = session.getPendingMessageId();
        String answer = message.getContent().trim();

        ConversationService.InputDecisionResult answered;
        try {
            answered = conversationService.submitInputAnswer(
                    conversationId, askMessageId, userId, answer);
        } catch (Exception e) {
            // Already answered / expired / wrong role — the pending pair is
            // stale. Clear it so the hot path stops routing here, and let
            // the message flow as a fresh turn.
            log.warn("Auto-answer of pending ask {} for run {} failed: {} — clearing stale pair",
                    askMessageId, conversationId, e.getMessage());
            clearPending(session);
            dispatchFreshTurn(run, session, message, attachments);
            return DispatchResult.none();
        }

        // Clear the pair, then dispatch the resume turn.
        clearPending(session);

        long pausedTurn = session.getLastTerminalTurn() == null
                ? 0L : session.getLastTerminalTurn();
        long turn = mintTurn(run.getId());
        session.setInFlightCount(session.getInFlightCount() + 1);
        sessionRepository.save(session);

        // The SDK validates resume.digest against the ask's digest (stored in
        // the INPUT_REQUEST marker under "digest"), not the whole payload JSON.
        String digest = inputDigestOf(answered.request());
        ExecutionStartPayload.Resume resume = new ExecutionStartPayload.Resume(
                pausedTurn, null, null,
                new ExecutionStartPayload.AskAnswer("text", null, answer),
                digest);
        ExecutionStartPayload payload = new ExecutionStartPayload(
                turn,
                new ExecutionStartPayload.Input(List.of(), null),
                Instant.now().plusSeconds(executionStartTimeoutSeconds),
                resume);
        boolean sent = executionCommandSender.sendExecutionStart(session.getId(), payload);
        if (!sent) {
            // No-queueing: the resume start did not reach the agent. The
            // throw rolls back the answer + pair clear + mint + count —
            // the ask returns to PENDING and the sender's retry re-answers.
            throw new CapacityException(
                    "The agent's channel is unavailable right now — the answer was not "
                            + "delivered; retry");
        }
        log.info("Resumed paused turn {} for run {} as turn {} (ask {})",
                pausedTurn, conversationId, turn, askMessageId);
        return new DispatchResult(answered);
    }

    /**
     * IDLE: mint the next run-scoped turn, mark it in flight, and send
     * {@code execution.start} with the new row as the turn's input — the
     * row carries the attachment delivery split (inline image parts for a
     * vision model within the caps, plus the full manifest as refs). An
     * unbound channel is a delivery failure (no-queueing): the throw
     * rolls back the mint + count, and the sender retries.
     */
    private void dispatchFreshTurn(HarnessRun run, Session session, ConversationMessage message,
            List<ConversationMessageAttachment> attachments) {
        long turn = mintTurn(run.getId());
        session.setInFlightCount(session.getInFlightCount() + 1);
        sessionRepository.save(session);

        InferenceMessage inferenceMessage = toInferenceMessage(run, message, attachments);
        ExecutionStartPayload payload = new ExecutionStartPayload(
                turn,
                new ExecutionStartPayload.Input(List.of(inferenceMessage), null),
                Instant.now().plusSeconds(executionStartTimeoutSeconds),
                null);
        boolean sent = executionCommandSender.sendExecutionStart(session.getId(), payload);
        if (!sent) {
            // No-queueing: the start did not reach the agent. The throw
            // rolls back the mint + count — the retry mints a fresh turn.
            throw new CapacityException(
                    "The agent's channel is unavailable right now — the message was not "
                            + "delivered; retry");
        }
        log.info("Dispatched turn {} for run {}", turn, run.getId());
    }

    /**
     * RUNNING: steer — the message rides the running turn as {@code
     * interaction.message}; the SDK's inbox drains it into the model at the
     * next safe point. Text-only by protocol (the schema has no parts or
     * attachments arms), so attachment-bearing or over-length messages are
     * rejected rather than silently stripped. The count is untouched: the
     * steered text belongs to the turn already in flight.
     */
    private void dispatchSteer(HarnessRun run, Session session, ConversationMessage message,
            List<ConversationMessageAttachment> attachments) {
        if (attachments != null && !attachments.isEmpty()) {
            throw new BadRequestException(
                    "The agent is working on your earlier message; attachments cannot ride a "
                            + "steering message — resend them after the agent responds");
        }
        String text = message.getContent();
        if (text != null && text.length() > STEER_TEXT_MAX) {
            throw new BadRequestException(
                    "The agent is working on your earlier message; steering text is limited to "
                            + STEER_TEXT_MAX + " characters — resend after the agent responds");
        }
        // The running turn is the last minted run-scoped turn (the count is
        // only ever non-zero alongside a mint).
        long runningTurn = run.getMessageSequenceNo();
        boolean sent = executionCommandSender.sendInteractionMessage(
                session.getId(), runningTurn, text);
        if (!sent) {
            // No queueing for steering: without a bound channel there is no
            // running turn to drain the text into. The sender retries.
            throw new CapacityException(
                    "The agent's channel is unavailable right now — the message was not "
                            + "delivered; retry");
        }
        log.info("Steered running turn {} for run {} (interaction.message)",
                runningTurn, run.getId());
    }

    /**
     * Phase 8c pre-flight quota check (429), ported from the legacy
     * dispatcher: charge 0 tokens (the LLM hasn't run yet) and rely on
     * prior consumption to drive the block. When the conversation has a
     * pinned assistant, check at SERVICE scope (scopeId = assistantId) —
     * {@code check} internally walks SERVICE→Team→GROUP→ORG and returns
     * the most restrictive decision; otherwise fall back to Team scope
     * (scopeId = teamId). Checked on every post, steers included.
     */
    private void checkQuota(UUID conversationId) {
        Conversation conversation = conversationService.findById(conversationId);
        UUID teamId = conversation.getTeamId();
        UUID assistantId = conversation.getAssistantId();
        if (teamId == null && assistantId == null) {
            return;
        }
        QuotaDecision decision;
        UUID effectiveScopeId;
        if (assistantId != null) {
            decision = quotaPolicyEngine.check(
                    QuotaScope.SERVICE, assistantId, QuotaResourceType.TOKENS, 0L);
            effectiveScopeId = assistantId;
        } else {
            decision = quotaPolicyEngine.check(
                    QuotaScope.TEAM, teamId, QuotaResourceType.TOKENS, 0L);
            effectiveScopeId = teamId;
        }
        if (decision.isBlocked()) {
            log.warn("Conversation message blocked by quota -- conv {} scopeId {} (used {} of {})",
                    conversationId, effectiveScopeId,
                    decision.getConsumedAmount(), decision.getLimitAmount());
            throw new QuotaExceededException(
                    decision.getScopeHit() != null ? decision.getScopeHit() : QuotaScope.TEAM,
                    effectiveScopeId,
                    QuotaResourceType.TOKENS,
                    decision.getLimitAmount(),
                    decision.getConsumedAmount());
        }
    }

    /**
     * Require a live session for the conversation, else 409. A conversation
     * is created then explicitly {@code start}ed; user messages are only
     * legal once a session exists (create/start are the two explicit ops).
     * The row is NOT persisted when this throws — the client must start
     * first.
     *
     * @return the live session's id (to stamp onto the appended row)
     */
    @Transactional(readOnly = true)
    public UUID requireLiveSession(UUID conversationId) {
        HarnessRun run = harnessRunRepository.findById(conversationId)
                .orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", conversationId));
        Session session = liveSessionOf(run);
        if (session == null) {
            throw new ResourceInUseException(
                    "The conversation has no open agent session — start it before sending messages",
                    List.of(ResourceInUseDetail.of("SESSION", true, 1)));
        }
        return session.getId();
    }

    /**
     * The run's live session, null when there is none. A session is live
     * when it exists, is the run's current session, and has not been
     * closed (the idle lease / host loss close it; the run's pointer is
     * the truth for "which session is mine").
     */
    private Session liveSessionOf(HarnessRun run) {
        if (run.getCurrentSessionId() == null) {
            return null;
        }
        Session session = sessionRepository.findById(run.getCurrentSessionId()).orElse(null);
        if (session == null) {
            return null;
        }
        return "CLOSED".equals(session.getAllocationState()) ? null : session;
    }

    /**
     * Atomically mint the next run-scoped turn number. The bulk UPDATE is
     * the atomic reservation; the follow-up read returns the NEW value.
     */
    private long mintTurn(UUID runId) {
        harnessRunRepository.incrementMessageSequenceNo(runId);
        return harnessRunRepository.findMessageSequenceNoById(runId).orElse(0L);
    }

    /**
     * The row as a wire message, with the attachment delivery split: the
     * verbatim text as {@code content}, inline image parts (vision model,
     * within the caps) as {@code parts}, and ALL of the row's attachments
     * as the {@code attachments} manifest (inline ones flagged).
     */
    private InferenceMessage toInferenceMessage(HarnessRun run, ConversationMessage row,
            List<ConversationMessageAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return new InferenceMessage("user", row.getId().toString(), row.getContent(),
                    null, null);
        }
        AttachmentDeliverySplitter.Split split = attachmentDeliverySplitter.split(
                attachments, visionModelOf(run));
        return new InferenceMessage("user", row.getId().toString(), row.getContent(),
                split.parts().isEmpty() ? null : split.parts(),
                split.refs().isEmpty() ? null : split.refs());
    }

    /**
     * Whether the session's primary model declares vision support — the
     * run's stored snapshot carries the primary model's parameters, and
     * the mock's rule is {@code parameters.vision === true}.
     */
    private boolean visionModelOf(HarnessRun run) {
        try {
            SessionOpenPayload snapshot = harnessRunService.readSnapshot(run.getId());
            String primaryModel = snapshot.profile().primaryModel();
            if (primaryModel == null) {
                return false;
            }
            SessionOpenPayload.ModelSpec spec = snapshot.profile().models().get(primaryModel);
            if (spec == null || spec.parameters() == null) {
                return false;
            }
            return Boolean.TRUE.equals(spec.parameters().get("vision"));
        } catch (Exception e) {
            // A snapshot read failure must not fail the dispatch — degrade
            // to the ref lane (no inline parts).
            log.warn("Vision resolution failed for run {}: {} — degrading to attachment refs",
                    run.getId(), e.getMessage());
            return false;
        }
    }

    private void clearPending(Session session) {
        session.setPendingMessageId(null);
        session.setPendingUserAction(null);
        sessionRepository.save(session);
    }

    /**
     * Decide a pending approval AND resume the agent — all-or-nothing.
     *
     * <p>The human decision is persisted ({@link ConversationService#submitApprovalDecision})
     * and the {@code execution.start.resume} is dispatched inside a single
     * transaction. There are no retries: if the resume start cannot reach the
     * agent the whole thing rolls back, the APPROVAL_REQUEST stays PENDING,
     * and the decider can retry once the session is reachable again. The
     * decision binds to the durable {@code messageId} + {@code pendingActionDigest}
     * (read from the persisted APPROVAL_REQUEST marker), NOT the session's
     * transient {@code pendingMessageId} pair — that pair is migrated across
     * session replacement and must not be the resume authority.</p>
     *
     * <p>A closed / missing live session is a hard 409: the decision is not
     * persisted — the client must {@code start} the conversation (which
     * migrates the pending pair to the fresh session) and re-submit.</p>
     *
     * @param conversationId the conversation's harness run id (1:1)
     * @param messageId      the APPROVAL_REQUEST row id (durable resume key)
     * @param userId         the decider
     * @param decision       APPROVED or REJECTED
     * @param comment        the human's optional comment (sent on reject)
     * @return the persisted decision + response rows
     */
    @Transactional
    public ConversationService.ApprovalDecisionResult decideApproval(
            UUID conversationId, UUID messageId, UUID userId,
            ConversationMessage.ApprovalStatus decision, String comment) {
        HarnessRun run = harnessRunRepository.findById(conversationId)
                .orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", conversationId));
        Session session = liveSessionOf(run);
        if (session == null) {
            throw new ResourceInUseException(
                    "The conversation has no open agent session — start it, then decide the approval",
                    List.of(ResourceInUseDetail.of("SESSION", true, 1)));
        }

        ConversationService.ApprovalDecisionResult result = conversationService.submitApprovalDecision(
                conversationId, messageId, userId, decision, comment);

        clearPending(session);

        long turn = mintTurn(run.getId());
        session.setInFlightCount(session.getInFlightCount() + 1);
        sessionRepository.save(session);

        String decisionStr = decision == ConversationMessage.ApprovalStatus.APPROVED
                ? "approve" : "reject";
        String digest = pendingActionDigestOf(result.request());
        // The SDK binds the resume via `digest` + `decision`, not `turn`; the
        // resume.turn field is schema-required but ignored (a placeholder).
        ExecutionStartPayload.Resume resume = new ExecutionStartPayload.Resume(
                0L, decisionStr, comment, null, digest);
        ExecutionStartPayload payload = new ExecutionStartPayload(
                turn,
                new ExecutionStartPayload.Input(List.of(), null),
                Instant.now().plusSeconds(executionStartTimeoutSeconds),
                resume);
        boolean sent = executionCommandSender.sendExecutionStart(session.getId(), payload);
        if (!sent) {
            // No-queueing: the resume start did not reach the agent. The throw
            // rolls back the decision persistence + pair clear + mint + count —
            // the approval stays PENDING and can be re-decided once reachable.
            throw new CapacityException(
                    "The agent's channel is unavailable right now — the approval decision was "
                            + "not delivered; retry");
        }
        log.info("Decided approval {} for run {} as turn {} (decision {})",
                messageId, conversationId, turn, decisionStr);
        return result;
    }

    /**
     * Persist a pending ask's answer AND resume the paused agent — all-or-nothing.
     *
     * <p>Mirrors the composer-text path ({@link #dispatchPaused}) but is the
     * card-answer route's dispatcher: the answer arrives via
     * {@code POST /inputs/{messageId}/answer} (an option selection, typed
     * text, or a dismissal) rather than as a chat message. The answer is
     * persisted ({@link ConversationService#submitInputAnswer}) and the
     * {@code execution.start.resume} is dispatched inside a single transaction.
     * The resume binds to the durable {@code messageId} + the ask's digest
     * (read from the INPUT_REQUEST marker under {@code digest}).</p>
     *
     * @param conversationId the conversation's harness run id (1:1)
     * @param messageId      the INPUT_REQUEST row id
     * @param userId         the answerer
     * @param kind           the answer kind: "options" | "text" | "dismissed"
     * @param ids            the selected option ids (kind=options)
     * @param text           the typed answer (kind=text)
     * @param display        the resolved display form for the INPUT_RESPONSE row
     * @return the persisted answer + response rows
     */
    @Transactional
    public ConversationService.InputDecisionResult resumeAsk(
            UUID conversationId, UUID messageId, UUID userId,
            String kind, java.util.List<String> ids, String text, String display) {
        HarnessRun run = harnessRunRepository.findById(conversationId)
                .orElseThrow(() -> ResourceNotFoundException.of("HarnessRun", conversationId));
        Session session = liveSessionOf(run);
        if (session == null) {
            throw new ResourceInUseException(
                    "The conversation has no open agent session — start it, then answer the question",
                    List.of(ResourceInUseDetail.of("SESSION", true, 1)));
        }

        ConversationService.InputDecisionResult result =
                conversationService.submitInputAnswer(conversationId, messageId, userId, display);

        clearPending(session);

        long turn = mintTurn(run.getId());
        session.setInFlightCount(session.getInFlightCount() + 1);
        sessionRepository.save(session);

        String digest = inputDigestOf(result.request());
        ExecutionStartPayload.Resume resume = new ExecutionStartPayload.Resume(
                0L, null, null,
                new ExecutionStartPayload.AskAnswer(kind, ids, text),
                digest);
        ExecutionStartPayload payload = new ExecutionStartPayload(
                turn,
                new ExecutionStartPayload.Input(List.of(), null),
                Instant.now().plusSeconds(executionStartTimeoutSeconds),
                resume);
        boolean sent = executionCommandSender.sendExecutionStart(session.getId(), payload);
        if (!sent) {
            // No-queueing: the resume start did not reach the agent. The throw
            // rolls back the answer + pair clear + mint + count — the ask
            // returns to PENDING and the answer can be re-applied once reachable.
            throw new CapacityException(
                    "The agent's channel is unavailable right now — the answer was not "
                            + "delivered; retry");
        }
        log.info("Resumed ask {} for run {} as turn {} (answer {})",
                messageId, conversationId, turn, kind);
        return result;
    }

    /** Extract the ask's resume digest from the INPUT_REQUEST marker JSON. */
    private String inputDigestOf(ConversationMessage request) {
        String payloadJson = request.getPayloadJson();
        if (payloadJson == null || payloadJson.isBlank()) {
            return null;
        }
        try {
            var node = objectMapper.readTree(payloadJson);
            var digest = node.get("digest");
            return digest != null && digest.isTextual() ? digest.asText() : null;
        } catch (Exception e) {
            log.debug("Failed to parse input marker for request {}: {}",
                    request.getId(), e.getMessage());
            return null;
        }
    }

    /** Extract the approval's resume digest from the APPROVAL_REQUEST marker JSON. */
    private String pendingActionDigestOf(ConversationMessage request) {
        String payloadJson = request.getPayloadJson();
        if (payloadJson == null || payloadJson.isBlank()) {
            return null;
        }
        try {
            var node = objectMapper.readTree(payloadJson);
            var digest = node.get("pendingActionDigest");
            return digest != null && digest.isTextual() ? digest.asText() : null;
        } catch (Exception e) {
            log.debug("Failed to parse approval marker for request {}: {}",
                    request.getId(), e.getMessage());
            return null;
        }
    }
}
