// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workflow;

import java.util.Set;

public final class ExecutionEventDurability {
    private static final Set<String> EPHEMERAL = Set.of("TOOL_OUTPUT");

    private ExecutionEventDurability() {}

    public static boolean isEphemeral(String eventType) {
        return eventType != null && EPHEMERAL.contains(eventType);
    }
}
