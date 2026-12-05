// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.admin;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ai.myrmec.engine.harness.HarnessCommandPolicyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

import java.util.Map;
import java.util.UUID;

/**
 * Admin surface for generating and persisting a harness's command policy.
 *
 * <p>Two-phase: {@code GET} generates (LLM translate + union) without
 * persisting so the admin can review/modify the agent profiles; {@code POST}
 * persists the admin-reviewed policy. The engine stores it and forwards it in
 * {@code session.open.policy.commandPolicy}; the Agent SDK enforces it
 * per-session.</p>
 */
@RestController
@RequestMapping("/api/v1/admin/harnesses")
@RequiredArgsConstructor
@PreAuthorize("hasRole('PLATFORM_ADMIN') or hasRole('ORG_ADMIN')")
@Tag(name = "Harness Command Policy (Admin)", description = "Command-policy generation for harnesses")
public class HarnessCommandPolicyController {

    private final HarnessCommandPolicyService commandPolicyService;

    /**
     * Generate (without persisting) the unioned command policy for the
     * harness's bound agent profiles. Works for a draft harness: bindings with
     * no pinned version resolve their profile's published version.
     */
    @GetMapping("/{harnessId}/command-policy/generate")
    @Operation(summary = "Generate (preview) a harness's command policy without persisting")
    public ResponseEntity<Map<String, Object>> generate(
            @PathVariable UUID harnessId) {
        return ResponseEntity.ok(commandPolicyService.generate(harnessId));
    }

    /**
     * Return the harness's already-persisted command policy (empty when none
     * has been committed yet). The assistant view uses this to display the
     * effective policy without re-invoking the LLM.
     */
    @GetMapping("/{harnessId}/command-policy")
    @Operation(summary = "Return the harness's persisted command policy")
    public ResponseEntity<Map<String, Object>> persisted(
            @PathVariable UUID harnessId) {
        return ResponseEntity.ok(commandPolicyService.load(harnessId));
    }

    /**
     * Persist the admin-reviewed command policy for the harness.
     */
    @PostMapping("/{harnessId}/command-policy")
    @Operation(summary = "Persist an admin-reviewed command policy for a harness")
    public ResponseEntity<Map<String, Object>> persist(
            @PathVariable UUID harnessId,
            @RequestBody Map<String, Object> policy) {
        return ResponseEntity.ok(commandPolicyService.persist(harnessId, policy));
    }
}
