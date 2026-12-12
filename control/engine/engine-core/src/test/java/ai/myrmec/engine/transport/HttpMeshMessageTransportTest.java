// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.transport;

import ai.myrmec.engine.spi.transport.AgentFrame;
import ai.myrmec.engine.spi.transport.UserFrame;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class HttpMeshMessageTransportTest {

    private HttpMeshMessageTransport localOnlyTransport() {
        // All repository deps null + relay disabled → exercises the local arm only.
        return new HttpMeshMessageTransport(
                null, null, null, null,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                false, "");
    }

    @Test
    void sendToAgentForwardsRawPayloadVerbatim() {
        HttpMeshMessageTransport t = localOnlyTransport();
        List<String> got = new CopyOnWriteArrayList<>();
        UUID sessionId = UUID.randomUUID();
        t.bindAgentChannel(sessionId, got::add);

        boolean sent = t.sendToAgent(AgentFrame.raw(sessionId, "{\"type\":\"execution.start\"}"));

        assertTrue(sent);
        assertEquals(List.of("{\"type\":\"execution.start\"}"), got);
    }

    @Test
    void sendToAgentSerializesTypedPayload() {
        HttpMeshMessageTransport t = localOnlyTransport();
        List<String> got = new CopyOnWriteArrayList<>();
        UUID sessionId = UUID.randomUUID();
        t.bindAgentChannel(sessionId, got::add);

        boolean sent = t.sendToAgent(AgentFrame.typed(sessionId, Map.of("type", "execution.start")));

        assertTrue(sent);
        assertEquals(List.of("{\"type\":\"execution.start\"}"), got);
    }

    @Test
    void sendToAgentReturnsFalseWhenNoConsumer() {
        HttpMeshMessageTransport t = localOnlyTransport();
        boolean sent = t.sendToAgent(AgentFrame.raw(UUID.randomUUID(), "x"));
        assertFalse(sent);
    }

    @Test
    void sendToUserFansOutToAllBoundConsumers() {
        HttpMeshMessageTransport t = localOnlyTransport();
        List<String> a = new CopyOnWriteArrayList<>();
        List<String> b = new CopyOnWriteArrayList<>();
        UUID conv = UUID.randomUUID();
        t.bindUserChannel(conv, a::add);
        t.bindUserChannel(conv, b::add);

        t.sendToUser(UserFrame.raw(conv, "delta"));

        assertEquals(1, a.size());
        assertEquals(1, b.size());
    }
}
