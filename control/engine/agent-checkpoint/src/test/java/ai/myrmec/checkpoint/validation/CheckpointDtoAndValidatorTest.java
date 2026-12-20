// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckpointDtoAndValidatorTest {

	private final ObjectMapper mapper = new ObjectMapper();
	private final CheckpointRequestValidator validator = new CheckpointRequestValidator();

	private static byte[] raw(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static CheckpointWireV2Codec.RunnableConfig config(String checkpointId) {
		return new CheckpointWireV2Codec.RunnableConfig(
				Map.of("thread_id", CheckpointWireV2Codec.JsonValue.ofString("thread-1"),
						"checkpoint_ns", CheckpointWireV2Codec.JsonValue.ofString("ns/part"),
						"checkpoint_id", CheckpointWireV2Codec.JsonValue.ofString(checkpointId)),
				List.of("tag-1"), Map.of(), 25, 3, 10_000);
	}

	private static CheckpointWireV2Codec.PutCheckpointRequest put(String checkpointId) {
		return new CheckpointWireV2Codec.PutCheckpointRequest(
				2, "thread-1", "ns/part", checkpointId, "cp-0", config(checkpointId),
				new CheckpointWireV2Codec.SerializerBlob("json", raw("{\"id\":\"cp\"}")),
				new CheckpointWireV2Codec.SerializerBlob("json", raw("{\"step\":1}")),
				Map.of(), 1, "input");
	}

	private static CheckpointWireV2Codec.PutWritesRequest writes(List<Integer> indices) {
		return new CheckpointWireV2Codec.PutWritesRequest(
				2, "thread-1", "ns/part", "cp-1", "task-1",
				indices.stream().map(idx -> new CheckpointWireV2Codec.PendingWrite(
						"task-1", idx < 0 ? "__error__" : "channel", "json",
						raw("value"), idx)).toList());
	}

	@Test
	void errorResponseUsesExactStructuredJsonContract() throws Exception {
		String json = mapper.writeValueAsString(
				ai.myrmec.checkpoint.dto.ErrorResponse.of("VALIDATION_ERROR", "bad request"));
		JsonNode node = mapper.readTree(json);
		assertThat(node.fieldNames()).toIterable()
				.containsExactly("errorCode", "message", "details");
		assertThat(json).isEqualTo(
				"{\"errorCode\":\"VALIDATION_ERROR\",\"message\":\"bad request\",\"details\":[]}");
	}

	@Test
	void wireRecordsCarryRawBytesAndNeverBase64() {
		CheckpointWireV2Codec.PutCheckpointRequest request = put("cp-1");
		assertThat(request.checkpoint().value()).isEqualTo(raw("{\"id\":\"cp\"}"));
		assertThat(request.metadata().value()).isEqualTo(raw("{\"step\":1}"));
		assertThat(request.newVersions()).isEmpty();
		assertThat(CheckpointWireV2Codec.SerializerBlob.class.getRecordComponents())
				.extracting(component -> component.getName())
				.containsExactly("type", "value");
		assertThat(CheckpointWireV2Codec.SerializerBlob.class.getRecordComponents()[1]
				.getType()).isEqualTo(byte[].class);
		assertThat(CheckpointWireV2Codec.PendingWrite.class.getRecordComponents())
				.extracting(component -> component.getName())
				.containsExactly("taskId", "channel", "type", "value", "idx");
		assertThat(CheckpointWireV2Codec.PendingWrite.class.getRecordComponents()[3]
				.getType()).isEqualTo(byte[].class);
		assertThat(ai.myrmec.checkpoint.storage.CheckpointIdentity.class
				.getRecordComponents())
				.extracting(component -> component.getName())
				.containsExactly("threadId", "checkpointNs", "checkpointId");
	}

	@Test
	void putValidationRejectsMissingIdentityUnsupportedVersionAndOversizedBlobs() {
		validator.validatePut(put("cp-1"));
		assertThatThrownBy(() -> validator.validatePut(null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessage("request body is required");
		assertThatThrownBy(() -> validator.validatePut(new CheckpointWireV2Codec.PutCheckpointRequest(
				1, "thread-1", "", "cp-1", null, null,
				new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
				new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
				Map.of(), null, null)))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("protocol_version must be 2");
		assertThatThrownBy(() -> validator.validatePut(new CheckpointWireV2Codec.PutCheckpointRequest(
				2, "", "", "cp-1", null, null,
				new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
				new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
				Map.of(), null, null)))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("threadId must be non-empty");
		assertThatThrownBy(() -> validator.validatePut(new CheckpointWireV2Codec.PutCheckpointRequest(
				2, "thread-1", "", "cp-1", null, null,
				new CheckpointWireV2Codec.SerializerBlob("json",
						new byte[CheckpointRequestValidator.MAX_BLOB_BYTES + 1]),
				new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
				Map.of(), null, null)))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("checkpoint.value exceeds");
	}

	@Test
	void putWritesValidationRequiresIdentityAndExactSpecialIndexes() {
		validator.validatePutWrites(writes(List.of(0, -1)));
		assertThatThrownBy(() -> validator.validatePutWrites(new CheckpointWireV2Codec.PutWritesRequest(
				2, "thread-1", "", "", "task-1", List.of())))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("checkpointId must be non-empty");
		assertThatThrownBy(() -> validator.validatePutWrites(new CheckpointWireV2Codec.PutWritesRequest(
				2, "thread-1", "", "cp-1", "task-1", List.of(
						new CheckpointWireV2Codec.PendingWrite(
								"task-1", "__error__", "json", raw("x"), -2)))))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("__error__ write index must be -1");
		assertThatThrownBy(() -> validator.validatePutWrites(new CheckpointWireV2Codec.PutWritesRequest(
				2, "thread-1", "", "cp-1", "task-1", List.of(
						new CheckpointWireV2Codec.PendingWrite(
								"task-1", "channel", "json", raw("x"), -1)))))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("regular write index must be >= 0");
	}

	@Test
	void listValidationUsesBeforeCheckpointIdAndRejectsNonEmptyFilter() {
		CheckpointRequestValidator.ListQuery query = validator.validateList(
				"thread-1", "", 7, "cp-10", null);
		assertThat(query.threadId()).isEqualTo("thread-1");
		assertThat(query.checkpointNs()).isEmpty();
		assertThat(query.limit()).isEqualTo(7);
		assertThat(query.beforeCheckpointId()).isEqualTo("cp-10");
		assertThat(validator.validateList("thread-1", "", null, null, null).limit())
				.isEqualTo(100);
		assertThatThrownBy(() -> validator.validateList(
				"thread-1", "", 1, null, "{\"source\":\"input\"}"))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessage("Checkpoint metadata filters are not supported by protocol version 2");
		assertThatThrownBy(() -> validator.validateList("thread-1", "", 0, null, null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("limit must be positive");
	}

	@Test
	void pathValidationUsesExactBounds() {
		validator.validateGetTuple("thread-1", "", null);
		validator.validateDeleteThread("thread-1");
		assertThatThrownBy(() -> validator.validateGetTuple("", "", null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("threadId must be non-empty");
		assertThatThrownBy(() -> validator.validateGetTuple("t".repeat(256), "", null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("threadId exceeds 255");
		assertThatThrownBy(() -> validator.validateGetTuple("thread-1", "n".repeat(256), null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("checkpointNs exceeds 255");
		assertThatThrownBy(() -> validator.validateGetTuple("thread-1", "", "c".repeat(256)))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("checkpointId exceeds 255");
	}
}