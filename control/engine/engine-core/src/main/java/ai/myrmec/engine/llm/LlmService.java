// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import ai.myrmec.engine.agent.AgentProfileCapabilityRepository;
import ai.myrmec.engine.agent.AgentProfileVersion;
import ai.myrmec.engine.agent.AgentProfileVersionService;
import ai.myrmec.engine.agent.dto.AgentProfileCapabilityInfo;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Engine-facing facade for direct, one-turn LLM calls that bypass the agent
 * SDK (and the host channel) entirely. Internal-only — no REST surface.
 *
 * <p>Model and system prompt are resolved from an {@link AgentProfileVersion}
 * (the published behaviour contract): either the profile bound to a named
 * capability, or an explicit profile id. Callers never see LangChain4j
 * types.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmService {

    /** Capability key identifying the capability-translation profile. */
    public static final String CAPABILITY_TRANSLATION = "myrmec.capability.translation";

    private final LlmModelFactory modelFactory;
    private final AgentProfileVersionService agentProfileVersionService;
    private final AgentProfileCapabilityRepository agentProfileCapabilityRepository;
    private final ObjectMapper objectMapper;

    /**
     * Translate a technical capability description into a command policy,
     * using the agent profile that advertises
     * {@value #CAPABILITY_TRANSLATION} (its published model + system prompt).
     *
     * @param capability the capability text to transform
     * @return the structured command policy
     * @throws LlmModelException when no profile serves the capability, or the call fails
     */
    public CommandPolicy translateCapability(String capability) {
        AgentProfileVersion version = resolveByCapability(CAPABILITY_TRANSLATION);
        CapabilityToCommandService service = AiServices.builder(CapabilityToCommandService.class)
                .chatModel(modelFactory.forCode(version.getDefaultModel()))
                .build();
        String raw = service.toCommand(capability, version.getSystemPrompt());
        return CommandPolicySanitizer.sanitize(parsePolicy(raw));
    }

    /**
     * Parse the model's raw JSON into a {@link CommandPolicy}, repairing the
     * known escaping bug first. LLMs frequently leave regex shorthand escapes
     * ({@code \s}, {@code \d}, {@code \w}, {@code \b}) single-backslashed in
     * the JSON, which is invalid JSON (those are not legal JSON escapes) and
     * fails Jackson before the sanitizer can run. Doubling those backslashes
     * turns them into literal regex backslashes, which is what the regex
     * compiler expects.
     */
    private CommandPolicy parsePolicy(String raw) {
        try {
            return objectMapper.readValue(repairRegexJson(raw), CommandPolicy.class);
        } catch (Exception e) {
            throw new LlmModelException(
                    "Failed to parse command-policy JSON from LLM response: " + e.getMessage(), e);
        }
    }

    /**
     * Doubles the backslash of regex-shorthand escapes that are invalid JSON
     * ({@code \s \d \w \b} and their uppercase/lowercase variants) when they
     * are not already double-escaped. A backslash already preceded by another
     * backslash is left untouched.
     */
    private static String repairRegexJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        // Strip markdown fences if present, then trim to the JSON object.
        String text = raw.trim();
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            text = firstNewline >= 0 ? text.substring(firstNewline + 1) : "";
            int fence = text.lastIndexOf("```");
            if (fence >= 0) {
                text = text.substring(0, fence);
            }
        }
        int objStart = text.indexOf('{');
        int objEnd = text.lastIndexOf('}');
        if (objStart >= 0 && objEnd > objStart) {
            text = text.substring(objStart, objEnd + 1);
        }
        // Double any single backslash that is NOT already a valid JSON escape
        // (" \ / f n r t u). This turns regex escapes the model left
        // single-backslashed (\s \d \w \| \( \. \b …) into literal backslashes
        // for the regex compiler. Note \b is intentionally doubled (the model
        // means regex word-boundary, not the JSON backspace escape). Already
        // doubled sequences (\\s) are left alone by the negative lookbehind.
        return text.replaceAll("(?<!\\\\)\\\\(?![\"\\\\/fnrtu])", "\\\\\\\\");
    }

    /**
     * Translate a profile's whole capability set into one command policy. The
     * capabilities are concatenated (display name + description) into a single
     * prompt so the model produces a policy covering the combined capability
     * surface.
     *
     * @param capabilities the profile's resolved capabilities
     * @return the structured command policy
     * @throws LlmModelException when no translation profile serves the call, or it fails
     */
    public CommandPolicy translateCapabilities(List<AgentProfileCapabilityInfo> capabilities) {
        if (capabilities == null || capabilities.isEmpty()) {
            return new CommandPolicy(List.of(), List.of(), List.of(), List.of());
        }
        String text = capabilities.stream()
                .map(c -> "- " + c.displayName()
                        + (c.description() == null || c.description().isBlank()
                                ? "" : ": " + c.description()))
                .collect(Collectors.joining("\n"));
        return translateCapability(text);
    }

    /**
     * Generic one-turn chat: send a single message through the given agent
     * profile's published model + system prompt and return the text response.
     *
     * @param agentProfileId the profile whose published version supplies the model + system prompt
     * @param message        the one-shot message
     * @return the assistant's text response
     * @throws LlmModelException when the profile/model cannot be resolved or the call fails
     */
    public String oneShot(UUID agentProfileId, String message) {
        AgentProfileVersion version = agentProfileVersionService.requirePublished(agentProfileId);
        ChatModel model = modelFactory.forCode(version.getDefaultModel());
        String systemPrompt = version.getSystemPrompt();

        ChatRequest request = ChatRequest.builder()
                .messages(systemPrompt == null || systemPrompt.isBlank()
                        ? List.of(UserMessage.from(message))
                        : List.of(SystemMessage.from(systemPrompt), UserMessage.from(message)))
                .build();
        return model.chat(request).aiMessage().text();
    }

    /**
     * Generic one-turn chat returning a typed result: the model's text (JSON)
     * response is bound to the requested {@code resultType}.
     *
     * @param agentProfileId the profile whose published version supplies the model + system prompt
     * @param message        the one-shot message
     * @param resultType     the POJO/record type to bind the JSON response into
     * @param <T>            the result type
     * @return the bound result
     * @throws LlmModelException when the profile/model cannot be resolved, the call
     *                           fails, or the response cannot be mapped to {@code resultType}
     */
    public <T> T oneShot(UUID agentProfileId, String message, Class<T> resultType) {
        String text = oneShot(agentProfileId, message);
        try {
            return objectMapper.readValue(text, resultType);
        } catch (Exception e) {
            throw new LlmModelException(
                    "Failed to map LLM response to " + resultType.getSimpleName(), e);
        }
    }

    private AgentProfileVersion resolveByCapability(String capabilityKey) {
        List<UUID> profileIds = agentProfileCapabilityRepository
                .findPublishedProfileIdsByCapabilityKey(capabilityKey);
        if (profileIds.isEmpty()) {
            throw new LlmModelException("No published agent profile serves capability " + capabilityKey);
        }
        if (profileIds.size() > 1) {
            log.warn("Capability {} is served by {} profiles; using the first ({})",
                    capabilityKey, profileIds.size(), profileIds.get(0));
        }
        return agentProfileVersionService.requirePublished(profileIds.get(0));
    }
}
