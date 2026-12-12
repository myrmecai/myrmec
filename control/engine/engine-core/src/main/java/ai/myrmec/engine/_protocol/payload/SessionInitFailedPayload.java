// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.time.Instant;

/** session.init.failed payload: an Agent.init failure after session.accept. */
public record SessionInitFailedPayload(
        String reasonCode,
        String message,
        boolean retryable,
        boolean fatal,
        Instant at) {}
