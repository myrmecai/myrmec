// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonInclude; import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List; import java.util.Map; @JsonInclude(JsonInclude.Include.NON_NULL) public record RunnableConfig(
        @JsonProperty("configurable") Map<String, Object> configurable,         @JsonProperty("tags") List<String> tags,
        @JsonProperty("metadata") Map<String, Object> metadata,         @JsonProperty("recursionLimit") Integer recursionLimit,
        @JsonProperty("maxConcurrency") Integer maxConcurrency,         @JsonProperty("timeout") Integer timeout) {
    public RunnableConfig withConfigurable(Map<String, Object> newConfigurable) {
        return new RunnableConfig(newConfigurable, tags, metadata,                 recursionLimit, maxConcurrency, timeout);     } }
