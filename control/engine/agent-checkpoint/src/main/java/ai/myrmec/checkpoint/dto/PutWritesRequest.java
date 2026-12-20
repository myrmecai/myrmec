// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonProperty; import java.util.List;
public record PutWritesRequest(         @JsonProperty("config") RunnableConfig config,         @JsonProperty("taskId") String taskId,
        @JsonProperty("writes") List<PendingWrite> writes) { }
