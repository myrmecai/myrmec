package ai.myrmec.engine._controllers.runtime;

import java.util.List;
import java.util.UUID;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ai.myrmec.engine._system.common.Constants;
import ai.myrmec.engine.attachment.AttachmentService;
import ai.myrmec.engine.attachment.ConversationMessageAttachment;
import ai.myrmec.engine.harness.runtime.inference.AttachmentDeliverySplitter;
import ai.myrmec.engine.harness.runtime.inference.InferenceMessage;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * REST surface for the agent's session-scoped attachment access (#103).
 * Authentication is enforced by the security chain ({@code /api/v1/agent/**}
 * requires the {@code AGENT_HOST} role); authorization is the
 * {@code @sessionAccess.canServe} gate — the calling host must be the one
 * serving the session (the host-id → instance → session ownership hop).
 */
@RestController
@RequestMapping("/api/v1/agent/sessions/{sessionId}")
@RequiredArgsConstructor
@Tag(name = "AgentSession", description = "Agent session api calls")
public class AgentSessionController {

    private final AttachmentService attachmentService;
    private final SessionRepository sessionRepository;
    private final AttachmentDeliverySplitter attachmentDeliverySplitter;

    @GetMapping("/attachments")
    @Operation(summary = "List every clean attachment on the session's conversation (tool-addressable refs)")
    @PreAuthorize("@sessionAccess.canServe(#sessionId, authentication)")
    public ResponseEntity<List<InferenceMessage.AttachmentRef>> list(
            @PathVariable UUID sessionId) {

        Session session = sessionRepository.findByIdAndStatus(sessionId, Constants.STATUS_ACTIVE)
                .orElseThrow(() -> new IllegalArgumentException("Session not found or not active"));

        List<InferenceMessage.AttachmentRef> refs = attachmentService.listClean(session.getRefId())
                .stream()
                .map(attachmentDeliverySplitter::catalogRef)
                .toList();
        return ResponseEntity.ok(refs);
    }

    @GetMapping("/attachments/{attachmentId}/content")
    @Operation(summary = "Download the raw bytes of a clean attachment")
    @PreAuthorize("@sessionAccess.canServe(#sessionId, authentication)")
    public ResponseEntity<Resource> download(
            @PathVariable UUID sessionId,
            @PathVariable UUID attachmentId) {

        Session session = sessionRepository.findByIdAndStatus(sessionId, Constants.STATUS_ACTIVE)
                .orElseThrow(() -> new IllegalArgumentException("Session not found or not active"));

        ConversationMessageAttachment row =
                attachmentService.require(session.getRefId(), attachmentId);
        byte[] bytes = attachmentService.download(session.getRefId(), attachmentId);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(row.getFilename())
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType(row.getMediaType()))
                .body(new ByteArrayResource(bytes));
    }
}
