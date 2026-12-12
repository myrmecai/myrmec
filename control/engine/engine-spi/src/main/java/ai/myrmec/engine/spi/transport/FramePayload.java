// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.spi.transport;

/** A frame's payload — either pre-serialized wire text, or a typed object the
 *  transport serializes once at its edge. Distinguished by subtype. */
public sealed interface FramePayload<T>
        permits FramePayload.Raw, FramePayload.Typed {

    /** Already-serialized JSON text; the transport forwards it verbatim. */
    record Raw(String serialized) implements FramePayload<String> {}

    /** A typed object; the transport serializes it with its ObjectMapper. */
    record Typed<T>(T value) implements FramePayload<T> {}
}
