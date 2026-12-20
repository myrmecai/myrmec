// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.service;

import ai.myrmec.checkpoint.security.CheckpointNotFoundException;
import ai.myrmec.checkpoint.storage.CheckpointIdentity;
import ai.myrmec.checkpoint.storage.CheckpointStorage;
import ai.myrmec.checkpoint.storage.StoredCheckpoint;
import ai.myrmec.checkpoint.storage.StoredWrite;
import ai.myrmec.checkpoint.validation.CheckpointRequestValidator;
import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

/**
 * Generic checkpoint service keyed only by explicit identity. It never decodes
 * opaque checkpoint or metadata blobs to infer ids.
 */
public class CheckpointService {

	private final CheckpointStorage storage;
	private final CheckpointRequestValidator validator;

	public CheckpointService(CheckpointStorage storage,
			CheckpointRequestValidator validator) {
		this.storage = storage;
		this.validator = validator;
	}

	@Transactional
	public CheckpointWireV2Codec.RunnableConfig put(
			CheckpointWireV2Codec.PutCheckpointRequest request) {
		validator.validatePut(request);
		CheckpointWireV2Codec.RunnableConfig canonical = canonicalConfig(
				request.config(), request.threadId(), request.checkpointNs(),
				request.checkpointId());
		CheckpointIdentity identity = new CheckpointIdentity(
				request.threadId(), request.checkpointNs(), request.checkpointId());
		String parentId = request.parentCheckpointId();
		if (parentId != null && parentId.equals(request.checkpointId())) {
			parentId = null;
		}
		storage.upsertCheckpoint(new StoredCheckpoint(
				identity, parentId, request.checkpoint(), request.metadata(),
				canonical, request.newVersions(), request.step(), request.source(),
				Instant.now()));
		return canonical;
	}

	@Transactional
	public void putWrites(CheckpointWireV2Codec.PutWritesRequest request) {
		validator.validatePutWrites(request);
		CheckpointIdentity identity = new CheckpointIdentity(
				request.threadId(), request.checkpointNs(), request.checkpointId());
		List<StoredWrite> writes = new ArrayList<>();
		for (CheckpointWireV2Codec.PendingWrite write : request.writes()) {
			writes.add(new StoredWrite(write.taskId(), write.channel(),
					write.type(), write.idx(), write.value()));
		}
		storage.upsertWrites(identity, writes);
	}

	public CheckpointWireV2Codec.CheckpointTuple getTuple(
			String threadId, String checkpointNs, String checkpointId) {
		validator.validateGetTuple(threadId, checkpointNs, checkpointId);
		StoredCheckpoint stored = storage.findCheckpoint(
					threadId, checkpointNs, checkpointId)
				.orElseThrow(CheckpointNotFoundException::new);
		return toWireTuple(stored);
	}

	public List<CheckpointWireV2Codec.CheckpointTuple> list(
			String threadId, String checkpointNs, Integer limit,
			String beforeCheckpointId, String filter) {
		CheckpointRequestValidator.ListQuery query = validator.validateList(
				threadId, checkpointNs, limit, beforeCheckpointId, filter);
		return storage.listCheckpoints(query.threadId(), query.checkpointNs(),
					query.beforeCheckpointId(), query.limit()).stream()
				.map(this::toWireTuple)
				.toList();
	}

	@Transactional
	public void deleteThread(String threadId) {
		validator.validateDeleteThread(threadId);
		storage.deleteThread(threadId);
	}

	private CheckpointWireV2Codec.CheckpointTuple toWireTuple(StoredCheckpoint stored) {
		List<CheckpointWireV2Codec.PendingWrite> pendingWrites = new ArrayList<>();
		for (StoredWrite write : storage.findWrites(stored.identity())) {
			pendingWrites.add(new CheckpointWireV2Codec.PendingWrite(
					write.taskId(), write.channel(), write.type(),
					write.value(), write.idx()));
		}
		CheckpointWireV2Codec.RunnableConfig parentConfig = null;
		if (stored.parentCheckpointId() != null) {
			parentConfig = canonicalConfig(null, stored.identity().threadId(),
					stored.identity().checkpointNs(), stored.parentCheckpointId());
		}
		return new CheckpointWireV2Codec.CheckpointTuple(
				stored.config(), stored.checkpoint(), stored.metadata(),
				parentConfig, pendingWrites);
	}

	private static CheckpointWireV2Codec.RunnableConfig canonicalConfig(
			CheckpointWireV2Codec.RunnableConfig requested, String threadId,
			String checkpointNs, String checkpointId) {
		Map<String, CheckpointWireV2Codec.JsonValue> configurable =
				new LinkedHashMap<>(requested == null || requested.configurable() == null
						? Map.of() : requested.configurable());
		configurable.put("thread_id",
				CheckpointWireV2Codec.JsonValue.ofString(threadId));
		configurable.put("checkpoint_ns",
				CheckpointWireV2Codec.JsonValue.ofString(checkpointNs));
		configurable.put("checkpoint_id",
				CheckpointWireV2Codec.JsonValue.ofString(checkpointId));
		return new CheckpointWireV2Codec.RunnableConfig(configurable,
				requested == null || requested.tags() == null
						? List.of() : requested.tags(),
				requested == null || requested.metadata() == null
						? Map.of() : requested.metadata(),
				requested == null ? null : requested.recursionLimit(),
				requested == null ? null : requested.maxConcurrency(),
				requested == null ? null : requested.timeout());
	}
}