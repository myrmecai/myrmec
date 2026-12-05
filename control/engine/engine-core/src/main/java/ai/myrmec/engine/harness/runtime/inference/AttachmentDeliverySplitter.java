// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.inference;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import ai.myrmec.engine.attachment.ConversationMessageAttachment;
import ai.myrmec.engine.harness.runtime.inference.InferenceMessage.AttachmentRef;
import ai.myrmec.engine.harness.runtime.inference.InferenceMessage.MessagePart;
import ai.myrmec.engine.spi.storage.BlobStore;

/**
 * The attachment delivery split (037) — the engine-side port of the mock's
 * {@code splitAttachmentDelivery}.
 *
 * <p>The engine decides — at dispatch time, from deterministic inputs only —
 * how each attachment's content reaches the model, and expresses the
 * decision STRUCTURALLY on the outgoing USER row:</p>
 * <ul>
 *   <li>image on a vision model, within the byte cap, batch under the count
 *       cap → an inline {@code parts} entry (base64 rides the frame, with a
 *       filename pointer) AND an {@code attachments} ref flagged
 *       {@code inline}</li>
 *   <li>everything else → an {@code attachments} ref only (tool-addressable;
 *       the attachment tools arrive in a later phase)</li>
 * </ul>
 *
 * <p>The row's {@code content} stays the user's verbatim text: the SDK renders
 * the manifest from the refs (the single view of what exists). Deterministic
 * inputs: model capabilities ({@code parameters.vision}), mediaType,
 * sizeBytes, and the turn's attachment count. Degradation is graceful — a
 * non-vision model, an oversize image, an over-count batch, or missing bytes
 * falls through to the ref lane instead of failing the turn.</p>
 */
@Component
public class AttachmentDeliverySplitter {

    /** Max bytes a single image may occupy for inline delivery. */
    public static final long DEFAULT_MAX_IMAGE_BYTES = 5L * 1024 * 1024;

    /**
     * Max inline images per message; beyond this the batch degrades to
     * metadata-first (attachment refs) so the model retrieves only what it
     * needs.
     */
    public static final int MAX_INLINE_IMAGE_COUNT = 4;

    private final BlobStore blobStore;

    @Value("${myrmec.attachment.inline-max-image-bytes:5242880}")
    private long maxImageBytes;

    public AttachmentDeliverySplitter(BlobStore blobStore) {
        this.blobStore = blobStore;
    }

    /**
     * Split the row's bound attachments into the wire shape.
     *
     * @param rows        the message's bound attachments (never null; may be empty)
     * @param visionModel whether the session's primary model declares
     *                    {@code parameters.vision === true}
     * @return the split — inline parts (possibly empty) and ALL of the row's
     *         attachments as refs (inline ones flagged)
     */
    public Split split(List<ConversationMessageAttachment> rows, boolean visionModel) {
        Split split = new Split(new ArrayList<>(), new ArrayList<>());

        long imageCount = rows.stream()
                .filter(a -> isImage(a.getMediaType()))
                .count();
        boolean inlineEligible = visionModel && imageCount <= MAX_INLINE_IMAGE_COUNT;

        for (ConversationMessageAttachment row : rows) {
            boolean isImage = isImage(row.getMediaType());
            if (isImage && inlineEligible && row.getSizeBytes() <= maxImageBytes) {
                String data = readBase64(row);
                if (data != null) {
                    split.parts().add(new MessagePart(
                            "image", null, data, row.getMediaType(), row.getFilename()));
                    split.refs().add(refOf(row, true));
                    continue;
                }
                // Bytes missing (deleted between bind and compose): fall
                // through to the ref lane instead of failing the turn.
            }
            split.refs().add(refOf(row, false));
        }
        return split;
    }

    /** The per-row delivery plan the dispatcher projects onto the wire. */
    public record Split(
            /** Inline multimodal parts (images; base64 + filename pointer ride the frame). */
            List<MessagePart> parts,
            /** ALL of the row's attachments — inline ones flagged {@code inline}. */
            List<AttachmentRef> refs) {}

    private AttachmentRef refOf(ConversationMessageAttachment row, boolean inline) {
        return new AttachmentRef(
                row.getId().toString(),
                row.getFilename(),
                null,  // description — the engine has no user-typed note yet
                row.getMediaType(),
                row.getSizeBytes(),
                supportedOperationsOf(row.getMediaType()),
                inline);
    }

    /**
     * The tool-addressable catalog ref for one clean attachment — the
     * {@code GET /api/v1/agent/sessions/{id}/attachments} list shape
     * ({@code inline: false}; delivery placement is a per-turn concern).
     */
    public InferenceMessage.AttachmentRef catalogRef(ConversationMessageAttachment row) {
        return new InferenceMessage.AttachmentRef(
                row.getId().toString(),
                row.getFilename(),
                null,  // description — the engine has no user-typed note yet
                row.getMediaType(),
                row.getSizeBytes(),
                supportedOperationsOf(row.getMediaType()),
                false);
    }

    /** Supported operations the engine offers for one file this turn. */
    public static List<String> supportedOperationsOf(String mediaType) {
        if (mediaType == null) {
            return List.of();
        }
        if (mediaType.startsWith("image/")) {
            return List.of("IMAGE_INPUT");
        }
        if (isTextLike(mediaType)) {
            return List.of("TEXT_EXTRACTION");
        }
        return List.of();
    }

    /** v1 text-like set: readable as UTF-8 by the read_attachment tool. */
    private static boolean isTextLike(String mediaType) {
        return mediaType.startsWith("text/")
                || "application/json".equals(mediaType)
                || "application/xml".equals(mediaType);
    }

    private static boolean isImage(String mediaType) {
        return mediaType != null && mediaType.startsWith("image/");
    }

    /**
     * The attachment's bytes as standard base64 (no data: URL prefix), or
     * null when the blob is gone (deleted between bind and compose) or the
     * row is quarantined (no bytes stored — never exposed to an agent).
     */
    private String readBase64(ConversationMessageAttachment row) {
        if (row.getStorageKey() == null) {
            return null;
        }
        try {
            return Base64.getEncoder().encodeToString(blobStore.get(row.getStorageKey()));
        } catch (Exception e) {
            return null;
        }
    }
}
