// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._system.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import ai.myrmec.engine._controllers.runtime.websocket.AgentChannelWebSocketHandler;
import ai.myrmec.engine._controllers.runtime.websocket.HostChannelWebSocketHandler;
import ai.myrmec.engine._controllers.runtime.websocket.HostControlHandshakeInterceptor;

class WebSocketConfigTest {

    @Test
    void advertisesMatchingWebSocketBufferLimits() {
        WebSocketConfig config = new WebSocketConfig(
                mock(HostChannelWebSocketHandler.class),
                mock(AgentChannelWebSocketHandler.class),
                mock(HostControlHandshakeInterceptor.class),
                65_536);

        ServletServerContainerFactoryBean container = config.webSocketContainer();

        assertEquals(65_536, container.getMaxTextMessageBufferSize());
        assertEquals(65_536, container.getMaxBinaryMessageBufferSize());
    }
}
