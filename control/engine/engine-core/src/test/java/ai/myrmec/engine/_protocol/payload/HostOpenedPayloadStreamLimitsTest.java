// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HostOpenedPayloadStreamLimitsTest {

    @Test
    void carriesGlobalMessageContentLimits() {
        HostOpenedPayload.StreamLimits limits = new HostOpenedPayload.StreamLimits(
                65536,
                32768,
                1024,
                262144,
                8388608,
                30);

        assertEquals(32768, limits.maxInlineContentBytes());
        assertEquals(1024, limits.previewMessageSize());
    }
}
