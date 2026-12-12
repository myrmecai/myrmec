package ai.myrmec.engine.conversation.stream;

import ai.myrmec.engine.spi.transport.MessageTransport;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

/**
 * A {@link MessageTransport.UserDelivery} backed by an {@link SseEmitter}.
 *
 * <p>Each connected browser tab opens one SSE stream
 * ({@code GET /api/v1/conversations/{id}/stream}); the controller wraps the
 * emitter in one of these and registers it with the transport via
 * {@code bindUserChannel}. Frames are sent under the default {@code message}
 * event so the client reads them via {@code EventSource.onmessage} and parses
 * the same {@code {type,payload}} envelope the WebSocket transport used to
 * send.</p>
 *
 * <p>{@link #deliver} synchronizes on {@code this} so concurrent broadcasts
 * don't interleave frames on the same emitter, and returns {@code false} once
 * the emitter has completed/timed out/errored so the transport drops the sink.</p>
 */
public class SseConversationSubscriber implements MessageTransport.UserDelivery {

    private final SseEmitter emitter;

    public SseConversationSubscriber(SseEmitter emitter) {
        this.emitter = emitter;
    }

    @Override
    public boolean deliver(String serializedEnvelope) {
        synchronized (this) {
            try {
                emitter.send(SseEmitter.event().data(serializedEnvelope));
                return true;
            } catch (IOException | IllegalStateException e) {
                // Emitter completed/timed out — a dead sink the transport drops.
                return false;
            }
        }
    }

    /** Mark the sink dead once the emitter has completed/timed out/errored. */
    public void markClosed() {
        // deliver() reports false on the next frame and the transport drops the
        // sink; there is no separate state to flip.
    }
}
