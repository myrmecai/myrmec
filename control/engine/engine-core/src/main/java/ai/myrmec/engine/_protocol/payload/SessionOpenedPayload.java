// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.util.UUID;

/** session.opened payload (§7.4): context installed, ready for execution.
 *  sessionId travels once, on the envelope. */
public record SessionOpenedPayload(
        boolean ready,
        String channelMode) {}
