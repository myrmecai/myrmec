// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

import static org.assertj.core.api.Assertions.assertThat;

import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcCheckpointStorageTest {

	private DriverManagerDataSource dataSource;
	private JdbcCheckpointStorage storage;

	@BeforeEach
	void createSchema() throws Exception {
		dataSource = new DriverManagerDataSource();
		dataSource.setDriverClassName("org.h2.Driver");
		dataSource.setUrl("jdbc:h2:mem:checkpoint-storage;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		dataSource.setUsername("sa");
		dataSource.setPassword("");
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("DROP ALL OBJECTS");
		}
		CheckpointModuleLiquibase.create(dataSource).afterPropertiesSet();
		storage = new JdbcCheckpointStorage(dataSource);
	}

	private static byte[] raw(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	private static CheckpointWireV2Codec.RunnableConfig config(String checkpointId) {
		Map<String, CheckpointWireV2Codec.JsonValue> configurable = new LinkedHashMap<>();
		configurable.put("thread_id", CheckpointWireV2Codec.JsonValue.ofString("thread-1"));
		configurable.put("checkpoint_ns", CheckpointWireV2Codec.JsonValue.ofString("ns/part"));
		configurable.put("checkpoint_id", CheckpointWireV2Codec.JsonValue.ofString(checkpointId));
		return new CheckpointWireV2Codec.RunnableConfig(configurable, List.of("tag-1"),
				Map.of("source", CheckpointWireV2Codec.JsonValue.ofString("input")),
				25, 3, 10_000);
	}

	private static CheckpointIdentity identity(String checkpointId) {
		return new CheckpointIdentity("thread-1", "ns/part", checkpointId);
	}

	private static StoredCheckpoint row(String checkpointId, String parentId, Instant createdAt) {
		return new StoredCheckpoint(
				identity(checkpointId), parentId,
				new CheckpointWireV2Codec.SerializerBlob("json", raw("{\"id\":\"" + checkpointId + "\",\"v\":4}")),
				new CheckpointWireV2Codec.SerializerBlob("json", raw("{\"source\":\"input\",\"step\":1}")),
				config(checkpointId),
				Map.of("answer", CheckpointWireV2Codec.JsonValue.ofNumber(1)),
				1, "input", createdAt);
	}

	private static StoredWrite write(String taskId, String channel, int idx, byte[] value) {
		return new StoredWrite(taskId, channel, "json", idx, value);
	}

	private int count(String sql) {
		return storage.countForTest(sql);
	}

	@Test
	void upsertSqlUsesPortableStatementsInsteadOfH2MergeKeySyntax() throws Exception {
		String source = Files.readString(Path.of(
				"src/main/java/ai/myrmec/checkpoint/storage/JdbcCheckpointStorage.java"));
		assertThat(source).doesNotContain("MERGE INTO");
		assertThat(source).doesNotContain(") KEY (");
		assertThat(source).contains("UPDATE agent_checkpoints SET");
		assertThat(source).contains("INSERT INTO agent_checkpoints");
		assertThat(source).contains("UPDATE agent_checkpoint_writes SET");
		assertThat(source).contains("INSERT INTO agent_checkpoint_writes");
	}

	@Test
	void freshV2SchemaHasNoOwnerHostIdAndUsesBinaryBlobColumns() throws Exception {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			try (ResultSet columns = statement.executeQuery(
					"SELECT column_name FROM information_schema.columns "
							+ "WHERE LOWER(table_schema) = 'public' AND column_name = 'owner_host_id'")) {
				assertThat(columns.next()).isFalse();
			}
			try (ResultSet columns = statement.executeQuery(
					"SELECT table_name, column_name, data_type FROM information_schema.columns "
							+ "WHERE LOWER(table_schema) = 'public' AND column_name IN "
							+ "('checkpoint_blob', 'metadata_blob', 'value_blob') "
							+ "ORDER BY table_name, column_name")) {
				List<String> names = new ArrayList<>();
				while (columns.next()) {
					names.add(columns.getString(1) + "." + columns.getString(2));
				}
				assertThat(names).containsExactlyInAnyOrder(
						"agent_checkpoints.checkpoint_blob",
						"agent_checkpoints.metadata_blob",
						"agent_checkpoint_writes.value_blob");
			}
			try (ResultSet columns = statement.executeQuery(
					"SELECT column_name FROM information_schema.columns "
							+ "WHERE LOWER(table_schema) = 'public' AND LOWER(table_name) = 'agent_checkpoints' "
							+ "AND column_name IN ('step', 'source', 'parent_checkpoint_id')")) {
				List<String> names = new ArrayList<>();
				while (columns.next()) {
					names.add(columns.getString(1));
				}
				assertThat(names).containsExactlyInAnyOrder(
						"parent_checkpoint_id", "step", "source");
			}
		}
	}

	@Test
	void roundTripPersistsRawBinaryBlobsConfigAndWritesForANewStorageInstance() {
		StoredCheckpoint checkpoint = row("cp-1", "cp-0", Instant.parse("2026-12-20T10:00:00Z"));
		byte[] binary = new byte[] {0, 1, -1, 127, -128};
		storage.upsertCheckpoint(checkpoint);
		storage.upsertWrites(checkpoint.identity(), List.of(
				write("task-1", "channel", 0, raw("{\"first\":1}")),
				write("task-1", "__error__", -1, binary)));

		JdbcCheckpointStorage restarted = new JdbcCheckpointStorage(dataSource);
		StoredCheckpoint loaded = restarted.findCheckpoint(
				"thread-1", "ns/part", "cp-1").orElseThrow();
		assertThat(loaded.identity()).isEqualTo(checkpoint.identity());
		assertThat(loaded.parentCheckpointId()).isEqualTo("cp-0");
		assertThat(loaded.checkpoint().value()).isEqualTo(checkpoint.checkpoint().value());
		assertThat(loaded.metadata().value()).isEqualTo(checkpoint.metadata().value());
		assertThat(loaded.config().configurable().get("checkpoint_id"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("cp-1"));
		assertThat(loaded.config().tags()).containsExactly("tag-1");
		assertThat(loaded.config().maxConcurrency()).isEqualTo(3);
		assertThat(loaded.newVersions().get("answer"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofNumber(1));
		assertThat(loaded.step()).isEqualTo(1);
		assertThat(loaded.source()).isEqualTo("input");
		assertThat(restarted.findWrites(loaded.identity()))
				.extracting(StoredWrite::taskId, StoredWrite::channel,
						StoredWrite::idx, StoredWrite::value)
				.containsExactly(
						org.assertj.core.groups.Tuple.tuple("task-1", "__error__", -1, binary),
						org.assertj.core.groups.Tuple.tuple("task-1", "channel", 0,
								raw("{\"first\":1}")));
	}

	@Test
	void repeatedPutIsATrueUpsertAndDoesNotDeleteSiblingWrites() {
		StoredCheckpoint checkpoint = row("cp-1", null, Instant.parse("2026-12-20T10:00:00Z"));
		storage.upsertWrites(checkpoint.identity(), List.of(
				write("task-1", "channel", 0, raw("one"))));
		storage.upsertCheckpoint(checkpoint);
		storage.upsertCheckpoint(row("cp-1", "cp-0", Instant.parse("2026-12-20T10:02:00Z")));
		assertThat(count("SELECT COUNT(*) FROM agent_checkpoints")).isEqualTo(1);
		assertThat(storage.findCheckpoint("thread-1", "ns/part", "cp-1")
				.orElseThrow().parentCheckpointId()).isEqualTo("cp-0");
		assertThat(count("SELECT COUNT(*) FROM agent_checkpoint_writes")).isEqualTo(1);
	}

	@Test
	void twoPutWritesCallsWithDifferentTaskIdsPreserveBothWrites() {
		CheckpointIdentity identity = identity("cp-1");
		storage.upsertWrites(identity, List.of(
				write("task-1", "channel", 0, raw("first"))));
		storage.upsertWrites(identity, List.of(
				write("task-2", "channel", 0, raw("second")),
				write("task-2", "__error__", -1, raw("error"))));

		assertThat(storage.findWrites(identity))
				.extracting(StoredWrite::taskId, StoredWrite::channel, StoredWrite::idx)
				.containsExactlyInAnyOrder(
						org.assertj.core.groups.Tuple.tuple("task-1", "channel", 0),
						org.assertj.core.groups.Tuple.tuple("task-2", "channel", 0),
						org.assertj.core.groups.Tuple.tuple("task-2", "__error__", -1));
	}

	@Test
	void repeatedWriteWithSameFullKeyIsUpserted() {
		CheckpointIdentity identity = identity("cp-1");
		storage.upsertWrites(identity, List.of(
				write("task-1", "channel", 0, raw("first"))));
		storage.upsertWrites(identity, List.of(
				write("task-1", "channel", 0, raw("updated"))));
		assertThat(count("SELECT COUNT(*) FROM agent_checkpoint_writes")).isEqualTo(1);
		assertThat(storage.findWrites(identity).get(0).value()).isEqualTo(raw("updated"));
	}

	@Test
	void deleteThreadRemovesWritesThenCheckpointsOnlyForThatThread() {
		StoredCheckpoint row = row("cp-1", null, Instant.parse("2026-12-20T10:00:00Z"));
		storage.upsertCheckpoint(row);
		storage.upsertWrites(row.identity(), List.of(
				write("task-1", "channel", 0, raw("one"))));
		StoredCheckpoint other = new StoredCheckpoint(
				identity("cp-2"), null, row.checkpoint(), row.metadata(),
				row.config(), row.newVersions(), row.step(), row.source(), row.createdAt());
		storage.upsertCheckpoint(other);
		storage.deleteThread("thread-1");

		assertThat(storage.findCheckpoint("thread-1", "ns/part", "cp-1")).isEmpty();
		assertThat(storage.findWrites(row.identity())).isEmpty();
		assertThat(storage.findCheckpoint("thread-1", "ns/part", "cp-2")).isEmpty();
	}

	@Test
	void listUsesCheckpointIdDescendingOrderBeforeAndLimit() {
		storage.upsertCheckpoint(row("cp-1", null, Instant.parse("2026-12-20T10:00:00Z")));
		storage.upsertCheckpoint(row("cp-2", null, Instant.parse("2026-12-20T10:01:00Z")));
		storage.upsertCheckpoint(row("cp-3", null, Instant.parse("2026-12-20T10:02:00Z")));
		assertThat(storage.listCheckpoints("thread-1", "ns/part", null, 100))
				.extracting(row -> row.identity().checkpointId())
				.containsExactly("cp-3", "cp-2", "cp-1");
		assertThat(storage.listCheckpoints("thread-1", "ns/part", "cp-3", 2))
				.extracting(row -> row.identity().checkpointId())
				.containsExactly("cp-2", "cp-1");
	}

	@Test
	void latestUsesCreatedAtDescendingThenCheckpointIdDescending() {
		Instant older = Instant.parse("2026-12-20T10:00:00Z");
		Instant newer = Instant.parse("2026-12-20T10:01:00Z");
		storage.upsertCheckpoint(row("cp-z", null, newer));
		storage.upsertCheckpoint(row("cp-a", null, newer));
		storage.upsertCheckpoint(row("cp-old", null, older));
		assertThat(storage.findCheckpoint("thread-1", "ns/part", null))
				.get().extracting(row -> row.identity().checkpointId())
				.isEqualTo("cp-z");
	}
}