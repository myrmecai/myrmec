// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.validation;

import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;

/** Boundary validation for the v2 Protobuf request records. */
public class CheckpointRequestValidator {

	public static final int MAX_BLOB_BYTES = 1_500_000;
	public static final int DEFAULT_LIST_LIMIT = 100;
	private static final int MAX_IDENTIFIER_LENGTH = 255;
	private static final String UNSUPPORTED_FILTER_MESSAGE =
			"Checkpoint metadata filters are not supported by protocol version 2";

	public void validatePut(CheckpointWireV2Codec.PutCheckpointRequest request) {
		if (request == null) {
			throw invalid("request body is required");
		}
		requireVersion(request.protocolVersion());
		requireLength("threadId", request.threadId(), false);
		requireLength("checkpointNs", request.checkpointNs(), true);
		requireLength("checkpointId", request.checkpointId(), false);
		if (request.parentCheckpointId() != null) {
			requireLength("parentCheckpointId", request.parentCheckpointId(), false);
		}
		if (request.source() != null) {
			requireLength("source", request.source(), false);
		}
		validateBlob("checkpoint", request.checkpoint());
		validateBlob("metadata", request.metadata());
		if (request.newVersions() == null) {
			throw invalid("newVersions is required");
		}
	}

	public void validatePutWrites(CheckpointWireV2Codec.PutWritesRequest request) {
		if (request == null) {
			throw invalid("request body is required");
		}
		requireVersion(request.protocolVersion());
		requireLength("threadId", request.threadId(), false);
		requireLength("checkpointNs", request.checkpointNs(), true);
		requireLength("checkpointId", request.checkpointId(), false);
		requireLength("taskId", request.taskId(), false);
		if (request.writes() == null) {
			throw invalid("writes is required");
		}
		for (CheckpointWireV2Codec.PendingWrite write : request.writes()) {
			if (write == null) {
				throw invalid("writes must not contain null");
			}
			requireLength("taskId", write.taskId(), false);
			requireLength("channel", write.channel(), true);
			requireLength("type", write.type(), false);
			validateBytes("write.value", write.value());
			validateWriteIndex(write);
		}
	}

	public void validateGetTuple(String threadId, String checkpointNs, String checkpointId) {
		requireLength("threadId", threadId, false);
		requireLength("checkpointNs", checkpointNs, true);
		if (checkpointId != null) {
			requireLength("checkpointId", checkpointId, false);
		}
	}

	public void validateDeleteThread(String threadId) {
		requireLength("threadId", threadId, false);
	}

	public ListQuery validateList(String threadId, String checkpointNs, Integer limit,
			String beforeCheckpointId, String filter) {
		requireLength("threadId", threadId, false);
		requireLength("checkpointNs", checkpointNs, true);
		int resolvedLimit = limit == null ? DEFAULT_LIST_LIMIT : limit;
		if (resolvedLimit <= 0) {
			throw invalid("limit must be positive");
		}
		if (beforeCheckpointId != null && !beforeCheckpointId.isEmpty()) {
			requireLength("beforeCheckpointId", beforeCheckpointId, false);
		}
		if (filter != null && !filter.isEmpty()) {
			throw invalid(UNSUPPORTED_FILTER_MESSAGE);
		}
		return new ListQuery(threadId, checkpointNs == null ? "" : checkpointNs,
				resolvedLimit,
				beforeCheckpointId == null || beforeCheckpointId.isEmpty()
						? null : beforeCheckpointId);
	}

	private void requireVersion(int version) {
		if (version != CheckpointWireV2Codec.PROTOCOL_VERSION) {
			throw invalid("protocol_version must be 2");
		}
	}

	private void validateBlob(String name, CheckpointWireV2Codec.SerializerBlob blob) {
		if (blob == null) {
			throw invalid(name + " is required");
		}
		requireLength(name + ".type", blob.type(), false);
		validateBytes(name + ".value", blob.value());
	}

	private void validateBytes(String name, byte[] value) {
		if (value == null) {
			throw invalid(name + " is required");
		}
		if (value.length > MAX_BLOB_BYTES) {
			throw invalid(name + " exceeds " + MAX_BLOB_BYTES + " bytes");
		}
	}

	private void validateWriteIndex(CheckpointWireV2Codec.PendingWrite write) {
		int idx = write.idx();
		int expected = switch (write.channel()) {
			case "__error__" -> -1;
			case "__scheduled__" -> -2;
			case "__interrupt__" -> -3;
			case "__resume__" -> -4;
			default -> Integer.MIN_VALUE;
		};
		if (expected != Integer.MIN_VALUE && idx != expected) {
			throw invalid(write.channel() + " write index must be " + expected);
		}
		if (expected == Integer.MIN_VALUE && idx < 0) {
			throw invalid("regular write index must be >= 0");
		}
	}

	private void requireLength(String name, String value, boolean emptyAllowed) {
		if (value == null) {
			throw invalid(name + (emptyAllowed
					? " must not be null"
					: " must be non-empty and at most 255 characters"));
		}
		if (value.length() > MAX_IDENTIFIER_LENGTH) {
			throw invalid(name + " exceeds 255 characters");
		}
		if (!emptyAllowed && value.isEmpty()) {
			throw invalid(name + " must be non-empty");
		}
	}

	private CheckpointValidationException invalid(String message) {
		return new CheckpointValidationException(message);
	}

	public record ListQuery(String threadId, String checkpointNs, int limit,
			String beforeCheckpointId) {
	}
}