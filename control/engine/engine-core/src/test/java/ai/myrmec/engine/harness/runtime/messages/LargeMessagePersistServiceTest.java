// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.messages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.security.scan.SecretLeakService;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LargeMessagePersistServiceTest {

    @Test
    void persistsSafeContentAsHiddenPendingMessage() {
        ConversationService conversations = mock(ConversationService.class);
        SessionRepository sessions = mock(SessionRepository.class);
        AgentHostInstanceRepository instances = mock(AgentHostInstanceRepository.class);
        SecretLeakService secrets = mock(SecretLeakService.class);
        LargeMessagePersistService service = new LargeMessagePersistService(
                conversations, sessions, instances, secrets, 1_000L);
        UUID sessionId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        Session session = new Session();
        session.setServiceType("CONVERSATION");
        session.setRefId(conversationId);
        when(sessions.findByIdAndStatus(sessionId, "ACTIVE")).thenReturn(Optional.of(session));
        when(secrets.inspectOutbound("hello", conversationId, messageId))
                .thenReturn(SecretLeakService.Result.passthrough("hello"));
        ConversationMessage saved = new ConversationMessage();
        saved.setId(messageId);
        when(conversations.appendPendingAssistantMessage(
                eq(messageId), eq(conversationId), eq(sessionId), any(), eq("hello")))
                .thenReturn(saved);

        UUID result = service.persist(sessionId, messageId, 3, "hello".getBytes(StandardCharsets.UTF_8));

        assertEquals(messageId, result);
        verify(conversations).appendPendingAssistantMessage(
                eq(messageId), eq(conversationId), eq(sessionId), any(), eq("hello"));
    }

    @Test
    void rejectsInactiveSessionWithoutPersisting() {
        ConversationService conversations = mock(ConversationService.class);
        SessionRepository sessions = mock(SessionRepository.class);
        LargeMessagePersistService service = new LargeMessagePersistService(
                conversations, sessions, mock(AgentHostInstanceRepository.class),
                mock(SecretLeakService.class), 1_000L);
        when(sessions.findByIdAndStatus(any(UUID.class), eq("ACTIVE"))).thenReturn(Optional.empty());

        assertThrows(BadRequestException.class, () -> service.persist(
                UUID.randomUUID(), UUID.randomUUID(), 3, "hello".getBytes(StandardCharsets.UTF_8)));
        verify(conversations, never()).appendPendingAssistantMessage(
                any(), any(), any(), any(), any());
    }
}
