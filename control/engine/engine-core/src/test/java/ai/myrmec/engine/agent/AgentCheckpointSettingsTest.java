// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.payload.HostOpenedPayload;
import ai.myrmec.engine.setting.SystemSettingService;
import org.junit.jupiter.api.Test;

class AgentCheckpointSettingsTest {

    private final SystemSettingService systemSettingService = mock(SystemSettingService.class);
    private final AgentCheckpointSettings settings = new AgentCheckpointSettings(systemSettingService);

    @Test
    void returnsNullWhenDisabled() {
        when(systemSettingService.getBoolean("myrmec.agentCheckpoints.enabled", false))
                .thenReturn(false);

        assertThat(settings.toCapability()).isNull();
    }

    @Test
    void readsEveryEnabledFieldFromSystemSettings() {
        when(systemSettingService.getBoolean("myrmec.agentCheckpoints.enabled", false))
                .thenReturn(true);
        when(systemSettingService.getString("myrmec.agentCheckpoints.mode", "embedded"))
                .thenReturn("remote");
        when(systemSettingService.getString(
                "myrmec.agentCheckpoints.baseUrl",
                "http://localhost:9090/api/v1/agent/checkpoints"))
                .thenReturn("https://checkpoints.example.test/api/v1/agent/checkpoints");
        when(systemSettingService.getInt("myrmec.agentCheckpoints.version", 2L))
                .thenReturn(2L);

        HostOpenedPayload.AgentCheckpointCapability capability = settings.toCapability();

        assertThat(AgentCheckpointSettings.SUPPORTED_VERSION).isEqualTo(2);
        assertThat(capability.enabled()).isTrue();
        assertThat(capability.mode()).isEqualTo("remote");
        assertThat(capability.baseUrl())
                .isEqualTo("https://checkpoints.example.test/api/v1/agent/checkpoints");
        assertThat(capability.version()).isEqualTo(2);
    }

    @Test
    void rejectsRemovedVersionOne() {
        when(systemSettingService.getBoolean("myrmec.agentCheckpoints.enabled", false))
                .thenReturn(true);
        when(systemSettingService.getInt("myrmec.agentCheckpoints.version", 2L))
                .thenReturn(1L);

        assertThatThrownBy(() -> settings.toCapability())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("myrmec.agentCheckpoints.version")
                .hasMessageContaining("2")
                .hasMessageContaining("1");
    }

    @Test
    void rejectsUnsupportedVersionAtTheBoundary() {
        when(systemSettingService.getBoolean("myrmec.agentCheckpoints.enabled", false))
                .thenReturn(true);
        when(systemSettingService.getInt("myrmec.agentCheckpoints.version", 2L))
                .thenReturn(3L);

        assertThatThrownBy(() -> settings.toCapability())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("myrmec.agentCheckpoints.version");
    }
}
