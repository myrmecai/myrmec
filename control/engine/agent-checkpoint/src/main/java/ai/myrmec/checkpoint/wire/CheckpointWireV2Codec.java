// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.wire;

import ai.myrmec.checkpoint.validation.CheckpointValidationException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Minimal hand-written Protobuf 3 codec for checkpoint.wire.v2. The field
 * numbers are taken verbatim from checkpoint.proto; no protoc-generated code
 * or protobuf-java dependency is used. Only the wire types used by the
 * checkpoint protocol are supported: varint (0), fixed64 (1), length-delimited
 * (2), and fixed32 (5). Unknown fields of those wire types are skipped.
 */
public final class CheckpointWireV2Codec {

	public static final int PROTOCOL_VERSION = 2;
	public static final String WIRE_VERSION_HEADER = "X-Checkpoint-Wire-Version";
	public static final String MEDIA_TYPE = "application/x-protobuf";

	private static final int WIRE_VARINT = 0;
	private static final int WIRE_FIXED64 = 1;
	private static final int WIRE_LENGTH_DELIMITED = 2;
	private static final int WIRE_FIXED32 = 5;
	private static final long MAX_BODY_BYTES = 16L * 1024 * 1024;

	private CheckpointWireV2Codec() {
	}

	public record JsonValue(Kind kind, String stringValue, double numberValue,
			boolean booleanValue, List<JsonValue> arrayValue,
			Map<String, JsonValue> objectValue) {

		public enum Kind {
			STRING, NUMBER, BOOLEAN, NULL, ARRAY, OBJECT
		}

		public static JsonValue ofString(String value) {
			return new JsonValue(Kind.STRING, value, 0, false, null, null);
		}

		public static JsonValue ofNumber(double value) {
			return new JsonValue(Kind.NUMBER, null, value, false, null, null);
		}

		public static JsonValue ofBoolean(boolean value) {
			return new JsonValue(Kind.BOOLEAN, null, 0, value, null, null);
		}

		public static JsonValue ofNull() {
			return new JsonValue(Kind.NULL, null, 0, true, null, null);
		}

		public static JsonValue ofArray(List<JsonValue> values) {
			return new JsonValue(Kind.ARRAY, null, 0, false, values, null);
		}

		public static JsonValue ofObject(Map<String, JsonValue> values) {
			return new JsonValue(Kind.OBJECT, null, 0, false, null, values);
		}
	}

	public record RunnableConfig(Map<String, JsonValue> configurable, List<String> tags,
			Map<String, JsonValue> metadata, Integer recursionLimit,
			Integer maxConcurrency, Integer timeout) {
	}

	public record SerializerBlob(String type, byte[] value) {
	}

	public record PendingWrite(String taskId, String channel, String type,
			byte[] value, int idx) {
	}

	public record CheckpointTuple(RunnableConfig config, SerializerBlob checkpoint,
			SerializerBlob metadata, RunnableConfig parentConfig,
			List<PendingWrite> pendingWrites) {
	}

	public record PutCheckpointRequest(int protocolVersion, String threadId,
			String checkpointNs, String checkpointId, String parentCheckpointId,
			RunnableConfig config, SerializerBlob checkpoint, SerializerBlob metadata,
			Map<String, JsonValue> newVersions, Integer step, String source) {
	}

	public record PutWritesRequest(int protocolVersion, String threadId,
			String checkpointNs, String checkpointId, String taskId,
			List<PendingWrite> writes) {
	}

	/** Strictly checks the required transport header. */
	public static void checkHeader(String value) {
		if (!Integer.toString(PROTOCOL_VERSION).equals(value)) {
			throw invalid(WIRE_VERSION_HEADER + " must be " + PROTOCOL_VERSION);
		}
	}

	public static byte[] encodePutCheckpointRequest(PutCheckpointRequest request) {
		Writer writer = new Writer();
		writer.varint(1, request.protocolVersion());
		writer.string(2, request.threadId());
		writer.string(3, request.checkpointNs());
		writer.string(4, request.checkpointId());
		if (request.parentCheckpointId() != null) {
			writer.string(5, request.parentCheckpointId());
		}
		if (request.config() != null) {
			writer.message(6, writeRunnableConfig(request.config()).finish());
		}
		writer.message(7, writeSerializerBlob(request.checkpoint()).finish());
		writer.message(8, writeSerializerBlob(request.metadata()).finish());
		writeMap(9, request.newVersions(), writer);
		if (request.step() != null) {
			writer.varint(10, request.step());
		}
		if (request.source() != null) {
			writer.string(11, request.source());
		}
		return writer.finish();
	}

	public static PutCheckpointRequest decodePutCheckpoint(byte[] body) {
		Reader reader = body(body);
		int version = 0;
		boolean versionPresent = false;
		String threadId = "";
		String checkpointNs = "";
		String checkpointId = "";
		String parentCheckpointId = null;
		RunnableConfig config = null;
		SerializerBlob checkpoint = null;
		SerializerBlob metadata = null;
		Map<String, JsonValue> newVersions = new LinkedHashMap<>();
		Integer step = null;
		String source = null;
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					version = (int) reader.varint();
					versionPresent = true;
				}
				case 2 -> threadId = stringField(reader, field, wireType);
				case 3 -> checkpointNs = stringField(reader, field, wireType);
				case 4 -> checkpointId = stringField(reader, field, wireType);
				case 5 -> parentCheckpointId = stringField(reader, field, wireType);
				case 6 -> {
					requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
					config = readRunnableConfig(reader.message());
				}
				case 7 -> {
					requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
					checkpoint = readSerializerBlob(reader.message());
				}
				case 8 -> {
					requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
					metadata = readSerializerBlob(reader.message());
				}
				case 9 -> newVersions.putAll(readMapEntry(reader.message()));
				case 10 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					step = (int) reader.varint();
				}
				case 11 -> source = stringField(reader, field, wireType);
				default -> reader.skip(wireType, field);
			}
		}
		requireVersion(versionPresent, version);
		return new PutCheckpointRequest(version, threadId, checkpointNs, checkpointId,
				parentCheckpointId, config, checkpoint, metadata, newVersions, step, source);
	}

	public static byte[] encodePutWritesRequest(PutWritesRequest request) {
		Writer writer = new Writer();
		writer.varint(1, request.protocolVersion());
		writer.string(2, request.threadId());
		writer.string(3, request.checkpointNs());
		writer.string(4, request.checkpointId());
		writer.string(5, request.taskId());
		for (PendingWrite write : request.writes()) {
			writer.message(6, writePendingWrite(write).finish());
		}
		return writer.finish();
	}

	public static PutWritesRequest decodePutWrites(byte[] body) {
		Reader reader = body(body);
		int version = 0;
		boolean versionPresent = false;
		String threadId = "";
		String checkpointNs = "";
		String checkpointId = "";
		String taskId = "";
		List<PendingWrite> writes = new ArrayList<>();
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					version = (int) reader.varint();
					versionPresent = true;
				}
				case 2 -> threadId = stringField(reader, field, wireType);
				case 3 -> checkpointNs = stringField(reader, field, wireType);
				case 4 -> checkpointId = stringField(reader, field, wireType);
				case 5 -> taskId = stringField(reader, field, wireType);
				case 6 -> {
					requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
					writes.add(readPendingWrite(reader.message()));
				}
				default -> reader.skip(wireType, field);
			}
		}
		requireVersion(versionPresent, version);
		return new PutWritesRequest(version, threadId, checkpointNs, checkpointId,
				taskId, List.copyOf(writes));
	}

	/** PutCheckpointResponse: protocol_version = 2 and canonical config. */
	public static byte[] encodePutCheckpointResponse(RunnableConfig config) {
		Writer writer = new Writer();
		writer.varint(1, PROTOCOL_VERSION);
		writer.message(2, writeRunnableConfig(config).finish());
		return writer.finish();
	}

	/** GetTupleResponse: protocol_version = 2, tuple field 2. */
	public static byte[] encodeGetTuple(CheckpointTuple tuple) {
		Writer writer = new Writer();
		writer.varint(1, PROTOCOL_VERSION);
		writer.message(2, writeCheckpointTuple(tuple).finish());
		return writer.finish();
	}

	/** ListCheckpointsResponse: protocol_version = 2, repeated items field 2. */
	public static byte[] encodeList(List<CheckpointTuple> items) {
		Writer writer = new Writer();
		writer.varint(1, PROTOCOL_VERSION);
		for (CheckpointTuple item : items) {
			writer.message(2, writeCheckpointTuple(item).finish());
		}
		return writer.finish();
	}

	/** OkResponse: protocol_version = 2, ok = true. */
	public static byte[] encodeOk() {
		Writer writer = new Writer();
		writer.varint(1, PROTOCOL_VERSION);
		writer.varint(2, 1);
		return writer.finish();
	}

	/** ===================== message helpers ===================== */

	private static Writer writeRunnableConfig(RunnableConfig config) {
		Writer writer = new Writer();
		writeMap(1, config.configurable(), writer);
		for (String tag : config.tags()) {
			writer.string(2, tag);
		}
		writeMap(3, config.metadata(), writer);
		if (config.recursionLimit() != null) {
			writer.varint(4, config.recursionLimit());
		}
		if (config.maxConcurrency() != null) {
			writer.varint(5, config.maxConcurrency());
		}
		if (config.timeout() != null) {
			writer.varint(6, config.timeout());
		}
		return writer;
	}

	public static RunnableConfig readRunnableConfig(Reader reader) {
		Map<String, JsonValue> configurable = new LinkedHashMap<>();
		List<String> tags = new ArrayList<>();
		Map<String, JsonValue> metadata = new LinkedHashMap<>();
		Integer recursionLimit = null;
		Integer maxConcurrency = null;
		Integer timeout = null;
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> configurable.putAll(readMapEntry(requiredMessage(reader, field, wireType)));
				case 2 -> tags.add(stringField(reader, field, wireType));
				case 3 -> metadata.putAll(readMapEntry(requiredMessage(reader, field, wireType)));
				case 4 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					recursionLimit = (int) reader.varint();
				}
				case 5 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					maxConcurrency = (int) reader.varint();
				}
				case 6 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					timeout = (int) reader.varint();
				}
				default -> reader.skip(wireType, field);
			}
		}
		return new RunnableConfig(configurable, List.copyOf(tags), metadata,
				recursionLimit, maxConcurrency, timeout);
	}

	private static Writer writeSerializerBlob(SerializerBlob blob) {
		Writer writer = new Writer();
		writer.string(1, blob.type());
		writer.bytes(2, blob.value());
		return writer;
	}

	private static SerializerBlob readSerializerBlob(Reader reader) {
		String type = "";
		byte[] value = new byte[0];
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> type = stringField(reader, field, wireType);
				case 2 -> {
					requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
					value = reader.bytes();
				}
				default -> reader.skip(wireType, field);
			}
		}
		return new SerializerBlob(type, value);
	}

	private static Writer writePendingWrite(PendingWrite write) {
		Writer writer = new Writer();
		writer.string(1, write.taskId());
		writer.string(2, write.channel());
		writer.string(3, write.type());
		writer.bytes(4, write.value());
		// Proto3 int32 negatives are sign-extended to a ten-byte unsigned varint.
		writer.varint(5, write.idx());
		return writer;
	}

	private static PendingWrite readPendingWrite(Reader reader) {
		String taskId = "";
		String channel = "";
		String type = "";
		byte[] value = new byte[0];
		int idx = 0;
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> taskId = stringField(reader, field, wireType);
				case 2 -> channel = stringField(reader, field, wireType);
				case 3 -> type = stringField(reader, field, wireType);
				case 4 -> {
					requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
					value = reader.bytes();
				}
				case 5 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					idx = (int) reader.varint();
				}
				default -> reader.skip(wireType, field);
			}
		}
		return new PendingWrite(taskId, channel, type, value, idx);
	}

	private static Writer writeCheckpointTuple(CheckpointTuple tuple) {
		Writer writer = new Writer();
		if (tuple.config() != null) {
			writer.message(1, writeRunnableConfig(tuple.config()).finish());
		}
		writer.message(2, writeSerializerBlob(tuple.checkpoint()).finish());
		writer.message(3, writeSerializerBlob(tuple.metadata()).finish());
		if (tuple.parentConfig() != null) {
			writer.message(4, writeRunnableConfig(tuple.parentConfig()).finish());
		}
		for (PendingWrite write : tuple.pendingWrites()) {
			writer.message(5, writePendingWrite(write).finish());
		}
		return writer;
	}

	public static CheckpointTuple readCheckpointTuple(Reader reader) {
		RunnableConfig config = null;
		SerializerBlob checkpoint = null;
		SerializerBlob metadata = null;
		RunnableConfig parentConfig = null;
		List<PendingWrite> pendingWrites = new ArrayList<>();
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> config = readRunnableConfig(requiredMessage(reader, field, wireType));
				case 2 -> checkpoint = readSerializerBlob(requiredMessage(reader, field, wireType));
				case 3 -> metadata = readSerializerBlob(requiredMessage(reader, field, wireType));
				case 4 -> parentConfig = readRunnableConfig(requiredMessage(reader, field, wireType));
				case 5 -> pendingWrites.add(readPendingWrite(requiredMessage(reader, field, wireType)));
				default -> reader.skip(wireType, field);
			}
		}
		return new CheckpointTuple(config, checkpoint, metadata, parentConfig,
				List.copyOf(pendingWrites));
	}

	private static Writer writeJsonValue(JsonValue value) {
		Writer writer = new Writer();
		switch (value.kind()) {
			case STRING -> writer.string(1, value.stringValue());
			case NUMBER -> writer.doubleValue(2, value.numberValue());
			case BOOLEAN -> writer.varint(3, value.booleanValue() ? 1 : 0);
			case NULL -> writer.varint(4, 1);
			case ARRAY -> {
				Writer array = new Writer();
				for (JsonValue item : value.arrayValue()) {
					array.message(1, writeJsonValue(item).finish());
				}
				writer.message(5, array.finish());
			}
			case OBJECT -> {
				Writer object = new Writer();
				writeMap(1, value.objectValue(), object);
				writer.message(6, object.finish());
			}
		}
		return writer;
	}

	private static JsonValue readJsonValue(Reader reader) {
		JsonValue value = null;
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> value = JsonValue.ofString(stringField(reader, field, wireType));
				case 2 -> {
					requireWireType(field, wireType, WIRE_FIXED64);
					value = JsonValue.ofNumber(reader.doubleValue());
				}
				case 3 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					value = JsonValue.ofBoolean(reader.varint() != 0);
				}
				case 4 -> {
					requireWireType(field, wireType, WIRE_VARINT);
					value = reader.varint() != 0
							? JsonValue.ofNull()
							: JsonValue.ofBoolean(false);
				}
				case 5 -> {
					Reader array = requiredMessage(reader, field, wireType);
					List<JsonValue> items = new ArrayList<>();
					while (!array.finished()) {
						long itemTag = array.varint();
						if (field(itemTag) == 1) {
							items.add(readJsonValue(requiredMessage(array, 1, wireType(itemTag))));
						} else {
							array.skip(wireType(itemTag), field(itemTag));
						}
					}
					value = JsonValue.ofArray(List.copyOf(items));
				}
				case 6 -> value = JsonValue.ofObject(
						readJsonObject(requiredMessage(reader, field, wireType)));
				default -> reader.skip(wireType, field);
			}
		}
		return value == null ? JsonValue.ofNull() : value;
	}

	private static Map<String, JsonValue> readJsonObject(Reader reader) {
		Map<String, JsonValue> values = new LinkedHashMap<>();
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			if (field == 1) {
				values.putAll(readMapEntry(requiredMessage(reader, field, wireType)));
			} else {
				reader.skip(wireType, field);
			}
		}
		return values;
	}

	/** Map entries are repeated messages with key field 1 and value field 2. */
	private static void writeMap(int fieldNumber, Map<String, JsonValue> values,
			Writer writer) {
		if (values == null) {
			return;
		}
		for (Map.Entry<String, JsonValue> entry : new TreeMap<>(values).entrySet()) {
			Writer entryWriter = new Writer();
			entryWriter.string(1, entry.getKey());
			entryWriter.message(2, writeJsonValue(entry.getValue()).finish());
			writer.message(fieldNumber, entryWriter.finish());
		}
	}

	private static Map<String, JsonValue> readMapEntry(Reader reader) {
		String key = "";
		JsonValue value = null;
		while (!reader.finished()) {
			long tag = reader.varint();
			int field = field(tag);
			int wireType = wireType(tag);
			switch (field) {
				case 1 -> key = stringField(reader, field, wireType);
				case 2 -> value = readJsonValue(requiredMessage(reader, field, wireType));
				default -> reader.skip(wireType, field);
			}
		}
		Map<String, JsonValue> result = new LinkedHashMap<>();
		result.put(key, value == null ? JsonValue.ofNull() : value);
		return result;
	}

	private static Reader requiredMessage(Reader reader, int field, int wireType) {
		requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
		return reader.message();
	}

	private static String stringField(Reader reader, int field, int wireType) {
		requireWireType(field, wireType, WIRE_LENGTH_DELIMITED);
		return new String(reader.bytes(), StandardCharsets.UTF_8);
	}

	private static void requireVersion(boolean present, long version) {
		if (!present) {
			throw invalid("protocol_version is required");
		}
		if (version != PROTOCOL_VERSION) {
			throw invalid("protocol_version must be " + PROTOCOL_VERSION);
		}
	}

	private static Reader body(byte[] body) {
		if (body == null) {
			throw invalid("request body is required");
		}
		if (body.length > MAX_BODY_BYTES) {
			throw invalid("checkpoint request body exceeds maximum size");
		}
		return new Reader(body);
	}

	private static int field(long tag) {
		return (int) (tag >>> 3);
	}

	private static int wireType(long tag) {
		return (int) (tag & 0x07);
	}

	private static void requireWireType(int field, int actual, int expected) {
		if (actual != expected) {
			throw malformed("unexpected wire type for field " + field);
		}
	}

	private static CheckpointValidationException invalid(String message) {
		return new CheckpointValidationException(message);
	}

	private static CheckpointValidationException malformed(String detail) {
		return new CheckpointValidationException(
				"Invalid checkpoint protocol buffer (" + detail + ")");
	}

	/** Bounded Protobuf varint/length-delimited writer. */
	public static final class Writer {
		private byte[] buffer = new byte[64];
		private int position;

		public void varint(int fieldNumber, long value) {
			tag(fieldNumber, WIRE_VARINT);
			writeVarint(value);
		}

		public void doubleValue(int fieldNumber, double value) {
			tag(fieldNumber, WIRE_FIXED64);
			long bits = Double.doubleToRawLongBits(value);
			for (int shift = 0; shift < 64; shift += 8) {
				append((byte) (bits >>> shift));
			}
		}

		public void string(int fieldNumber, String value) {
			bytes(fieldNumber, value == null
					? new byte[0]
					: value.getBytes(StandardCharsets.UTF_8));
		}

		public void bytes(int fieldNumber, byte[] value) {
			tag(fieldNumber, WIRE_LENGTH_DELIMITED);
			writeVarint(value.length);
			append(value);
		}

		public void message(int fieldNumber, byte[] value) {
			bytes(fieldNumber, value);
		}

		public byte[] finish() {
			return Arrays.copyOf(buffer, position);
		}

		private void tag(int fieldNumber, int wireType) {
			if (fieldNumber <= 0) {
				throw malformed("invalid field number");
			}
			writeVarint(((long) fieldNumber << 3) | wireType);
		}

		private void writeVarint(long value) {
			long remaining = value;
			while ((remaining & ~0x7FL) != 0) {
				append((byte) ((remaining & 0x7F) | 0x80));
				remaining >>>= 7;
			}
			append((byte) remaining);
		}

		private void append(byte value) {
			ensureCapacity(1);
			buffer[position] = value;
			position += 1;
		}

		private void append(byte[] values) {
			ensureCapacity(values.length);
			System.arraycopy(values, 0, buffer, position, values.length);
			position += values.length;
		}

		private void ensureCapacity(int extra) {
			if (position + extra > buffer.length) {
				int capacity = Math.max(buffer.length * 2, position + extra);
				buffer = Arrays.copyOf(buffer, capacity);
			}
		}
	}

	/** Bounded Protobuf reader; all framing errors become validation errors. */
	public static final class Reader {
		private final byte[] bytes;
		private final int limit;
		private int position;

		public Reader(byte[] bytes) {
			this(bytes, 0, bytes.length);
		}

		private Reader(byte[] bytes, int offset, int limit) {
			this.bytes = bytes;
			this.position = offset;
			this.limit = limit;
		}

		public boolean finished() {
			return position >= limit;
		}

		public long varint() {
			long result = 0;
			for (int shift = 0; shift < 70; shift += 7) {
				if (position >= limit) {
					throw malformed("truncated varint");
				}
				byte current = bytes[position];
				position += 1;
				result |= (long) (current & 0x7F) << shift;
				if ((current & 0x80) == 0) {
					return result;
				}
			}
			throw malformed("varint exceeds 64 bits");
		}

		public long tag() {
			return varint();
		}

		public byte[] bytes() {
			long length = varint();
			if (length < 0 || length > limit - position || length > Integer.MAX_VALUE) {
				throw malformed("truncated length-delimited field");
			}
			int size = (int) length;
			byte[] result = Arrays.copyOfRange(bytes, position, position + size);
			position += size;
			return result;
		}

		public Reader message() {
			byte[] value = bytes();
			return new Reader(value, 0, value.length);
		}

		public double doubleValue() {
			if (limit - position < 8) {
				throw malformed("truncated fixed64");
			}
			long bits = 0;
			for (int shift = 0; shift < 64; shift += 8) {
				bits |= (long) (bytes[position] & 0xFF) << shift;
				position += 1;
			}
			return Double.longBitsToDouble(bits);
		}

		public void skip(int wireType, int field) {
			switch (wireType) {
				case WIRE_VARINT -> varint();
				case WIRE_FIXED64 -> fixed(8);
				case WIRE_LENGTH_DELIMITED -> bytes();
				case WIRE_FIXED32 -> fixed(4);
				default -> throw malformed("unknown wire type for field " + field);
			}
		}

		private void fixed(int size) {
			if (limit - position < size) {
				throw malformed("truncated fixed-width field");
			}
			position += size;
		}
	}
}
