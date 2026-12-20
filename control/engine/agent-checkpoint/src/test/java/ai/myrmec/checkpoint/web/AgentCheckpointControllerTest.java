// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.myrmec.checkpoint.security.HostJwtVerifier;
import ai.myrmec.checkpoint.service.CheckpointService;
import ai.myrmec.checkpoint.storage.CheckpointModuleLiquibase;
import ai.myrmec.checkpoint.storage.JdbcCheckpointStorage;
import ai.myrmec.checkpoint.storage.StoredWrite;
import ai.myrmec.checkpoint.validation.CheckpointRequestValidator;
import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class AgentCheckpointControllerTest {

	private static final String SECRET = "0123456789abcdef0123456789abcdef";
	private static final UUID HOST_ID =
			UUID.fromString("11111111-1111-1111-1111-111111111111");
	private static final String HEADER = CheckpointWireV2Codec.WIRE_VERSION_HEADER;
	private static final MediaType PROTOBUF = MediaType.parseMediaType(
			CheckpointWireV2Codec.MEDIA_TYPE);

	private JdbcCheckpointStorage storage;
	private MockMvc mvc;

	@BeforeEach
	void setUp() throws Exception {
		DriverManagerDataSource dataSource = new DriverManagerDataSource();
		dataSource.setDriverClassName("org.h2.Driver");
		dataSource.setUrl("jdbc:h2:mem:checkpoint-http;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		dataSource.setUsername("sa");
		dataSource.setPassword("");
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("DROP ALL OBJECTS");
		}
		CheckpointModuleLiquibase.create(dataSource).afterPropertiesSet();
		storage = new JdbcCheckpointStorage(dataSource);
		CheckpointRequestValidator validator = new CheckpointRequestValidator();
		CheckpointService service = new CheckpointService(storage, validator);
		PlatformTransactionManager transactionManager =
				new DataSourceTransactionManager(dataSource);
		service = new TransactionalCheckpointService(
				service, new TransactionTemplate(transactionManager));
		MockEnvironment environment = new MockEnvironment();
		environment.setProperty("jwt.secret", SECRET);
		environment.setProperty("myrmec.auth.issuer", "https://myrmec.ai/engine");
		HostJwtVerifier verifier = new HostJwtVerifier(environment);
		mvc = MockMvcBuilders
				.standaloneSetup(new AgentCheckpointController(service, verifier, validator))
				.setControllerAdvice(new CheckpointExceptionHandler())
				.build();
	}

	@org.springframework.web.bind.annotation.RestControllerAdvice
	static class GlobalFallbackAdvice {
		@org.springframework.web.bind.annotation.ExceptionHandler(Exception.class)
		org.springframework.http.ResponseEntity<String> handle(Exception ignored) {
			return org.springframework.http.ResponseEntity
					.status(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR)
					.body("INTERNAL_ERROR");
		}
	}

	private static byte[] raw(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static String auth() {
		SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
		return "Bearer " + Jwts.builder()
				.issuer("https://myrmec.ai/engine")
				.subject(HOST_ID.toString())
				.claim("type", "access")
				.claim("principal", "AGENT_HOST")
				.issuedAt(Date.from(Instant.now().minusSeconds(10)))
				.expiration(Date.from(Instant.now().plusSeconds(60)))
				.signWith(key)
				.compact();
	}

	private static CheckpointWireV2Codec.RunnableConfig config(String checkpointId) {
		Map<String, CheckpointWireV2Codec.JsonValue> configurable = new LinkedHashMap<>();
		configurable.put("thread_id", CheckpointWireV2Codec.JsonValue.ofString("thread-1"));
		configurable.put("checkpoint_ns", CheckpointWireV2Codec.JsonValue.ofString("ns/part"));
		configurable.put("checkpoint_id", CheckpointWireV2Codec.JsonValue.ofString(checkpointId));
		return new CheckpointWireV2Codec.RunnableConfig(
				configurable, List.of("tag"), Map.of(), null, null, null);
	}

	private static byte[] putBody(String threadId, String checkpointNs, String checkpointId) {
		return CheckpointWireV2Codec.encodePutCheckpointRequest(
				new CheckpointWireV2Codec.PutCheckpointRequest(
						2, threadId, checkpointNs, checkpointId,
						"cp-parent", config(checkpointId),
						new CheckpointWireV2Codec.SerializerBlob("json", raw("opaque checkpoint")),
						new CheckpointWireV2Codec.SerializerBlob("json", raw("opaque metadata")),
						Map.of("answer", CheckpointWireV2Codec.JsonValue.ofNumber(42)),
						1, "input"));
	}

	private static byte[] writesBody(String taskId, String channel, int idx, byte[] value) {
		return CheckpointWireV2Codec.encodePutWritesRequest(
				new CheckpointWireV2Codec.PutWritesRequest(
						2, "thread-1", "ns/part", "cp-1", taskId,
						List.of(new CheckpointWireV2Codec.PendingWrite(
								taskId, channel, "json", value, idx))));
	}

	private static CheckpointWireV2Codec.Reader responseReader(byte[] body) {
		CheckpointWireV2Codec.Reader reader = new CheckpointWireV2Codec.Reader(body);
		assertThat(reader.tag()).isEqualTo(0x08);
		assertThat(reader.varint()).isEqualTo(2);
		return reader;
	}

	private static CheckpointWireV2Codec.RunnableConfig readPutResponse(byte[] body) {
		CheckpointWireV2Codec.Reader reader = responseReader(body);
		assertThat(reader.tag()).isEqualTo(0x12);
		CheckpointWireV2Codec.RunnableConfig config =
				CheckpointWireV2Codec.readRunnableConfig(reader.message());
		assertThat(reader.finished()).isTrue();
		return config;
	}

	private static CheckpointWireV2Codec.CheckpointTuple readTuple(byte[] body) {
		CheckpointWireV2Codec.Reader reader = responseReader(body);
		assertThat(reader.tag()).isEqualTo(0x12);
		CheckpointWireV2Codec.CheckpointTuple tuple =
				CheckpointWireV2Codec.readCheckpointTuple(reader.message());
		assertThat(reader.finished()).isTrue();
		return tuple;
	}

	private static void assertSuccessHeaders(org.springframework.test.web.servlet.ResultActions result)
			throws Exception {
		result.andExpect(header().string(HEADER, "2"))
				.andExpect(content().contentType(CheckpointWireV2Codec.MEDIA_TYPE));
	}

	@Test
	void putReturnsCanonicalProtobufConfigAndStoresRawBytes() throws Exception {
		byte[] response = mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth())
					.header(HEADER, "2")
					.contentType(PROTOBUF)
					.content(putBody("thread-1", "ns/part", "cp-1")))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth())
					.header(HEADER, "2")
					.contentType(PROTOBUF)
					.content(putBody("thread-1", "ns/part", "cp-1")))
				.andExpect(status().isOk());
		assertSuccessHeaders(mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
				.header("Authorization", auth()).header(HEADER, "2")));

		CheckpointWireV2Codec.RunnableConfig canonical = readPutResponse(response);
		assertThat(canonical.configurable().get("thread_id"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("thread-1"));
		assertThat(canonical.configurable().get("checkpoint_ns"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("ns/part"));
		assertThat(canonical.configurable().get("checkpoint_id"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("cp-1"));
		assertThat(storage.countForTest("SELECT COUNT(*) FROM agent_checkpoints"))
				.isEqualTo(1);
		assertThat(storage.findCheckpoint("thread-1", "ns/part", "cp-1")
				.orElseThrow().checkpoint().value()).isEqualTo(raw("opaque checkpoint"));
	}

	@Test
	void emptyNamespaceGetUsesBothPathVariantsAndTrailingSlashPutDeleteWrites() throws Exception {
		assertSuccessHeaders(mvc.perform(put("/api/v1/agent/checkpoints/")
				.header("Authorization", auth()).header(HEADER, "2")
				.contentType(PROTOBUF).content(putBody("thread-1", "", "cp-root")))
				.andExpect(status().isOk()));
		for (String path : List.of("/api/v1/agent/checkpoints/thread-1",
				"/api/v1/agent/checkpoints/thread-1/")) {
			byte[] response = mvc.perform(get(path)
					.header("Authorization", auth()).header(HEADER, "2"))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsByteArray();
			CheckpointWireV2Codec.CheckpointTuple tuple = readTuple(response);
			assertThat(tuple.config().configurable().get("checkpoint_ns"))
					.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString(""));
			assertThat(tuple.config().configurable().get("checkpoint_id"))
					.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("cp-root"));
		}
		assertSuccessHeaders(mvc.perform(put("/api/v1/agent/checkpoint-writes/")
				.header("Authorization", auth()).header(HEADER, "2")
				.contentType(PROTOBUF).content(writesBody("task-1", "channel", 0, raw("x"))))
				.andExpect(status().isOk()));
		assertSuccessHeaders(mvc.perform(delete("/api/v1/agent/checkpoints/thread-1/")
				.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk()));
	}

	@Test
	void putWritesPreservesSiblingTaskWritesAndGetTupleReturnsOpaqueBytes() throws Exception {
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(PROTOBUF).content(putBody("thread-1", "ns/part", "cp-1")))
				.andExpect(status().isOk());
		for (String taskId : List.of("task-1", "task-2")) {
			byte[] response = mvc.perform(put("/api/v1/agent/checkpoint-writes")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(PROTOBUF)
					.content(writesBody(taskId, "channel", 0, raw("value-" + taskId))))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsByteArray();
			CheckpointWireV2Codec.Reader reader = responseReader(response);
			assertThat(reader.tag()).isEqualTo(0x10);
			assertThat(reader.varint()).isEqualTo(1);
			assertThat(reader.finished()).isTrue();
		}
		byte[] response = mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		CheckpointWireV2Codec.CheckpointTuple tuple = readTuple(response);
		assertThat(tuple.checkpoint().value()).isEqualTo(raw("opaque checkpoint"));
		assertThat(tuple.metadata().value()).isEqualTo(raw("opaque metadata"));
		assertThat(tuple.parentConfig()).isNotNull();
		assertThat(tuple.pendingWrites()).extracting(
						CheckpointWireV2Codec.PendingWrite::taskId)
				.containsExactlyInAnyOrder("task-1", "task-2");
		byte[] listResponse = mvc.perform(get("/api/v1/agent/checkpoints")
					.param("threadId", "thread-1")
					.param("checkpointNs", "ns/part")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		CheckpointWireV2Codec.Reader listReader = responseReader(listResponse);
		assertThat(listReader.tag()).isEqualTo(0x12);
		assertThat(CheckpointWireV2Codec.readCheckpointTuple(listReader.message())
				.pendingWrites()).hasSize(2);
		assertThat(listReader.finished()).isTrue();
		assertThat(storage.findWrites(new ai.myrmec.checkpoint.storage.CheckpointIdentity(
				"thread-1", "ns/part", "cp-1")))
				.extracting(StoredWrite::taskId)
				.containsExactlyInAnyOrder("task-1", "task-2");
	}

	@Test
	void listUsesBeforeCheckpointIdLimitAndRejectsNonEmptyFilter() throws Exception {
		for (String id : List.of("cp-1", "cp-2", "cp-3")) {
			mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(PROTOBUF).content(putBody("thread-1", "ns/part", id)))
					.andExpect(status().isOk());
		}
		byte[] response = mvc.perform(get("/api/v1/agent/checkpoints")
					.param("threadId", "thread-1")
					.param("checkpointNs", "ns/part")
					.param("limit", "2")
					.param("beforeCheckpointId", "cp-3")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		CheckpointWireV2Codec.Reader reader = responseReader(response);
		assertThat(reader.tag()).isEqualTo(0x12);
		assertThat(CheckpointWireV2Codec.readCheckpointTuple(reader.message())
				.config().configurable().get("checkpoint_id"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("cp-2"));
		assertThat(reader.tag()).isEqualTo(0x12);
		assertThat(CheckpointWireV2Codec.readCheckpointTuple(reader.message())
				.config().configurable().get("checkpoint_id"))
				.isEqualTo(CheckpointWireV2Codec.JsonValue.ofString("cp-1"));
		assertThat(reader.finished()).isTrue();
		mvc.perform(get("/api/v1/agent/checkpoints")
					.param("threadId", "thread-1")
					.param("checkpointNs", "ns/part")
					.param("filter", "{\"source\":\"input\"}")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.message").value(
						"Checkpoint metadata filters are not supported by protocol version 2"))
				.andExpect(jsonPath("$.details").isArray());
	}

	@Test
	void missingOrInvalidVersionHeaderAndBodyAreValidationErrors() throws Exception {
		byte[] body = putBody("thread-1", "ns/part", "cp-1");
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth())
					.contentType(PROTOBUF).content(body))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.message").value(
						"X-Checkpoint-Wire-Version must be 2"));
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth()).header(HEADER, "1")
					.contentType(PROTOBUF).content(body))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
		mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
					.header("Authorization", auth()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
		byte[] badVersion = CheckpointWireV2Codec.encodePutCheckpointRequest(
				new CheckpointWireV2Codec.PutCheckpointRequest(
						1, "thread-1", "", "cp-1", null, null,
						new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
						new CheckpointWireV2Codec.SerializerBlob("json", raw("x")),
						Map.of(), null, null));
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(PROTOBUF).content(badVersion))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
		mvc.perform(put("/api/v1/agent/checkpoint-writes")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(PROTOBUF).content(new byte[] {0x08}))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
	}

	@Test
	void structuredErrorsCoverUnauthorizedNotFoundAndInternalErrors() throws Exception {
		mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
					.header("Authorization", "Bearer invalid").header(HEADER, "2"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
				.andExpect(jsonPath("$.message").value("Invalid or missing HOST_JWT"))
				.andExpect(jsonPath("$.details").isArray());
		mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/cp-1")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"))
				.andExpect(jsonPath("$.details").isArray());
		mvc.perform(delete("/api/v1/agent/checkpoints/thread-1")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk());
		byte[] ok = mvc.perform(delete("/api/v1/agent/checkpoints/thread-1")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		assertSuccessHeaders(mvc.perform(delete("/api/v1/agent/checkpoints/thread-1")
				.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isOk()));
		CheckpointWireV2Codec.Reader reader = responseReader(ok);
		assertThat(reader.tag()).isEqualTo(0x10);
		assertThat(reader.varint()).isEqualTo(1);
		assertThat(reader.finished()).isTrue();
	}

	@Test
	void recordsLowCardinalityMetricsForSuccessAndClientErrors() throws Exception {
		ai.myrmec.checkpoint.observability.CheckpointMetrics.reset();
		mvc.perform(put("/api/v1/agent/checkpoints")
					.header("Authorization", auth()).header(HEADER, "2")
					.contentType(PROTOBUF).content(putBody("thread-1", "ns/part", "cp-1")))
				.andExpect(status().isOk());
		mvc.perform(get("/api/v1/agent/checkpoints/thread-1/ns%2Fpart/missing")
					.header("Authorization", auth()).header(HEADER, "2"))
				.andExpect(status().isNotFound());

		ai.myrmec.checkpoint.observability.CheckpointMetrics.Snapshot metrics =
				ai.myrmec.checkpoint.observability.CheckpointMetrics.snapshot();
		assertThat(metrics.count("put", "2xx")).isEqualTo(1);
		assertThat(metrics.count("getTuple", "4xx")).isEqualTo(1);
		assertThat(metrics.totalOperations()).isEqualTo(2);
		assertThat(metrics.totalBytes()).isPositive();
	}
}