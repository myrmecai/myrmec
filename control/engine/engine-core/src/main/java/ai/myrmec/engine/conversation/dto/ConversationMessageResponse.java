package ai.myrmec.engine.conversation.dto;

import java.time.Instant;
import java.util.UUID;

import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;

public record ConversationMessageResponse(
        UUID id,
        UUID conversationId,
        long sequenceNo,
        String role,
        String content,
        UUID authorUserId,
        UUID authorAgentId,
        String modelCode,
        Integer tokenCount,
        String toolCallId,
        UUID parentMessageId,
        String payloadJson,
        String approvalStatus,
        UUID approverId,
        Instant expiresAt,
        boolean pinned,
        String feedbackRating,
        String feedbackReason,
        UUID feedbackBy,
        Instant feedbackAt,
        boolean superseded,
        Instant createdAt,
        String contentMode,
        Long contentSizeBytes,
        Boolean contentTruncated,
        String contentUrl
) {
    public static ConversationMessageResponse from(ConversationMessage m) {
        return new ConversationMessageResponse(
                m.getId(),
                m.getConversationId(),
                m.getSequenceNo(),
                m.getRole() == null ? null : m.getRole().name(),
                m.getContent(),
                m.getAuthorUserId(),
                m.getAuthorAgentId(),
                m.getModelCode(),
                m.getTokenCount(),
                m.getToolCallId(),
                m.getParentMessageId(),
                m.getPayloadJson(),
                m.getApprovalStatus() == null ? null : m.getApprovalStatus().name(),
                m.getApproverId(),
                m.getExpiresAt(),
                m.isPinned(),
                m.getFeedbackRating() == null ? null : m.getFeedbackRating().name(),
                m.getFeedbackReason(),
                m.getFeedbackBy(),
                m.getFeedbackAt(),
                m.isSuperseded(),
                m.getCreatedAt(),
                "inline",
                m.getContent() == null ? 0L
                        : (long) m.getContent().getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                false,
                null
        );
    }
}
