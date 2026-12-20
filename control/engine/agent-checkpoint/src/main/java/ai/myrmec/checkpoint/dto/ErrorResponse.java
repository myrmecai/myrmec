// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder; import java.util.List; @JsonPropertyOrder({"errorCode", "message", "details"})
public record ErrorResponse(         @JsonProperty("errorCode") String errorCode,         @JsonProperty("message") String message,
        @JsonProperty("details") List<String> details) {     public static ErrorResponse of(String errorCode, String message) {
        return new ErrorResponse(errorCode, message, List.of());     } }
