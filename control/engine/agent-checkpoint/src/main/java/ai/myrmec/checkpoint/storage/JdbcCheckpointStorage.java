// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * JDBC storage for Protobuf v2. All opaque payloads are raw byte[] columns.
 * Upserts use portable UPDATE-then-INSERT statements because H2's
 * MERGE ... KEY syntax is rejected by PostgreSQL; no sibling writes are deleted.
 */
public class JdbcCheckpointStorage implements CheckpointStorage {

	private static final String SELECT_CHECKPOINT_COLUMNS = """
			SELECT thread_id, checkpoint_ns, checkpoint_id,
			       parent_checkpoint_id, checkpoint_type, checkpoint_blob,
			       metadata_type, metadata_blob, config_json, new_versions_json,
			       step, source, created_at
			FROM agent_checkpoints
			""";

	private static final String UPDATE_CHECKPOINT = """
			UPDATE agent_checkpoints SET
			    parent_checkpoint_id = ?, checkpoint_type = ?, checkpoint_blob = ?,
			    metadata_type = ?, metadata_blob = ?, config_json = ?,
			    new_versions_json = ?, step = ?, source = ?, created_at = ?
			WHERE thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
			""";

	private static final String INSERT_CHECKPOINT = """
			INSERT INTO agent_checkpoints (
			    thread_id, checkpoint_ns, checkpoint_id, parent_checkpoint_id,
			    checkpoint_type, checkpoint_blob, metadata_type, metadata_blob,
			    config_json, new_versions_json, step, source, created_at
			) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			""";

	private static final String UPDATE_WRITE = """
			UPDATE agent_checkpoint_writes SET write_type = ?, value_blob = ?
			WHERE thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
			  AND task_id = ? AND channel = ? AND idx = ?
			""";

	private static final String INSERT_WRITE = """
			INSERT INTO agent_checkpoint_writes (
			    thread_id, checkpoint_ns, checkpoint_id, task_id, channel, idx,
			    write_type, value_blob
			) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
			""";

	private final JdbcClient jdbcClient;

	public JdbcCheckpointStorage(DataSource dataSource) {
		this.jdbcClient = JdbcClient.create(dataSource);
	}

	@Override
	public void upsertCheckpoint(StoredCheckpoint checkpoint) {
		CheckpointIdentity identity = checkpoint.identity();
		String configJson = writeConfigJson(checkpoint.config());
		String newVersionsJson = writeJsonValuesJson(checkpoint.newVersions());
		Timestamp createdAt = Timestamp.from(checkpoint.createdAt());
		int updated = jdbcClient.sql(UPDATE_CHECKPOINT)
				.params(
						checkpoint.parentCheckpointId(),
						checkpoint.checkpoint().type(), checkpoint.checkpoint().value(),
						checkpoint.metadata().type(), checkpoint.metadata().value(),
						configJson, newVersionsJson,
						checkpoint.step(), checkpoint.source(), createdAt,
						identity.threadId(), identity.checkpointNs(), identity.checkpointId())
				.update();
		if (updated > 0) {
			return;
		}
		jdbcClient.sql(INSERT_CHECKPOINT)
				.params(
						identity.threadId(), identity.checkpointNs(), identity.checkpointId(),
						checkpoint.parentCheckpointId(),
						checkpoint.checkpoint().type(), checkpoint.checkpoint().value(),
						checkpoint.metadata().type(), checkpoint.metadata().value(),
						configJson, newVersionsJson,
						checkpoint.step(), checkpoint.source(), createdAt)
				.update();
	}

	@Override
	public void upsertWrites(CheckpointIdentity identity, List<StoredWrite> writes) {
		for (StoredWrite write : writes) {
			int updated = jdbcClient.sql(UPDATE_WRITE)
					.params(
							write.type(), write.value(),
							identity.threadId(), identity.checkpointNs(), identity.checkpointId(),
							write.taskId(), write.channel(), write.idx())
					.update();
			if (updated > 0) {
				continue;
			}
			jdbcClient.sql(INSERT_WRITE)
					.params(
							identity.threadId(), identity.checkpointNs(), identity.checkpointId(),
							write.taskId(), write.channel(), write.idx(),
							write.type(), write.value())
					.update();
		}
	}

	@Override
	public Optional<StoredCheckpoint> findCheckpoint(String threadId,
			String checkpointNs, String checkpointId) {
		if (checkpointId == null) {
			return jdbcClient.sql(SELECT_CHECKPOINT_COLUMNS + """
					WHERE thread_id = ? AND checkpoint_ns = ?
					ORDER BY created_at DESC, checkpoint_id DESC LIMIT ?
					""")
					.params(threadId, checkpointNs, 1)
					.query(this::mapCheckpoint)
					.optional();
		}
		return jdbcClient.sql(SELECT_CHECKPOINT_COLUMNS + """
				WHERE thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
				""")
				.params(threadId, checkpointNs, checkpointId)
				.query(this::mapCheckpoint)
				.optional();
	}

	@Override
	public List<StoredCheckpoint> listCheckpoints(String threadId,
			String checkpointNs, String beforeCheckpointId, int limit) {
		StringBuilder sql = new StringBuilder(SELECT_CHECKPOINT_COLUMNS)
				.append("WHERE thread_id = ? AND checkpoint_ns = ? ");
		List<Object> params = new ArrayList<>();
		params.add(threadId);
		params.add(checkpointNs);
		if (beforeCheckpointId != null) {
			sql.append("AND checkpoint_id < ? ");
			params.add(beforeCheckpointId);
		}
		sql.append("ORDER BY checkpoint_id DESC LIMIT ?");
		params.add(limit);
		return jdbcClient.sql(sql.toString())
				.params(params)
				.query(this::mapCheckpoint)
				.list();
	}

	@Override
	public List<StoredWrite> findWrites(CheckpointIdentity identity) {
		return jdbcClient.sql("""
				SELECT task_id, channel, idx, write_type, value_blob
				FROM agent_checkpoint_writes
				WHERE thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
				ORDER BY idx ASC, channel ASC, task_id ASC
				""")
				.params(identity.threadId(), identity.checkpointNs(),
						identity.checkpointId())
				.query((rs, rowNum) -> new StoredWrite(
						rs.getString("task_id"),
						rs.getString("channel"),
						rs.getString("write_type"),
						rs.getInt("idx"),
						rs.getBytes("value_blob")))
				.list();
	}

	@Override
	public void deleteThread(String threadId) {
		jdbcClient.sql("DELETE FROM agent_checkpoint_writes WHERE thread_id = ?")
				.params(threadId)
				.update();
		jdbcClient.sql("DELETE FROM agent_checkpoints WHERE thread_id = ?")
				.params(threadId)
				.update();
	}

	public int countForTest(String sql) {
		Integer count = jdbcClient.sql(sql).query(Integer.class).single();
		return count == null ? 0 : count;
	}

	private StoredCheckpoint mapCheckpoint(ResultSet rs, int rowNum) throws SQLException {
		CheckpointIdentity identity = new CheckpointIdentity(
				rs.getString("thread_id"), rs.getString("checkpoint_ns"),
				rs.getString("checkpoint_id"));
		return new StoredCheckpoint(
				identity,
				rs.getString("parent_checkpoint_id"),
				new CheckpointWireV2Codec.SerializerBlob(rs.getString("checkpoint_type"),
						rs.getBytes("checkpoint_blob")),
				new CheckpointWireV2Codec.SerializerBlob(rs.getString("metadata_type"),
						rs.getBytes("metadata_blob")),
				readConfig(rs.getString("config_json")),
				readJsonValues(rs.getString("new_versions_json")),
				nullableInteger(rs, "step"),
				rs.getString("source"),
				rs.getTimestamp("created_at").toInstant());
	}

	private static Integer nullableInteger(ResultSet rs, String column) throws SQLException {
		int value = rs.getInt(column);
		return rs.wasNull() ? null : value;
	}

	private static String writeConfigJson(CheckpointWireV2Codec.RunnableConfig config) {
		return java.util.HexFormat.of().formatHex(
				CheckpointWireV2Codec.encodePutCheckpointResponse(config));
	}

	private static String writeJsonValuesJson(
			Map<String, CheckpointWireV2Codec.JsonValue> values) {
		byte[] encoded = CheckpointWireV2Codec.encodePutCheckpointRequest(
				new CheckpointWireV2Codec.PutCheckpointRequest(
						2, "", "", "", null, null,
						new CheckpointWireV2Codec.SerializerBlob("", new byte[0]),
						new CheckpointWireV2Codec.SerializerBlob("", new byte[0]),
						values, null, null));
		CheckpointWireV2Codec.Writer writer = new CheckpointWireV2Codec.Writer();
		CheckpointWireV2Codec.Reader reader = new CheckpointWireV2Codec.Reader(encoded);
		while (!reader.finished()) {
			long tag = reader.varint();
			if ((tag >>> 3) == 9) {
				writer.bytes(1, reader.bytes());
			} else {
				reader.skip((int) (tag & 7), (int) (tag >>> 3));
			}
		}
		return java.util.HexFormat.of().formatHex(writer.finish());
	}

	private static CheckpointWireV2Codec.RunnableConfig readConfig(String hex) {
		CheckpointWireV2Codec.Reader reader = new CheckpointWireV2Codec.Reader(
				java.util.HexFormat.of().parseHex(hex));
		CheckpointWireV2Codec.RunnableConfig wire = null;
		while (!reader.finished()) {
			long tag = reader.varint();
			if ((tag >>> 3) == 2) {
				wire = CheckpointWireV2Codec.readRunnableConfig(reader.message());
			} else {
				reader.skip((int) (tag & 7), (int) (tag >>> 3));
			}
		}
		return wire;
	}

	private static Map<String, CheckpointWireV2Codec.JsonValue> readJsonValues(String hex) {
		Map<String, CheckpointWireV2Codec.JsonValue> values = new LinkedHashMap<>();
		CheckpointWireV2Codec.Writer request = new CheckpointWireV2Codec.Writer();
		request.varint(1, 2);
		CheckpointWireV2Codec.Reader stored = new CheckpointWireV2Codec.Reader(
				java.util.HexFormat.of().parseHex(hex));
		while (!stored.finished()) {
			long tag = stored.varint();
			request.bytes(9, stored.bytes());
		}
		return CheckpointWireV2Codec.decodePutCheckpoint(request.finish()).newVersions();
	}
}