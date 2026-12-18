package ai.myrmec.engine._controllers.conversation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._system.security.CurrentUser;
import ai.myrmec.engine.attachment.ConversationMessageAttachment;
import ai.myrmec.engine.conversation.AgentAvailabilityResponse;
import ai.myrmec.engine.conversation.ApprovalDecisionDispatcher;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.ConversationSummaryService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.conversation.MessageContentService;
import ai.myrmec.engine.conversation.dispatch.ConversationTurnDispatcher;
import ai.myrmec.engine.conversation.dto.ApprovalDecisionRequest;
import ai.myrmec.engine.conversation.dto.ConversationBudgetResponse;
import ai.myrmec.engine.conversation.dto.ConversationEventResponse;
import ai.myrmec.engine.conversation.dto.ConversationMessageResponse;
import ai.myrmec.engine.conversation.dto.ConversationResponse;
import ai.myrmec.engine.conversation.dto.CreateConversationRequest;
import ai.myrmec.engine.conversation.dto.InputAnswerRequest;
import ai.myrmec.engine.conversation.dto.MessageContentResponse;
import ai.myrmec.engine.conversation.dto.MessageFeedbackRequest;
import ai.myrmec.engine.conversation.dto.PinMessageRequest;
import ai.myrmec.engine.conversation.dto.PostUserMessageRequest;
import ai.myrmec.engine.conversation.dto.UpdateConversationRequest;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.harness.runtime.context.HarnessRunContextResponse;
import ai.myrmec.engine.harness.runtime.context.HarnessRunContextService;
import ai.myrmec.engine.harness.runtime.events.ConversationEventService;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.run.UserMessageDispatcher;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * User-facing REST surface for conversational sessions.
 *
 * <p>Phase 6c-1 ships create + list-messages + post-user-message; the
 * agent reads inbound user messages by polling its existing task queue
 * (a separate dispatcher will land in Phase 6c-2 to push them through
 * the agent WebSocket). The WebSocket stream endpoint for live viewers
 * also lands in Phase 6c-2.</p>
 */
@RestController
@RequestMapping("/api/v1/conversations")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Conversations", description = "Conversational session management (Phase 6)")
public class ConversationController {

    /** Upper bound for a single scrollback page, to cap query cost. */
    private static final int MAX_MESSAGE_PAGE_SIZE = 200;

    private final ConversationService conversationService;
    private final ConversationEventService conversationEventService;
    private final ConversationTurnDispatcher turnDispatcher;
    private final ApprovalDecisionDispatcher approvalDecisionDispatcher;
    private final ai.myrmec.engine.attachment.AttachmentService attachmentService;
    private final ConversationSummaryService conversationSummaryService;
    private final ai.myrmec.engine.agent.HostSelectionService hostSelectionService;
    /** 2026-09-21 close/archive lifecycle design 5.1: the controller owns the
     * conversation.state SSE push (the service must not hold the broker). */
    private final MessageTransport transport;
    private final ObjectMapper objectMapper;
    private final HarnessRunContextService harnessRunContextService;
    private final UserMessageDispatcher userMessageDispatcher;
    private final MessageContentProjectionService projectionService;
    private final MessageContentService messageContentService;
    
    @PostMapping
    @Operation(summary = "Create a new conversation from an assistant")
    @PreAuthorize("@assistantAccess.canView(#request.assistantId, authentication)")
    public ResponseEntity<ConversationResponse> create(
            @Valid @RequestBody CreateConversationRequest request,
            @CurrentUser UUID userId) {
        Conversation c = conversationService.createConversation(
                request.assistantId(),
                userId,
                request.title());
        return ResponseEntity.status(HttpStatus.CREATED).body(ConversationResponse.from(c));
    }

    @PostMapping("/{id}/start")
    @Operation(summary = "Start (or resume) a conversation: attach an active run "
            + "to a created transcript (pins the profile version and selects a host)")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<ConversationResponse> start(@PathVariable UUID id) {
        Conversation started = conversationService.start(id);
        return ResponseEntity.ok(ConversationResponse.from(started));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a conversation by id")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<ConversationResponse> get(@PathVariable UUID id) {
        return ResponseEntity.ok(ConversationResponse.from(conversationService.findById(id)));
    }

    // TODO(budget): real per-conversation budget read-model. This is a dummy
    // returning zeros so the header's budget bagel renders; resolve the
    // effective quota (per-user / shared per-assistant), the caller's own
    // spend, shared-pool usage, and atRisk/exceeded (>= 80% / >= 100%) —
    // see quota-budget-ui-design.md §22.
    @GetMapping("/{id}/budget")
    @Operation(summary = "The conversation's budget read-model (dummy placeholder)")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<ConversationBudgetResponse> budget(@PathVariable UUID id) {
        conversationService.findById(id); // existence + view ACL via @PreAuthorize
        return ResponseEntity.ok(ConversationBudgetResponse.dummy());
    }

    @GetMapping("/{id}/context")
    @Operation(summary = "The conversation's per-turn context-window read-model")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<HarnessRunContextResponse> context(@PathVariable UUID id) {
        return ResponseEntity.ok(harnessRunContextService.context(id));
    }

    @GetMapping
    @Operation(summary = "List conversations under a Team (most recently updated first). "
            + "CLOSED and ARCHIVED conversations are hidden unless includeClosed/includeArchived "
            + "are passed as true")
    @PreAuthorize("@teamAccess.canView(#teamId, authentication)")
    public ResponseEntity<List<ConversationResponse>> listByTeam(
            @RequestParam UUID teamId,
            @RequestParam(defaultValue = "false") boolean includeClosed,
            @RequestParam(defaultValue = "false") boolean includeArchived) {
        List<ConversationResponse> body = conversationService
                .listByTeam(teamId, includeClosed, includeArchived).stream()
                .map(ConversationResponse::from)
                .toList();
        return ResponseEntity.ok(body);
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Rename a conversation (owner-only menu action; rename-only - "
            + "status transitions moved to POST /{id}/close and POST /{id}/archive)")
    @PreAuthorize("@conversationAccess.canOwn(#id, authentication)")
    public ResponseEntity<ConversationResponse> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateConversationRequest request) {
        Conversation updated = conversationService.updateConversation(id, request.title());
        return ResponseEntity.ok(ConversationResponse.from(updated));
    }

    @PostMapping("/{id}/close")
    @Operation(summary = "Close a conversation (owner-only menu action): flips ACTIVE "
            + "to the terminal CLOSED state, stamps the close audit trail and runs the "
            + "worker release + session teardown. Idempotent; archiving first is rejected")
    @PreAuthorize("@conversationAccess.canOwn(#id, authentication)")
    public ResponseEntity<ConversationResponse> close(
            @PathVariable UUID id,
            @CurrentUser UUID userId) {
        ConversationResponse response =
                ConversationResponse.from(conversationService.closeConversation(id, userId));
        // Design 5.1: broadcast after the service call succeeded - the SSE
        // viewers learn the conversation just went terminal.
        broadcastState(id, "CLOSED", "USER_ENDED");
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/archive")
    @Operation(summary = "Archive a conversation (owner-only menu action): soft-deletes "
            + "an ACTIVE or CLOSED conversation, stamping the archive audit trail. Archiving "
            + "an ACTIVE conversation also stamps an implicit close (closeReason=ARCHIVED) "
            + "and runs the teardown. Idempotent; no un-archive")
    @PreAuthorize("@conversationAccess.canOwn(#id, authentication)")
    public ResponseEntity<ConversationResponse> archive(
            @PathVariable UUID id,
            @CurrentUser UUID userId) {
        ConversationResponse response =
                ConversationResponse.from(conversationService.archiveConversation(id, userId));
        // Design 5.1: broadcast after the service call succeeded.
        broadcastState(id, "ARCHIVED", "USER_ARCHIVED");
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{id}/messages")
    @Operation(summary = "List messages in a conversation in sequence order; "
            + "pass limit (and optional before cursor) to page scrollback")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<List<ConversationMessageResponse>> messages(
            @PathVariable UUID id,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Long before) {
        List<ConversationMessage> rows = (limit == null)
                ? conversationService.listMessages(id)
                : conversationService.listMessages(
                        id, Math.min(Math.max(limit, 1), MAX_MESSAGE_PAGE_SIZE), before);
        List<ConversationMessageResponse> body = rows.stream()
                .map(projectionService::toResponse)
                .toList();
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{id}/messages/{messageId}/content")
    @Operation(summary = "Fetch full content for a large message descriptor")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<MessageContentResponse> messageContent(
            @PathVariable UUID id,
            @PathVariable UUID messageId) {
        return ResponseEntity.ok(messageContentService.getContent(id, messageId));
    }

    @GetMapping("/{id}/events")
    @Operation(summary = "Replay the append-only lifecycle log for a conversation "
            + "(worker reserve/bind/release transitions), oldest first")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<List<ConversationEventResponse>> events(@PathVariable UUID id) {
        List<ConversationEventResponse> body = conversationEventService.findByConversation(id).stream()
                .map(ConversationEventResponse::from)
                .toList();
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{id}/agent-availability")
    @Operation(summary = "Whether a worker is online to answer this conversation "
            + "(#88) — lets the chat UI warn before sending that a message will queue")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<AgentAvailabilityResponse> agentAvailability(@PathVariable UUID id) {
        Conversation conversation = conversationService.findById(id);
        // With the agent-instance model removed, availability = whether a live
        // host with capacity serves the conversation's team.
        var host = hostSelectionService.selectForTeam(conversation.getTeamId());
        boolean available = host.isPresent();
        int connected = available ? 1 : 0;
        int idle = available ? 1 : 0;
        return ResponseEntity.ok(new AgentAvailabilityResponse(available, connected, idle));
    }

    @PostMapping("/{id}/messages")
    @Operation(summary = "Append a USER message to a conversation")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<ConversationMessageResponse> postUserMessage(
            @PathVariable UUID id,
            @Valid @RequestBody PostUserMessageRequest request,
            @CurrentUser UUID userId) {
        // No user messages without a live session (create/start are the two
        // explicit ops). 409 before persisting anything, and the live session
        // id is stamped onto the row so it is tied to its producing session.
        UUID sessionId = userMessageDispatcher.requireLiveSession(id);
        ConversationMessage saved = conversationService.appendMessage(
                id,
                ConversationMessage.Role.USER,
                request.content(),
                userId,
                null,
                sessionId);
        // #103 — bind any freshly uploaded, scan-clean attachments to this turn
        // before dispatch so the agent receives them with the message.
        List<ConversationMessageAttachment> attachments = attachmentService.bindUnboundToMessage(id, saved.getId(), userId);
        // 037 dispatch: the session row alone decides the frame —
        // execution.start (fresh turn / ask resume) or interaction.message
        // (steer the running turn). Delivery failures propagate to the
        // GlobalExceptionHandler (409 pending approval, 400 steer limits,
        // 429 quota, 503 no capacity / channel) so the sender knows the
        // message did not reach the agent; the USER row stays (append-only
        // transcript — the client marks the row undelivered and may resend).
        UserMessageDispatcher.DispatchResult result = userMessageDispatcher.dispatch(
                id, saved, attachments, userId);
        if (result.askAnswered() != null) {
            // The typed text auto-answered the pending ask — viewers' ask
            // cards collapse on the message.complete frame.
            broadcastInputAnswered(id, result.askAnswered());
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ConversationMessageResponse.from(saved));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel the in-flight assistant turn for a conversation")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<Map<String, Boolean>> cancelTurn(@PathVariable UUID id) {
        boolean delivered = turnDispatcher.cancel(id);
        return ResponseEntity.ok(Map.of("delivered", delivered));
    }

    /**
     * SSE conversation.state frame to the conversation's viewers (2026-09-21
     * close/archive lifecycle design section 5.1) - same best-effort
     * broadcast pattern as ApprovalExpirySweeper's approval.decision frame.
     * The host session.close push is the event listener's job; viewers get
     * exactly one frame per transition.
     */
    private void broadcastState(UUID conversationId, String state, String reason) {
        try {
            Map<String, Object> payload = Map.of(
                    "conversationId", conversationId.toString(),
                    "state", state,
                    "reason", reason,
                    "at", Instant.now().toString());
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.CONVERSATION_STATE, payload));
            transport.sendToUser(UserFrame.raw(conversationId, json));
        } catch (Exception e) {
            log.warn("conversation.state broadcast for conversation {} failed: {}",
                    conversationId, e.getMessage());
        }
    }

    @PostMapping("/{id}/summarise")
    @Operation(summary = "Explicitly summarise the conversation so far (#8), "
            + "folding the earlier turns into a running summary for handoff to a "
            + "fresh assistant. Best-effort: returns dispatched=false when a "
            + "summary is already in flight or there is nothing new to fold.")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<Map<String, Boolean>> summariseNow(@PathVariable UUID id) {
        boolean dispatched = conversationSummaryService.summariseNow(id);
        return ResponseEntity.ok(Map.of("dispatched", dispatched));
    }

    @PostMapping("/{id}/messages/{messageId}/edit")
    @Operation(summary = "Edit a prior USER turn and resend it, forking the "
            + "conversation from that point (#104b)")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<ConversationMessageResponse> editAndResend(
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody PostUserMessageRequest request,
            @CurrentUser UUID userId) {
        ConversationMessage replacement = conversationService.editUserMessageAndResend(
                id, messageId, request.content(), userId);
        // 037: the engine sees a new message, never an edit (append-only) —
        // the replacement row dispatches like any USER row; the session row
        // alone decides the frame. Failures propagate (the sender knows the
        // branch was not answered).
        userMessageDispatcher.dispatch(id, replacement, List.of(), userId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ConversationMessageResponse.from(replacement));
    }

    @PostMapping("/{id}/messages/{messageId}/regenerate")
    @Operation(summary = "Regenerate an ASSISTANT answer, retaining the "
            + "superseded turn (#104b)")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<ConversationMessageResponse> regenerate(
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @CurrentUser UUID userId) {
        ConversationMessage superseded = conversationService.regenerateAssistantMessage(
                id, messageId, userId);
        // 037: the superseded tail is gone from the active branch — the head
        // USER row re-runs as a fresh turn. The engine sees a new message,
        // never a regenerate (append-only).
        ConversationMessage head = conversationService.findActiveHeadUserMessage(id)
                .orElseThrow(() -> new IllegalStateException(
                        "No active USER message to regenerate from in conversation " + id));
        userMessageDispatcher.dispatch(id, head, List.of(), userId);
        return ResponseEntity.ok(ConversationMessageResponse.from(superseded));
    }

    @PatchMapping("/{id}/messages/{messageId}/pin")
    @Operation(summary = "Pin or unpin a single message in a conversation")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<ConversationMessageResponse> pinMessage(
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody PinMessageRequest request) {
        ConversationMessage updated =
                conversationService.setMessagePinned(id, messageId, request.pinned());
        return ResponseEntity.ok(ConversationMessageResponse.from(updated));
    }

    @PatchMapping("/{id}/messages/{messageId}/feedback")
    @Operation(summary = "Rate (\uD83D\uDC4D / \uD83D\uDC4E) or clear feedback on an ASSISTANT message")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<ConversationMessageResponse> rateMessage(
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody MessageFeedbackRequest request,
            @CurrentUser UUID userId) {
        ConversationMessage updated = conversationService.setMessageFeedback(
                id, messageId, request.rating(), request.reason(), userId);
        return ResponseEntity.ok(ConversationMessageResponse.from(updated));
    }

    @GetMapping(value = "/{id}/export", produces = "text/markdown")
    @Operation(summary = "Export a conversation transcript as Markdown (audited)")
    @PreAuthorize("@conversationAccess.canView(#id, authentication)")
    public ResponseEntity<String> exportConversation(
            @PathVariable UUID id,
            @CurrentUser UUID userId) {
        String markdown = conversationService.exportMarkdown(id, userId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"conversation-" + id + ".md\"")
                .contentType(MediaType.parseMediaType("text/markdown; charset=UTF-8"))
                .body(markdown);
    }

    @PostMapping("/{id}/approvals/{messageId}")
    @Operation(summary = "Submit a human decision (APPROVED / REJECTED) for an APPROVAL_REQUEST row")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<List<ConversationMessageResponse>> submitApprovalDecision(
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody ApprovalDecisionRequest body,
            @CurrentUser UUID userId) {
        // Decide + resume atomically: persist the decision AND push the
        // execution.start.resume in one transaction. A closed/missing session
        // is a 409 (nothing persisted); an unreachable channel rolls back the
        // decision so it stays PENDING and can be re-decided once reachable.
        ConversationService.ApprovalDecisionResult result =
                approvalDecisionDispatcher.decide(id, messageId, userId, body.decision(), body.comment());
        // Return both rows so the UI can refresh the request card AND the
        // appended response row in one network call.
        List<ConversationMessageResponse> out = List.of(
                ConversationMessageResponse.from(result.request()),
                ConversationMessageResponse.from(result.response()));
        return ResponseEntity.ok(out);
    }

    @PostMapping("/{id}/inputs/{messageId}/answer")
    @Operation(summary = "Answer a pending ask_user question (INPUT_REQUEST row)")
    @PreAuthorize("@conversationAccess.canEdit(#id, authentication)")
    public ResponseEntity<List<ConversationMessageResponse>> answerInput(
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody InputAnswerRequest body,
            @CurrentUser UUID userId) {
        InputAnswerRequest.Answer answer = body.answer();
        String display = inputDisplayOf(id, messageId, answer);
        ConversationService.InputDecisionResult result;
        try {
            // Persist the answer AND resume the paused agent atomically (the
            // card-answer route is the dispatcher — mirrors the mock's
            // resumeAskTurn). A closed/missing session is a 409; an unreachable
            // channel rolls back so the ask stays PENDING and can be re-answered.
            result = userMessageDispatcher.resumeAsk(
                    id, messageId, userId,
                    answer.kind(), answer.ids(), answer.text(), display);
        } catch (IllegalStateException e) {
            // ALREADY_ANSWERED / expired / wrong-role → 409 (resource in use).
            throw new ai.myrmec.engine._system.exception.ResourceInUseException(
                    e.getMessage(),
                    List.of(ai.myrmec.engine._system.exception.ResourceInUseDetail
                            .of("Message", true, 1)));
        }
        // Live viewers: the card collapses to the answered line; the
        // response row merges invisibly (the card reads it).
        broadcastInputAnswered(id, result);
        List<ConversationMessageResponse> out = List.of(
                ConversationMessageResponse.from(result.request()),
                ConversationMessageResponse.from(result.response()));
        return ResponseEntity.ok(out);
    }

    /**
     * The answer's display form (the answered line + audit): the chosen
     * option labels joined, the typed text, or the dismissal note — resolved
     * against the request row's payload. Mirrors the mock's {@code inputDisplayOf}.
     */
    private String inputDisplayOf(UUID conversationId, UUID messageId, InputAnswerRequest.Answer answer) {
        if (answer.kind() == null) {
            throw new IllegalArgumentException("'answer.kind' must be options, text or dismissed");
        }
        return switch (answer.kind()) {
            case "text" -> answer.text() == null ? "" : answer.text().trim();
            case "dismissed" -> "dismissed";
            case "options" -> optionLabelsOf(conversationId, messageId, answer.ids());
            default -> throw new IllegalArgumentException(
                    "'answer.kind' must be options, text or dismissed");
        };
    }

    /** Resolve option ids to their labels from the INPUT_REQUEST payload. */
    private String optionLabelsOf(UUID conversationId, UUID messageId, List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("At least one option id is required.");
        }
        ConversationMessage request = conversationService.findMessage(messageId).orElse(null);
        if (request == null || request.getPayloadJson() == null) {
            return String.join(", ", ids);
        }
        try {
            JsonNode node = objectMapper.readTree(request.getPayloadJson());
            JsonNode options = node.get("options");
            if (options == null || !options.isArray()) {
                return String.join(", ", ids);
            }
            List<String> labels = new java.util.ArrayList<>();
            for (JsonNode opt : options) {
                String oid = opt.hasNonNull("id") ? opt.get("id").asText() : null;
                if (oid != null && ids.contains(oid)) {
                    labels.add(opt.hasNonNull("label") ? opt.get("label").asText() : oid);
                }
            }
            return labels.isEmpty() ? String.join(", ", ids) : String.join(", ", labels);
        } catch (Exception e) {
            return String.join(", ", ids);
        }
    }

    /**
     * Broadcast the INPUT_RESPONSE row's arrival as a {@code message.complete}
     * history envelope so live viewers collapse the ask card to its answered
     * line. The request-row mutation (PENDING → APPROVED) rides the same row
     * the controller returns to the answerer; viewers reconcile via the
     * {@code message.complete} frame.
     */
    private void broadcastInputAnswered(UUID conversationId, ConversationService.InputDecisionResult result) {
        try {
            String json = objectMapper.writeValueAsString(
                    WebSocketMessage.of(MessageType.MESSAGE_COMPLETE,
                            Map.of(
                                    "conversationId", conversationId.toString(),
                                    "messageId", result.response().getId().toString(),
                                    "sequenceNo", result.response().getSequenceNo(),
                                    "role", result.response().getRole().name(),
                                    "content", result.response().getContent() == null ? "" : result.response().getContent(),
                                    "parentMessageId", result.response().getParentMessageId() == null
                                            ? null : result.response().getParentMessageId().toString(),
                                    "payloadJson", result.response().getPayloadJson() == null
                                            ? null : result.response().getPayloadJson(),
                                    "createdAt", result.response().getCreatedAt() == null
                                            ? null : result.response().getCreatedAt().toString())));
            transport.sendToUser(UserFrame.raw(conversationId, json));
        } catch (Exception e) {
            log.warn("input.answer broadcast failed for conv {} msg {}: {}",
                    conversationId, result.response().getId(), e.getMessage());
        }
    }
}
