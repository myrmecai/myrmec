// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web;

import ai.myrmec.checkpoint.observability.CheckpointMetrics;
import ai.myrmec.checkpoint.security.HostJwtVerifier;
import ai.myrmec.checkpoint.service.CheckpointService;
import ai.myrmec.checkpoint.validation.CheckpointRequestValidator;
import ai.myrmec.checkpoint.wire.CheckpointWireV2Codec;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriUtils;

/**
 * Protobuf v2 boundary adapter. Success bodies are application/x-protobuf;
 * structured JSON errors are produced by CheckpointExceptionHandler.
 */
@RestController
@RequestMapping("/api/v1/agent")
public class AgentCheckpointController {

	private static final MediaType PROTOBUF =
			MediaType.parseMediaType(CheckpointWireV2Codec.MEDIA_TYPE);

	private final CheckpointService service;
	private final HostJwtVerifier verifier;
	private final CheckpointRequestValidator validator;

	public AgentCheckpointController(CheckpointService service, HostJwtVerifier verifier,
			CheckpointRequestValidator validator) {
		this.service = service;
		this.verifier = verifier;
		this.validator = validator;
	}

	@PutMapping(value = { "/checkpoints", "/checkpoints/" },
			produces = CheckpointWireV2Codec.MEDIA_TYPE)
	public ResponseEntity<byte[]> put(
			@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = CheckpointWireV2Codec.WIRE_VERSION_HEADER,
					required = false) String wireVersion,
			@RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false)
					String contentType,
			@RequestBody byte[] body) {
		return CheckpointMetrics.observe(CheckpointMetrics.Operation.PUT,
				body.length, () -> {
			gate(authorization, wireVersion);
			requireProtobufContentType(contentType);
			CheckpointWireV2Codec.PutCheckpointRequest request =
					CheckpointWireV2Codec.decodePutCheckpoint(body);
			return protobuf(CheckpointWireV2Codec.encodePutCheckpointResponse(
					service.put(request)));
		});
	}

	@PutMapping(value = { "/checkpoint-writes", "/checkpoint-writes/" },
			produces = CheckpointWireV2Codec.MEDIA_TYPE)
	public ResponseEntity<byte[]> putWrites(
			@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = CheckpointWireV2Codec.WIRE_VERSION_HEADER,
					required = false) String wireVersion,
			@RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false)
					String contentType,
			@RequestBody byte[] body) {
		return CheckpointMetrics.observe(CheckpointMetrics.Operation.PUT_WRITES,
				body.length, () -> {
			gate(authorization, wireVersion);
			requireProtobufContentType(contentType);
			service.putWrites(CheckpointWireV2Codec.decodePutWrites(body));
			return protobuf(CheckpointWireV2Codec.encodeOk());
		});
	}

	@GetMapping(value = { "/checkpoints", "/checkpoints/" },
			produces = CheckpointWireV2Codec.MEDIA_TYPE)
	public ResponseEntity<byte[]> list(
			@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = CheckpointWireV2Codec.WIRE_VERSION_HEADER,
					required = false) String wireVersion,
			@RequestParam("threadId") String threadId,
			@RequestParam("checkpointNs") String checkpointNs,
			@RequestParam(value = "limit", required = false) Integer limit,
			@RequestParam(value = "beforeCheckpointId", required = false)
					String beforeCheckpointId,
			@RequestParam(value = "filter", required = false) String filter) {
		return CheckpointMetrics.observe(CheckpointMetrics.Operation.LIST, 0L,
				() -> {
			gate(authorization, wireVersion);
			List<CheckpointWireV2Codec.CheckpointTuple> items = service.list(
					threadId, checkpointNs, limit, beforeCheckpointId, filter);
			return protobuf(CheckpointWireV2Codec.encodeList(items));
		});
	}

	@GetMapping(value = {
			"/checkpoints/{threadId}/{checkpointNs}",
			"/checkpoints/{threadId}/{checkpointNs}/",
			"/checkpoints/{threadId}/{checkpointNs}/{checkpointId}",
			"/checkpoints/{threadId}/{checkpointNs}/{checkpointId}/" },
			produces = CheckpointWireV2Codec.MEDIA_TYPE)
	public ResponseEntity<byte[]> getTuple(
			@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = CheckpointWireV2Codec.WIRE_VERSION_HEADER,
					required = false) String wireVersion,
			@PathVariable String threadId, @PathVariable String checkpointNs,
			@PathVariable(required = false) String checkpointId) {
		return CheckpointMetrics.observe(CheckpointMetrics.Operation.GET_TUPLE, 0L,
				() -> {
			gate(authorization, wireVersion);
			return protobuf(CheckpointWireV2Codec.encodeGetTuple(service.getTuple(
					decodePathSegment(threadId), decodePathSegment(checkpointNs),
					decodePathSegment(checkpointId))));
		});
	}

	@GetMapping(value = { "/checkpoints/{threadId}", "/checkpoints/{threadId}/" },
			produces = CheckpointWireV2Codec.MEDIA_TYPE)
	public ResponseEntity<byte[]> getTupleWithEmptyNamespace(
			@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = CheckpointWireV2Codec.WIRE_VERSION_HEADER,
					required = false) String wireVersion,
			@PathVariable String threadId) {
		return CheckpointMetrics.observe(CheckpointMetrics.Operation.GET_TUPLE, 0L,
				() -> {
			gate(authorization, wireVersion);
			return protobuf(CheckpointWireV2Codec.encodeGetTuple(service.getTuple(
					decodePathSegment(threadId), "", null)));
		});
	}

	@DeleteMapping(value = { "/checkpoints/{threadId}", "/checkpoints/{threadId}/" },
			produces = CheckpointWireV2Codec.MEDIA_TYPE)
	public ResponseEntity<byte[]> deleteThread(
			@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestHeader(value = CheckpointWireV2Codec.WIRE_VERSION_HEADER,
					required = false) String wireVersion,
			@PathVariable String threadId) {
		return CheckpointMetrics.observe(CheckpointMetrics.Operation.DELETE_THREAD,
				0L, () -> {
			gate(authorization, wireVersion);
			service.deleteThread(decodePathSegment(threadId));
			return protobuf(CheckpointWireV2Codec.encodeOk());
		});
	}

	private void gate(String authorization, String wireVersion) {
		verifier.verify(authorization);
		CheckpointWireV2Codec.checkHeader(wireVersion);
	}

	private void requireProtobufContentType(String contentType) {
		if (contentType == null || !PROTOBUF.equalsTypeAndSubtype(
				MediaType.parseMediaType(contentType))) {
			throw new ai.myrmec.checkpoint.validation.CheckpointValidationException(
					"Content-Type must be application/x-protobuf");
		}
	}

	private static ResponseEntity<byte[]> protobuf(byte[] body) {
		return ResponseEntity.ok()
				.header(CheckpointWireV2Codec.WIRE_VERSION_HEADER,
						Integer.toString(CheckpointWireV2Codec.PROTOCOL_VERSION))
				.header(HttpHeaders.CONTENT_TYPE, CheckpointWireV2Codec.MEDIA_TYPE)
				.contentType(PROTOBUF)
				.body(body);
	}

	private static String decodePathSegment(String value) {
		return value == null ? null : UriUtils.decode(value, StandardCharsets.UTF_8);
	}
}