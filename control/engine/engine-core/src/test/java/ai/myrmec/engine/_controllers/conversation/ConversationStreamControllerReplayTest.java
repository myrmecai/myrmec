// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.security.ConversationAccessEvaluator;
import ai.myrmec.engine._system.security.JwtTokenProvider;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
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
import org.junit.jupiter.api.Test;

class ConversationStreamControllerReplayTest {

    private static final String HISTORY_REPLAY_START = "history.replay.start";
    private static final String HISTORY_MESSAGE = "history.message";
    private static final String HISTORY_REPLAY_END = "history.replay.end";

    @Test
    void wrapsDurableHistoryReplayWithLifecycleFrames() throws Exception {
        UUID conversationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String token = "token";
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        MessageTransport transport = mock(MessageTransport.class);
        ConversationService conversations = mock(ConversationService.class);
        SessionContextAssembler sessionContextAssembler = mock(SessionContextAssembler.class);
        JwtTokenProvider jwtTokenProvider = mock(JwtTokenProvider.class);
        UserRepository users = mock(UserRepository.class);
        ConversationAccessEvaluator access = mock(ConversationAccessEvaluator.class);

        User user = new User();
        user.setId(userId);
        user.setName("Viewer");
        user.setEmail("viewer@example.test");
        user.setIsActive(true);
        when(jwtTokenProvider.validateAccessToken(token)).thenReturn(true);
        when(jwtTokenProvider.isUserToken(token)).thenReturn(true);
        when(jwtTokenProvider.getSubjectId(token)).thenReturn(userId);
        when(jwtTokenProvider.getRoles(token)).thenReturn(List.of());
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(access.canView(eq(conversationId), any())).thenReturn(true);

        ConversationMessage row = message(conversationId, "hello");
        when(conversations.listMessages(conversationId, 50, null)).thenReturn(List.of(row));
        when(sessionContextAssembler.findActiveSession(conversationId, "CONVERSATION")).thenReturn(null);

        ConversationStreamController controller = new ConversationStreamController(
                transport,
                conversations,
                sessionContextAssembler,
                objectMapper,
                jwtTokenProvider,
                users,
                access,
                new MessageContentProjectionService(65536, 1024),
                mock(ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository.class));
        List<String> delivered = new ArrayList<>();
        java.lang.reflect.Field sinkField = ConversationStreamController.class.getDeclaredField("replayDeliverySink");
        sinkField.setAccessible(true);
        sinkField.set(controller, (java.util.function.Consumer<String>) delivered::add);
        controller.stream(conversationId, token);

        List<JsonNode> envelopes = delivered.stream()
                .map(json -> {
                    try {
                        return objectMapper.readTree(json);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                })
                .toList();
        assertEquals(HISTORY_REPLAY_START, envelopes.get(0).path("type").asText());
        assertEquals(conversationId.toString(),
                envelopes.get(0).path("payload").path("conversationId").asText());
        String replayId = envelopes.get(0).path("payload").path("replayId").asText();
        assertTrue(!replayId.isBlank());
        assertEquals(HISTORY_MESSAGE, envelopes.get(1).path("type").asText());
        assertEquals(row.getId().toString(),
                envelopes.get(1).path("payload").path("messageId").asText());
        assertEquals(HISTORY_REPLAY_END, envelopes.get(envelopes.size() - 1).path("type").asText());
        assertEquals(conversationId.toString(),
                envelopes.get(envelopes.size() - 1).path("payload").path("conversationId").asText());
        assertEquals(replayId,
                envelopes.get(envelopes.size() - 1).path("payload").path("replayId").asText());
    }

    private static ConversationMessage message(UUID conversationId, String content) {
        ConversationMessage message = new ConversationMessage();
        message.setId(UUID.randomUUID());
        message.setConversationId(conversationId);
        message.setSequenceNo(1L);
        message.setRole(ConversationMessage.Role.USER);
        message.setContent(content);
        message.setCreatedAt(Instant.parse("2026-12-24T12:00:00Z"));
        return message;
    }
}
