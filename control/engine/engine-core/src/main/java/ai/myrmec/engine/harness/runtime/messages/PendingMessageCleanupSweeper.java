// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.messages;

import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Removes hidden PENDING message rows that never received a terminal frame. */
@Component
@RequiredArgsConstructor
public class PendingMessageCleanupSweeper {

    private final ConversationMessageRepository repository;

    @Scheduled(fixedDelayString = "${myrmec.message.pending-cleanup-ms:600000}")
    @Transactional
    public void deleteExpired() {
        repository.deleteByRoleAndCreatedAtBefore(
                ConversationMessage.Role.PENDING,
                Instant.now().minusSeconds(600));
    }
}
