package ai.myrmec.engine._controllers.conversation;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.MessageType;
import ai.myrmec.engine._system.security.ConversationAccessEvaluator;
import ai.myrmec.engine._system.security.JwtTokenProvider;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.conversation.stream.SseConversationSubscriber;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.user.User;
import ai.myrmec.engine.user.UserPrincipal;
import ai.myrmec.engine.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * User-facing live conversation stream over Server-Sent Events.
 *
 * <p>Replaces the former WebSocket transport
 * ({@code UserConversationWebSocketHandler}) per the locked client-facing
 * transport standard (ARCHITECTURE.md → <em>Client-Facing Real-Time
 * Transport</em>): conversation streaming is push-only (server → client),
 * so SSE is the right fit and the WebSocket tier is reserved for the
 * genuinely bidirectional agent↔engine sockets.</p>
 *
 * <p>On connect the endpoint replays the newest page of durable history
 * (so a late joiner sees prior turns) and then binds its emitter to the
 * {@link MessageTransport} via {@code bindUserChannel}, draining live
 * {@code message.delta} / {@code message.durable} / {@code task.cancelled}
 * / approval frames as they are produced. Client→server actions (send a
 * turn, cancel, regenerate) are discrete REST {@code POST}s on other
 * endpoints — this stream carries no inbound traffic.</p>
 *
 * <p>Authentication mirrors the old WebSocket handshake: the browser
 * {@code EventSource} API cannot set an {@code Authorization} header, so
 * the access token arrives as a {@code ?token=} query parameter and is
 * validated here (signature/expiry, user token, active user, viewer ACL).
 * The path is {@code permitAll} in {@code SecurityConfig} precisely
 * because this method performs the check itself.</p>
 */
@RestController
@RequestMapping("/api/v1/conversations")
@RequiredArgsConstructor
@Slf4j
public class ConversationStreamController {

    /**
     * Newest-N transcript rows replayed to a late joiner on connect. Older
     * turns are pulled on demand via {@code GET /messages?limit=&before=}
     * (scrollback pagination) so a long conversation does not flood the
     * stream at connect time.
     */
    private static final int HISTORY_REPLAY_LIMIT = 50;

    /** 30 minutes — matches the workflow-log SSE stream. */
    private static final long STREAM_TIMEOUT_MS = 30 * 60 * 1000L;

    private final MessageTransport transport;
    private final ConversationService conversationService;
    private final ai.myrmec.engine.harness.runtime.session.SessionContextAssembler sessionContextAssembler;
    private final ObjectMapper objectMapper;
    private final JwtTokenProvider jwtTokenProvider;
    private final UserRepository userRepository;
    private final ConversationAccessEvaluator conversationAccess;
    private final MessageContentProjectionService projectionService;
    private final ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository executionRepository;

    /** Test seam for replay frames; production delivery always uses the SSE subscriber. */
    private java.util.function.Consumer<String> replayDeliverySink;

    @GetMapping(value = "/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable UUID id,
                             @RequestParam(value = "token", required = false) String token) {
        authorize(id, token);

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        SseConversationSubscriber subscriber = new SseConversationSubscriber(emitter);
        String replayId = UUID.randomUUID().toString();

        // Replay durable history once so a late joiner sees prior turns before
        // live streaming kicks in. Lifecycle frames bound the replay; each row
        // remains a history.message envelope.
        deliverReplay(subscriber, replayEnvelope(MessageType.HISTORY_REPLAY_START, id, replayId));
        List<ConversationMessage> messages =
                conversationService.listMessages(id, HISTORY_REPLAY_LIMIT, null);
        for (ConversationMessage msg : messages) {
            deliverReplay(subscriber, buildHistoryEnvelope(msg));
        }
        // Replay a session.active frame when the conversation already has a
        // live session (re-open of an ACTIVE conversation): no fresh
        // session.opened will arrive, so this is the client's "ready" signal.
        buildSessionActiveEnvelope(id).ifPresent(env -> deliverReplay(subscriber, env));
        buildActiveTurnEnvelope(id).ifPresent(env -> deliverReplay(subscriber, env));
        deliverReplay(subscriber, replayEnvelope(MessageType.HISTORY_REPLAY_END, id, replayId));

        transport.bindUserChannel(id, subscriber);

        emitter.onCompletion(() -> {
            subscriber.markClosed();
            transport.unbindUserChannel(id, subscriber);
        });
        emitter.onTimeout(() -> {
            subscriber.markClosed();
            transport.unbindUserChannel(id, subscriber);
            emitter.complete();
        });
        emitter.onError(e -> {
            subscriber.markClosed();
            transport.unbindUserChannel(id, subscriber);
        });

        // Periodic heartbeat keeps idle proxies from dropping the stream.
        ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
        heartbeat.scheduleAtFixedRate(() -> {
            try {
                emitter.send(SseEmitter.event()
                        .name("heartbeat")
                        .data(Instant.now().toString()));
            } catch (Exception e) {
                heartbeat.shutdown();
            }
        }, 30, 30, TimeUnit.SECONDS);
        emitter.onCompletion(heartbeat::shutdown);
        emitter.onTimeout(heartbeat::shutdown);

        log.debug("Conversation SSE client connected to conversation {}", id);
        return emitter;
    }

    /**
     * Validate the {@code ?token=} access token and viewer ACL — same
     * checks the retired WebSocket handshake interceptor performed.
     */
    private void authorize(UUID conversationId, String token) {
        if (token == null || token.isBlank()
                || !jwtTokenProvider.validateAccessToken(token)
                || !jwtTokenProvider.isUserToken(token)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing or invalid token");
        }

        UUID userId = jwtTokenProvider.getSubjectId(token);
        User user = userRepository.findById(userId).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getIsActive())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User missing or inactive");
        }

        UserPrincipal principal = new UserPrincipal(
                user.getId(), user.getName(), user.getEmail(), jwtTokenProvider.getRoles(token));
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principal, null, Collections.emptyList());
        if (!conversationAccess.canView(conversationId, auth)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No view access on conversation");
        }
    }

    private Map<String, Object> buildHistoryEnvelope(ConversationMessage msg) {
        Map<String, Object> envelope = new HashMap<>();
        envelope.put("type", MessageType.HISTORY_MESSAGE);
        envelope.put("payload", projectionService.toFramePayload(msg));
        return envelope;
    }

    private Map<String, Object> replayEnvelope(String type, UUID conversationId, String replayId) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("conversationId", conversationId.toString());
        payload.put("replayId", replayId);
        Map<String, Object> envelope = new HashMap<>();
        envelope.put("type", type);
        envelope.put("payload", payload);
        return envelope;
    }

    private void deliverReplay(SseConversationSubscriber subscriber, Map<String, Object> envelope) {
        try {
            String json = objectMapper.writeValueAsString(envelope);
            if (replayDeliverySink != null) {
                replayDeliverySink.accept(json);
            }
            subscriber.deliver(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize replay envelope", e);
        }
    }

    /** Replay the active turn identity so late joiners can ignore stale terminals. */
    private java.util.Optional<Map<String, Object>> buildActiveTurnEnvelope(UUID conversationId) {
        ai.myrmec.engine.harness.runtime.session.Session session =
                sessionContextAssembler.findActiveSession(conversationId, "CONVERSATION");
        if (session == null || session.getInFlightCount() <= 0) {
            return java.util.Optional.empty();
        }
        Integer turn = executionRepository.findBySessionIdOrderBySequenceNoDesc(session.getId())
                .stream()
                .map(ai.myrmec.engine.harness.runtime.execution.SessionExecution::getSequenceNo)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
        if (turn == null) {
            return java.util.Optional.empty();
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("conversationId", conversationId.toString());
        payload.put("turnId", Long.toString(turn));
        payload.put("active", true);
        Map<String, Object> envelope = new HashMap<>();
        envelope.put("type", MessageType.TURN_STATE);
        envelope.put("payload", payload);
        return java.util.Optional.of(envelope);
    }

    /**
     * Build a {@code session.active} replay frame when the conversation
     * already has an ACTIVE session (re-open of a started conversation).
     * Empty when the conversation is unstarted or its session is closed —
     * in which case the caller's {@code start()} will emit a fresh
     * {@code session.active} once the host confirms.
     */
    private java.util.Optional<Map<String, Object>> buildSessionActiveEnvelope(UUID conversationId) {
        // The authoritative current-session pointer lives on the harness run
        // (the session-model migration). findActiveSession resolves by refId +
        // ACTIVE status and is the single source of truth: null means unstarted
        // OR closed — either way no session.active replay.
        ai.myrmec.engine.harness.runtime.session.Session session =
                sessionContextAssembler.findActiveSession(conversationId, "CONVERSATION");
        if (session == null) {
            return java.util.Optional.empty();
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("conversationId", conversationId.toString());
        payload.put("sessionId", session.getId().toString());
        payload.put("at", Instant.now().toString());
        Map<String, Object> envelope = new HashMap<>();
        envelope.put("type", MessageType.SESSION_ACTIVE);
        envelope.put("payload", payload);
        return java.util.Optional.of(envelope);
    }
}
