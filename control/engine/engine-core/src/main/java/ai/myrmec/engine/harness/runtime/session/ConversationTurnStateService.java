// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ai.myrmec.engine.harness.runtime.session.Session.PendingUserAction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 037: the session-level conversation turn state transitions.
 *
 * <p>The conversation path carries its entire turn state on the session row
 * (no per-turn execution rows): {@code inFlightCount} (dispatched turns
 * pending with the agent), the {@code pendingMessageId} /
 * {@code pendingUserAction} pair (the at-most-one blocking user action), and
 * {@code lastTerminalTurn} (the monotonic idempotency gate). This service
 * owns those transitions so the channel handlers, the dispatcher and the
 * sweepers share exactly one implementation of each rule.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConversationTurnStateService {

    private final SessionRepository sessionRepository;

    /**
     * The monotonic terminal rule: a terminal frame with
     * {@code turn <= lastTerminalTurn} is a replay (idempotent — no side
     * effects); a greater turn applies — the in-flight count resets (the
     * agent answered) and the gate advances.
     *
     * @return true when the terminal was applied; false for a replay/stale
     */
    @Transactional
    public boolean applyTerminal(UUID sessionId, long turn) {
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return false;
        }
        Integer last = session.getLastTerminalTurn();
        if (last != null && turn <= last) {
            log.debug("Terminal turn {} for session {} is a replay (last {}) — idempotent no-op",
                    turn, sessionId, last);
            return false;
        }
        session.setLastTerminalTurn((int) turn);
        session.setInFlightCount(0);
        sessionRepository.save(session);
        return true;
    }

    /**
     * Reset the in-flight count WITHOUT advancing the terminal gate — the
     * host refused the dispatched turn (execution.reject), so the next
     * message must be able to dispatch.
     */
    @Transactional
    public void resetInFlight(UUID sessionId) {
        sessionRepository.findById(sessionId).ifPresent(session -> {
            if (session.getInFlightCount() != 0) {
                session.setInFlightCount(0);
                sessionRepository.save(session);
                log.info("Reset in-flight count for session {} (turn refused)", sessionId);
            }
        });
    }

    /** Mark the session paused on a pending INPUT (the ask_user tool). */
    @Transactional
    public void markPendingInput(UUID sessionId, UUID messageId) {
        markPending(sessionId, messageId, PendingUserAction.INPUT);
    }

    /** Mark the session paused on a pending APPROVAL (request_approval). */
    @Transactional
    public void markPendingApproval(UUID sessionId, UUID messageId) {
        markPending(sessionId, messageId, PendingUserAction.APPROVAL);
    }

    private void markPending(UUID sessionId, UUID messageId, PendingUserAction action) {
        if (messageId == null) {
            return;
        }
        sessionRepository.findById(sessionId).ifPresent(session -> {
            if (session.getPendingMessageId() != null
                    && !messageId.equals(session.getPendingMessageId())) {
                // Pause-is-last makes this near-impossible; overwrite loudly.
                log.warn("Session {} pending {} {} superseded by {} {}",
                        sessionId, session.getPendingUserAction(),
                        session.getPendingMessageId(), action, messageId);
            }
            session.setPendingMessageId(messageId);
            session.setPendingUserAction(action);
            sessionRepository.save(session);
        });
    }

    /**
     * Guarded clear: only when the pair still points at {@code messageId} —
     * a late-firing expiry sweeper must not clear a newer pending action.
     */
    @Transactional
    public void clearPending(UUID sessionId, UUID messageId) {
        if (messageId == null) {
            return;
        }
        sessionRepository.findById(sessionId).ifPresent(session -> {
            if (messageId.equals(session.getPendingMessageId())) {
                session.setPendingMessageId(null);
                session.setPendingUserAction(null);
                sessionRepository.save(session);
            }
        });
    }
}
