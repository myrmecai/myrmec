// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonProperty;
public record OkResponse(@JsonProperty("ok") boolean ok) { }
