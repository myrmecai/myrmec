// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.time.Instant;
import java.util.UUID;

/** session.closed payload (§9): cleanup confirmed, slot returned.
 *  sessionId travels once, on the envelope. */
public record SessionClosedPayload(
        Instant closedAt,
        String reasonCode) {}
