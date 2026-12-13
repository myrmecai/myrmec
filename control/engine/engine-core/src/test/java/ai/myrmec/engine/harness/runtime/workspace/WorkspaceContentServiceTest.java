// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.security.ConversationAccessEvaluator;
import ai.myrmec.engine.harness.runtime.run.HarnessRun;
import ai.myrmec.engine.harness.runtime.run.HarnessRunRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

class WorkspaceContentServiceTest {

    private final WorkspaceContentStore store = mock(WorkspaceContentStore.class);
    private final SessionRepository sessions = mock(SessionRepository.class);
    private final HarnessRunRepository runs = mock(HarnessRunRepository.class);
    private final ConversationAccessEvaluator access = mock(ConversationAccessEvaluator.class);
    private final WorkspaceContentService service =
            new WorkspaceContentService(store, sessions, runs, access, 10L * 1024 * 1024);

    private WorkspaceContentBlob row(UUID contentId, UUID sessionId) {
        WorkspaceContentBlob row = new WorkspaceContentBlob();
        row.setContentId(contentId);
        row.setSessionId(sessionId);
        row.setStorageKey("workspace-content/" + contentId);
        row.setSizeBytes(5L);
        row.setSha256("hash");
        row.setMediaType("text/plain");
        row.setBinary(false);
        row.setTruncated(false);
        row.setExpiresAt(Instant.now().plusSeconds(300));
        row.setCreatedAt(Instant.now());
        row.setFormatVersion(1);
        return row;
    }

    private Session activeSession(UUID sessionId, UUID conversationId) {
        Session session = new Session();
        session.setId(sessionId);
        session.setRefId(conversationId);
        session.setStatus("ACTIVE");
        session.setServiceType("CONVERSATION");
        return session;
    }

    @Test
    void uploadStoresOnlySessionIdAsDomainIdentifier() {
        UUID sessionId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        WorkspaceContentUploadCommand command = new WorkspaceContentUploadCommand(
                "request-1", "FILE", "text/plain", false, false);
        WorkspaceContentBlob persisted = row(contentId, sessionId);
        when(sessions.findByIdAndStatus(eq(sessionId), eq("ACTIVE")))
                .thenReturn(Optional.of(activeSession(sessionId, UUID.randomUUID())));
        when(store.put(eq(sessionId), any(byte[].class), same(command))).thenReturn(persisted);

        WorkspaceContentDescriptor descriptor =
                service.upload(sessionId, command, "hello".getBytes());

        assertEquals(contentId, descriptor.contentId());
        assertEquals(sessionId, descriptor.sessionId());
        assertEquals("request-1", descriptor.requestId());
        assertEquals("FILE", descriptor.kind());
        for (String forbidden : List.of("conversationId", "harnessRunId", "workspacePath",
                "requestId", "casToken", "userId", "teamId")) {
            assertThrows(NoSuchFieldException.class,
                    () -> WorkspaceContentBlob.class.getDeclaredField(forbidden));
        }
    }

    @Test
    void downloadAuthorizesThroughSessionDerivedHarnessRunScope() {
        UUID contentId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        WorkspaceContentBlob metadata = row(contentId, sessionId);
        Session session = activeSession(sessionId, conversationId);
        HarnessRun run = new HarnessRun();
        run.setCurrentSessionId(sessionId);
        Authentication authentication = mock(Authentication.class);

        when(store.load(contentId)).thenReturn(
                new WorkspaceContentStore.Payload("hello".getBytes(), metadata));
        when(sessions.findByIdAndStatus(sessionId, "ACTIVE")).thenReturn(Optional.of(session));
        when(runs.findById(conversationId)).thenReturn(Optional.of(run));
        when(access.canView(eq(conversationId), same(authentication))).thenReturn(true);

        WorkspaceContentDownload download = service.download(contentId, authentication);

        assertArrayEquals("hello".getBytes(), download.bytes());
        assertEquals(5L, download.sizeBytes());
        assertEquals("text/plain", download.mediaType());
        verify(access).canView(eq(conversationId), same(authentication));
    }
}
