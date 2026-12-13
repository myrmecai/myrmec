// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceContentBlobRepository extends JpaRepository<WorkspaceContentBlob, UUID> {
    List<WorkspaceContentBlob> findByExpiresAtBefore(Instant now);
    List<WorkspaceContentBlob> findBySessionId(UUID sessionId);
}
