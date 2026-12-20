// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.myrmec.checkpoint.validation.CheckpointValidationException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckpointWireV2CodecTest {

	private static byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] blob(byte[]... parts) {
		int length = 0;
		for (byte[] part : parts) {
			length += part.length;
		}
		byte[] result = new byte[length];
		int offset = 0;
		for (byte[] part : parts) {
			System.arraycopy(part, 0, result, offset, part.length);
			offset += part.length;
		}
		return result;
	}

	private static byte[] hex(String value) {
		byte[] result = new byte[value.length() / 2];
		for (int i = 0; i < result.length; i += 1) {
			result[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
		}
		return result;
	}

	@Test
	void putCheckpointRequestRoundTripsIdentityConfigOptionalScalarsAndRawBytes() {
		Map<String, CheckpointWireV2Codec.JsonValue> configurable = new LinkedHashMap<>();
		configurable.put("thread_id", CheckpointWireV2Codec.JsonValue.ofString("thread-1"));
		configurable.put("checkpoint_ns", CheckpointWireV2Codec.JsonValue.ofString("ns/part"));
		Map<String, CheckpointWireV2Codec.JsonValue> metadata = new LinkedHashMap<>();
		metadata.put("source", CheckpointWireV2Codec.JsonValue.ofString("input"));
		metadata.put("score", CheckpointWireV2Codec.JsonValue.ofNumber(1.5));
		metadata.put("active", CheckpointWireV2Codec.JsonValue.ofBoolean(true));
		metadata.put("missing", CheckpointWireV2Codec.JsonValue.ofNull());
		metadata.put("nested", CheckpointWireV2Codec.JsonValue.ofArray(List.of(
				CheckpointWireV2Codec.JsonValue.ofNumber(2),
				CheckpointWireV2Codec.JsonValue.ofObject(Map.of(
						"child", CheckpointWireV2Codec.JsonValue.ofString("yes"))))));
		CheckpointWireV2Codec.RunnableConfig config = new CheckpointWireV2Codec.RunnableConfig(
				configurable, List.of("tag-1", "tag-2"), metadata, 25, 3, 10_000);
		CheckpointWireV2Codec.PutCheckpointRequest request =
				new CheckpointWireV2Codec.PutCheckpointRequest(
						2, "thread-1", "ns/part", "cp-1", "cp-0", config,
						new CheckpointWireV2Codec.SerializerBlob("json", bytes("{\"id\":\"cp-1\"}")),
						new CheckpointWireV2Codec.SerializerBlob("json", bytes("{\"step\":1}")),
						Map.of("answer", CheckpointWireV2Codec.JsonValue.ofNumber(42)),
						1, "input");

		CheckpointWireV2Codec.PutCheckpointRequest decoded =
				CheckpointWireV2Codec.decodePutCheckpoint(
						CheckpointWireV2Codec.encodePutCheckpointRequest(request));

		// Java records compare byte[] by identity; use recursive (value) equality.
		assertThat(decoded).usingRecursiveComparison().isEqualTo(request);
		assertThat(decoded.checkpoint().value()).isEqualTo(bytes("{\"id\":\"cp-1\"}"));
		assertThat(decoded.parentCheckpointId()).isEqualTo("cp-0");
		assertThat(decoded.step()).isEqualTo(1);
		assertThat(decoded.source()).isEqualTo("input");
		assertThat(decoded.config().configurable().get("thread_id"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("thread-1"));
		assertThat(decoded.newVersions().get("answer"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNumber(42));
	}

	@Test
	void codecUsesExactProtoFieldNumbersAndJsonValueOneofNumbers() {
		// PutCheckpointRequest: field 1 varint = 2; field 2 length-delimited thread_id.
		byte[] put = CheckpointWireV2Codec.encodePutCheckpointRequest(
				new CheckpointWireV2Codec.PutCheckpointRequest(
						2, "t", "", "c", null, null,
						new CheckpointWireV2Codec.SerializerBlob("json", new byte[0]),
						new CheckpointWireV2Codec.SerializerBlob("json", new byte[0]),
						Map.of(), null, null));
		assertThat(put).startsWith(hex("0802"));
		assertThat(put).contains(hex("120174"));

		// PutWritesRequest: repeated PendingWrite at field 6; PendingWrite.idx = -1
		// is a negative int32 encoded as a ten-byte two's-complement varint.
		byte[] writes = CheckpointWireV2Codec.encodePutWritesRequest(
				new CheckpointWireV2Codec.PutWritesRequest(
						2, "t", "", "c", "task-1", List.of(
								new CheckpointWireV2Codec.PendingWrite(
										"task-1", "__error__", "json",
										bytes("err"), -1))));
		assertThat(writes).startsWith(hex("0802"));
		assertThat(writes).contains(hex("32"));
		assertThat(writes).contains(hex("28ffffffffffffffffff01"));

		// JsonValue: null_value is field 4 (tag 0x20), value true (0x01).
		assertThat(CheckpointWireV2Codec.encodePutCheckpointRequest(
				new CheckpointWireV2Codec.PutCheckpointRequest(
						2, "t", "", "c", null, null,
						new CheckpointWireV2Codec.SerializerBlob("json", new byte[0]),
						new CheckpointWireV2Codec.SerializerBlob("json", new byte[0]),
						Map.of("nil", CheckpointWireV2Codec.JsonValue.ofNull()),
						null, null)))
				.contains(hex("2001"));

		// Responses: protocol_version field 1, ok field 2, tuple field 2, items field 2.
		assertThat(CheckpointWireV2Codec.encodeOk()).isEqualTo(hex("08021001"));
		assertThat(CheckpointWireV2Codec.encodeList(List.of())).isEqualTo(hex("0802"));
		assertThat(CheckpointWireV2Codec.encodeGetTuple(
				new CheckpointWireV2Codec.CheckpointTuple(
						null, new CheckpointWireV2Codec.SerializerBlob("json", bytes("x")),
						new CheckpointWireV2Codec.SerializerBlob("json", bytes("y")),
						null, List.of())))
				.startsWith(hex("080212"));
	}

	@Test
	void putWritesRequestRoundTripsRepeatedWritesBinaryValuesAndNegativeIndices() {
		List<CheckpointWireV2Codec.PendingWrite> writes = List.of(
				new CheckpointWireV2Codec.PendingWrite(
						"task-1", "channel", "json", new byte[] {0, 1, -1, 127}, 0),
				new CheckpointWireV2Codec.PendingWrite(
						"task-1", "__error__", "json", bytes("{\"error\":true}"), -1),
				new CheckpointWireV2Codec.PendingWrite(
						"task-2", "__scheduled__", "binary", new byte[] {-128, 0}, -2));
		CheckpointWireV2Codec.PutWritesRequest request =
				new CheckpointWireV2Codec.PutWritesRequest(
						2, "thread-1", "", "cp-1", "task-1", writes);

		CheckpointWireV2Codec.PutWritesRequest decoded = CheckpointWireV2Codec.decodePutWrites(
				CheckpointWireV2Codec.encodePutWritesRequest(request));

		assertThat(decoded).usingRecursiveComparison().isEqualTo(request);
		assertThat(decoded.writes()).hasSize(3);
		assertThat(decoded.writes().get(0).value()).isEqualTo(new byte[] {0, 1, -1, 127});
		assertThat(decoded.writes().get(2).taskId()).isEqualTo("task-2");
		assertThat(decoded.writes().get(2).idx()).isEqualTo(-2);
	}

	@Test
	void putCheckpointResponseCarriesProtocolVersionAndCanonicalConfig() {
		CheckpointWireV2Codec.RunnableConfig config = new CheckpointWireV2Codec.RunnableConfig(
				Map.of("thread_id", CheckpointWireV2Codec.JsonValue.ofString("thread-1"),
						"checkpoint_ns", CheckpointWireV2Codec.JsonValue.ofString(""),
						"checkpoint_id", CheckpointWireV2Codec.JsonValue.ofString("cp-1")),
				List.of(), Map.of(), null, null, null);

		byte[] response = CheckpointWireV2Codec.encodePutCheckpointResponse(config);
		CheckpointWireV2Codec.Reader reader = new CheckpointWireV2Codec.Reader(response);
		assertThat(reader.tag()).isEqualTo(0x08);
		assertThat(reader.varint()).isEqualTo(2);
		assertThat(reader.tag()).isEqualTo(0x12);
		assertThat(CheckpointWireV2Codec.readRunnableConfig(reader.message()))
				.isEqualTo(config);
		assertThat(reader.finished()).isTrue();
	}

	@Test
	void responsesRoundTripTuplesListsAndOkWithNestedJsonValues() {
		CheckpointWireV2Codec.JsonValue nested = CheckpointWireV2Codec.JsonValue.ofObject(
				Map.of("array", CheckpointWireV2Codec.JsonValue.ofArray(List.of(
						CheckpointWireV2Codec.JsonValue.ofNull(),
						CheckpointWireV2Codec.JsonValue.ofBoolean(false),
						CheckpointWireV2Codec.JsonValue.ofString("s")))));
		CheckpointWireV2Codec.RunnableConfig config = new CheckpointWireV2Codec.RunnableConfig(
				Map.of("checkpoint_id", CheckpointWireV2Codec.JsonValue.ofString("cp-1")),
				List.of("tag"), Map.of("nested", nested), 25, null, null);
		CheckpointWireV2Codec.CheckpointTuple tuple =
				new CheckpointWireV2Codec.CheckpointTuple(
						config,
						new CheckpointWireV2Codec.SerializerBlob("json", bytes("checkpoint")),
						new CheckpointWireV2Codec.SerializerBlob("json", bytes("metadata")),
						config,
						List.of(new CheckpointWireV2Codec.PendingWrite(
								"task-1", "channel", "json", bytes("value"), 0)));

		CheckpointWireV2Codec.Reader getTuple =
				new CheckpointWireV2Codec.Reader(CheckpointWireV2Codec.encodeGetTuple(tuple));
		assertThat(getTuple.tag()).isEqualTo(0x08);
		assertThat(getTuple.varint()).isEqualTo(2);
		assertThat(getTuple.tag()).isEqualTo(0x12);
		assertThat(CheckpointWireV2Codec.readCheckpointTuple(getTuple.message()))
				.usingRecursiveComparison().isEqualTo(tuple);
		assertThat(getTuple.finished()).isTrue();

		CheckpointWireV2Codec.Reader list =
				new CheckpointWireV2Codec.Reader(CheckpointWireV2Codec.encodeList(List.of(tuple)));
		assertThat(list.tag()).isEqualTo(0x08);
		assertThat(list.varint()).isEqualTo(2);
		assertThat(list.tag()).isEqualTo(0x12);
		assertThat(CheckpointWireV2Codec.readCheckpointTuple(list.message()))
				.usingRecursiveComparison().isEqualTo(tuple);
		assertThat(list.finished()).isTrue();

		CheckpointWireV2Codec.Reader ok =
				new CheckpointWireV2Codec.Reader(CheckpointWireV2Codec.encodeOk());
		assertThat(ok.tag()).isEqualTo(0x08);
		assertThat(ok.varint()).isEqualTo(2);
		assertThat(ok.tag()).isEqualTo(0x10);
		assertThat(ok.varint()).isEqualTo(1);
		assertThat(ok.finished()).isTrue();
	}

	@Test
	void decodesAndReencodesCommittedSdkGoldenRequestBytes() {
		// Produced by agent-sdk/src/agent/execution/checkpointWireV2Codec.ts.
		// Covers FIXED64 doubles, null_value, nested JsonObject map entries,
		// explicit identity, optional step/source and 64-bit negative idx.
		byte[] sdkPut = hex("080212087468726561642d311a076e732f70617274220463702d312a0463702d30325a"
				+ "0a170a097468726561645f6964120a0a087468726561642d3112037461671a0e0a016e"
				+ "120911000000000000f83f1a1d0a066e6573746564121332110a0f0a056368696c641206"
				+ "2a040a0218011a090a036e696c1202200120193a0e0a046a736f6e12066f7061717565"
				+ "420c0a046a736f6e12046d6574614a130a06616e737765721209110000000000004540"
				+ "50015a05696e707574");
		CheckpointWireV2Codec.PutCheckpointRequest put =
				CheckpointWireV2Codec.decodePutCheckpoint(sdkPut);
		assertThat(put.protocolVersion()).isEqualTo(2);
		assertThat(put.threadId()).isEqualTo("thread-1");
		assertThat(put.checkpointNs()).isEqualTo("ns/part");
		assertThat(put.checkpointId()).isEqualTo("cp-1");
		assertThat(put.parentCheckpointId()).isEqualTo("cp-0");
		assertThat(put.step()).isEqualTo(1);
		assertThat(put.source()).isEqualTo("input");
		assertThat(put.checkpoint().value()).isEqualTo(bytes("opaque"));
		assertThat(put.config().metadata().get("n"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNumber(1.5));
		assertThat(put.config().metadata().get("nil"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNull());
		assertThat(put.config().metadata().get("nested").objectValue()
				.get("child").arrayValue().get(0))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofBoolean(true));
		assertThat(put.newVersions().get("answer"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNumber(42));
		assertThat(CheckpointWireV2Codec.encodePutCheckpointRequest(put))
				.isEqualTo(sdkPut);

		byte[] sdkWrites = hex("080212087468726561642d311a00220463702d312a067461736b2d31321c"
				+ "0a067461736b2d3112076368616e6e656c1a046a736f6e220176280032270a067461736b"
				+ "2d3112095f5f6572726f725f5f1a046a736f6e22016528ffffffffffffffffff01");
		CheckpointWireV2Codec.PutWritesRequest writes =
				CheckpointWireV2Codec.decodePutWrites(sdkWrites);
		assertThat(writes.taskId()).isEqualTo("task-1");
		assertThat(writes.writes()).hasSize(2);
		assertThat(writes.writes().get(1).idx()).isEqualTo(-1);
		assertThat(writes.writes().get(1).value()).isEqualTo(bytes("e"));
		assertThat(CheckpointWireV2Codec.encodePutWritesRequest(writes))
				.isEqualTo(sdkWrites);
	}

	@Test
	void javaProducedResponsesMatchSdkGoldenBytes() {
		CheckpointWireV2Codec.RunnableConfig config =
				new CheckpointWireV2Codec.RunnableConfig(
						Map.of("checkpoint_id",
								CheckpointWireV2Codec.JsonValue.ofString("cp-1"),
								"checkpoint_ns",
								CheckpointWireV2Codec.JsonValue.ofString(""),
								"thread_id",
								CheckpointWireV2Codec.JsonValue.ofString("thread-1")),
						List.of("tag"),
						Map.of("n", CheckpointWireV2Codec.JsonValue.ofNumber(1.5),
								"nil", CheckpointWireV2Codec.JsonValue.ofNull()),
						null, null, null);
		String sdkResponse = "080212670a170a0d636865636b706f696e745f696412060a0463702d310a130a0d"
				+ "636865636b706f696e745f6e7312020a000a170a097468726561645f6964120a0a08"
				+ "7468726561642d3112037461671a0e0a016e120911000000000000f83f1a090a036e"
				+ "696c12022001";
		assertThat(CheckpointWireV2Codec.encodePutCheckpointResponse(config))
				.isEqualTo(hex(sdkResponse));
		assertThat(CheckpointWireV2Codec.encodeOk()).isEqualTo(hex("08021001"));
		assertThat(CheckpointWireV2Codec.encodeList(List.of())).isEqualTo(hex("0802"));
	}

	@Test
	void checkHeaderRejectsMissingAndInvalidVersion() {
		CheckpointWireV2Codec.checkHeader("2");
		assertThatThrownBy(() -> CheckpointWireV2Codec.checkHeader(null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessage("X-Checkpoint-Wire-Version must be 2");
		assertThatThrownBy(() -> CheckpointWireV2Codec.checkHeader(""))
				.isInstanceOf(CheckpointValidationException.class);
		assertThatThrownBy(() -> CheckpointWireV2Codec.checkHeader("1"))
				.isInstanceOf(CheckpointValidationException.class);
		assertThatThrownBy(() -> CheckpointWireV2Codec.checkHeader(" 2"))
				.isInstanceOf(CheckpointValidationException.class);
		assertThatThrownBy(() -> CheckpointWireV2Codec.checkHeader("3"))
				.isInstanceOf(CheckpointValidationException.class);
	}

	@Test
	void unsupportedBodyProtocolVersionIsRejected() {
		byte[] badPut = blob(hex("0801"), hex("120174"));
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(badPut))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("protocol_version must be 2");
		byte[] badWrites = blob(hex("0803"), hex("120174"));
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutWrites(badWrites))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("protocol_version must be 2");
		byte[] missingVersion = hex("120174");
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(missingVersion))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("protocol_version is required");
	}

	@Test
	void truncatedInvalidVarintAndTruncatedFramesAreValidationErrors() {
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(
				new byte[] {0x08}))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("Invalid checkpoint protocol buffer");
		// 0x08 followed by ten continuation bytes and 0x01 exceeds the 64-bit
		// varint limit of ten bytes.
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(
				hex("088080808080808080808001")))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("Invalid checkpoint protocol buffer");
		byte[] truncatedFrame = blob(hex("0802"), hex("12057468"));
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(truncatedFrame))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("Invalid checkpoint protocol buffer");
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutWrites(
				blob(hex("0802"), hex("3205"))))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("Invalid checkpoint protocol buffer");
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(null))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("request body is required");
		assertThatThrownBy(() -> CheckpointWireV2Codec.decodePutCheckpoint(new byte[0]))
				.isInstanceOf(CheckpointValidationException.class)
				.hasMessageContaining("protocol_version is required");
	}

	@Test
	void decodesCrossLanguageGoldenVectorsWithFixed64AndNegativeInt32() {
		byte[] putHex = hex("080212087468726561642d311a00220463702d312a0463702d303259"
				+ "0a170a0d636865636b706f696e745f696412060a0463702d310a130a0d636865636b"
				+ "706f696e745f6e7312020a000a100a0a6e756c6c5f76616c7565120220010a170a09"
				+ "7468726561645f6964120a0a087468726561642d313a0b0a046a736f6e1203010203"
				+ "420a0a046a736f6e120204054a140a076368616e6e656c120911000000000000f03f"
				+ "50035a046c6f6f70");
		CheckpointWireV2Codec.PutCheckpointRequest put =
				CheckpointWireV2Codec.decodePutCheckpoint(putHex);
		assertThat(put.protocolVersion()).isEqualTo(2);
		assertThat(put.threadId()).isEqualTo("thread-1");
		assertThat(put.checkpointNs()).isEmpty();
		assertThat(put.checkpointId()).isEqualTo("cp-1");
		assertThat(put.parentCheckpointId()).isEqualTo("cp-0");
		assertThat(put.config().configurable().get("null_value"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNull());
		assertThat(put.checkpoint().type()).isEqualTo("json");
		assertThat(put.checkpoint().value()).isEqualTo(hex("010203"));
		assertThat(put.metadata().type()).isEqualTo("json");
		assertThat(put.metadata().value()).isEqualTo(hex("0405"));
		assertThat(put.newVersions().get("channel"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNumber(1.0));
		assertThat(put.step()).isEqualTo(3);
		assertThat(put.source()).isEqualTo("loop");
		assertThat(CheckpointWireV2Codec.encodePutCheckpointRequest(put))
				.isEqualTo(putHex);

		byte[] writesHex = hex("080212087468726561642d311a00220463702d312a067461736b2d31321d"
				+ "0a067461736b2d3112076368616e6e656c1a046a736f6e22020607280032270a0674"
				+ "61736b2d3112095f5f6572726f725f5f1a046a736f6e22010828ffffffffffffffff"
				+ "ff01");
		CheckpointWireV2Codec.PutWritesRequest writes =
				CheckpointWireV2Codec.decodePutWrites(writesHex);
		assertThat(writes.protocolVersion()).isEqualTo(2);
		assertThat(writes.threadId()).isEqualTo("thread-1");
		assertThat(writes.checkpointNs()).isEmpty();
		assertThat(writes.checkpointId()).isEqualTo("cp-1");
		assertThat(writes.taskId()).isEqualTo("task-1");
		assertThat(writes.writes()).hasSize(2);
		assertThat(writes.writes().get(0).idx()).isZero();
		assertThat(writes.writes().get(0).value()).isEqualTo(hex("0607"));
		assertThat(writes.writes().get(1).channel()).isEqualTo("__error__");
		assertThat(writes.writes().get(1).idx()).isEqualTo(-1);
		assertThat(writes.writes().get(1).value()).isEqualTo(hex("08"));
		assertThat(CheckpointWireV2Codec.encodePutWritesRequest(writes))
				.isEqualTo(writesHex);
	}
}
