// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import ai.myrmec.engine.model.Model;
import ai.myrmec.engine.model.ModelProviderConfig;
import ai.myrmec.engine.model.ModelService;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Builds LangChain4j {@link ChatModel} instances on demand from the engine's
 * own {@link Model} registry — the engine's {@code Model} /
 * {@code ModelProviderConfig} / {@code model_capabilities} tables stay the
 * single source of truth; LangChain4j's model concept is never auto-wired by
 * Spring.
 *
 * <p>Initial scope is OpenAI-compatible providers (OpenAI, GitHub Models,
 * Ollama, vLLM, LocalAI, …) — the {@code OpenAiChatModel} adapter covers all
 * of them via {@code baseUrl}. Additional provider families (Anthropic,
 * Gemini) slot in as new branches keyed by {@code Model.provider}.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmModelFactory {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);

    private final ModelService modelService;

    private final Map<String, ChatModel> cache = new ConcurrentHashMap<>();

    /**
     * The chat model for the given model code, building it on first use and
     * caching by code.
     *
     * @throws LlmModelException when the model is unknown, has no endpoint, or
     *                           has no resolvable credential
     */
    public ChatModel forCode(String modelCode) {
        if (modelCode == null || modelCode.isBlank()) {
            throw new LlmModelException("Model code is required");
        }
        return cache.computeIfAbsent(modelCode, this::build);
    }

    private ChatModel build(String modelCode) {
        Model model = modelService.findByCode(modelCode);
        if (model == null) {
            throw new LlmModelException("Model not found: " + modelCode);
        }
        ModelProviderConfig provider = model.getProviderConfig();
        String baseUrl = resolveBaseUrl(model, provider);
        String apiKey = modelService.getApiKey(modelCode);
        if (apiKey == null && provider != null && provider.isRequiresAuth()) {
            throw new LlmModelException("No resolvable credential for model " + modelCode);
        }

        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .modelName(model.getModelId())
                .baseUrl(baseUrl)
                .timeout(REQUEST_TIMEOUT);
        if (apiKey != null) {
            builder.apiKey(apiKey);
        }
        log.info("Built direct LLM model '{}' (provider {}, modelId {})",
                modelCode, model.getProvider(), model.getModelId());
        return builder.build();
    }

    private String resolveBaseUrl(Model model, ModelProviderConfig provider) {
        if (model.getApiEndpoint() != null && !model.getApiEndpoint().isBlank()) {
            return model.getApiEndpoint();
        }
        if (provider != null && provider.getBaseUrl() != null && !provider.getBaseUrl().isBlank()) {
            return provider.getBaseUrl();
        }
        throw new LlmModelException(
                "No API endpoint for model " + model.getCode()
                        + " (model.api_endpoint or provider.base_url)");
    }
}
