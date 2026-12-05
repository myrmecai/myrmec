// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import ai.myrmec.engine._system.common.JsonMapConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Session — unified session model for inference dispatch (§15.3).
 *
 * <p>One row per conversation or workflow execution session. Stores the
 * pinned context (instruction asset version IDs + knowledge source IDs)
 * so mid-session republish can't change behaviour.</p>
 */
@Entity
@Table(name = "sessions")
@Getter
@Setter
@NoArgsConstructor
public class Session {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "service_type", nullable = false, length = 20)
    private String serviceType;  // "CONVERSATION" or "WORKFLOW"

    @Column(name = "ref_id", nullable = false)
    private UUID refId;  // conversation_id or workflow_request_id

    @Column(name = "team_id", nullable = false)
    private UUID teamId;

    @org.hibernate.annotations.JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "context_pins", columnDefinition = "jsonb")
    private Map<String, Object> contextPins;

    @Column(name = "status", nullable = false, length = 20)
    private String status;  // "ACTIVE" or "CLOSED"

    /** Protocol §3.1 session kind: CONVERSATION | ORCHESTRATION_TASK. */
    @Column(name = "kind", length = 20)
    private String kind;

    /** The agent_host_instances row serving this session (FK SET NULL). */
    @Column(name = "host_instance_id")
    private UUID hostInstanceId;

    /**
     * The prior session id whose checkpoint thread this session continues
     * (the SDK's {@code thread_id = resumeOf ?? sessionId}). Null for a fresh
     * session; set on {@code startNewSession} when the previous session had
     * actually reached ACTIVE (and therefore carried resumable agent state).
     */
    @Column(name = "resume_of")
    private UUID resumeOf;

    /** §20 routing identity: the engine node whose host socket serves this session. */
    @Column(name = "home_node_id", length = 255)
    private String homeNodeId;

    /** Protocol §11.1 allocation FSM: OFFERED|INITIALIZING|ACTIVE|CLOSING|CLOSED|RECOVERING. */
    @Column(name = "allocation_state", length = 20)
    private String allocationState;

    /** Protocol §12.3 durable event-ack cursor: highest contiguous envelope sequence. */
    @Column(name = "highest_contiguous_sequence", nullable = false)
    private Long highestContiguousSequence;

    /** Pending-offer lease expiry (§7.1); engine-expired offers return capacity. */
    @Column(name = "offer_expires_at")
    private Instant offerExpiresAt;

    /** Conversation idle-lease expiry (§12.2); NULL when no idle lease runs. */
    @Column(name = "idle_lease_expires_at")
    private Instant idleLeaseExpiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    /**
     * Protocol §9/P6-T6: why the session closed (IDLE_LEASE_EXPIRED,
     * HOST_LOST, ASSEMBLY_FAILED, …). Write-once at close; the value is
     * operational forensics for "why did this conversation stop?".
     */
    @Column(name = "close_reason", length = 40)
    private String closeReason;

    /**
     * The session-level conversation turn model (037): dispatched turns
     * pending with the agent. 0 = IDLE (next message triggers
     * {@code execution.start}); >=1 = the agent is busy (messages
     * accumulate in the unanswered tail; steering rides the running
     * turn later). Reset to 0 on the agent's terminal frame.
     */
    @Column(name = "in_flight_count", nullable = false)
    private int inFlightCount;

    /**
     * The pending user-action row's conversation_messages.id (an
     * INPUT_REQUEST or APPROVAL_REQUEST row); null = nothing pending.
     * At most one pending action can exist per session (pause-is-last),
     * and the pair with {@link #pendingUserAction} encodes that mutual
     * exclusion structurally. Read from the already-loaded session row
     * on the postUserMessage hot path — no transcript query.
     */
    @Column(name = "pending_message_id")
    private UUID pendingMessageId;

    /**
     * The pending action's type: APPROVAL | INPUT (extensible). Null
     * iff {@link #pendingMessageId} is null. Lets the dispatcher branch
     * (resolve ask vs decision) and the client learn which endpoint to
     * call, with zero extra lookups.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "pending_user_action", length = 20)
    private PendingUserAction pendingUserAction;

    /**
     * Idempotency for the agent's terminal frames: a terminal with
     * {@code turn <= lastTerminalTurn} is a replay (idempotent
     * protocol.ack, no side effects); a terminal with a greater turn
     * applies (reset inFlightCount, run the bridges) and becomes the
     * new last. Null on a fresh session.
     */
    @Column(name = "last_terminal_turn")
    private Integer lastTerminalTurn;

    /**
     * The pending user-action discriminator (037). Extensible: a new
     * action type is a new constant — no schema change.
     */
    public enum PendingUserAction {
        APPROVAL, INPUT
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        if (status == null) status = "ACTIVE";
        if (highestContiguousSequence == null) highestContiguousSequence = 0L;
    }
}