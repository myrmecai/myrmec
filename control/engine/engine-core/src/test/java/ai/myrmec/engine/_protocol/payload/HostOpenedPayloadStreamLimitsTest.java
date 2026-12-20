// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._protocol.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.myrmec.engine._protocol.SessionInteractionCapability;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HostOpenedPayloadStreamLimitsTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void carriesGlobalMessageContentLimits() {
        HostOpenedPayload.StreamLimits limits = new HostOpenedPayload.StreamLimits(
                65536,
                32768,
                1024,
                262144,
                8388608,
                30);

        assertEquals(32768, limits.maxInlineContentBytes());
        assertEquals(1024, limits.previewMessageSize());
    }

    @Test
    void serializesAdditiveCheckpointCapabilityAndOmitsNull() throws Exception {
        HostOpenedPayload.AgentCheckpointCapability capability =
                new HostOpenedPayload.AgentCheckpointCapability(
                        true,
                        "embedded",
                        "http://localhost:9090/api/v1/agent/checkpoints",
                        2);
        HostOpenedPayload payload = payloadWith(capability);

        JsonNode node = mapper.valueToTree(payload);
        JsonNode advertised = node.path("agentCheckpoints");
        assertTrue(advertised.path("enabled").asBoolean());
        assertEquals("embedded", advertised.path("mode").asText());
        assertEquals("http://localhost:9090/api/v1/agent/checkpoints",
                advertised.path("baseUrl").asText());
        assertEquals(2, advertised.path("version").asInt());
        assertFalse(mapper.valueToTree(payloadWith(null)).has("agentCheckpoints"));
        assertTrue(payload.toString().contains("agentCheckpoints="));
    }

    @Test
    void rejectsInvalidCapabilityShape() {
        assertThrows(IllegalArgumentException.class, () ->
                new HostOpenedPayload.AgentCheckpointCapability(
                        true, "database", "https://example.test", 2));
        assertThrows(IllegalArgumentException.class, () ->
                new HostOpenedPayload.AgentCheckpointCapability(
                        true, "embedded", "", 2));
    }

    @Test
    void rejectsRemovedCapabilityVersionOne() {
        assertThrows(IllegalArgumentException.class, () ->
                new HostOpenedPayload.AgentCheckpointCapability(
                        true, "embedded", "https://example.test", 1));
    }

    @Test
    void rejectsUnsupportedCapabilityVersionThree() {
        assertThrows(IllegalArgumentException.class, () ->
                new HostOpenedPayload.AgentCheckpointCapability(
                        true, "embedded", "https://example.test", 3));
    }

    private HostOpenedPayload payloadWith(
            HostOpenedPayload.AgentCheckpointCapability capability) {
        return new HostOpenedPayload(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                1,
                1,
                15,
                10,
                3600,
                new HostOpenedPayload.StreamLimits(65536, 32768, 1024, 262144, 8388608, 30),
                "node-1",
                null,
                null,
                new HostOpenedPayload.AcceptedCapabilities(
                        SessionInteractionCapability.required()),
                capability);
    }
}
