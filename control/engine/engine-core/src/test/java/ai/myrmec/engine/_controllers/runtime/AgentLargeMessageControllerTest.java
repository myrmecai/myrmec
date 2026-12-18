// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine.harness.runtime.messages.LargeMessagePersistService;
import ai.myrmec.engine.harness.runtime.messages.dto.LargeMessageResponse;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AgentLargeMessageControllerTest {

    @Test
    void delegatesPersistenceAndReturnsOnlyMessageId() {
        LargeMessagePersistService service = mock(LargeMessagePersistService.class);
        AgentLargeMessageController controller = new AgentLargeMessageController(service);
        UUID sessionId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        byte[] body = "large content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(service.persist(sessionId, messageId, 7, body)).thenReturn(messageId);

        LargeMessageResponse response = controller.upload(sessionId, messageId, 7, body);

        assertEquals(messageId, response.messageId());
        verify(service).persist(sessionId, messageId, 7, body);
    }
}
