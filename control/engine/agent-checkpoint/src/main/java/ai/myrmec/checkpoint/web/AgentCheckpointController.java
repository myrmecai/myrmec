// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web; import ai.myrmec.checkpoint.dto.CheckpointTuple; import ai.myrmec.checkpoint.dto.ListResponse;
import ai.myrmec.checkpoint.dto.OkResponse; import ai.myrmec.checkpoint.dto.PutRequest; import ai.myrmec.checkpoint.dto.PutResponse;
import ai.myrmec.checkpoint.dto.PutWritesRequest; import ai.myrmec.checkpoint.security.HostJwtVerifier;
import ai.myrmec.checkpoint.service.CheckpointService; import ai.myrmec.checkpoint.validation.CheckpointRequestValidator;
import java.nio.charset.StandardCharsets; import java.util.UUID; import org.springframework.http.ResponseEntity; import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping; import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping; import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader; import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam; import org.springframework.web.bind.annotation.RestController; import org.springframework.web.util.UriUtils; @RestController
@RequestMapping("/api/v1/agent") public class AgentCheckpointController {     private final CheckpointService service;
    private final HostJwtVerifier verifier;     private final CheckpointRequestValidator validator;     public AgentCheckpointController(
            CheckpointService service,             HostJwtVerifier verifier,             CheckpointRequestValidator validator) {
        this.service = service;         this.verifier = verifier;         this.validator = validator;     }     @PutMapping({"/checkpoints", "/checkpoints/"})
    public PutResponse put(             @RequestHeader(value = "Authorization", required = false)                     String authorization,
            @RequestBody PutRequest request) {         UUID ownerHostId = verifier.verify(authorization);
        return service.put(ownerHostId, request);     }     @PutMapping({"/checkpoint-writes", "/checkpoint-writes/"})     public OkResponse putWrites(
            @RequestHeader(value = "Authorization", required = false)                     String authorization,
            @RequestBody PutWritesRequest request) {         UUID ownerHostId = verifier.verify(authorization);
        return service.putWrites(ownerHostId, request);     }     @GetMapping({"/checkpoints", "/checkpoints/"})     public ListResponse list(
            @RequestHeader(value = "Authorization", required = false)                     String authorization,
            @RequestParam("threadId") String threadId,             @RequestParam("checkpointNs") String checkpointNs,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "before", required = false) String before,
            @RequestParam(value = "filter", required = false) String filter) {         UUID ownerHostId = verifier.verify(authorization);
        return service.list(                 ownerHostId, threadId, checkpointNs, limit, before, filter);     }     @GetMapping({
            "/checkpoints/{threadId}/{checkpointNs}",
            "/checkpoints/{threadId}/{checkpointNs}/",
            "/checkpoints/{threadId}/{checkpointNs}/{checkpointId}",
            "/checkpoints/{threadId}/{checkpointNs}/{checkpointId}/"})
    public ResponseEntity<CheckpointTuple> getTuple(             @RequestHeader(value = "Authorization", required = false)
                    String authorization,             @PathVariable String threadId,             @PathVariable String checkpointNs,
            @PathVariable(required = false) String checkpointId) {         UUID ownerHostId = verifier.verify(authorization);
        threadId = decodePathSegment(threadId);         checkpointNs = decodePathSegment(checkpointNs);
        checkpointId = decodePathSegment(checkpointId);         validator.validateGetTuple(threadId, checkpointNs, checkpointId);         CheckpointTuple tuple = service.getTuple(
                ownerHostId, threadId, checkpointNs, checkpointId);         return ResponseEntity.ok(tuple);     }
    @GetMapping({"/checkpoints/{threadId}", "/checkpoints/{threadId}/"})
    public ResponseEntity<CheckpointTuple> getTupleWithEmptyNamespace(
            @RequestHeader(value = "Authorization", required = false)                     String authorization,
            @PathVariable String threadId) {         UUID ownerHostId = verifier.verify(authorization);
        threadId = decodePathSegment(threadId);         validator.validateGetTuple(threadId, "", null);
        CheckpointTuple tuple = service.getTuple(ownerHostId, threadId, "", null);         return ResponseEntity.ok(tuple);     }
    @DeleteMapping({"/checkpoints/{threadId}", "/checkpoints/{threadId}/"})     public OkResponse deleteThread(
            @RequestHeader(value = "Authorization", required = false)                     String authorization,
            @PathVariable String threadId) {         UUID ownerHostId = verifier.verify(authorization);
        validator.validateDeleteThread(threadId);         return service.deleteThread(ownerHostId, threadId);     }     private static String decodePathSegment(String value) {
        return value == null ? null : UriUtils.decode(value, StandardCharsets.UTF_8);     } }
