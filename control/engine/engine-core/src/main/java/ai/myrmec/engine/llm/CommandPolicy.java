// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * The typed result of the capability-translation transform: the command
 * governance policy derived from a technical capability description.
 *
 * <p>Returned as a POJO from a LangChain4j {@code AiService}; the library
 * binds the model's JSON response into this shape. JSON keys are snake_case
 * per the wire contract.</p>
 */
public record CommandPolicy(
        @JsonProperty("allowed_paths_glob") List<String> allowedPathsGlob,
        @JsonProperty("denied_paths_glob") List<String> deniedPathsGlob,
        @JsonProperty("auto_approve_command_regex") List<String> autoApproveCommandRegex,
        @JsonProperty("always_block_command_regex") List<String> alwaysBlockCommandRegex) {
}
