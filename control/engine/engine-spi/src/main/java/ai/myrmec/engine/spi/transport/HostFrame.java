// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.spi.transport;

import java.util.UUID;

/** A frame headed to a host instance's control socket — unicast, host lifecycle. */
public record HostFrame<T>(UUID hostInstanceId, FramePayload<T> payload) {
    public static HostFrame<String> raw(UUID hostInstanceId, String serialized) {
        return new HostFrame<>(hostInstanceId, new FramePayload.Raw(serialized));
    }

    public static <T> HostFrame<T> typed(UUID hostInstanceId, T value) {
        return new HostFrame<>(hostInstanceId, new FramePayload.Typed<>(value));
    }
}
