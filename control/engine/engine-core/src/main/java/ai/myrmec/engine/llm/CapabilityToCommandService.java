// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * LangChain4j AI Service for the capability-translation transform: translate a
 * technical capability description into a raw JSON string.
 *
 * <p>The system prompt is injected dynamically from the agent profile's
 * published {@code systemPrompt} (via {@link V}). The return type is
 * {@code String} (not a POJO) so the caller owns JSON parsing: the model can
 * emit invalid JSON (regex backslashes left unescaped), which a
 * structured-output POJO binding would reject before the sanitizer can repair
 * it. {@link LlmService} repairs + parses + sanitizes the raw text.</p>
 */
public interface CapabilityToCommandService {

    @SystemMessage("{{systemPrompt}}")
    String toCommand(@UserMessage String capability, @V("systemPrompt") String systemPrompt);
}
