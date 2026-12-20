// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.agent;

import ai.myrmec.engine._protocol.payload.HostOpenedPayload;
import ai.myrmec.engine.setting.SystemSettingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Engine system settings are the source of truth for agent-facing checkpoint capability. */
@Component
@RequiredArgsConstructor
public class AgentCheckpointSettings {

    public static final String ENABLED_KEY = "myrmec.agentCheckpoints.enabled";
    public static final String MODE_KEY = "myrmec.agentCheckpoints.mode";
    public static final String BASE_URL_KEY = "myrmec.agentCheckpoints.baseUrl";
    public static final String VERSION_KEY = "myrmec.agentCheckpoints.version";
    public static final int SUPPORTED_VERSION = 1;

    private final SystemSettingService systemSettingService;

    public HostOpenedPayload.AgentCheckpointCapability toCapability() {
        boolean enabled = systemSettingService.getBoolean(ENABLED_KEY, false);
        if (!enabled) {
            return null;
        }
        String mode = systemSettingService.getString(MODE_KEY, "embedded");
        String baseUrl = systemSettingService.getString(
                BASE_URL_KEY, "http://localhost:9090/api/v1/agent/checkpoints");
        long version = systemSettingService.getInt(VERSION_KEY, SUPPORTED_VERSION);
        if (version != SUPPORTED_VERSION) {
            throw new IllegalArgumentException(
                    VERSION_KEY + " must be " + SUPPORTED_VERSION + " but was " + version);
        }
        return new HostOpenedPayload.AgentCheckpointCapability(
                true, mode, baseUrl, SUPPORTED_VERSION);
    }
}
