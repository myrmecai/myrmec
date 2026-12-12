// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol;

/**
 * Unified agent-protocol constants (§4.3/§5/§14): message discriminators,
 * the negotiated wire version, and the protocol error codes.
 */
public final class HostProtocol {

    private HostProtocol() {}

    /** The wire contract version this engine speaks (§4.3). */
    public static final int SUPPORTED_VERSION = 1;

    // ---- Message types (§5 catalogue, host-lifecycle subset) ----
    public static final String HOST_OPEN = "host.open";
    public static final String HOST_OPENED = "host.opened";
    public static final String HOST_HEARTBEAT = "host.heartbeat";
    public static final String HOST_CAPACITY = "host.capacity";
    public static final String HOST_RESUME = "host.resume";
    public static final String HOST_RECONCILE = "host.reconcile";
    public static final String PROTOCOL_ERROR = "protocol.error";
    public static final String PROTOCOL_ACK = "protocol.ack";

    // ---- §13 recovery: reconcile decision actions ----
    public static final String RECONCILE_KEEP = "KEEP";
    public static final String RECONCILE_CANCEL_EXECUTION = "CANCEL_EXECUTION";
    public static final String RECONCILE_CLOSE = "CLOSE";

    // ---- Error codes (§14) ----
    public static final String INVALID_MESSAGE = "INVALID_MESSAGE";
    public static final String UNSUPPORTED_VERSION = "UNSUPPORTED_VERSION";
    public static final String UNSUPPORTED_MESSAGE = "UNSUPPORTED_MESSAGE";
    public static final String INVALID_STATE = "INVALID_STATE";
    public static final String IDENTITY_MISMATCH = "IDENTITY_MISMATCH";
    /** §14 addition (extensible table): the §12.2 execution.start window lapsed. */
    public static final String DISPATCH_TIMEOUT = "DISPATCH_TIMEOUT";

    // ---- Session allocation (§5 catalogue, §7 payloads) ----
    public static final String SESSION_OFFER = "session.offer";
    public static final String SESSION_ACCEPT = "session.accept";
    public static final String SESSION_REJECT = "session.reject";
    /** Host → engine: Agent.init failed after the offer was accepted. */
    public static final String SESSION_INIT_FAILED = "session.init.failed";
    public static final String SESSION_OPEN = "session.open";
    public static final String SESSION_OPENED = "session.opened";
    public static final String SESSION_CLOSE = "session.close";
    public static final String SESSION_CLOSED = "session.closed";

    // ---- Channel (§5 catalogue, §7.5): optional dedicated session transport ----
    public static final String CHANNEL_OPEN = "channel.open";
    public static final String CHANNEL_OPENED = "channel.opened";

    // ---- Execution lifecycle (§5 catalogue, §8 payloads) ----
    public static final String EXECUTION_START = "execution.start";
    public static final String EXECUTION_ACCEPT = "execution.accept";
    public static final String EXECUTION_REJECT = "execution.reject";
    public static final String EXECUTION_DELTA = "execution.delta";
    public static final String EXECUTION_EVENT = "execution.event";
    public static final String EXECUTION_COMPLETE = "execution.complete";
    public static final String EXECUTION_FAILED = "execution.failed";
    public static final String EXECUTION_PAUSED = "execution.paused";
    public static final String EXECUTION_CANCEL = "execution.cancel";
    public static final String EXECUTION_CANCELLED = "execution.cancelled";
    public static final String EXECUTION_POLICY_UPDATE = "execution.policy.update";
    public static final String EXECUTION_APPROVAL_REQUESTED = "execution.approval.requested";

    /** Ask-user interrupt (§22.6): the agent pauses awaiting a human answer. */
    public static final String EXECUTION_INPUT_REQUESTED = "execution.input.requested";

    /**
     * Mid-run steering (§22.6): the human's message into the RUNNING turn,
     * delivered on the bound Agent Channel. Content, not control — the text
     * lands in the model's context at the next safe point. The engine sends
     * this instead of a second execution.start while a turn is in flight
     * (one-in-flight); the payload is {@code InteractionMessagePayload}.
     */
    public static final String INTERACTION_MESSAGE = "interaction.message";

    /** Session-level interaction request (status/todos/hold/continue + workspace queries). */
    public static final String INTERACTION_REQUEST = "interaction.request";
    /** The matching agent → engine response, correlated by {@code replyTo}. */
    public static final String INTERACTION_RESPONSE = "interaction.response";
    /** Workspace actions carried in {@code InteractionRequestPayload.action}. */
    public static final String WORKSPACE_ACTION_TREE = "workspace.tree";
    public static final String WORKSPACE_ACTION_SEARCH = "workspace.search";
    public static final String WORKSPACE_ACTION_FILE = "workspace.file";
    public static final String WORKSPACE_ACTION_REVIEW_LIST = "workspace.review.list";
    public static final String WORKSPACE_ACTION_REVIEW_FILE = "workspace.review.file";
    public static final String WORKSPACE_ACTION_REVIEW_APPLY = "workspace.review.apply";
    public static final String WORKSPACE_ACTION_REVIEW_UNDO = "workspace.review.undo";

    // ---- Session interaction + temporary hold (§22 catalogue, §22.3) ----
    // All eight ride the session's dedicated Agent Channel; identity rules and
    // durability semantics are §22.3. Validated payloads are the typed records
    // in websocket.host.payload.
    public static final String EXECUTION_CONTROL = "execution.control";
    public static final String EXECUTION_CONTROL_STATE = "execution.control.state";
    public static final String EXECUTION_INTERACTION = "execution.interaction";
    public static final String EXECUTION_INTERACTION_DELTA = "execution.interaction.delta";
    public static final String EXECUTION_INTERACTION_COMPLETE = "execution.interaction.complete";
    public static final String EXECUTION_INTERACTION_FAILED = "execution.interaction.failed";
    public static final String EXECUTION_CONTROL_REQUEST = "execution.control.request";
    public static final String EXECUTION_CONTROL_REQUEST_RESOLVED =
            "execution.control.request.resolved";

    public static final String EVENT_BACKPRESSURE_TIMEOUT = "EVENT_BACKPRESSURE_TIMEOUT";
    public static final String SESSION_NOT_FOUND = "SESSION_NOT_FOUND";
    public static final String EXECUTION_NOT_FOUND = "EXECUTION_NOT_FOUND";
    public static final String REPLAY_WINDOW_EXPIRED = "REPLAY_WINDOW_EXPIRED";
    public static final String NO_CAPACITY = "NO_CAPACITY";

    // ---- §13 recovery reason codes ----
    /** Orchestration execution whose outcome is already durably recorded. */
    public static final String TASK_ALREADY_RETRIED = "TASK_ALREADY_RETRIED";
}