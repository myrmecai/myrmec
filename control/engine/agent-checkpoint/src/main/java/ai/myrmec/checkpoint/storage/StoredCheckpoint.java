// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import java.time.Instant;
import java.util.Map;

public record StoredCheckpoint(CheckpointIdentity identity,
		String parentCheckpointId, CheckpointWireV2Codec.SerializerBlob checkpoint,
		CheckpointWireV2Codec.SerializerBlob metadata,
		CheckpointWireV2Codec.RunnableConfig config,
		Map<String, CheckpointWireV2Codec.JsonValue> newVersions,
		Integer step, String source, Instant createdAt) {
}