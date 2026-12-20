// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonProperty; import java.util.List;
public record ListResponse(@JsonProperty("items") List<CheckpointTuple> items) { }
