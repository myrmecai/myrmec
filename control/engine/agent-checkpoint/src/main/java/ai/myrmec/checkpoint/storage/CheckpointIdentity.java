// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

/** Storage identity keyed only by explicit checkpoint fields. */
public record CheckpointIdentity(String threadId, String checkpointNs,
		String checkpointId) {
}