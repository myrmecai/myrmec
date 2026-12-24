// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.conversation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.security.ConversationAccessEvaluator;
import ai.myrmec.engine._system.security.JwtTokenProvider;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.session.SessionContextAssembler;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.user.User;
import ai.myrmec.engine.user.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class TestFixture {
    private final MessageTransport transport = mock(MessageTransport.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final SessionContextAssembler sessionContextAssembler = mock(SessionContextAssembler.class);
    private final SessionExecutionRepository executions = mock(SessionExecutionRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final JwtTokenProvider jwtTokenProvider = mock(JwtTokenProvider.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ConversationAccessEvaluator access = mock(ConversationAccessEvaluator.class);
    private final List<String> delivered = new ArrayList<>();
    private final ConversationStreamController controller;

    TestFixture() {
        controller = new ConversationStreamController(
                transport, conversations, sessionContextAssembler, objectMapper,
                jwtTokenProvider, users, access,
                new MessageContentProjectionService(65536, 1024), executions);
        try {
            java.lang.reflect.Field sink = ConversationStreamController.class
                    .getDeclaredField("replayDeliverySink");
            sink.setAccessible(true);
            sink.set(controller, (java.util.function.Consumer<String>) delivered::add);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    void authorize(UUID conversationId) {
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setId(userId);
        user.setName("Viewer");
        user.setEmail("viewer@example.test");
        user.setIsActive(true);
        when(jwtTokenProvider.validateAccessToken("token")).thenReturn(true);
        when(jwtTokenProvider.isUserToken("token")).thenReturn(true);
        when(jwtTokenProvider.getSubjectId("token")).thenReturn(userId);
        when(jwtTokenProvider.getRoles("token")).thenReturn(List.of());
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(access.canView(eq(conversationId), any())).thenReturn(true);
    }

    void conversationRows(List<ConversationMessage> rows) {
        when(conversations.listMessages(org.mockito.ArgumentMatchers.any(UUID.class),
                org.mockito.ArgumentMatchers.eq(50),
                org.mockito.ArgumentMatchers.isNull())).thenReturn(rows);
    }

    SessionContextAssembler sessionContextAssembler() { return sessionContextAssembler; }
    SessionExecutionRepository executions() { return executions; }
    ConversationStreamController controller() { return controller; }

    List<JsonNode> deliveredFrames() {
        return delivered.stream().map(json -> {
            try {
                return objectMapper.readTree(json);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    static ConversationMessage message(UUID conversationId) {
        ConversationMessage message = new ConversationMessage();
        message.setId(UUID.randomUUID());
        message.setConversationId(conversationId);
        message.setSequenceNo(1L);
        message.setRole(ConversationMessage.Role.USER);
        message.setContent("hello");
        message.setCreatedAt(Instant.parse("2026-12-24T12:00:00Z"));
        return message;
    }
}
