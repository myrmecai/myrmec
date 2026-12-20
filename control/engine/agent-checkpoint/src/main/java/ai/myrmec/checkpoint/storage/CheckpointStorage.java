// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

import java.util.List;
import java.util.Optional;

public interface CheckpointStorage {

	void upsertCheckpoint(StoredCheckpoint checkpoint);

	void upsertWrites(CheckpointIdentity identity, List<StoredWrite> writes);

	Optional<StoredCheckpoint> findCheckpoint(String threadId, String checkpointNs,
			String checkpointId);

	List<StoredCheckpoint> listCheckpoints(String threadId, String checkpointNs,
			String beforeCheckpointId, int limit);

	List<StoredWrite> findWrites(CheckpointIdentity identity);

	void deleteThread(String threadId);
}