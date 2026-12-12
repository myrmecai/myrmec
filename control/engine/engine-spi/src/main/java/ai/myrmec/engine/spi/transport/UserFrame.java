// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.spi.transport;

import java.util.UUID;

/** A frame headed to the conversation's SSE viewers — broadcast. */
public record UserFrame<T>(UUID conversationId, FramePayload<T> payload) {
    public static UserFrame<String> raw(UUID conversationId, String serialized) {
        return new UserFrame<>(conversationId, new FramePayload.Raw(serialized));
    }

    public static <T> UserFrame<T> typed(UUID conversationId, T value) {
        return new UserFrame<>(conversationId, new FramePayload.Typed<>(value));
    }
}
