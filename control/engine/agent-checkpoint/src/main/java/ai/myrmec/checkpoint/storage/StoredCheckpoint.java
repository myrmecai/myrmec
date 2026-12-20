// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import ai.myrmec.checkpoint.dto.RunnableConfig; import ai.myrmec.checkpoint.dto.SerializerBlob;
import java.time.Instant; import java.util.Map; public record StoredCheckpoint(         CheckpointIdentity identity,
        String parentCheckpointId,         SerializerBlob checkpoint,         SerializerBlob metadata,         RunnableConfig config,
        Map<String, Object> newVersions,         Instant createdAt) { }
