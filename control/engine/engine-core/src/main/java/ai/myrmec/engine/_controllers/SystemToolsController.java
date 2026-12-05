// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ai.myrmec.engine.llm.CommandPolicy;
import ai.myrmec.engine.llm.LlmService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Internal system-tools surface for exercising engine capabilities directly.
 * Unprotected (permitAll) and disabled by default; enable with
 * {@code MYRMEC_SYSTEM_TOOLS_ENABLED=true}.
 *
 * <p>This is a testing seam — never ship with the flag on in a real
 * deployment. The {@code @ConditionalOnProperty} gate removes the bean
 * entirely when disabled (404, not 403).</p>
 */
@RestController
@RequestMapping("/api/v1/system-tools")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "myrmec.system-tools.enabled", havingValue = "true")
@Tag(name = "System Tools", description = "Internal engine testing surface (dev only)")
public class SystemToolsController {

    private final LlmService llmService;

    @PostMapping("/capability/translate")
    @Operation(summary = "Translate a capability description into a command policy")
    public ResponseEntity<CommandPolicy> translateCapability(
            @RequestBody CapabilityTranslationRequest request) {
        CommandPolicy policy = llmService.translateCapability(request.capability());
        return ResponseEntity.ok(policy);
    }

    /** Request body for the capability-translation test endpoint. */
    public record CapabilityTranslationRequest(String capability) {
    }
}
