// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web;

import ai.myrmec.checkpoint.service.CheckpointService;
import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import java.util.List;
import org.springframework.transaction.support.TransactionTemplate;

final class TransactionalCheckpointService extends CheckpointService {

	private final CheckpointService delegate;
	private final TransactionTemplate transactionTemplate;

	TransactionalCheckpointService(CheckpointService delegate,
			TransactionTemplate transactionTemplate) {
		super(null, null);
		this.delegate = delegate;
		this.transactionTemplate = transactionTemplate;
	}

	@Override
	public CheckpointWireV2Codec.RunnableConfig put(
			CheckpointWireV2Codec.PutCheckpointRequest request) {
		return transactionTemplate.execute(status -> delegate.put(request));
	}

	@Override
	public void putWrites(CheckpointWireV2Codec.PutWritesRequest request) {
		transactionTemplate.execute(status -> {
			delegate.putWrites(request);
			return null;
		});
	}

	@Override
	public CheckpointWireV2Codec.CheckpointTuple getTuple(
			String threadId, String checkpointNs, String checkpointId) {
		return delegate.getTuple(threadId, checkpointNs, checkpointId);
	}

	@Override
	public List<CheckpointWireV2Codec.CheckpointTuple> list(
			String threadId, String checkpointNs, Integer limit,
			String beforeCheckpointId, String filter) {
		return delegate.list(threadId, checkpointNs, limit, beforeCheckpointId, filter);
	}

	@Override
	public void deleteThread(String threadId) {
		transactionTemplate.execute(status -> {
			delegate.deleteThread(threadId);
			return null;
		});
	}
}