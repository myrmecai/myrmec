// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import com.fasterxml.jackson.annotation.JsonInclude;

/** protocol.ack (§12.3) — acknowledges durable host→engine frames. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProtocolAckPayload(
        String acknowledgedMessageId,
        long highestContiguousSequence,
        String status,
        Object reply) {   // present only when the answered frame asked expectedReply=REPLY

    public static final String STATUS_DURABLY_RECORDED = "DURABLY_RECORDED";

    /** Backward-compatible constructor: ack with no decision reply. */
    public ProtocolAckPayload(String acknowledgedMessageId, long highestContiguousSequence, String status) {
        this(acknowledgedMessageId, highestContiguousSequence, status, null);
    }
}