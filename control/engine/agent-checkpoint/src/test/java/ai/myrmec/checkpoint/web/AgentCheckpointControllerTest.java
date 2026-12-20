// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web; import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status; import ai.myrmec.checkpoint.dto.RunnableConfig;
import ai.myrmec.checkpoint.security.HostJwtVerifier; import ai.myrmec.checkpoint.service.CheckpointService;
import ai.myrmec.checkpoint.storage.CheckpointModuleLiquibase; import ai.myrmec.checkpoint.storage.JdbcCheckpointStorage;
import ai.myrmec.checkpoint.validation.CheckpointRequestValidator; import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper; import io.jsonwebtoken.Jwts; import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets; import java.sql.Connection; import java.sql.Statement; import java.time.Instant;
import java.util.Base64; import java.util.Date; import java.util.LinkedHashMap; import java.util.List; import java.util.Map;
import java.util.UUID; import javax.crypto.SecretKey; import org.junit.jupiter.api.BeforeEach; import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType; import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource; import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc; import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager; import org.springframework.transaction.support.TransactionTemplate;
class AgentCheckpointControllerTest {     private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final UUID HOST_ID =             UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER_HOST_ID =             UUID.fromString("22222222-2222-2222-2222-222222222222");
    private final ObjectMapper mapper = new ObjectMapper();     private JdbcCheckpointStorage storage;     private MockMvc mvc;
    @BeforeEach     void setUp() throws Exception {         DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");         dataSource.setUrl(
                "jdbc:h2:mem:checkpoint-http;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");         dataSource.setPassword("");         try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {             statement.execute("DROP ALL OBJECTS");         }
        CheckpointModuleLiquibase.create(dataSource).afterPropertiesSet();         storage = new JdbcCheckpointStorage(dataSource, mapper);
        CheckpointRequestValidator validator = new CheckpointRequestValidator(mapper);
        CheckpointService service = new CheckpointService(storage, validator, mapper);
        PlatformTransactionManager transactionManager =                 new DataSourceTransactionManager(dataSource);
        service = new TransactionalCheckpointService(                 service, new TransactionTemplate(transactionManager));
        MockEnvironment environment = new MockEnvironment();         environment.setProperty("jwt.secret", SECRET);
        environment.setProperty("myrmec.auth.issuer", "https://myrmec.ai/engine");
        HostJwtVerifier verifier = new HostJwtVerifier(environment);         mvc = MockMvcBuilders
                .standaloneSetup(new AgentCheckpointController(service, verifier, validator))
                .setControllerAdvice(new GlobalFallbackAdvice(),                         new CheckpointExceptionHandler())                 .build();     }

    @org.springframework.web.bind.annotation.RestControllerAdvice
    static class GlobalFallbackAdvice {
        @org.springframework.web.bind.annotation.ExceptionHandler(Exception.class)
        org.springframework.http.ResponseEntity<String> handle(Exception ignored) {
            return org.springframework.http.ResponseEntity
                    .status(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("INTERNAL_ERROR");
        }
    }
    private static String base64(String text) {         return Base64.getEncoder().encodeToString(
                text.getBytes(StandardCharsets.UTF_8));     }     private static String hostToken(UUID hostId) {
        SecretKey key = Keys.hmacShaKeyFor(                 SECRET.getBytes(StandardCharsets.UTF_8));         return Jwts.builder()
                .issuer("https://myrmec.ai/engine")
                .subject(hostId.toString())                 .claim("type", "access")                 .claim("principal", "AGENT_HOST")
                .issuedAt(Date.from(Instant.now().minusSeconds(10)))                 .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(key)                 .compact();     }     private static String auth(UUID hostId) {
        return "Bearer " + hostToken(hostId);     }     private static RunnableConfig config(String checkpointId) {
        Map<String, Object> configurable = new LinkedHashMap<>();         configurable.put("thread_id", "thread-1");
        configurable.put("checkpoint_ns", "ns/part");         if (checkpointId != null) configurable.put("checkpoint_id", checkpointId);
        return new RunnableConfig(configurable, null, null, null, null, null);     }
    private String putBody(String checkpointId, String checkpointJson) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();         body.put("config", config(checkpointId));
        body.put("checkpoint", Map.of(                 "type", "json", "valueBase64", base64(checkpointJson)));
        body.put("metadata", Map.of(                 "type", "json", "valueBase64", base64("{\"source\":\"input\"}")));
        body.put("newVersions", Map.of("answer", 1));         return mapper.writeValueAsString(body);     }
    private String emptyNamespacePutBody(String checkpointId) throws Exception {
        Map<String, Object> configurable = new LinkedHashMap<>();
        configurable.put("thread_id", "thread-1");         configurable.put("checkpoint_ns", "");
        configurable.put("checkpoint_id", checkpointId);         Map<String, Object> body = new LinkedHashMap<>();
        body.put("config", new RunnableConfig(                 configurable, null, null, null, null, null));
        body.put("checkpoint", Map.of("type", "json",                 "valueBase64", base64("{\"id\":\"" + checkpointId + "\",\"v\":4}")));
        body.put("metadata", Map.of("type", "json",                 "valueBase64", base64("{\"source\":\"input\"}")));
        body.put("newVersions", Map.of("answer", 1));         return mapper.writeValueAsString(body);     }     @Test
    void getTupleWithEmptyNamespaceUsesTrailingSlashNormalizedPath() throws Exception {
        mvc.perform(put("/api/v1/agent/checkpoints")
                        .header("Authorization", auth(HOST_ID))                         .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyNamespacePutBody("cp-root")))
                .andExpect(status().isOk());         mvc.perform(get("/api/v1/agent/checkpoints/thread-1")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.configurable.thread_id")                         .value("thread-1"))
                .andExpect(jsonPath("$.config.configurable.checkpoint_ns")                         .value(""))
                .andExpect(jsonPath("$.config.configurable.checkpoint_id")                         .value("cp-root"));
    }
    @Test
    void getTupleWithEmptyNamespaceUsesSdkTrailingSlashPath() throws Exception {
        mvc.perform(put("/api/v1/agent/checkpoints")
                        .header("Authorization", auth(HOST_ID))                         .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyNamespacePutBody("cp-root")))
                .andExpect(status().isOk());         mvc.perform(get("/api/v1/agent/checkpoints/thread-1/")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.configurable.thread_id")                         .value("thread-1"))
                .andExpect(jsonPath("$.config.configurable.checkpoint_ns")                         .value(""))
                .andExpect(jsonPath("$.config.configurable.checkpoint_id")                         .value("cp-root"));
    }     @Test
    void putInfersCheckpointIdAndGetTupleReturnsExactWireShape() throws Exception {         String body = putBody(
                null, "{\"id\":\"cp-42\",\"v\":4,\"channel_values\":{\"answer\":42}}");         mvc.perform(put("/api/v1/agent/checkpoints")
                        .header("Authorization", auth(HOST_ID))                         .contentType(MediaType.APPLICATION_JSON)
                        .content(body))                 .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.configurable.thread_id")                         .value("thread-1"))
                .andExpect(jsonPath("$.config.configurable.checkpoint_ns")                         .value("ns/part"))
                .andExpect(jsonPath("$.config.configurable.checkpoint_id")                         .value("cp-42"));
        String writes = mapper.writeValueAsString(Map.of(                 "config", config("cp-42"),                 "taskId", "task-1",
                "writes", List.of(                         List.of("task-1", "channel", "json",
                                base64("{\"write\":1}"), 0),                         List.of("task-1", "__error__", "json",
                                base64("{\"error\":true}"), -1))));         mvc.perform(put("/api/v1/agent/checkpoint-writes")
                        .header("Authorization", auth(HOST_ID))                         .contentType(MediaType.APPLICATION_JSON)
                        .content(writes))                 .andExpect(status().isOk())
                .andExpect(content().json("{\"ok\":true}"));         String response = mvc.perform(get(
                        "/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-42")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.configurable.checkpoint_id")                         .value("cp-42"))
                .andExpect(jsonPath("$.checkpoint.type").value("json"))
                .andExpect(jsonPath("$.metadata.type").value("json"))
                .andExpect(jsonPath("$.parentConfig").value((Object) null))
                .andExpect(jsonPath("$.pendingWrites[0][0]").value("task-1"))
                .andReturn().getResponse().getContentAsString();         JsonNode tuple = mapper.readTree(response);
        assertThat(tuple.path("pendingWrites").isArray()).isTrue();
        assertThat(tuple.path("pendingWrites").get(0).isArray()).isTrue();
        assertThat(tuple.path("pendingWrites").get(0).size()).isEqualTo(5);
        assertThat(storage.findCheckpoint(HOST_ID, "thread-1", "ns/part", "cp-42")
                .orElseThrow().checkpoint().valueBase64())
                .isEqualTo(base64("{\"id\":\"cp-42\",\"v\":4,\"channel_values\":{\"answer\":42}}"));     }     @Test
    void listDeleteLatestParentAndOwnerIsolationWork() throws Exception {         mvc.perform(put("/api/v1/agent/checkpoints")
                        .header("Authorization", auth(HOST_ID))                         .contentType(MediaType.APPLICATION_JSON)
                        .content(putBody("cp-1", "{\"id\":\"cp-1\",\"v\":4}")))                 .andExpect(status().isOk());
        Map<String, Object> second = new LinkedHashMap<>();         Map<String, Object> configurable = new LinkedHashMap<>();
        configurable.put("thread_id", "thread-1");         configurable.put("checkpoint_ns", "ns/part");
        configurable.put("checkpoint_id", "cp-2");         second.put("config", new RunnableConfig(
                configurable, null, null, null, null, null));         second.put("checkpoint", Map.of("type", "json",
                "valueBase64", base64("{\"id\":\"cp-2\",\"v\":4}")));         second.put("metadata", Map.of("type", "json",
                "valueBase64", base64("{\"source\":\"input\"}")));         second.put("newVersions", Map.of("answer", 2));
        mvc.perform(put("/api/v1/agent/checkpoints")                         .header("Authorization", auth(HOST_ID))
                        .contentType(MediaType.APPLICATION_JSON)                         .content(mapper.writeValueAsString(second)))
                .andExpect(status().isOk());         mvc.perform(get("/api/v1/agent/checkpoints")
                        .param("threadId", "thread-1")                         .param("checkpointNs", "ns/part")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].config.configurable.checkpoint_id")                         .value("cp-2"))
                .andExpect(jsonPath("$.items[1].config.configurable.checkpoint_id")                         .value("cp-1"));
        mvc.perform(get("/api/v1/agent/checkpoints")                         .param("threadId", "thread-1")
                        .param("checkpointNs", "ns/part")                         .param("filter", "{\"source\":\"input\"}")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))                 .andExpect(jsonPath("$.message").value(
                        "Checkpoint metadata filters are not supported by protocol version 1"))
                .andExpect(jsonPath("$.details").isArray());         mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.configurable.checkpoint_id")                         .value("cp-2"));
        mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
                        .header("Authorization", auth(OTHER_HOST_ID)))                 .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));
        mvc.perform(delete("/api/v1/agent/checkpoints/thread-1")                         .header("Authorization", auth(HOST_ID)))
                .andExpect(status().isOk())                 .andExpect(content().json("{\"ok\":true}"));
        mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isNotFound());     }     @Test
    void errorsAreExactAndMissingTokenWinsOverBodyValidation() throws Exception {
        mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
                        .header("Authorization", "Bearer invalid"))                 .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))                 .andExpect(jsonPath("$.message")
                        .value("Invalid or missing HOST_JWT"))                 .andExpect(jsonPath("$.details").isArray());
        mvc.perform(put("/api/v1/agent/checkpoints")                         .header("Authorization", auth(HOST_ID))
                        .contentType(MediaType.APPLICATION_JSON)                         .content("{}"))
                .andExpect(status().isBadRequest())                 .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details").isArray());         mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
                        .header("Authorization", auth(HOST_ID)))                 .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));     } }
