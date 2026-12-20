// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import java.util.List; import java.util.Optional; import java.util.UUID;
public interface CheckpointStorage {     void upsertCheckpoint(StoredCheckpoint checkpoint);
    void replaceWrites(CheckpointIdentity identity, List<StoredWrite> writes);     Optional<StoredCheckpoint> findCheckpoint(
            UUID ownerHostId,             String threadId,             String checkpointNs,             String checkpointId);
    List<StoredCheckpoint> listCheckpoints(             UUID ownerHostId,             String threadId,             String checkpointNs,
            String beforeCheckpointId,             int limit);     List<StoredWrite> findWrites(CheckpointIdentity identity);
    void deleteThread(UUID ownerHostId, String threadId); }
