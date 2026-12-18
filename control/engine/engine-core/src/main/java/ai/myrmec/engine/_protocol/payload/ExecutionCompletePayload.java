// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** execution.complete (§8.5). */
public record ExecutionCompletePayload(
        UUID executionId, Instant completedAt,
        Result result, Usage usage) {

    public record Result(
            String mode,
            String content,
            Map<String, Object> structured,
            List<String> artifacts,
            UUID messageId) {

        public static Result inline(String content, Map<String, Object> structured, List<String> artifacts) {
            return new Result("inline", content, structured, artifacts, null);
        }

        public static Result descriptor(UUID messageId) {
            return new Result("descriptor", null, null, null, messageId);
        }

        @JsonCreator
        public static Result fromWire(
                @JsonProperty("mode") String mode,
                @JsonProperty("content") String content,
                @JsonProperty("structured") Map<String, Object> structured,
                @JsonProperty("artifacts") List<String> artifacts,
                @JsonProperty("messageId") UUID messageId) {
            return new Result(mode, content, structured, artifacts, messageId);
        }

        public boolean isDescriptor() {
            return "descriptor".equals(mode);
        }
    }

    public record Usage(String modelId, Long inputTokens, Long outputTokens, Long durationMs) {}
}
