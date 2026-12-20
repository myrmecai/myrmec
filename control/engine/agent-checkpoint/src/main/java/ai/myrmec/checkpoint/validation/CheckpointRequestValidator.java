// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.validation; import ai.myrmec.checkpoint.dto.PendingWrite; import ai.myrmec.checkpoint.dto.PutRequest;
import ai.myrmec.checkpoint.dto.PutWritesRequest; import ai.myrmec.checkpoint.dto.RunnableConfig;
import ai.myrmec.checkpoint.dto.SerializerBlob; import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode; import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets; import java.util.Base64; import java.util.Map; public class CheckpointRequestValidator {
    public static final int MAX_BLOB_BASE64_CHARS = 2_000_000;     public static final int DEFAULT_LIST_LIMIT = 100;
    private static final int MAX_IDENTIFIER_LENGTH = 255;     private static final String UNSUPPORTED_FILTER_MESSAGE =
            "Checkpoint metadata filters are not supported by protocol version 1";     private final ObjectMapper objectMapper;
    public CheckpointRequestValidator(ObjectMapper objectMapper) {         this.objectMapper = objectMapper;     }
    public void validatePut(PutRequest request) {         if (request == null) throw invalid("request body is required");
        validateConfig(request.config(), false);         validateBlob("checkpoint", request.checkpoint());
        validateBlob("metadata", request.metadata());         if (request.newVersions() == null) throw invalid("newVersions is required");
    }     public void validatePutWrites(PutWritesRequest request) {         if (request == null) throw invalid("request body is required");
        validateConfig(request.config(), true);         requireLength("taskId", request.taskId(), false);
        if (request.writes() == null) throw invalid("writes is required");         for (PendingWrite write : request.writes()) {
            if (write == null) throw invalid("writes must not contain null");             requireLength("taskId", write.taskId(), false);
            requireLength("channel", write.channel(), true);             requireLength("type", write.type(), false);
            validateBase64("write.valueBase64", write.valueBase64());             validateWriteIndex(write);         }     }
    public void validateGetTuple(String threadId, String checkpointNs, String checkpointId) {
        requireLength("threadId", threadId, false);         requireLength("checkpointNs", checkpointNs, true);
        if (checkpointId != null) requireLength("checkpointId", checkpointId, false);     }
    public void validateDeleteThread(String threadId) {         requireLength("threadId", threadId, false);     }
    public ListQuery validateList(             String threadId,             String checkpointNs,             Integer limit,
            String beforeJson,             String filterJson) {         requireLength("threadId", threadId, false);
        requireLength("checkpointNs", checkpointNs, true);         int resolvedLimit = limit == null ? DEFAULT_LIST_LIMIT : limit;
        if (resolvedLimit <= 0) throw invalid("limit must be positive");         String beforeCheckpointId = parseBefore(beforeJson);
        Map<String, Object> filter = parseJsonObject("filter", filterJson);         if (filter != null && !filter.isEmpty()) {
            throw invalid(UNSUPPORTED_FILTER_MESSAGE);         }
        return new ListQuery(threadId, checkpointNs == null ? "" : checkpointNs,                 resolvedLimit, beforeCheckpointId);     }
    public String inferCheckpointId(SerializerBlob checkpoint) {         if (!"json".equals(checkpoint.type())) return null;
        byte[] decoded = Base64.getDecoder().decode(checkpoint.valueBase64());         try {
            JsonNode root = objectMapper.readTree(decoded);             JsonNode id = root.path("id");
            if (!root.isObject() || !id.isTextual() || id.asText().isBlank()
                    || id.asText().length() > MAX_IDENTIFIER_LENGTH) {                 return null;             }
            return id.asText();         } catch (Exception ignored) {             return null;         }     }
    private void validateConfig(RunnableConfig config, boolean requireCheckpointId) {
        if (config == null) throw invalid("config is required");         Map<String, Object> configurable = config.configurable();
        if (configurable == null) throw invalid("config.configurable is required");         Object threadId = configurable.get("thread_id");
        Object checkpointNs = configurable.get("checkpoint_ns");         Object checkpointId = configurable.get("checkpoint_id");
        if (!(threadId instanceof String threadValue) || threadValue.isEmpty()                 || threadValue.length() > MAX_IDENTIFIER_LENGTH) {
            throw invalid("config.configurable.thread_id must be a non-empty string of at most 255 characters");         }
        if (checkpointNs != null && (!(checkpointNs instanceof String nsValue)                 || nsValue.length() > MAX_IDENTIFIER_LENGTH)) {
            throw invalid("config.configurable.checkpoint_ns must be a string of at most 255 characters");         }
        if (requireCheckpointId && (!(checkpointId instanceof String requiredIdValue)
                || requiredIdValue.isEmpty() || requiredIdValue.length() > MAX_IDENTIFIER_LENGTH)) {
            throw invalid("config.configurable.checkpoint_id is required");         }
        if (checkpointId != null && (!(checkpointId instanceof String idValue)
                || idValue.isEmpty() || idValue.length() > MAX_IDENTIFIER_LENGTH)) {
            throw invalid("config.configurable.checkpoint_id must be a non-empty string of at most 255 characters");         }     }
    private void validateBlob(String name, SerializerBlob blob) {         if (blob == null) throw invalid(name + " is required");
        requireLength(name + ".type", blob.type(), false);         if (blob.valueBase64() == null
                || blob.valueBase64().length() > MAX_BLOB_BASE64_CHARS) {
            throw invalid(name + ".valueBase64 exceeds " + MAX_BLOB_BASE64_CHARS + " characters");         }
        validateBase64(name + ".valueBase64", blob.valueBase64());     }     private void validateWriteIndex(PendingWrite write) {
        int idx = write.idx();         int expected = switch (write.channel()) {             case "__error__" -> -1;
            case "__scheduled__" -> -2;             case "__interrupt__" -> -3;             case "__resume__" -> -4;
            default -> Integer.MIN_VALUE;         };         if (expected != Integer.MIN_VALUE && idx != expected) {
            throw invalid(write.channel() + " write index must be " + expected);         }
        if (expected == Integer.MIN_VALUE && idx < 0) {             throw invalid("regular write index must be >= 0");         }     }
    private void validateBase64(String name, String value) {         if (value == null) throw invalid(name + " is required");         try {
            Base64.getDecoder().decode(value);         } catch (IllegalArgumentException ignored) {
            throw invalid(name + " is not valid base64");         }     }     private String parseBefore(String beforeJson) {
        Map<String, Object> before = parseJsonObject("before", beforeJson);         if (before == null || before.isEmpty()) return null;
        Object configurableValue = before.get("configurable");         if (!(configurableValue instanceof Map<?, ?> configurable)) {
            throw invalid("before.configurable is required");         }         Object checkpointId = configurable.get("checkpoint_id");
        if (!(checkpointId instanceof String value) || value.isEmpty()                 || value.length() > MAX_IDENTIFIER_LENGTH) {
            throw invalid("before.configurable.checkpoint_id is required");         }         return value;     }
    private Map<String, Object> parseJsonObject(String name, String raw) {         if (raw == null || raw.isBlank()) return null;
        try {             JsonNode node = objectMapper.readTree(raw.getBytes(StandardCharsets.UTF_8));
            if (!node.isObject()) throw invalid(name + " must be a JSON object");
            return objectMapper.convertValue(node, new TypeReference<Map<String, Object>>() {});
        } catch (CheckpointValidationException exception) {             throw exception;         } catch (Exception ignored) {
            throw invalid(name + " must be a JSON object");         }     }
    private void requireLength(String name, String value, boolean emptyAllowed) {
        if (value == null) {
            throw invalid(name + (emptyAllowed ? " must not be null" : " must be non-empty and at most 255 characters"));
        }
        if (value.length() > MAX_IDENTIFIER_LENGTH) {
            throw invalid(name + " exceeds 255 characters");
        }
        if (!emptyAllowed && value.isEmpty()) {
            throw invalid(name + " must be non-empty");
        }
    }
    private CheckpointValidationException invalid(String message) {         return new CheckpointValidationException(message);     }
    public record ListQuery(             String threadId,             String checkpointNs,             int limit,
            String beforeCheckpointId) {     } }
