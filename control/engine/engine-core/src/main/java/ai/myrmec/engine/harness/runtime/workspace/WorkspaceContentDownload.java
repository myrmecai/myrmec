// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;

public record WorkspaceContentDownload(
        byte[] bytes,
        String mediaType,
        long sizeBytes,
        String sha256,
        boolean isBinary,
        boolean truncated,
        Instant expiresAt) {}
