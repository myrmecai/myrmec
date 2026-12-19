// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workflow;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ExecutionEventDurabilityTest {
    @Test
    void classifiesOnlyLiveToolOutputAsEphemeral() {
        assertTrue(ExecutionEventDurability.isEphemeral("TOOL_OUTPUT"));
        assertFalse(ExecutionEventDurability.isEphemeral("TOOL_COMPLETED"));
        assertFalse(ExecutionEventDurability.isEphemeral("MODEL_USAGE"));
        assertFalse(ExecutionEventDurability.isEphemeral(null));
    }
}
