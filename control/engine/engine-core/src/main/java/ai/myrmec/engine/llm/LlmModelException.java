// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

/**
 * Raised when a direct engine-side LLM call cannot be assembled or executed
 * (unknown model, missing endpoint, unresolvable credential, provider failure).
 */
public class LlmModelException extends RuntimeException {

    public LlmModelException(String message) {
        super(message);
    }

    public LlmModelException(String message, Throwable cause) {
        super(message, cause);
    }
}
