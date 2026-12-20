// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.validation; import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy; import ai.myrmec.checkpoint.dto.CheckpointTuple;
import ai.myrmec.checkpoint.dto.ErrorResponse; import ai.myrmec.checkpoint.dto.ListResponse; import ai.myrmec.checkpoint.dto.OkResponse;
import ai.myrmec.checkpoint.dto.PendingWrite; import ai.myrmec.checkpoint.dto.PutRequest; import ai.myrmec.checkpoint.dto.PutResponse;
import ai.myrmec.checkpoint.dto.PutWritesRequest; import ai.myrmec.checkpoint.dto.RunnableConfig;
import ai.myrmec.checkpoint.dto.SerializerBlob; import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper; import java.nio.charset.StandardCharsets; import java.util.Base64;
import java.util.LinkedHashMap; import java.util.List; import java.util.Map; import org.junit.jupiter.api.Test;
class CheckpointDtoAndValidatorTest {     private final ObjectMapper mapper = new ObjectMapper();
    private final CheckpointRequestValidator validator = new CheckpointRequestValidator(mapper);
    private static RunnableConfig config(String checkpointId) {         Map<String, Object> configurable = new LinkedHashMap<>();
        configurable.put("thread_id", "thread-1");         configurable.put("checkpoint_ns", "ns/part");
        if (checkpointId != null) configurable.put("checkpoint_id", checkpointId);
        return new RunnableConfig(configurable, List.of("tag"), Map.of("source", "input"), 25, 3, 10_000);     }
    private static String base64(String text) {         return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }     @Test     void pendingWriteSerializesAsExactFiveElementArray() throws Exception {
        PendingWrite write = new PendingWrite("task-1", "channel", "json", "aGk=", 0);
        JsonNode serialized = mapper.valueToTree(write);         assertThat(serialized.isArray()).isTrue();
        assertThat(serialized.size()).isEqualTo(5);         assertThat(serialized.get(0).asText()).isEqualTo("task-1");
        assertThat(serialized.get(1).asText()).isEqualTo("channel");         assertThat(serialized.get(2).asText()).isEqualTo("json");
        assertThat(serialized.get(3).asText()).isEqualTo("aGk=");         assertThat(serialized.get(4).asInt()).isZero();
        PutWritesRequest parsed = mapper.readValue("""
                {"config":{"configurable":{"thread_id":"thread-1","checkpoint_ns":"","checkpoint_id":"cp-1"}},
                 "taskId":"task-1","writes":[["task-1","channel","json","aGk=",0],
                 ["task-1","__error__","json","aGk=",-1]]}
                """, PutWritesRequest.class);
        assertThat(parsed.writes()).hasSize(2);         assertThat(parsed.writes().get(1).channel()).isEqualTo("__error__");
        assertThat(parsed.writes().get(1).idx()).isEqualTo(-1);
        assertThat(mapper.writeValueAsString(parsed.writes().get(0))).isEqualTo("[\"task-1\",\"channel\",\"json\",\"aGk=\",0]");     }
    @Test     void dtoJsonUsesExactProtocolFieldNames() throws Exception {         RunnableConfig cfg = config("cp-1");
        SerializerBlob blob = new SerializerBlob("json", "aGk=");
        CheckpointTuple tuple = new CheckpointTuple(cfg, blob, blob, null, List.of());
        JsonNode tupleNode = mapper.valueToTree(new ListResponse(List.of(tuple)));
        JsonNode cfgNode = tupleNode.path("items").get(0).path("config");
        assertThat(cfgNode.fieldNames()).toIterable().containsExactly(
                "configurable", "tags", "metadata", "recursionLimit", "maxConcurrency", "timeout");
        assertThat(cfgNode.path("configurable").path("checkpoint_id").asText()).isEqualTo("cp-1");
        assertThat(mapper.writeValueAsString(new PutResponse(cfg))).contains("\"maxConcurrency\":3");
        assertThat(mapper.writeValueAsString(new OkResponse(true))).isEqualTo("{\"ok\":true}");
        assertThat(mapper.writeValueAsString(ErrorResponse.of("VALIDATION_ERROR", "bad request")))
                .isEqualTo("{\"errorCode\":\"VALIDATION_ERROR\",\"message\":\"bad request\",\"details\":[]}");
        assertThat(mapper.writeValueAsString(new CheckpointTuple(cfg, blob, blob, null, List.of())))
                .contains("\"parentConfig\":null");     }     @Test
    void putValidationAcceptsJsonIdentityInferenceWithoutCheckpointId() throws Exception {
        String checkpointJson = base64("{\"id\":\"cp-42\",\"v\":4,\"channel_values\":{\"x\":1}}");
        PutRequest request = new PutRequest(                 config(null),                 new SerializerBlob("json", checkpointJson),
                new SerializerBlob("json", base64("{\"source\":\"input\"}")),                 Map.of("answer", 1));
        validator.validatePut(request);         assertThat(validator.inferCheckpointId(request.checkpoint())).isEqualTo("cp-42");
        assertThat(validator.inferCheckpointId(new SerializerBlob("bytes", checkpointJson))).isNull();     }     @Test
    void putValidationRejectsOversizedAndInvalidBase64() {         SerializerBlob huge = new SerializerBlob("json", "A".repeat(
                CheckpointRequestValidator.MAX_BLOB_BASE64_CHARS + 1));
        assertThatThrownBy(() -> validator.validatePut(new PutRequest(
                config("cp-1"), huge, new SerializerBlob("json", "aGk="), Map.of())))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("checkpoint.valueBase64 exceeds");
        assertThatThrownBy(() -> validator.validatePut(new PutRequest(                 config("cp-1"), new SerializerBlob("json", "%%%"),
                new SerializerBlob("json", "aGk="), Map.of())))                 .isInstanceOf(CheckpointValidationException.class)
                .hasMessageContaining("checkpoint.valueBase64 is not valid base64");     }     @Test
    void writesValidationRequiresCheckpointIdAndExactSpecialIndexes() {
        PutWritesRequest good = new PutWritesRequest(config("cp-1"), "task-1", List.of(
                new PendingWrite("task-1", "channel", "json", "aGk=", 0),
                new PendingWrite("task-1", "__error__", "json", "aGk=", -1),
                new PendingWrite("task-1", "__scheduled__", "json", "aGk=", -2),
                new PendingWrite("task-1", "__interrupt__", "json", "aGk=", -3),
                new PendingWrite("task-1", "__resume__", "json", "aGk=", -4)));         validator.validatePutWrites(good);
        assertThatThrownBy(() -> validator.validatePutWrites(new PutWritesRequest(                 config(null), "task-1", List.of())))
                .isInstanceOf(CheckpointValidationException.class)
                .hasMessageContaining("config.configurable.checkpoint_id is required");
        assertThatThrownBy(() -> validator.validatePutWrites(new PutWritesRequest(                 config("cp-1"), "task-1", List.of(
                        new PendingWrite("task-1", "__error__", "json", "aGk=", -2)))))
                .isInstanceOf(CheckpointValidationException.class)
                .hasMessageContaining("__error__ write index must be -1");
        assertThatThrownBy(() -> validator.validatePutWrites(new PutWritesRequest(                 config("cp-1"), "task-1", List.of(
                        new PendingWrite("task-1", "channel", "json", "aGk=", -1)))))
                .isInstanceOf(CheckpointValidationException.class)
                .hasMessageContaining("regular write index must be >= 0");     }     @Test
    void listValidationParsesBeforeAndRejectsNonEmptyMetadataFilter() {
        CheckpointRequestValidator.ListQuery query = validator.validateList(                 "thread-1", "", 7,
                "{\"configurable\":{\"checkpoint_id\":\"cp-10\"}}", "{}");         assertThat(query.threadId()).isEqualTo("thread-1");
        assertThat(query.checkpointNs()).isEmpty();         assertThat(query.limit()).isEqualTo(7);
        assertThat(query.beforeCheckpointId()).isEqualTo("cp-10");
        assertThat(validator.validateList("thread-1", "", null, null, null).limit()).isEqualTo(100);
        assertThatThrownBy(() -> validator.validateList(
                "thread-1", "", 1, "{\"configurable\":{\"checkpoint_id\":\"cp-1\"}}",                 "{\"source\":\"input\"}"))
                .isInstanceOf(CheckpointValidationException.class)
                .hasMessage("Checkpoint metadata filters are not supported by protocol version 1");
        assertThatThrownBy(() -> validator.validateList("thread-1", "", 0, null, null))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("limit must be positive");
        assertThatThrownBy(() -> validator.validateList("thread-1", "", 1, "[]", null))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("before must be a JSON object");
    }     @Test     void pathValidationUsesExactBounds() {         validator.validateGetTuple("thread-1", "", null);
        validator.validateDeleteThread("thread-1");         assertThatThrownBy(() -> validator.validateGetTuple("", "", null))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("threadId must be non-empty");
        assertThatThrownBy(() -> validator.validateGetTuple("t".repeat(256), "", null))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("threadId exceeds 255");
        assertThatThrownBy(() -> validator.validateGetTuple("thread-1", "n".repeat(256), null))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("checkpointNs exceeds 255");
        assertThatThrownBy(() -> validator.validateGetTuple("thread-1", "", "c".repeat(256)))
                .isInstanceOf(CheckpointValidationException.class)                 .hasMessageContaining("checkpointId exceeds 255");     }
}
