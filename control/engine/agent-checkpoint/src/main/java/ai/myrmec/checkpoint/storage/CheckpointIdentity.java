// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import java.util.UUID; public record CheckpointIdentity(         UUID ownerHostId,
        String threadId,         String checkpointNs,         String checkpointId) { }
