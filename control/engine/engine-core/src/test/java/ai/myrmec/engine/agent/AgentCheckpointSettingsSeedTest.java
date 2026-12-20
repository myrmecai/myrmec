// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

class AgentCheckpointSettingsSeedTest {

    @Test
    void seedsTheFourAgentCheckpointSettings() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream input = getClass().getResourceAsStream(
                "/seed-data/required/system-settings.json")) {
            assertThat(input).isNotNull();
            JsonNode settings = mapper.readTree(input);
            assertThat(settings).isNotEmpty();

            java.util.Set<String> keys = new java.util.HashSet<>();
            settings.forEach(node -> keys.add(node.path("key").asText()));
            assertThat(keys).contains(
                    "myrmec.agentCheckpoints.enabled",
                    "myrmec.agentCheckpoints.mode",
                    "myrmec.agentCheckpoints.baseUrl",
                    "myrmec.agentCheckpoints.version");
        }
    }

    @Test
    void seedsWireProtocolVersionTwo() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream input = getClass().getResourceAsStream(
                "/seed-data/required/system-settings.json")) {
            assertThat(input).isNotNull();
            JsonNode settings = mapper.readTree(input);

            JsonNode version = java.util.stream.StreamSupport.stream(settings.spliterator(), false)
                    .filter(node -> "myrmec.agentCheckpoints.version".equals(node.path("key").asText()))
                    .findFirst()
                    .orElseThrow();

            assertThat(version.path("value").asText()).isEqualTo("2");
        }
    }
}
