// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.transport;

import ai.myrmec.engine.spi.transport.MessageTransport;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;

/**
 * Owns the {@link MessageTransport} lifecycle boundary on behalf of the engine:
 * the transport is a pluggable SPI, so the ENGINE decides when it is "live"
 * (all beans ready, replica registered) rather than each backend embedding a
 * framework annotation or doing work in its constructor.
 *
 * <p>{@code init()} fires on {@link ApplicationReadyEvent} — the same point the
 * node registry and bootstrap use — and {@code close()} on
 * {@link ContextClosedEvent}. Both are default no-ops, so the OSS HTTP-mesh
 * transport needs no changes.</p>
 */
@Configuration
public class TransportLifecycle {

    private final MessageTransport transport;

    public TransportLifecycle(MessageTransport transport) {
        this.transport = transport;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        transport.init();
    }

    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        transport.close();
    }
}
