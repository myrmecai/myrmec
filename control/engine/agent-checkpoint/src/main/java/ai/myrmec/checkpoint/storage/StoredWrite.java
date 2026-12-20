// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import ai.myrmec.checkpoint.dto.SerializerBlob; public record StoredWrite(         String taskId,
        String channel,         int idx,         SerializerBlob value) { }
