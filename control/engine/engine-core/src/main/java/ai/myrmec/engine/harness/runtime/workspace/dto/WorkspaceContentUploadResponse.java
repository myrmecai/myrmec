// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace.dto;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDescriptor;
import java.time.Instant;
import java.util.UUID;

public record WorkspaceContentUploadResponse(
        UUID contentId,
        UUID sessionId,
        String requestId,
        String kind,
        long sizeBytes,
        String sha256,
        String mediaType,
        boolean isBinary,
        boolean truncated,
        Instant expiresAt) {

    public static WorkspaceContentUploadResponse from(WorkspaceContentDescriptor descriptor) {
        return new WorkspaceContentUploadResponse(
                descriptor.contentId(), descriptor.sessionId(), descriptor.requestId(),
                descriptor.kind(), descriptor.sizeBytes(), descriptor.sha256(),
                descriptor.mediaType(), descriptor.isBinary(), descriptor.truncated(),
                descriptor.expiresAt());
    }
}
