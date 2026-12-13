// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._controllers.runtime.WorkspaceContentAgentController;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDescriptor;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceQueryService;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDownload;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentUploadCommand;
import ai.myrmec.engine.harness.runtime.workspace.dto.WorkspaceContentUploadResponse;
import ai.myrmec.engine.mywork.MyWorkService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

class WorkspaceContentControllerTest {

    @Test
    void agentUploadReturnsDescriptor() {
        WorkspaceContentService service = mock(WorkspaceContentService.class);
        WorkspaceContentAgentController controller = new WorkspaceContentAgentController(service);
        UUID sessionId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(900);
        WorkspaceContentDescriptor descriptor = new WorkspaceContentDescriptor(
                contentId, sessionId, "request-1", "FILE", 5L, "hash",
                "text/plain", false, false, expiresAt);
        WorkspaceContentUploadCommand command = new WorkspaceContentUploadCommand(
                "request-1", "FILE", "text/plain", false, false);
        when(service.upload(eq(sessionId), eq(command), any(byte[].class))).thenReturn(descriptor);

        WorkspaceContentUploadResponse response = controller.upload(
                sessionId, "request-1", "FILE", "text/plain", false, false, "hello".getBytes());

        assertEquals(contentId, response.contentId());
        assertEquals("request-1", response.requestId());
        verify(service).upload(eq(sessionId), eq(command), any(byte[].class));
    }

    @Test
    void uiDownloadReturnsBinaryResource() throws Exception {
        WorkspaceContentService service = mock(WorkspaceContentService.class);
        MyWorkController controller = new MyWorkController(
                mock(MyWorkService.class), mock(WorkspaceQueryService.class), service);
        UUID contentId = UUID.randomUUID();
        Authentication authentication = mock(Authentication.class);
        when(service.download(eq(contentId), eq(authentication))).thenReturn(
                new WorkspaceContentDownload("hello".getBytes(), "text/plain", 5L,
                        "hash", false, false, Instant.now().plusSeconds(900)));

        ResponseEntity<Resource> response = controller.workspaceContent(contentId, authentication);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(MediaType.TEXT_PLAIN, response.getHeaders().getContentType());
        assertEquals("hello",
                ((ByteArrayResource) response.getBody()).getContentAsString(StandardCharsets.UTF_8));
    }
}
