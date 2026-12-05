// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation;

import java.util.UUID;

import org.springframework.stereotype.Service;

import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.run.UserMessageDispatcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Decides a pending conversation approval AND resumes the agent — all-or-nothing.
 * Delegates to {@link UserMessageDispatcher#decideApproval}, which persists the
 * decision and sends the immediate {@code execution.start.resume} in a single
 * transaction. A closed / missing live session is a hard 409 (the decision is
 * NOT persisted; the client must {@code start} then re-submit).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ApprovalDecisionDispatcher {

    private final UserMessageDispatcher userMessageDispatcher;

    /**
     * Decide + resume a pending APPROVAL_REQUEST atomically.
     *
     * @param conversationId the conversation whose agent must resume
     * @param messageId      the APPROVAL_REQUEST row id
     * @param userId         the decider
     * @param decision       APPROVED or REJECTED
     * @param comment        the decider's optional comment
     * @return the persisted decision + response rows
     */
    public ConversationService.ApprovalDecisionResult decide(
            UUID conversationId, UUID messageId, UUID userId,
            ConversationMessage.ApprovalStatus decision, String comment) {
        ConversationService.ApprovalDecisionResult result = userMessageDispatcher.decideApproval(
                conversationId, messageId, userId, decision, comment);
        log.info("Decided approval {} for conv {} ({})",
                messageId, conversationId, decision);
        return result;
    }
}