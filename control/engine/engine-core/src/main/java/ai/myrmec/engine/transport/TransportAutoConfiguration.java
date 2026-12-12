// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.transport;

import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.node.EngineNodeRepository;
import ai.myrmec.engine.node.NodeRegistryService;
import ai.myrmec.engine.spi.transport.MessageTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Registers {@link HttpMeshMessageTransport} as the default
 * {@link MessageTransport} bean under {@link ConditionalOnMissingBean}. The
 * Enterprise jar publishes a Redis-backed transport in an auto-configuration
 * annotated {@code @AutoConfigureBefore(TransportAutoConfiguration.class)},
 * which causes Spring to skip this bean and use the Enterprise implementation
 * instead.
 */
@AutoConfiguration
public class TransportAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(MessageTransport.class)
    public MessageTransport httpMeshMessageTransport(
            EngineNodeRepository nodeRepository,
            NodeRegistryService nodeRegistry,
            SessionRepository sessionRepository,
            AgentHostInstanceRepository instanceRepository,
            ObjectMapper objectMapper,
            @Value("${myrmec.node.relay.enabled:false}") boolean relayEnabled,
            @Value("${myrmec.node.relay.secret:}") String relaySecret) {
        return new HttpMeshMessageTransport(
                nodeRepository, nodeRegistry, sessionRepository, instanceRepository,
                objectMapper, relayEnabled, relaySecret);
    }
}
