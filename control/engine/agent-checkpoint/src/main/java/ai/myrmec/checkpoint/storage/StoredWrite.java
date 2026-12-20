// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

/** Full write key is identity plus taskId, channel and idx. */
public record StoredWrite(String taskId, String channel, String type, int idx,
		byte[] value) {
}