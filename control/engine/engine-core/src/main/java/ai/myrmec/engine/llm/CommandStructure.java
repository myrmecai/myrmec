// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import java.util.List;

/**
 * The typed result of the initial one-turn LLM transform: a technical
 * capability expressed as an executable command structure.
 *
 * <p>Returned as a POJO from a LangChain4j {@code AiService}; the library
 * binds the model's JSON response into this shape.</p>
 */
public record CommandStructure(
        String name,
        String description,
        String executable,
        List<String> arguments,
        List<CommandParameter> parameters) {

    /** One parameter of the command, with its type and constraints. */
    public record CommandParameter(
            String name,
            String type,
            boolean required,
            String description) {
    }
}
