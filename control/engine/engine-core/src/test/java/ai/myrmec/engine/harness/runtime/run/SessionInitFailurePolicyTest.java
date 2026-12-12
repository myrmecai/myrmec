// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class SessionInitFailurePolicyTest {

    @Test
    void removesUrlCredentialsFromTerminalReason() {
        String reason = SessionInitFailurePolicy.terminalReason(
                "fatal: unable to access https://user:secret-token@example.test/repo");

        assertFalse(reason.contains("secret-token"));
        assertEquals("Agent initialization failed on all available hosts: "
                + "fatal: unable to access https://[redacted]@example.test/repo", reason);
    }

    @Test
    void removesGitConfigValueFromTerminalReason() {
        String reason = SessionInitFailurePolicy.terminalReason(
                "git failed GIT_CONFIG_VALUE_0=Authorization: Bearer secret-token");

        assertFalse(reason.contains("secret-token"));
        assertEquals("Agent initialization failed on all available hosts: git failed", reason);
    }
}
