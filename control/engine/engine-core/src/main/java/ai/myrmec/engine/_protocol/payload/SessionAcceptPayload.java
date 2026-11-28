// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.time.Instant;
import java.util.UUID;

/** session.accept payload (§7.2): the host commits a local slot.
 *  sessionId travels once, on the envelope. */
public record SessionAcceptPayload(
        UUID allocationId,
        Instant acceptedAt) {}
