// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.service; import ai.myrmec.checkpoint.dto.CheckpointTuple; import ai.myrmec.checkpoint.dto.ListResponse;
import ai.myrmec.checkpoint.dto.OkResponse; import ai.myrmec.checkpoint.dto.PendingWrite; import ai.myrmec.checkpoint.dto.PutRequest;
import ai.myrmec.checkpoint.dto.PutResponse; import ai.myrmec.checkpoint.dto.PutWritesRequest;
import ai.myrmec.checkpoint.dto.RunnableConfig; import ai.myrmec.checkpoint.dto.SerializerBlob;
import ai.myrmec.checkpoint.security.CheckpointNotFoundException; import ai.myrmec.checkpoint.storage.CheckpointIdentity;
import ai.myrmec.checkpoint.storage.CheckpointStorage; import ai.myrmec.checkpoint.storage.StoredCheckpoint;
import ai.myrmec.checkpoint.storage.StoredWrite; import ai.myrmec.checkpoint.validation.CheckpointRequestValidator;
import ai.myrmec.checkpoint.validation.CheckpointValidationException; import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper; import java.time.Instant; import java.util.ArrayList; import java.util.Base64;
import java.util.LinkedHashMap; import java.util.List; import java.util.Map; import java.util.UUID;
import org.springframework.transaction.annotation.Transactional; public class CheckpointService {
    private final CheckpointStorage storage;     private final CheckpointRequestValidator validator;
    private final ObjectMapper objectMapper;     public CheckpointService(             CheckpointStorage storage,
            CheckpointRequestValidator validator,             ObjectMapper objectMapper) {         this.storage = storage;
        this.validator = validator;         this.objectMapper = objectMapper;     }     @Transactional
    public PutResponse put(UUID ownerHostId, PutRequest request) {         validator.validatePut(request);
        RunnableConfig requestedConfig = request.config();         Map<String, Object> configurable =
                new LinkedHashMap<>(requestedConfig.configurable());         Object checkpointIdValue = configurable.get("checkpoint_id");
        if (checkpointIdValue == null) {             String inferred = validator.inferCheckpointId(request.checkpoint());
            if (inferred == null) {                 throw new CheckpointValidationException(
                        "config.configurable.checkpoint_id is required "
                                + "when checkpoint identity cannot be inferred");             }
            configurable.put("checkpoint_id", inferred);         }
        if (!(configurable.get("checkpoint_id") instanceof String checkpointId)                 || checkpointId.isEmpty()) {
            throw new CheckpointValidationException(                     "config.configurable.checkpoint_id is required");         }
        if (configurable.get("checkpoint_ns") == null) {             configurable.put("checkpoint_ns", "");         }
        RunnableConfig returnedConfig =                 requestedConfig.withConfigurable(configurable);
        String parentId = parentCheckpointId(                 requestedConfig, request.metadata(), checkpointId);
        CheckpointIdentity identity = new CheckpointIdentity(                 ownerHostId,
                String.valueOf(configurable.get("thread_id")),                 String.valueOf(configurable.get("checkpoint_ns")),
                checkpointId);         storage.upsertCheckpoint(new StoredCheckpoint(                 identity,                 parentId,
                request.checkpoint(),                 request.metadata(),                 returnedConfig,
                request.newVersions(),                 Instant.now()));         return new PutResponse(returnedConfig);     }
    @Transactional     public OkResponse putWrites(UUID ownerHostId, PutWritesRequest request) {
        validator.validatePutWrites(request);         CheckpointIdentity identity = identity(ownerHostId, request.config());
        List<StoredWrite> writes = new ArrayList<>();         for (PendingWrite write : request.writes()) {
            writes.add(new StoredWrite(                     write.taskId(),                     write.channel(),
                    write.idx(),                     new SerializerBlob(                             write.type(), write.valueBase64())));
        }         storage.replaceWrites(identity, writes);         return new OkResponse(true);     }     public CheckpointTuple getTuple(
            UUID ownerHostId,             String threadId,             String checkpointNs,             String checkpointId) {
        validator.validateGetTuple(threadId, checkpointNs, checkpointId);         StoredCheckpoint stored = storage.findCheckpoint(
                        ownerHostId, threadId, checkpointNs, checkpointId)                 .orElseThrow(CheckpointNotFoundException::new);
        return toTuple(stored);     }     public ListResponse list(             UUID ownerHostId,             String threadId,
            String checkpointNs,             Integer limit,             String beforeJson,             String filterJson) {
        CheckpointRequestValidator.ListQuery query = validator.validateList(
                threadId, checkpointNs, limit, beforeJson, filterJson);         List<CheckpointTuple> items = new ArrayList<>();
        for (StoredCheckpoint stored : storage.listCheckpoints(                 ownerHostId,                 query.threadId(),
                query.checkpointNs(),                 query.beforeCheckpointId(),                 query.limit())) {
            items.add(toTuple(stored));         }         return new ListResponse(items);     }     @Transactional
    public OkResponse deleteThread(UUID ownerHostId, String threadId) {         validator.validateDeleteThread(threadId);
        storage.deleteThread(ownerHostId, threadId);         return new OkResponse(true);     }
    private CheckpointTuple toTuple(StoredCheckpoint stored) {         List<PendingWrite> pendingWrites = new ArrayList<>();
        for (StoredWrite write : storage.findWrites(stored.identity())) {             pendingWrites.add(new PendingWrite(
                    write.taskId(),                     write.channel(),                     write.value().type(),
                    write.value().valueBase64(),                     write.idx()));         }         RunnableConfig parentConfig = null;
        if (stored.parentCheckpointId() != null) {             Map<String, Object> parentConfigurable = new LinkedHashMap<>();
            parentConfigurable.put(                     "thread_id", stored.identity().threadId());             parentConfigurable.put(
                    "checkpoint_ns", stored.identity().checkpointNs());             parentConfigurable.put(
                    "checkpoint_id", stored.parentCheckpointId());             parentConfig = new RunnableConfig(
                    parentConfigurable, null, null, null, null, null);         }         return new CheckpointTuple(
                stored.config(),                 stored.checkpoint(),                 stored.metadata(),                 parentConfig,
                pendingWrites);     }     private CheckpointIdentity identity(             UUID ownerHostId,
            RunnableConfig config) {         Map<String, Object> configurable = config.configurable();
        Object namespace = configurable.get("checkpoint_ns");         return new CheckpointIdentity(                 ownerHostId,
                String.valueOf(configurable.get("thread_id")),                 namespace == null ? "" : String.valueOf(namespace),
                String.valueOf(configurable.get("checkpoint_id")));     }     private String parentCheckpointId(
            RunnableConfig requestedConfig,             SerializerBlob metadata,             String checkpointId) {
        String parentId = null;         if ("json".equals(metadata.type())) {             try {
                byte[] bytes = Base64.getDecoder().decode(                         metadata.valueBase64());
                Map<String, Object> metadataMap = objectMapper.readValue(
                        bytes, new TypeReference<Map<String, Object>>() {});                 Object parentFromMetadata =
                        metadataMap.get("parent_checkpoint_id");                 if (parentFromMetadata instanceof String value) {
                    parentId = value;                 }             } catch (Exception ignored) {                 parentId = null;
            }         }         if (parentId == null                 && requestedConfig.configurable().get("checkpoint_id")
                        instanceof String previous) {             parentId = previous;         }
        if (parentId != null && parentId.equals(checkpointId)) {             parentId = null;         }         return parentId;     } }
