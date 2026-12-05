// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import java.time.Instant;

/**
 * interaction.message payload (§22.6 steering) — mirrors the SDK's
 * {@code interactionMessagePayloadSchema} in {@code agentFrames.ts}: the
 * human's mid-run steering text, delivered on the bound Agent Channel while
 * the turn runs. This is content, not control: the text lands in the model's
 * context at the next safe point (the SDK's inbox/drain machinery).
 *
 * <p>Text-only by contract: the schema has no {@code parts} / {@code
 * attachments} arms, so a steering message cannot carry files. The envelope
 * carries the running turn's number ({@code turn}); there is no executionId
 * on the agent channel.</p>
 */
public record InteractionMessagePayload(
        String text,      // 1..8000 chars (SDK zod bound)
        Instant sentAt,  // when the engine accepted the message from the user
        String role) {   // literal "USER" (kept explicit for later variants)
}
