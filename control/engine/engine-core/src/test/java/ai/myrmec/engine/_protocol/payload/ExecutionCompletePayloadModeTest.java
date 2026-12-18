// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExecutionCompletePayloadModeTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void deserializesInlineCompletionResult() throws Exception {
        String json = """
                {
                  "completedAt": "2026-12-18T22:00:00Z",
                  "result": {"mode": "inline", "content": "done"},
                  "usage": {"modelId": "model-1", "inputTokens": 3, "outputTokens": 5}
                }
                """;

        ExecutionCompletePayload payload = mapper.readValue(json, ExecutionCompletePayload.class);

        assertEquals("inline", payload.result().mode());
        assertEquals("done", payload.result().content());
        assertEquals("model-1", payload.usage().modelId());
    }

    @Test
    void deserializesDescriptorCompletionResult() throws Exception {
        UUID messageId = UUID.randomUUID();
        String json = """
                {
                  "completedAt": "2026-12-18T22:00:00Z",
                  "result": {"mode": "descriptor", "messageId": "%s"},
                  "usage": {"modelId": "model-1"}
                }
                """.formatted(messageId);

        ExecutionCompletePayload payload = mapper.readValue(json, ExecutionCompletePayload.class);

        assertEquals("descriptor", payload.result().mode());
        assertEquals(messageId, payload.result().messageId());
    }
}
