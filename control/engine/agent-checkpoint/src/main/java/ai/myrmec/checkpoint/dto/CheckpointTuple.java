// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonProperty; import java.util.List;
public record CheckpointTuple(         @JsonProperty("config") RunnableConfig config,
        @JsonProperty("checkpoint") SerializerBlob checkpoint,         @JsonProperty("metadata") SerializerBlob metadata,
        @JsonProperty("parentConfig") RunnableConfig parentConfig,
        @JsonProperty("pendingWrites") List<PendingWrite> pendingWrites) { }
