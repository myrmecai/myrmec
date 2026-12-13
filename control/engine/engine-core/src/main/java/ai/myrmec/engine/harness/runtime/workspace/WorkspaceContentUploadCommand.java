// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

public record WorkspaceContentUploadCommand(
        String requestId,
        String kind,
        String mediaType,
        boolean isBinary,
        boolean truncated) {}
