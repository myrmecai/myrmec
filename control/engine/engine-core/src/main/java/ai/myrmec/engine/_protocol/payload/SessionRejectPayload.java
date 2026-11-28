// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.util.UUID;

/** session.reject payload (§7.2): refuse and release the reservation.
 *  sessionId travels once, on the envelope. */
public record SessionRejectPayload(
        UUID allocationId,
        String reasonCode,   // e.g. NO_CAPACITY, CAPABILITY_MISMATCH
        String message,
        boolean retryable) {}
