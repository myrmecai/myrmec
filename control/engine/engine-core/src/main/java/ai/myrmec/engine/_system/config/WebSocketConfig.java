// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._system.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import ai.myrmec.engine._controllers.runtime.websocket.AgentChannelWebSocketHandler;
import ai.myrmec.engine._controllers.runtime.websocket.HostChannelWebSocketHandler;
import ai.myrmec.engine._controllers.runtime.websocket.HostControlHandshakeInterceptor;
import ai.myrmec.engine._system.common.Constants;

/**
 * WebSocket configuration for the unified host-control protocol. 
 */
@Configuration
@EnableWebSocket
@EnableScheduling
public class WebSocketConfig implements WebSocketConfigurer {

    private final HostChannelWebSocketHandler hostChannelHandler;
    private final AgentChannelWebSocketHandler agentChannelHandler;
    private final HostControlHandshakeInterceptor hostControlHandshakeInterceptor;
    private final int maxFrameBytes;

    public WebSocketConfig(
            HostChannelWebSocketHandler hostChannelHandler,
            AgentChannelWebSocketHandler agentChannelHandler,
            HostControlHandshakeInterceptor hostControlHandshakeInterceptor,
            @Value("${myrmec.host.stream.max-frame-bytes:65536}") int maxFrameBytes) {
        this.hostChannelHandler = hostChannelHandler;
        this.agentChannelHandler = agentChannelHandler;
        this.hostControlHandshakeInterceptor = hostControlHandshakeInterceptor;
        this.maxFrameBytes = maxFrameBytes;
    }

    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(maxFrameBytes);
        container.setMaxBinaryMessageBufferSize(maxFrameBytes);
        return container;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Unified protocol §4.2 — host-principal control socket; auth is the
        // HOST_JWT validated in the handshake interceptor. The live instance
        // is created by the first host.open, not by the connection.
        registry.addHandler(hostChannelHandler, Constants.HOST_CHANNEL_ENDPOINT)
                .addInterceptors(hostControlHandshakeInterceptor)
                .setAllowedOrigins("*");
        // Unified protocol §7.5 — the optional dedicated session channel;
        // same HOST_JWT handshake gate, the single-use channel token rides
        // the channel.open payload.
        registry.addHandler(agentChannelHandler, Constants.SESSION_CHANNEL_ENDPOINT)
                .addInterceptors(hostControlHandshakeInterceptor)
                .setAllowedOrigins("*");
    }
}
