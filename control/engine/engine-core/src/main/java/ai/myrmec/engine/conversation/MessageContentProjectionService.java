// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation;

import ai.myrmec.engine.conversation.dto.ConversationMessageResponse;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Shared inline-or-descriptor projection for REST, SSE replay, and live frames. */
@Service
public class MessageContentProjectionService {

    private final int maxInlineContentBytes;
    private final int previewMessageSize;

    public MessageContentProjectionService(
            @Value("${myrmec.host.stream.max-inline-content-bytes:65536}") int maxInlineContentBytes,
            @Value("${myrmec.host.stream.preview-message-size:1024}") int previewMessageSize) {
        this.maxInlineContentBytes = maxInlineContentBytes;
        this.previewMessageSize = previewMessageSize;
    }

    public ConversationMessageResponse toResponse(ConversationMessage message) {
        return toResponse(message, maxInlineContentBytes, previewMessageSize);
    }

    public ConversationMessageResponse toResponse(
            ConversationMessage message,
            int inlineLimit,
            int previewLimit) {
        Projection projection = project(message, inlineLimit, previewLimit);
        return new ConversationMessageResponse(
                message.getId(),
                message.getConversationId(),
                message.getSequenceNo(),
                message.getRole() == null ? null : message.getRole().name(),
                projection.content(),
                message.getAuthorUserId(),
                message.getAuthorAgentId(),
                message.getModelCode(),
                message.getTokenCount(),
                message.getToolCallId(),
                message.getParentMessageId(),
                message.getPayloadJson(),
                message.getApprovalStatus() == null ? null : message.getApprovalStatus().name(),
                message.getApproverId(),
                message.getExpiresAt(),
                message.isPinned(),
                message.getFeedbackRating() == null ? null : message.getFeedbackRating().name(),
                message.getFeedbackReason(),
                message.getFeedbackBy(),
                message.getFeedbackAt(),
                message.isSuperseded(),
                message.getCreatedAt(),
                projection.mode(),
                projection.sizeBytes(),
                projection.truncated(),
                projection.url());
    }

    public Map<String, Object> toFramePayload(ConversationMessage message) {
        return toFramePayload(message, maxInlineContentBytes, previewMessageSize);
    }

    public Map<String, Object> toFramePayload(
            ConversationMessage message,
            int inlineLimit,
            int previewLimit) {
        Projection projection = project(message, inlineLimit, previewLimit);
        Map<String, Object> payload = baseFrameEnvelope(message);
        payload.put("content", projection.content());
        payload.put("contentMode", projection.mode());
        payload.put("contentSizeBytes", projection.sizeBytes());
        payload.put("contentTruncated", projection.truncated());
        if (projection.url() != null) {
            payload.put("contentUrl", projection.url());
        }
        return payload;
    }

    public Map<String, Object> baseFrameEnvelope(ConversationMessage message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("conversationId", message.getConversationId().toString());
        payload.put("messageId", message.getId().toString());
        payload.put("sequenceNo", message.getSequenceNo());
        payload.put("role", message.getRole() == null ? null : message.getRole().name());
        if (message.getAuthorUserId() != null) {
            payload.put("authorUserId", message.getAuthorUserId().toString());
        }
        if (message.getAuthorAgentId() != null) {
            payload.put("authorAgentId", message.getAuthorAgentId().toString());
        }
        if (message.getModelCode() != null) {
            payload.put("modelCode", message.getModelCode());
        }
        if (message.getTokenCount() != null) {
            payload.put("tokenCount", message.getTokenCount());
        }
        if (message.getPayloadJson() != null) {
            payload.put("payloadJson", message.getPayloadJson());
        }
        if (message.getApprovalStatus() != null) {
            payload.put("approvalStatus", message.getApprovalStatus().name());
        }
        if (message.getApproverId() != null) {
            payload.put("approverId", message.getApproverId().toString());
        }
        if (message.getExpiresAt() != null) {
            payload.put("expiresAt", message.getExpiresAt().toString());
        }
        payload.put("pinned", message.isPinned());
        if (message.getCreatedAt() != null) {
            payload.put("createdAt", message.getCreatedAt().toString());
        }
        return payload;
    }

    private Projection project(ConversationMessage message, int inlineLimit, int previewLimit) {
        String content = message.getContent();
        long sizeBytes = message.getContentSizeBytes() > 0 && content != null
                ? message.getContentSizeBytes()
                : content == null ? 0L : content.getBytes(StandardCharsets.UTF_8).length;
        if (sizeBytes <= inlineLimit) {
            return new Projection("inline", content, sizeBytes, false, null);
        }
        String preview = utf8Preview(content, previewLimit);
        String url = "/api/v1/conversations/" + message.getConversationId()
                + "/messages/" + message.getId() + "/content";
        return new Projection("descriptor", preview, sizeBytes, true, url);
    }

    /** Bounded preview that never splits a Unicode surrogate pair. */
    static String utf8Preview(String content, int maxBytes) {
        if (content == null || maxBytes <= 0) return "";
        if (content.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return content;
        byte[] encoded = content.getBytes(StandardCharsets.UTF_8);
        int end = Math.min(maxBytes, encoded.length);
        while (end > 0 && (encoded[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(encoded, 0, end, StandardCharsets.UTF_8);
    }

    private record Projection(
            String mode,
            String content,
            long sizeBytes,
            boolean truncated,
            String url) {}
}
