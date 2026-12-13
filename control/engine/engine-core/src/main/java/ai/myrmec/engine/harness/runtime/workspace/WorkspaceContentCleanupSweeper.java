// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class WorkspaceContentCleanupSweeper {

    private final WorkspaceContentStore store;

    public WorkspaceContentCleanupSweeper(WorkspaceContentStore store) {
        this.store = store;
    }

    @Scheduled(fixedDelayString = "${myrmec.workspace.content.cleanup-ms:300000}")
    public void deleteExpired() {
        store.deleteExpired(Instant.now());
    }
}
