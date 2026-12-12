// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class InteractionResponsePayloadTest {

    @Test
    void deserializesEngineGeneratedMessageIdAsReplyTo() throws Exception {
        String messageId = "843c5b70-fb31-418f-b8c9-a06808c0307c-4410";
        String json = """
                {
                  "replyTo": "%s",
                  "action": "workspace.tree",
                  "requestId": "request-1",
                  "ok": true,
                  "result": {"supported": true},
                  "error": null
                }
                """.formatted(messageId);

        InteractionResponsePayload payload = new ObjectMapper()
                .readValue(json, InteractionResponsePayload.class);

        assertEquals(messageId, payload.replyTo());
    }

    @Test
    void deserializesStaleReviewErrorDetails() throws Exception {
        String json = """
                {
                  "replyTo": "msg-1",
                  "action": "workspace.review.apply",
                  "requestId": "request-1",
                  "ok": false,
                  "result": null,
                  "error": {
                    "code": "RESOURCE_IN_USE",
                    "message": "Review token is stale",
                    "details": {"current": [{"path": "a.ts"}]}
                  }
                }
                """;
        InteractionResponsePayload payload = new ObjectMapper()
                .readValue(json, InteractionResponsePayload.class);
        assertEquals("RESOURCE_IN_USE", payload.error().code());
        org.junit.jupiter.api.Assertions.assertNotNull(payload.error().details());
    }
}
