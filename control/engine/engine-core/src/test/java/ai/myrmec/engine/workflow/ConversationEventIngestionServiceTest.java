// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workflow;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.SessionPolicyService;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConversationEventIngestionServiceTest {
    @Test
    void rejectsEphemeralToolOutputBeforePersistence() {
        ExecutionEventRepository events = mock(ExecutionEventRepository.class);
        ConversationEventIngestionService service = new ConversationEventIngestionService(
                events,
                mock(SessionExecutionRepository.class),
                mock(SessionRepository.class),
                mock(ConversationRepository.class),
                mock(QuotaPolicyEngine.class),
                mock(SessionPolicyService.class));
        ExecutionEventPayload payload = new ExecutionEventPayload(
                null,
                UUID.randomUUID(),
                "TOOL_OUTPUT",
                Instant.parse("2026-12-19T12:00:00Z"),
                Map.of("callId", "call-1", "chunk", "raw output"));

        assertThrows(IllegalArgumentException.class,
                () -> service.ingest(new Session(), payload));
        verify(events, never()).save(any(ExecutionEvent.class));
    }
}
