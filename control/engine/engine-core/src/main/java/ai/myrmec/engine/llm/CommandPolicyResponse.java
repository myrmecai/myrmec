// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import java.util.List;

/**
 * The camelCase wire shape of a {@link CommandPolicy}, used by the admin
 * translate/persist endpoints and mirrored by
 * {@code session.open.policy.commandPolicy} in the Agent SDK.
 */
public record CommandPolicyResponse(
        List<String> allowedPathsGlob,
        List<String> deniedPathsGlob,
        List<String> autoApproveCommandRegex,
        List<String> alwaysBlockCommandRegex) {

    public static CommandPolicyResponse from(CommandPolicy p) {
        return new CommandPolicyResponse(
                p.allowedPathsGlob() == null ? List.of() : p.allowedPathsGlob(),
                p.deniedPathsGlob() == null ? List.of() : p.deniedPathsGlob(),
                p.autoApproveCommandRegex() == null ? List.of() : p.autoApproveCommandRegex(),
                p.alwaysBlockCommandRegex() == null ? List.of() : p.alwaysBlockCommandRegex());
    }
}
