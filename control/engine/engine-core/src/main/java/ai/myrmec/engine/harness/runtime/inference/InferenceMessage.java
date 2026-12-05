// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.inference;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A single transcript row on the agent-channel wire — the V2 shape mirroring
 * the SDK's {@code inferenceMessageSchema} (protocol/common.ts). The engine
 * fully assembles each row; the agent maps it straight to LangChain.
 *
 * <p>V2 over the legacy §5.3 record:</p>
 * <ul>
 *   <li>{@code messageId} — the engine's durable transcript-row id; the
 *       addressing substrate for turn deltas, pin sync, thread compaction
 *       and cold-thread repair. Nullable for senders that have not adopted
 *       it yet.</li>
 *   <li>{@code attachments} — the row's attachment manifest: ALL of the
 *       row's files as refs, inline-delivered ones flagged. The manifest is
 *       the model's single view of what exists; content fetch is the
 *       attachment tools' concern, never the transcript's.</li>
 *   <li>{@code parts} — PURE CONTENT in the SDK's base64 union shape. The
 *       legacy pointer shape (attachmentId/readContentPath) is gone:
 *       delivery metadata lives on the manifest, bytes ride the frame.</li>
 * </ul>
 *
 * <p>Delivery is decided per row at compose time — from deterministic
 * inputs only (model capabilities, mediaType, sizeBytes, per-message
 * count) — and expressed structurally: an inline file rides {@code parts}
 * AND appears in {@code attachments} flagged {@code inline}; everything
 * else appears in {@code attachments} only. The row's {@code content}
 * stays the user's verbatim text.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InferenceMessage(
        String role,                        // "system", "user", "assistant", "tool"
        String messageId,                   // nullable — the engine's durable row id
        String content,                     // nullable when only parts ride the row
        List<MessagePart> parts,            // nullable — inline multimodal content
        List<AttachmentRef> attachments) {   // nullable — the row's attachment manifest

    /**
     * Convenience shape for rows without a durable id — keeps the pre-V2
     * call sites (role, content, parts, attachments) compiling.
     */
    public InferenceMessage(String role, String content,
                            List<MessagePart> parts, List<AttachmentRef> attachments) {
        this(role, null, content, parts, attachments);
    }

    /**
     * One inline content part — the SDK's {@code messagePartSchema} union.
     * The engine emits media parts only when the resolved model supports
     * the modality and the file fits the inline policy; {@code data} is
     * standard base64 WITHOUT a data: URL prefix — the SDK builds the
     * native content block. Parts are PURE CONTENT: which file a part
     * came from lives on the attachments manifest, not here.
     * {@code filename} is the pointer label rendered beside the block so
     * several inline files stay distinguishable. audio/video are reserved
     * for future providers; an SDK that cannot deliver them degrades the
     * part to a text note, never a failure.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessagePart(
            String type,         // "text", "image", "audio", "video"
            String text,         // present when type="text"
            String data,         // base64, no data: prefix — present for media types
            String mediaType,    // present for media types
            String filename) {}  // nullable pointer label for media types

    /**
     * Reference to a user-attached file — the SDK's
     * {@code attachmentRefSchema}. ALL of the row's attachments appear on
     * the manifest, inline ones flagged. {@code supportedOperations} is
     * the engine-declared open string set — the v1 closed set is
     * TEXT_EXTRACTION, IMAGE_INPUT; later values ship engine-side and are
     * ignored by SDKs that don't know them.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttachmentRef(
            String attachmentId,
            String filename,                   // original picker filename — the model's handle
            String description,                // nullable — user-typed context note
            String mediaType,
            long sizeBytes,
            List<String> supportedOperations,  // may be empty, never null
            boolean inline) {}                 // true when the bytes also ride parts
}