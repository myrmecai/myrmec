// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.util.Map;

/**
 * {@code interaction.request} — engine → agent session-level query.
 * Mirrors the SDK's {@code interactionRequestPayloadSchema}. Workspace
 * actions carry their arguments (parent/depth/limit/cursor, or q) plus a
 * client-generated {@code requestId} inside {@code args}.
 */
public record InteractionRequestPayload(
        String action,
        Map<String, Object> args) {}
