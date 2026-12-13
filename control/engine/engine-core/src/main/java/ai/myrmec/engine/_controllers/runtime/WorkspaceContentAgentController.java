// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentUploadCommand;
import ai.myrmec.engine.harness.runtime.workspace.dto.WorkspaceContentUploadResponse;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/agent/sessions/{sessionId}/workspace/content")
@RequiredArgsConstructor
public class WorkspaceContentAgentController {

    private final WorkspaceContentService workspaceContentService;

    @PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @PreAuthorize("@sessionAccess.canServe(#sessionId, authentication)")
    public WorkspaceContentUploadResponse upload(
            @PathVariable UUID sessionId,
            @RequestHeader("X-Workspace-Content-Request-Id") String requestId,
            @RequestHeader("X-Workspace-Content-Kind") String kind,
            @RequestHeader("X-Workspace-Content-Media-Type") String mediaType,
            @RequestHeader("X-Workspace-Content-Is-Binary") boolean isBinary,
            @RequestHeader("X-Workspace-Content-Truncated") boolean truncated,
            @RequestBody byte[] bytes) {
        WorkspaceContentUploadCommand command = new WorkspaceContentUploadCommand(
                requestId, kind, mediaType, isBinary, truncated);
        return WorkspaceContentUploadResponse.from(
                workspaceContentService.upload(sessionId, command, bytes));
    }
}
