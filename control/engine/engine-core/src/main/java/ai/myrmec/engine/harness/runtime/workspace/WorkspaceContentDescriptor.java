// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;
import java.util.UUID;

public record WorkspaceContentDescriptor(
        UUID contentId,
        UUID sessionId,
        String requestId,
        String kind,
        long sizeBytes,
        String sha256,
        String mediaType,
        boolean isBinary,
        boolean truncated,
        Instant expiresAt) {}
