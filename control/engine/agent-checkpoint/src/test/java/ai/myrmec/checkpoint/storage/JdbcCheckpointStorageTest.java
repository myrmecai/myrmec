// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import static org.assertj.core.api.Assertions.assertThat;
import ai.myrmec.checkpoint.dto.RunnableConfig; import ai.myrmec.checkpoint.dto.SerializerBlob;
import com.fasterxml.jackson.databind.ObjectMapper; import java.nio.charset.StandardCharsets; import java.sql.Connection;
import java.sql.Statement; import java.time.Instant; import java.util.Base64; import java.util.LinkedHashMap; import java.util.List;
import java.util.Map; import java.util.UUID; import org.junit.jupiter.api.BeforeEach; import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource; class JdbcCheckpointStorageTest {
    private static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER_OWNER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private DriverManagerDataSource dataSource;     private ObjectMapper objectMapper;     private JdbcCheckpointStorage storage;
    @BeforeEach     void createSchema() throws Exception {         dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:checkpoint;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");         dataSource.setPassword("");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");         }         CheckpointModuleLiquibase.create(dataSource).afterPropertiesSet();
        objectMapper = new ObjectMapper();         storage = new JdbcCheckpointStorage(dataSource, objectMapper);     }
    private static String base64(String text) {         return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }     private static RunnableConfig config(String checkpointId) {         Map<String, Object> configurable = new LinkedHashMap<>();
        configurable.put("thread_id", "thread-1");         configurable.put("checkpoint_ns", "ns/part");
        configurable.put("checkpoint_id", checkpointId);         return new RunnableConfig(configurable, List.of("tag-1"),
                Map.of("source", "input"), 25, 3, 10_000);     }
    private static CheckpointIdentity identity(UUID owner, String checkpointId) {
        return new CheckpointIdentity(owner, "thread-1", "ns/part", checkpointId);     }
    private static StoredCheckpoint row(UUID owner, String checkpointId, String parentId, Instant createdAt) {
        return new StoredCheckpoint(                 identity(owner, checkpointId),                 parentId,
                new SerializerBlob("json", base64("{\"id\":\"" + checkpointId + "\",\"v\":4}")),
                new SerializerBlob("json", base64("{\"source\":\"input\",\"step\":1}")),                 config(checkpointId),
                Map.of("answer", 1),                 createdAt);     }     private int count(String sql) {
        return storage.countForTest(sql);     }     @Test     void roundTripPersistsBlobsConfigAndWritesForANewStorageInstance() {
        StoredCheckpoint checkpoint = row(OWNER, "cp-1", "cp-0", Instant.parse("2026-12-20T10:00:00Z"));
        storage.upsertCheckpoint(checkpoint);         storage.replaceWrites(checkpoint.identity(), List.of(
                new StoredWrite("task-1", "channel", 0,                         new SerializerBlob("json", base64("{\"first\":1}"))),
                new StoredWrite("task-1", "__error__", -1,
                        new SerializerBlob("json", base64("{\"error\":true}")))));
        JdbcCheckpointStorage restarted = new JdbcCheckpointStorage(dataSource, objectMapper);
        StoredCheckpoint loaded = restarted.findCheckpoint(                 OWNER, "thread-1", "ns/part", "cp-1").orElseThrow();
        assertThat(loaded.identity()).isEqualTo(checkpoint.identity());         assertThat(loaded.parentCheckpointId()).isEqualTo("cp-0");
        assertThat(loaded.checkpoint()).isEqualTo(checkpoint.checkpoint());
        assertThat(loaded.metadata()).isEqualTo(checkpoint.metadata());
        assertThat(loaded.config().configurable()).containsEntry("checkpoint_id", "cp-1");
        assertThat(loaded.config().tags()).containsExactly("tag-1");         assertThat(loaded.config().maxConcurrency()).isEqualTo(3);
        assertThat(loaded.newVersions()).containsEntry("answer", 1);
        assertThat(restarted.findWrites(loaded.identity())).containsExactly(                 new StoredWrite("task-1", "__error__", -1,
                        new SerializerBlob("json", base64("{\"error\":true}"))),                 new StoredWrite("task-1", "channel", 0,
                        new SerializerBlob("json", base64("{\"first\":1}"))));     }     @Test
    void putAndWritesAreIdempotentByPrimaryKey() {
        StoredCheckpoint checkpoint = row(OWNER, "cp-1", null, Instant.parse("2026-12-20T10:00:00Z"));
        List<StoredWrite> writes = List.of(                 new StoredWrite("task-1", "channel", 0,
                        new SerializerBlob("json", base64("{\"value\":1}"))));         storage.upsertCheckpoint(checkpoint);
        storage.upsertCheckpoint(checkpoint);         storage.replaceWrites(checkpoint.identity(), writes);
        storage.replaceWrites(checkpoint.identity(), writes);
        assertThat(count("SELECT COUNT(*) FROM agent_checkpoints")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM agent_checkpoint_writes")).isEqualTo(1);
        assertThat(storage.findWrites(checkpoint.identity())).hasSize(1);     }     @Test
    void deleteThreadRemovesWritesThenCheckpointsOnlyForThatOwner() {
        StoredCheckpoint ownerRow = row(OWNER, "cp-1", null, Instant.parse("2026-12-20T10:00:00Z"));
        StoredCheckpoint otherRow = row(OTHER_OWNER, "cp-1", null, Instant.parse("2026-12-20T10:00:00Z"));
        storage.upsertCheckpoint(ownerRow);         storage.upsertCheckpoint(otherRow);
        storage.replaceWrites(ownerRow.identity(), List.of(                 new StoredWrite("task-1", "channel", 0,
                        new SerializerBlob("json", base64("{\"owner\":1}")))));         storage.replaceWrites(otherRow.identity(), List.of(
                new StoredWrite("task-1", "channel", 0,                         new SerializerBlob("json", base64("{\"owner\":2}")))));
        storage.deleteThread(OWNER, "thread-1");         assertThat(storage.findCheckpoint(OWNER, "thread-1", "ns/part", "cp-1")).isEmpty();
        assertThat(storage.findWrites(ownerRow.identity())).isEmpty();
        assertThat(storage.findCheckpoint(OTHER_OWNER, "thread-1", "ns/part", "cp-1")).isPresent();
        assertThat(storage.findWrites(otherRow.identity())).hasSize(1);     }     @Test
    void listUsesCheckpointIdDescendingOrderBeforeAndLimit() {
        storage.upsertCheckpoint(row(OWNER, "cp-1", null, Instant.parse("2026-12-20T10:00:00Z")));
        storage.upsertCheckpoint(row(OWNER, "cp-2", null, Instant.parse("2026-12-20T10:01:00Z")));
        storage.upsertCheckpoint(row(OWNER, "cp-3", null, Instant.parse("2026-12-20T10:02:00Z")));
        assertThat(storage.listCheckpoints(OWNER, "thread-1", "ns/part", null, 100))
                .extracting(row -> row.identity().checkpointId())                 .containsExactly("cp-3", "cp-2", "cp-1");
        assertThat(storage.listCheckpoints(OWNER, "thread-1", "ns/part", "cp-3", 2))
                .extracting(row -> row.identity().checkpointId())                 .containsExactly("cp-2", "cp-1");     }     @Test
    void latestUsesCreatedAtDescendingThenCheckpointIdDescending() {         Instant older = Instant.parse("2026-12-20T10:00:00Z");
        Instant newer = Instant.parse("2026-12-20T10:01:00Z");         storage.upsertCheckpoint(row(OWNER, "cp-z", null, newer));
        storage.upsertCheckpoint(row(OWNER, "cp-a", null, newer));         storage.upsertCheckpoint(row(OWNER, "cp-old", null, older));
        assertThat(storage.findCheckpoint(OWNER, "thread-1", "ns/part", null))                 .get().extracting(row -> row.identity().checkpointId())
                .isEqualTo("cp-z");     } }
