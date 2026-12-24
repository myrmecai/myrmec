// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.inference.execution;

import ai.myrmec.engine._protocol.payload.ExecutionCompletePayload;
import ai.myrmec.engine._protocol.payload.ExecutionEventPayload;
import ai.myrmec.engine._protocol.payload.ExecutionFailedPayload;
import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.conversation.ConversationRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.conversation.MessageContentProjectionService;
import ai.myrmec.engine.harness.runtime.execution.SessionExecutionRepository;
import ai.myrmec.engine.harness.runtime.messages.ConversationMessage;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.interaction.InteractionUsageService;
import ai.myrmec.engine.security.scan.SecretLeakService;
import ai.myrmec.engine.spi.quota.QuotaPolicyEngine;
import ai.myrmec.engine.spi.transport.FramePayload;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import ai.myrmec.engine.workflow.ExecutionApprovalService;
import ai.myrmec.engine.workflow.OrchestrationEventIngestionService;
import ai.myrmec.engine.workflow.OrchestrationOutcomeService;
import ai.myrmec.engine.workflow.TaskAttemptRepository;
import ai.myrmec.engine.workflow.TaskAttemptService;
import ai.myrmec.engine.workflow.WorkflowTaskRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

abstract class ExecutionBridgeDurableRowsTestSupport {

    private final Support support;

    protected ExecutionBridgeDurableRowsTestSupport() {
        support = new Support();
    }

    protected final Support support() {
        return support;
    }

    protected static Session session(UUID conversationId) {
        Session session = new Session();
        session.setServiceType("CONVERSATION");
        session.setRefId(conversationId);
        return session;
    }

    protected static final class Support {
        private final ConversationService conversations = Mockito.mock(ConversationService.class);
        private final MessageTransport transport = Mockito.mock(MessageTransport.class);
        private final SecretLeakService secrets = Mockito.mock(SecretLeakService.class);
        private final SessionRepository sessions = Mockito.mock(SessionRepository.class);
        private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        private final ExecutionBridge bridge = new ExecutionBridge(
                conversations, transport, secrets,
                Mockito.mock(QuotaPolicyEngine.class),
                Mockito.mock(OrchestrationEventIngestionService.class),
                Mockito.mock(OrchestrationOutcomeService.class),
                Mockito.mock(ExecutionApprovalService.class),
                Mockito.mock(InteractionUsageService.class),
                Mockito.mock(SessionExecutionRepository.class),
                Mockito.mock(TaskAttemptRepository.class),
                Mockito.mock(TaskAttemptService.class),
                Mockito.mock(WorkflowTaskRepository.class),
                Mockito.mock(ConversationRepository.class),
                Mockito.mock(AgentProfileVersionRepository.class),
                sessions, objectMapper,
                new MessageContentProjectionService(65536, 1024));

        ConversationService conversations() { return conversations; }
        SecretLeakService secrets() { return secrets; }
        SessionRepository sessions() { return sessions; }
        ObjectMapper objectMapper() { return objectMapper; }
        ExecutionBridge bridge() { return bridge; }

        List<JsonNode> sentFrames() throws Exception {
            ArgumentCaptor<UserFrame<String>> captor = ArgumentCaptor.forClass(UserFrame.class);
            Mockito.verify(transport, Mockito.atLeastOnce()).sendToUser(captor.capture());
            List<JsonNode> frames = new ArrayList<>();
            for (UserFrame<String> frame : captor.getAllValues()) {
                FramePayload<String> payload = frame.payload();
                frames.add(objectMapper.readTree(((FramePayload.Raw) payload).serialized()));
            }
            return frames;
        }
    }
}
