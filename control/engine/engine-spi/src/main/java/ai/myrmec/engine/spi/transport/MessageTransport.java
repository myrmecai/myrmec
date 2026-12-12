// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.spi.transport;

import java.util.UUID;

/**
 * The engine's pluggable transport. Producers name a logical destination and
 * hand a frame; the backend resolves which replica holds the consumer.
 *
 * <p>Guarantees: at-least-once + per-destination ordering. Exactly-once is the
 * consumer's job (turn/sequence/messageId idempotency). Serialization happens
 * inside each backend for Typed payloads; Raw payloads are forwarded verbatim.</p>
 *
 * <p>Implementations: {@code HttpMeshMessageTransport} (OSS default),
 * a Redis Streams transport (EE, follow-up).</p>
 */
public interface MessageTransport {

    /** Engine → agent: unicast to the single replica holding this session's
     *  socket. False when there is no live consumer (socket gone). */
    <T> boolean sendToAgent(AgentFrame<T> frame);

    /** Engine → host: unicast to the single replica holding this instance's
     *  control socket (pre-session lifecycle). False when absent. */
    <T> boolean sendToHost(HostFrame<T> frame);

    /** Engine → user: broadcast to every replica's SSE viewers on this
     *  conversation. Fire-and-forget. */
    <T> void sendToUser(UserFrame<T> frame);

    /** This replica now owns the agent socket for {@code sessionId}. */
    void bindAgentChannel(UUID sessionId, AgentDelivery cb);
    void unbindAgentChannel(UUID sessionId);

    /** This replica now owns the host control socket for {@code hostInstanceId}. */
    void bindHostChannel(UUID hostInstanceId, HostDelivery cb);
    void unbindHostChannel(UUID hostInstanceId);

    /** This replica has an SSE viewer for {@code conversationId}. */
    void bindUserChannel(UUID conversationId, UserDelivery cb);

    /** Remove one SSE viewer from {@code conversationId} — user channels are
     *  multi-consumer, so the callback identifies which sink to drop (unlike
     *  the single-consumer agent/host channels, keyed by id alone). */
    void unbindUserChannel(UUID conversationId, UserDelivery cb);

    /**
     * Deliver a user frame that arrived from a peer replica to local SSE
     * consumers — local-only, no re-fan-out. No-op by default: the HTTP-mesh
     * backend overrides this for its inbound relay endpoint; a broker-backed
     * backend (Redis) receives frames via subscription and never calls it.
     */
    default void handleInboundUserFrame(UUID conversationId, String frame) {
        // No-op for backends without an HTTP relay surface.
    }

    /**
     * Called once by the engine on {@code ApplicationReadyEvent} — all beans
     * exist and the replica is registered, before it serves traffic. Backends
     * use this for connection warm-up, startup sweeps, consumer-group setup,
     * etc. Default no-op so stateless transports need no override. The ENGINE
     * owns the timing; backends stay framework-annotation-free.
     */
    default void init() {
        // No-op default.
    }

    /**
     * Called once by the engine on {@code ContextClosedEvent}. Backends use
     * this to stop pollers / release connections. Default no-op.
     */
    default void close() {
        // No-op default.
    }

    /** Writes one serialized envelope to a local sink. false = sink is dead. */
    interface AgentDelivery { boolean deliver(String serializedEnvelope); }
    interface HostDelivery  { boolean deliver(String serializedEnvelope); }
    interface UserDelivery  { boolean deliver(String serializedEnvelope); }
}
