// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.spi.transport;

import java.util.UUID;

/** A frame headed to the agent's session socket — unicast. */
public record AgentFrame<T>(UUID sessionId, FramePayload<T> payload) {
    public static AgentFrame<String> raw(UUID sessionId, String serialized) {
        return new AgentFrame<>(sessionId, new FramePayload.Raw(serialized));
    }

    public static <T> AgentFrame<T> typed(UUID sessionId, T value) {
        return new AgentFrame<>(sessionId, new FramePayload.Typed<>(value));
    }
}
