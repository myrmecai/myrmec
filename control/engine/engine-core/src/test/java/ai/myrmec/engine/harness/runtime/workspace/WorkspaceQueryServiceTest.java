// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.run.HarnessRun;
import ai.myrmec.engine.harness.runtime.run.HarnessRunRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkspaceQueryServiceTest {

    private HarnessRunRepository runs;
    private SessionRepository sessions;
    private ExecutionCommandSender sender;
    private WorkspaceQueryService service;

    @BeforeEach
    void setUp() {
        runs = mock(HarnessRunRepository.class);
        sessions = mock(SessionRepository.class);
        sender = mock(ExecutionCommandSender.class);
        service = new WorkspaceQueryService(runs, sessions, sender);
    }

    private void liveSession(UUID conversationId, UUID sessionId) {
        HarnessRun run = new HarnessRun();
        run.setId(conversationId);
        run.setCurrentSessionId(sessionId);
        when(runs.findById(conversationId)).thenReturn(Optional.of(run));
        Session session = new Session();
        session.setId(sessionId);
        session.setServiceType("CONVERSATION");
        session.setAllocationState("ACTIVE");
        when(sessions.findById(sessionId)).thenReturn(Optional.of(session));
        when(sender.sendInteractionRequest(eq(sessionId), anyString(), anyMap()))
                .thenReturn(true);
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<Map<String, Object>> argsCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }

    @Test
    void requestTreeSendsWorkspaceTreeActionAndEchoesRequestId() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);

        UUID requestId = service.requestTree(conv, "customers/service", 2, 50, null);

        assertNotNull(requestId);
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_TREE), captor.capture());
        Map<String, Object> args = captor.getValue();
        assertEquals("customers/service", args.get("parent"));
        assertEquals(2, args.get("depth"));
        assertEquals(50, args.get("limit"));
        assertEquals(requestId.toString(), args.get("requestId"));
    }

    @Test
    void depthIsClampedAndParentTraversalRejected() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);

        service.requestTree(conv, "src", 99, null, null);
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess), anyString(), captor.capture());
        assertEquals(3, captor.getValue().get("depth"));

        assertThrows(BadRequestException.class,
                () -> service.requestTree(conv, "../etc", 1, null, null));
        assertThrows(BadRequestException.class,
                () -> service.requestTree(conv, "/etc", 1, null, null));
    }

    @Test
    void searchRejectsBlankQuery() {
        assertThrows(BadRequestException.class,
                () -> service.requestSearch(UUID.randomUUID(), "  ", null, null));
        verifyNoInteractions(sender);
    }

    @Test
    void requestFileSendsWorkspaceFileActionAndEchoesRequestId() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);

        UUID requestId = service.requestFile(conv, "src/main.ts");

        assertNotNull(requestId);
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_FILE), captor.capture());
        Map<String, Object> args = captor.getValue();
        assertEquals("src/main.ts", args.get("path"));
        assertEquals(requestId.toString(), args.get("requestId"));
    }

    @Test
    void requestFileRejectsParentTraversal() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);

        assertThrows(BadRequestException.class,
                () -> service.requestFile(conv, "../secret"));
        verifyNoInteractions(sender);
    }

    @Test
    void requestReviewListSendsListActionAndRequestId() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        UUID requestId = service.requestReviewList(conv);
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_REVIEW_LIST), captor.capture());
        assertEquals(requestId.toString(), captor.getValue().get("requestId"));
    }

    @Test
    void requestReviewFileValidatesPathAndSendsAction() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        UUID requestId = service.requestReviewFile(conv, "src/main.ts");
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_REVIEW_FILE), captor.capture());
        assertEquals("src/main.ts", captor.getValue().get("path"));
        assertEquals(requestId.toString(), captor.getValue().get("requestId"));
        assertThrows(BadRequestException.class, () -> service.requestReviewFile(conv, "../secret"));
    }

    @Test
    void requestApplyValidatesTokensAndSendsAction() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        UUID requestId = service.requestApply(conv, List.of(
                new ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken("a.ts", "base", "agent", "a.ts:base:agent")));
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_REVIEW_APPLY), captor.capture());
        assertEquals(requestId.toString(), captor.getValue().get("requestId"));
        assertThrows(BadRequestException.class, () -> service.requestApply(conv, List.of()));
    }

    @Test
    void requestApplyRejectsTraversalAndTooManyTokens() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        assertThrows(BadRequestException.class, () -> service.requestApply(conv, List.of(
                new ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken("../secret", null, "agent", "x"))));
        List<ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken> tooMany = java.util.stream.IntStream.range(0, 1001)
                .mapToObj(i -> new ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken("a" + i, null, "h", "t"))
                .toList();
        assertThrows(BadRequestException.class, () -> service.requestApply(conv, tooMany));
    }
}
