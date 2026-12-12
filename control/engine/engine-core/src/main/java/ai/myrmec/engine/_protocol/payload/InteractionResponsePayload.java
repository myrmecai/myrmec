// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

/**
 * {@code interaction.response} — agent → engine reply to an
 * {@link InteractionRequestPayload}. {@code action} is echoed by the SDK so
 * the engine can route without a pending-request map; {@code requestId}
 * correlates the SSE frame back to the originating UI request.
 * Query results are transient: they are NOT ingested as durable events.
 */
public record InteractionResponsePayload(
        String replyTo,
        String action,
        String requestId,
        boolean ok,
        Object result,
        ErrorDetail error) {

    public record ErrorDetail(String code, String message, Object details) {}
}
