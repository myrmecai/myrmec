// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.myrmec.engine.conversation.dto.ConversationMessageResponse;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MessageContentProjectionServiceTest {

    private final MessageContentProjectionService service =
            new MessageContentProjectionService(65_536, 1_024);

    @Test
    void projectsSmallContentInline() {
        ConversationMessage row = row("hello");
        row.setContentSizeBytes(5);

        ConversationMessageResponse response = service.toResponse(row, 10, 4);

        assertEquals("inline", response.contentMode());
        assertEquals("hello", response.content());
        assertEquals(5L, response.contentSizeBytes());
        assertEquals(false, response.contentTruncated());
        assertNull(response.contentUrl());
    }

    @Test
    void projectsLargeContentAsDescriptorWithBoundedPreview() {
        ConversationMessage row = row("abcdefghij😀");
        row.setContentSizeBytes(row.getContent().getBytes(StandardCharsets.UTF_8).length);

        ConversationMessageResponse response = service.toResponse(row, 8, 4);

        assertEquals("descriptor", response.contentMode());
        assertEquals("abcd", response.content());
        assertEquals(row.getContentSizeBytes(), response.contentSizeBytes());
        assertEquals(true, response.contentTruncated());
        assertEquals(
                "/api/v1/conversations/" + row.getConversationId()
                        + "/messages/" + row.getId() + "/content",
                response.contentUrl());
    }

    @Test
    void buildsTheSameProjectionForLiveFrames() {
        ConversationMessage row = row("abcdefghij");
        row.setContentSizeBytes(10);

        Map<String, Object> frame = service.toFramePayload(row, 8, 4);

        assertEquals("descriptor", frame.get("contentMode"));
        assertEquals("abcd", frame.get("content"));
        assertEquals(10L, frame.get("contentSizeBytes"));
        assertEquals(true, frame.get("contentTruncated"));
        assertTrue(String.valueOf(frame.get("contentUrl")).endsWith("/content"));
    }

    private static ConversationMessage row(String content) {
        ConversationMessage row = new ConversationMessage();
        row.setId(UUID.randomUUID());
        row.setConversationId(UUID.randomUUID());
        row.setSequenceNo(3);
        row.setRole(ConversationMessage.Role.ASSISTANT);
        row.setContent(content);
        return row;
    }
}
