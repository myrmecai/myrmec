// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine._system.security.ConversationAccessEvaluator;
import ai.myrmec.engine.harness.runtime.run.HarnessRun;
import ai.myrmec.engine.harness.runtime.run.HarnessRunRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WorkspaceContentService {

    private static final Set<String> KINDS = Set.of("FILE", "REVIEW_FILE");
    private static final Set<String> MEDIA_TYPES = Set.of(
            "application/json", "text/plain", "application/octet-stream");

    private final WorkspaceContentStore store;
    private final SessionRepository sessions;
    private final HarnessRunRepository runs;
    private final ConversationAccessEvaluator conversationAccess;
    private final long maxSizeBytes;

    public WorkspaceContentService(
            WorkspaceContentStore store,
            SessionRepository sessions,
            HarnessRunRepository runs,
            ConversationAccessEvaluator conversationAccess,
            @Value("${myrmec.workspace.content.max-size-bytes:10485760}") long maxSizeBytes) {
        this.store = store;
        this.sessions = sessions;
        this.runs = runs;
        this.conversationAccess = conversationAccess;
        this.maxSizeBytes = maxSizeBytes;
    }

    public WorkspaceContentDescriptor upload(
            UUID sessionId,
            WorkspaceContentUploadCommand command,
            byte[] bytes) {
        if (bytes == null || command == null || command.requestId() == null
                || command.requestId().isBlank() || command.kind() == null
                || command.mediaType() == null || !KINDS.contains(command.kind())
                || !MEDIA_TYPES.contains(command.mediaType()) || bytes.length > maxSizeBytes) {
            throw new BadRequestException("Invalid workspace content upload");
        }

        Session session = sessions.findByIdAndStatus(sessionId, "ACTIVE")
                .orElseThrow(() -> new BadRequestException("Session is not active"));
        if (!"CONVERSATION".equals(session.getServiceType())) {
            throw new BadRequestException("Session is not a conversation session");
        }

        WorkspaceContentBlob row = store.put(sessionId, bytes, command);
        return new WorkspaceContentDescriptor(
                row.getContentId(), row.getSessionId(), command.requestId(), command.kind(),
                row.getSizeBytes(), row.getSha256(), row.getMediaType(),
                row.isBinary(), row.isTruncated(), row.getExpiresAt());
    }

    public WorkspaceContentDownload download(UUID contentId, Authentication authentication) {
        WorkspaceContentStore.Payload payload = store.load(contentId);
        WorkspaceContentBlob row = payload.metadata();

        Session session = sessions.findByIdAndStatus(row.getSessionId(), "ACTIVE")
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Content session not found"));
        if (!"CONVERSATION".equals(session.getServiceType())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }

        HarnessRun run = runs.findById(session.getRefId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied"));
        if (!session.getId().equals(run.getCurrentSessionId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (!conversationAccess.canView(session.getRefId(), authentication)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }

        return new WorkspaceContentDownload(
                payload.bytes(), row.getMediaType(), row.getSizeBytes(), row.getSha256(),
                row.isBinary(), row.isTruncated(), row.getExpiresAt());
    }
}
