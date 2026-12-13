// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;
import java.util.UUID;

public interface WorkspaceContentStore {

    WorkspaceContentBlob put(UUID sessionId, byte[] bytes, WorkspaceContentUploadCommand command);

    Payload load(UUID contentId);

    void delete(WorkspaceContentBlob row);

    void deleteExpired(Instant now);

    record Payload(byte[] bytes, WorkspaceContentBlob metadata) {}
}
