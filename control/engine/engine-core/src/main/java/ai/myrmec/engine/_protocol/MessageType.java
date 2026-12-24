// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine._protocol;

/**
 * WebSocket message types for Engine ↔ Agent communication.
 */
public final class MessageType {
    
    private MessageType() {}
    
    // ==================== Engine → Agent ====================
    
    /** Task assignment - contains full task details */
    public static final String TASK_ASSIGN = "task.assign";
    
    /** Task cancellation request */
    public static final String TASK_CANCEL = "task.cancel";

    /**
     * Conversational turn assignment (Phase 6d). Sent when a USER
     * message lands and the engine wants the agent to produce one
     * assistant turn. Carries the full conversation context (system
     * prompt, pinned facts, sliding window, model handle) so the agent
     * can run an LLM call and stream its result back as deltas. The engine
     * separately persists and projects durable rows to UI viewers.
     */
    public static final String CONVERSATION_TURN_ASSIGN = "conversation.turn.assign";

    /**
     * Engine → Agent (conversation socket). Request cancellation of the
     * in-flight assistant turn. The host terminal path emits the UI cleanup
     * frame; {@link #TASK_CANCELLED} is the legacy task-level acknowledgement.
     */
    public static final String CONVERSATION_TURN_CANCEL = "conversation.turn.cancel";

    /** Task status inquiry (sent on agent reconnect) */
    public static final String TASK_STATUS_REQUEST = "task.status_request";
    
    /** Keep-alive ping - agent must respond with pong */
    public static final String PING = "ping";
    
    // ==================== Agent → Engine ====================
    
    /** Agent accepts assigned task (within 5s timeout) */
    public static final String TASK_ACCEPT = "task.accept";
    
    /** Agent rejects task (busy, incompatible, etc.) */
    public static final String TASK_REJECT = "task.reject";
    
    /** Task progress update (0-100%) */
    public static final String TASK_PROGRESS = "task.progress";
    
    /** Task completed successfully */
    public static final String TASK_COMPLETE = "task.complete";
    
    /** Task failed with error */
    public static final String TASK_FAILED = "task.failed";
    
    /** Task skipped (not executed, does not count toward retry limit) */
    public static final String TASK_SKIPPED = "task.skipped";
    
    /** Response to task.status_request */
    public static final String TASK_STATUS_RESPONSE = "task.status_response";
    
    /** Log entry from agent */
    public static final String LOG = "log";
    
    /** LLM tool invocation started */
    public static final String TOOL_CALL = "tool.call";
    
    /** Tool invocation completed */
    public static final String TOOL_RESULT = "tool.result";
    
    /** Response to ping */
    public static final String PONG = "pong";
    
    /** Agent graceful shutdown notification */
    public static final String DISCONNECT = "disconnect";

    /** LLM token usage from a single model call */
    public static final String TOKEN_USAGE = "token.usage";

    /** Per-task aggregated metrics summary (sent before task.complete/task.failed) */
    public static final String TASK_METRICS = "task.metrics";

    // ==================== Phase 6b — Conversational sessions (Agent → Engine) ====================

    /**
     * Streamed assistant token delta during a CONVERSATIONAL turn. The agent
     * emits zero-or-more of these between a USER message landing and the
     * host's terminal result. Engine fans them out to UI viewers;
     * {@link #MESSAGE_DURABLE} is an engine-produced durable-row frame.
     */
    public static final String MESSAGE_DELTA = "message.delta";

    /**
     * Agent → Engine execution event (§8.4). The engine ingests audit events
     * and forwards progress to UI SSE viewers; ordinary tool events do not
     * append TOOL rows to the durable conversation timeline.
     */
    public static final String EXECUTION_EVENT = "execution.event";

    /**
     * Engine → UI. A persisted conversation row projected to live viewers.
     * This is distinct from the legacy Agent → Engine
     * {@code MessageCompletePayload}: it is a non-terminal durable-row frame,
     * and the matching terminal frame closes the turn's progress state.
     */
    public static final String MESSAGE_DURABLE = "message.durable";

    /**
     * Legacy durable-row frame name. Engine producers use
     * {@link #MESSAGE_DURABLE}; consumers may retain this alias for rollback.
     *
     * @deprecated use {@link #MESSAGE_DURABLE}
     */
    @Deprecated
    public static final String MESSAGE_COMPLETE = "message.complete";

    /** One durable conversation row replayed on an SSE stream. */
    public static final String HISTORY_MESSAGE = "history.message";

    /** Marks the start of a bounded durable-history replay on an SSE stream. */
    public static final String HISTORY_REPLAY_START = "history.replay.start";

    /** Marks the end of a bounded durable-history replay on an SSE stream. */
    public static final String HISTORY_REPLAY_END = "history.replay.end";

    /** Successful terminal frame for a conversation turn. */
    public static final String EXECUTION_COMPLETE = "execution.complete";

    /** Failed terminal frame for a conversation turn. */
    public static final String EXECUTION_FAILED = "execution.failed";

    /** Cancelled terminal frame for a conversation turn. */
    public static final String EXECUTION_CANCELLED = "execution.cancelled";

    /** Paused terminal frame for a conversation turn. */
    public static final String EXECUTION_PAUSED = "execution.paused";

    /** Resumed lifecycle frame for a previously paused conversation turn. */
    public static final String EXECUTION_RESUMED = "execution.resumed";

    /** Task-level cancellation acknowledgement terminal frame. */
    public static final String TASK_CANCELLED = "task.cancelled";

    /** Current turn-activity state frame. */
    public static final String TURN_STATE = "turn.state";

    /** Active execution state frame. */
    public static final String EXECUTION_ACTIVE = "execution.active";

    // ==================== Phase 7c — HITL approvals ====================

    /**
     * Agent → Engine. The agent is about to perform a side-effecting
     * action and is asking the human in the loop for permission before
     * proceeding. Engine persists this as an APPROVAL_REQUEST row on
     * the conversation and broadcasts the same frame to viewers (so
     * the chat UI can render an approval card).
     */
    public static final String APPROVAL_REQUEST = "approval.request";

    /**
     * Engine → Agent. The decision corresponding to a previously
     * submitted {@link #APPROVAL_REQUEST}. {@code clientRequestId}
     * echoes the agent-supplied id so the SDK can resolve the matching
     * future.
     */
    public static final String APPROVAL_DECISION = "approval.decision";

    // ==================== Slice 2 — Agent Host control (Host → Engine) ====================

    /**
     * Agent Host → Engine. The Supervisor advertises its installed
     * capabilities ({@code provisions}: tools + runtime) and the CPU/RAM it
     * auto-sized from ({@code reportedCapacity}). Sent on each control-socket
     * (re)connect; the host is the source of truth, so the engine overwrites
     * the AgentHost's provisions/capacity each time.
     */
    public static final String HOST_ANNOUNCE = "host.announce";

    // ==================== Slice 3 — reserve-time binding (Engine → Agent) ====================

    /**
     * Engine → Agent. Reserve-time binding: the engine has atomically
     * claimed this warm worker for a specific conversation and pinned a
     * profile version. The frame tells the worker which conversation it is
     * now serving and which profile version to load (agent-concurrency
     * §9.5). Single-node strangler: the binding rides the worker's existing
     * control socket; the dedicated conversation socket + node addressing
     * arrive in a later slice.
     */
    public static final String AGENT_BIND = "agent.bind";

    /**
     * Engine → Agent. Release this worker from its current binding back into
     * the warm pool. Sent when the engine tears a binding down (turn done,
     * cancelled, or timed out); the worker drops its conversation context
     * and returns to {@code IDLE}.
     */
    public static final String AGENT_RELEASE = "agent.release";

    // ==================== Slice 4c — conversation socket (Agent → Engine) ====================

    /**
     * Agent → Engine. First frame on a freshly-opened, conversation-scoped
     * WebSocket. A worker that received {@link #AGENT_BIND} dials the named
     * home node directly and sends this to attach its conversation socket;
     * the engine authenticates it, registers it in the local
     * {@code conversationId → socket} map, and flips the worker to
     * {@code BOUND} (agent-concurrency §9.4/§9.5).
     */
    public static final String CONVERSATION_ATTACH = "conversation.attach";

    // ==================== Slice 4d — bind handshake (Host → Engine) ====================

    /**
     * Agent Host → Engine. The host received an {@link #AGENT_BIND} and its
     * worker is now dialing the home node to open its conversation socket.
     * The engine advances the reserved worker {@code RESERVED -> CONNECTING}
     * and restarts the connect-timeout reaper clock (agent-concurrency §9.5).
     */
    public static final String AGENT_BIND_ACK = "agent.bind.ack";

    /**
     * Agent Host → Engine. The host cannot serve an {@link #AGENT_BIND}
     * (worker spawn failed, capacity gone, etc.). The engine releases the
     * reserved worker straight back to {@code IDLE} so the dispatcher can
     * re-pick another candidate (agent-concurrency §9.5).
     */
    public static final String AGENT_BIND_NACK = "agent.bind.nack";

    // ==================== Unified Inference Dispatch (§5.1) ====================

    /** Engine → Agent. Establish a session; deliver workspace, tool catalog, KB catalog, model. Sent once. */
    public static final String SESSION_OPEN = "session.open";

    /** Engine → Agent. Tear down a session (conversation unbind / execution end). */
    public static final String SESSION_CLOSE = "session.close";

    /**
     * Engine → UI SSE viewers. The conversation's session is allocation-ACTIVE
     * (host confirmed context install) — the composer may open. Carries
     * { conversationId, sessionId, at }.
     */
    public static final String SESSION_ACTIVE = "session.active";

    /**
     * Engine → UI SSE viewers. A session offer was refused/expired — the
     * start did not complete. Carries { conversationId, sessionId, reason, at }.
     */
    public static final String SESSION_FAILED = "session.failed";

    /**
     * Engine to UI SSE viewers. Live conversation state change - IDLE from
     * the idle-lease sweep, CLOSED/ARCHIVED from the lifecycle endpoints.
     * Carries { conversationId, state, reason, at }.
     */
    public static final String CONVERSATION_STATE = "conversation.state";

    /** Engine → Agent. One LLM turn/step: assembled messages[], active tools, generation config. */
    public static final String INFERENCE_ASSIGN = "inference.assign";

    /** Agent → Engine. Streaming text chunk (only when stream=true). */
    public static final String INFERENCE_DELTA = "inference.delta";

    /** Agent → Engine. Agent's model requested a tool. */
    public static final String INFERENCE_TOOL_CALL = "inference.tool_call";

    /** Agent → Engine. Result of a tool execution. */
    public static final String INFERENCE_TOOL_RESULT = "inference.tool_result";

    /** Agent → Engine. Final assistant content + token usage. */
    public static final String INFERENCE_COMPLETE = "inference.complete";

    /** Agent → Engine. Turn failed (with error code/hint). */
    public static final String INFERENCE_FAILED = "inference.failed";

    /** Engine → Agent. Cancel an in-flight turn. */
    public static final String INFERENCE_CANCEL = "inference.cancel";

    /** Agent → Engine. Ack of cancellation (+ partial content). */
    public static final String INFERENCE_CANCELLED = "inference.cancelled";

    /**
     * Engine → UI SSE viewers. The ask_user tool's question
     * (execution.input.requested): persists INPUT_REQUEST row + this frame +
     * message.durable. Carries { conversationId, messageId, sequenceNo,
     * payloadJson, expiresAt }.
     */
    public static final String INPUT_REQUEST = "input.request";

    /** Engine → UI SSE viewers. Result of a workspace tree query. */
    public static final String WORKTREE_TREE = "worktree.tree";
    /** Engine → UI SSE viewers. Result of a workspace search query. */
    public static final String WORKTREE_SEARCH = "worktree.search";
    /** Engine → UI SSE viewers. Result of a workspace file-content query. */
    public static final String WORKTREE_FILE = "worktree.file";
    /** Engine → UI SSE viewers. A workspace query failed or the sandbox is unreachable. */
    public static final String WORKTREE_ERROR = "worktree.error";
    /** Engine → UI SSE viewers. Current live review items. */
    public static final String WORKTREE_REVIEW_LIST = "worktree.review.list";
    /** Engine → UI SSE viewers. Bounded review content and diff. */
    public static final String WORKTREE_REVIEW_FILE = "worktree.review.file";
    /** Engine → UI SSE viewers. Result of applying review tokens. */
    public static final String WORKTREE_REVIEW_APPLY_RESULT = "worktree.review.apply.result";
    /** Engine → UI SSE viewers. Result of undoing review tokens. */
    public static final String WORKTREE_REVIEW_UNDO_RESULT = "worktree.review.undo.result";
}
