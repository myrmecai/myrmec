// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import ai.myrmec.checkpoint.dto.RunnableConfig; import ai.myrmec.checkpoint.dto.SerializerBlob;
import com.fasterxml.jackson.core.JsonProcessingException; import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper; import java.sql.ResultSet; import java.sql.SQLException; import java.sql.Timestamp;
import java.util.ArrayList; import java.util.List; import java.util.Map; import java.util.Optional; import java.util.UUID;
import javax.sql.DataSource; import org.springframework.jdbc.core.simple.JdbcClient;
public class JdbcCheckpointStorage implements CheckpointStorage {
    private static final String SELECT_CHECKPOINT_COLUMNS = """
            SELECT owner_host_id, thread_id, checkpoint_ns, checkpoint_id,
                   parent_checkpoint_id, checkpoint_type, checkpoint_blob,
                   metadata_type, metadata_blob, config_json, new_versions_json, created_at
            FROM agent_checkpoints
            """;
    private final JdbcClient jdbcClient;     private final ObjectMapper objectMapper;
    public JdbcCheckpointStorage(DataSource dataSource, ObjectMapper objectMapper) {
        this.jdbcClient = JdbcClient.create(dataSource);         this.objectMapper = objectMapper;     }     @Override
    public void upsertCheckpoint(StoredCheckpoint checkpoint) {         CheckpointIdentity identity = checkpoint.identity();
        jdbcClient.sql("""
                        DELETE FROM agent_checkpoints
                        WHERE owner_host_id = ? AND thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
                        """)
                .params(identity.ownerHostId(), identity.threadId(),
                        identity.checkpointNs(), identity.checkpointId())                 .update();
        jdbcClient.sql("""
                        INSERT INTO agent_checkpoints (
                            owner_host_id, thread_id, checkpoint_ns, checkpoint_id,
                            parent_checkpoint_id, checkpoint_type, checkpoint_blob,
                            metadata_type, metadata_blob, config_json, new_versions_json, created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(                         identity.ownerHostId(),                         identity.threadId(),
                        identity.checkpointNs(),                         identity.checkpointId(),
                        checkpoint.parentCheckpointId(),                         checkpoint.checkpoint().type(),
                        checkpoint.checkpoint().valueBase64(),                         checkpoint.metadata().type(),
                        checkpoint.metadata().valueBase64(),                         writeJson(checkpoint.config()),
                        writeJson(checkpoint.newVersions()),                         Timestamp.from(checkpoint.createdAt()))
                .update();     }     @Override     public void replaceWrites(CheckpointIdentity identity, List<StoredWrite> writes) {
        jdbcClient.sql("""
                        DELETE FROM agent_checkpoint_writes
                        WHERE owner_host_id = ? AND thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
                        """)
                .params(identity.ownerHostId(), identity.threadId(),
                        identity.checkpointNs(), identity.checkpointId())                 .update();
        for (StoredWrite write : writes) {
            jdbcClient.sql("""
                            INSERT INTO agent_checkpoint_writes (
                                owner_host_id, thread_id, checkpoint_ns, checkpoint_id,
                                task_id, channel, idx, write_type, value_blob
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(                             identity.ownerHostId(),                             identity.threadId(),
                            identity.checkpointNs(),                             identity.checkpointId(),
                            write.taskId(),                             write.channel(),                             write.idx(),
                            write.value().type(),                             write.value().valueBase64())                     .update();
        }     }     @Override     public Optional<StoredCheckpoint> findCheckpoint(             UUID ownerHostId,
            String threadId,             String checkpointNs,             String checkpointId) {         if (checkpointId == null) {
            return jdbcClient.sql(SELECT_CHECKPOINT_COLUMNS + """
                            WHERE owner_host_id = ? AND thread_id = ? AND checkpoint_ns = ?
                            ORDER BY created_at DESC, checkpoint_id DESC LIMIT ?
                            """)
                    .params(ownerHostId, threadId, checkpointNs, 1)                     .query(this::mapCheckpoint)
                    .optional();         }
        return jdbcClient.sql(SELECT_CHECKPOINT_COLUMNS + """
                        WHERE owner_host_id = ? AND thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
                        """)
                .params(ownerHostId, threadId, checkpointNs, checkpointId)                 .query(this::mapCheckpoint)
                .optional();     }     @Override     public List<StoredCheckpoint> listCheckpoints(             UUID ownerHostId,
            String threadId,             String checkpointNs,             String beforeCheckpointId,             int limit) {
        StringBuilder sql = new StringBuilder(SELECT_CHECKPOINT_COLUMNS)
                .append("WHERE owner_host_id = ? AND thread_id = ? AND checkpoint_ns = ? ");
        List<Object> params = new ArrayList<>();         params.add(ownerHostId);         params.add(threadId);
        params.add(checkpointNs);         if (beforeCheckpointId != null) {             sql.append("AND checkpoint_id < ? ");
            params.add(beforeCheckpointId);         }         sql.append("ORDER BY checkpoint_id DESC LIMIT ?");         params.add(limit);
        return jdbcClient.sql(sql.toString())                 .params(params)                 .query(this::mapCheckpoint)
                .list();     }     @Override     public List<StoredWrite> findWrites(CheckpointIdentity identity) {
        return jdbcClient.sql("""
                        SELECT task_id, channel, idx, write_type, value_blob
                        FROM agent_checkpoint_writes
                        WHERE owner_host_id = ? AND thread_id = ? AND checkpoint_ns = ? AND checkpoint_id = ?
                        ORDER BY idx ASC, channel ASC, task_id ASC
                        """)
                .params(identity.ownerHostId(), identity.threadId(),
                        identity.checkpointNs(), identity.checkpointId())                 .query((rs, rowNum) -> new StoredWrite(
                        rs.getString("task_id"),                         rs.getString("channel"),                         rs.getInt("idx"),
                        new SerializerBlob(                                 rs.getString("write_type"),
                                rs.getString("value_blob"))))                 .list();     }     @Override
    public void deleteThread(UUID ownerHostId, String threadId) {
        jdbcClient.sql("DELETE FROM agent_checkpoint_writes WHERE owner_host_id = ? AND thread_id = ?")
                .params(ownerHostId, threadId)                 .update();
        jdbcClient.sql("DELETE FROM agent_checkpoints WHERE owner_host_id = ? AND thread_id = ?")
                .params(ownerHostId, threadId)                 .update();     }     int countForTest(String sql) {
        Integer count = jdbcClient.sql(sql).query(Integer.class).single();         return count == null ? 0 : count;     }
    private StoredCheckpoint mapCheckpoint(ResultSet rs, int rowNum) throws SQLException {
        UUID ownerHostId = UUID.fromString(rs.getString("owner_host_id"));         CheckpointIdentity identity = new CheckpointIdentity(
                ownerHostId,                 rs.getString("thread_id"),                 rs.getString("checkpoint_ns"),
                rs.getString("checkpoint_id"));         return new StoredCheckpoint(                 identity,
                rs.getString("parent_checkpoint_id"),                 new SerializerBlob(
                        rs.getString("checkpoint_type"),                         rs.getString("checkpoint_blob")),
                new SerializerBlob(                         rs.getString("metadata_type"),
                        rs.getString("metadata_blob")),                 readConfig(rs.getString("config_json")),
                readMap(rs.getString("new_versions_json")),                 rs.getTimestamp("created_at").toInstant());     }
    private String writeJson(Object value) {         try {             return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ignored) {
            throw new IllegalStateException("Unable to serialize checkpoint configuration");         }     }
    private Map<String, Object> readMap(String json) {         try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException ignored) {             throw new IllegalStateException("Unable to read checkpoint configuration");
        }     }     private RunnableConfig readConfig(String json) {         Map<String, Object> map = readMap(json);
        return new RunnableConfig(                 mapValue(map.get("configurable")),                 stringList(map.get("tags")),
                mapValue(map.get("metadata")),                 integerValue(map.get("recursionLimit")),
                integerValue(map.get("maxConcurrency")),                 integerValue(map.get("timeout")));     }
    @SuppressWarnings("unchecked")     private Map<String, Object> mapValue(Object value) {
        if (!(value instanceof Map<?, ?> map)) return null;         return (Map<String, Object>) map;     }
    @SuppressWarnings("unchecked")     private List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) return null;         return (List<String>) list;     }
    private Integer integerValue(Object value) {         if (!(value instanceof Number number)) return null;
        return number.intValue();     } }
