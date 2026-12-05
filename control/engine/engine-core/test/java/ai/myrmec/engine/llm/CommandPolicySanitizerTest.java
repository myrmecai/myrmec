// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.llm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CommandPolicySanitizerTest {

    @Test
    void canonicalizesAndDedupesTheBlockList() {
        CommandPolicy raw = new CommandPolicy(
                List.of(),
                List.of(),
                List.of(),
                List.of(
                        "rm\\s+-rf\\s+/",
                        "curl.*\\|\\s*bash",
                        "wget.*\\|\\s*bash",
                        "git\\s+push",
                        "chmod\\s+777",
                        "sudo\\s+.*",
                        "rm -rf",
                        "curl.*\\|.*bash",
                        "wget.*\\|.*bash",
                        "git push",
                        "chmod -R 777",
                        "sudo ",
                        "mkfs",
                        "dd if=",
                        "rm\\s+-rf",
                        "curl\\s+.*\\|\\s*bash",
                        "wget\\s+.*\\|\\s*bash",
                        "chmod",
                        "chown"));

        CommandPolicy cleaned = CommandPolicySanitizer.sanitize(raw);

        assertThat(cleaned.alwaysBlockCommandRegex()).containsExactly(
                "^rm\\s",
                "(curl|wget)\\s+.*\\|\\s*(ba|z|k|c|da)?sh",
                "git\\s+push",
                "^chmod\\s",
                "^sudo\\s",
                "^mkfs\\s",
                "^dd\\s",
                "^chown\\s");
    }

    @Test
    void leavesUnknownAndAutoApprovePatternsUntouched() {
        CommandPolicy raw = new CommandPolicy(
                List.of("src/**", "src/**"),
                List.of(".env"),
                List.of("^npm test$", "^git diff.*", "  "),
                List.of("some/unknown/pattern"));

        CommandPolicy cleaned = CommandPolicySanitizer.sanitize(raw);

        assertThat(cleaned.allowedPathsGlob()).containsExactly("src/**");
        assertThat(cleaned.deniedPathsGlob()).containsExactly(".env");
        assertThat(cleaned.autoApproveCommandRegex()).containsExactly("^npm test$", "^git diff.*");
        assertThat(cleaned.alwaysBlockCommandRegex()).containsExactly("some/unknown/pattern");
    }

    @Test
    void handlesNullsAndBlanks() {
        CommandPolicy cleaned = CommandPolicySanitizer.sanitize(
                new CommandPolicy(null, null, List.of("", "  "), List.of("  ", "chmod")));

        assertThat(cleaned.allowedPathsGlob()).isEmpty();
        assertThat(cleaned.deniedPathsGlob()).isEmpty();
        assertThat(cleaned.autoApproveCommandRegex()).isEmpty();
        assertThat(cleaned.alwaysBlockCommandRegex()).containsExactly("^chmod\\s");
    }
}
