// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.payload.SessionCloseReason;
import ai.myrmec.engine._protocol.payload.SessionInitFailedPayload;
import ai.myrmec.engine._system.common.Constants;
import ai.myrmec.engine._controllers.runtime.websocket.HostChannelWebSocketHandler;
import ai.myrmec.engine.agent.AgentHost;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.agent.HostSelectionService;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionAllocator;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.spi.transport.MessageTransport;
import ai.myrmec.engine.spi.transport.UserFrame;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class HarnessRunServiceSessionInitFailedTest {

    private HarnessRunRepository runs;
    private SessionRepository sessions;
    private SessionAllocator allocator;
    private AgentHostInstanceRepository instances;
    private HostSelectionService hostSelection;
    private ExecutionCommandSender executionCommandSender;
    private MessageTransport transport;
    private HostChannelWebSocketHandler hostHandler;
    private ObjectMapper objectMapper;
    private HarnessRunService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        runs = mock(HarnessRunRepository.class);
        sessions = mock(SessionRepository.class);
        allocator = mock(SessionAllocator.class);
        instances = mock(AgentHostInstanceRepository.class);
        hostSelection = mock(HostSelectionService.class);
        executionCommandSender = mock(ExecutionCommandSender.class);
        transport = mock(MessageTransport.class);
        hostHandler = mock(HostChannelWebSocketHandler.class);
        ObjectProvider<HostChannelWebSocketHandler> hostHandlerProvider = mock(ObjectProvider.class);
        objectMapper = new ObjectMapper().findAndRegisterModules();
        when(hostHandlerProvider.getObject()).thenReturn(hostHandler);
        service = new HarnessRunService(
                null, null, null, null, null, null, null, null, null,
                hostSelection, null, allocator, sessions, runs, null, instances,
                objectMapper, null, executionCommandSender, transport, hostHandlerProvider, null);
    }

    @Test
    void firstInitFailureReoffersOnUntriedHost() {
        UUID runId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID failedSessionId = UUID.randomUUID();
        UUID newSessionId = UUID.randomUUID();
        UUID host1Id = UUID.randomUUID();
        UUID host2Id = UUID.randomUUID();
        UUID instance1Id = UUID.randomUUID();

        AgentHost host1 = new AgentHost();
        host1.setId(host1Id);
        AgentHost host2 = new AgentHost();
        host2.setId(host2Id);
        AgentHostInstance instance1 = mock(AgentHostInstance.class);
        when(instance1.getAgentHostId()).thenReturn(host1Id);

        HarnessRun run = new HarnessRun();
        run.setId(runId);
        run.setHarnessId(UUID.randomUUID());
        run.setTeamId(teamId);
        run.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        run.setCurrentSessionId(failedSessionId);
        run.setInitAttemptCount(1);
        run.setInitTriedHostIds(List.of(host1Id.toString()));

        Session failedSession = new Session();
        failedSession.setId(failedSessionId);
        failedSession.setRefId(runId);
        failedSession.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        failedSession.setAllocationState(SessionAllocator.ALLOC_STATE_INITIALIZING);
        failedSession.setHostInstanceId(instance1Id);
        Session freshSession = new Session();
        freshSession.setId(newSessionId);

        when(sessions.findById(failedSessionId)).thenReturn(Optional.of(failedSession));
        when(sessions.findById(newSessionId)).thenReturn(Optional.of(freshSession));
        when(runs.findWithLockById(runId)).thenReturn(Optional.of(run));
        when(runs.save(any(HarnessRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(instances.findById(instance1Id)).thenReturn(Optional.of(instance1));
        when(hostSelection.selectCandidatesForTeam(teamId)).thenReturn(List.of(host1, host2));
        when(allocator.offer(eq(Constants.SERVICE_TYPE_CONVERSATION), eq(runId),
                eq(Constants.SERVICE_TYPE_CONVERSATION), eq(teamId), eq(host2Id)))
                .thenReturn(Optional.of(newSessionId));
        when(hostHandler.sendSessionOffer(eq(newSessionId), eq(Constants.SERVICE_TYPE_CONVERSATION), eq(runId)))
                .thenReturn(true);

        service.onSessionInitFailed(failedSessionId,
                new SessionInitFailedPayload("AGENT_INIT_FAILED", "spawn git ENOENT", true, true, Instant.now()),
                instance1Id);

        verify(allocator).close(failedSessionId, SessionCloseReason.INITIALIZATION_FAILED);
        verify(executionCommandSender).discardPendingStart(failedSessionId);
        verify(allocator).offer(eq(Constants.SERVICE_TYPE_CONVERSATION), eq(runId),
                eq(Constants.SERVICE_TYPE_CONVERSATION), eq(teamId), eq(host2Id));
        verify(hostHandler).sendSessionOffer(eq(newSessionId), eq(Constants.SERVICE_TYPE_CONVERSATION), eq(runId));
        verify(transport, never()).sendToUser(any(UserFrame.class));
        assertEquals(newSessionId, run.getCurrentSessionId());
        assertEquals(2, run.getInitAttemptCount());
        assertTrue(run.getInitTriedHostIds().contains(host1Id.toString()));
        assertTrue(run.getInitTriedHostIds().contains(host2Id.toString()));
        assertNotNull(run.getInitAttemptUpdatedAt());
    }

    @Test
    void thirdInitFailureEmitsTerminalSessionFailedAndClearsCurrentSession() throws Exception {
        Fixture fixture = fixture(3, List.of("Authorization: Bearer secret-token"));
        String message = "spawn git ENOENT; Authorization: Bearer secret-token";

        service.onSessionInitFailed(fixture.failedSessionId, payload(message),
                fixture.instanceId);

        verify(allocator).close(fixture.failedSessionId, SessionCloseReason.INITIALIZATION_FAILED);
        verify(executionCommandSender).discardPendingStart(fixture.failedSessionId);
        verify(hostHandler, never()).sendSessionOffer(any(), any(), any());
        assertNull(fixture.run.getCurrentSessionId());

        JsonNode frame = captureTerminalFrame();
        assertEquals("session.failed", frame.get("type").asText());
        assertEquals("Agent initialization failed on all available hosts: spawn git ENOENT",
                frame.get("payload").get("reason").asText());
        assertEquals(false, frame.toString().contains("secret-token"));
    }

    @Test
    void noUntriedHostEmitsTerminalSessionFailed() throws Exception {
        Fixture fixture = fixture(1, List.of("host-1"));
        AgentHost onlyHost = new AgentHost();
        onlyHost.setId(UUID.fromString(fixture.run.getInitTriedHostIds().get(0)));
        when(hostSelection.selectCandidatesForTeam(fixture.teamId)).thenReturn(List.of(onlyHost));

        service.onSessionInitFailed(fixture.failedSessionId, payload("spawn git ENOENT"),
                fixture.instanceId);

        verify(hostHandler, never()).sendSessionOffer(any(), any(), any());
        assertNull(fixture.run.getCurrentSessionId());
        assertEquals("session.failed", captureTerminalFrame().get("type").asText());
    }

    @Test
    void staleInitFailureForNonCurrentSessionIsIgnored() {
        Fixture fixture = fixture(1, List.of("host-1"));
        fixture.run.setCurrentSessionId(UUID.randomUUID());

        service.onSessionInitFailed(fixture.failedSessionId, payload("spawn git ENOENT"),
                fixture.instanceId);

        verify(allocator, never()).close(eq(fixture.failedSessionId), any());
        verify(executionCommandSender, never()).discardPendingStart(fixture.failedSessionId);
        verify(transport, never()).sendToUser(any(UserFrame.class));
    }

    @Test
    void duplicateInitFailureForClosedSessionIsIgnored() {
        Fixture fixture = fixture(1, List.of("host-1"));
        fixture.failedSession.setAllocationState(SessionAllocator.ALLOC_STATE_CLOSED);

        service.onSessionInitFailed(fixture.failedSessionId, payload("spawn git ENOENT"),
                fixture.instanceId);

        verify(allocator, never()).close(eq(fixture.failedSessionId), any());
        verify(executionCommandSender, never()).discardPendingStart(fixture.failedSessionId);
        verify(transport, never()).sendToUser(any(UserFrame.class));
    }

    @Test
    void retryOfferIsDeferredUntilAfterCommitWhenTransactionIsActive() {
        beginSynchronization();
        try {
            retryFixture();

            service.onSessionInitFailed(retrySessionId, payload("spawn git ENOENT"), retryInstanceId);

            verify(hostHandler, never()).sendSessionOffer(any(), any(), any());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);
            verify(hostHandler).sendSessionOffer(eq(retryNewSessionId),
                    eq(Constants.SERVICE_TYPE_CONVERSATION), eq(retryRunId));
        } finally {
            endSynchronization();
        }
    }

    @Test
    void terminalFailureIsDeferredUntilAfterCommitWhenTransactionIsActive() {
        beginSynchronization();
        try {
            Fixture fixture = fixture(3, List.of("host-1"));

            service.onSessionInitFailed(fixture.failedSessionId, payload("spawn git ENOENT"),
                    fixture.instanceId);

            verify(transport, never()).sendToUser(any(UserFrame.class));
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);
            verify(transport).sendToUser(any(UserFrame.class));
        } finally {
            endSynchronization();
        }
    }

    private UUID retryRunId;
    private UUID retrySessionId;
    private UUID retryNewSessionId;
    private UUID retryInstanceId;

    private void retryFixture() {
        retryRunId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        retrySessionId = UUID.randomUUID();
        retryNewSessionId = UUID.randomUUID();
        UUID host1Id = UUID.randomUUID();
        UUID host2Id = UUID.randomUUID();
        retryInstanceId = UUID.randomUUID();

        AgentHost host1 = new AgentHost();
        host1.setId(host1Id);
        AgentHost host2 = new AgentHost();
        host2.setId(host2Id);
        AgentHostInstance instance1 = mock(AgentHostInstance.class);
        when(instance1.getAgentHostId()).thenReturn(host1Id);

        HarnessRun run = new HarnessRun();
        run.setId(retryRunId);
        run.setTeamId(teamId);
        run.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        run.setCurrentSessionId(retrySessionId);
        run.setInitAttemptCount(1);
        run.setInitTriedHostIds(List.of(host1Id.toString()));

        Session failedSession = new Session();
        failedSession.setId(retrySessionId);
        failedSession.setRefId(retryRunId);
        failedSession.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        failedSession.setAllocationState(SessionAllocator.ALLOC_STATE_INITIALIZING);
        failedSession.setHostInstanceId(retryInstanceId);
        Session freshSession = new Session();
        freshSession.setId(retryNewSessionId);

        when(sessions.findById(retrySessionId)).thenReturn(Optional.of(failedSession));
        when(sessions.findById(retryNewSessionId)).thenReturn(Optional.of(freshSession));
        when(runs.findWithLockById(retryRunId)).thenReturn(Optional.of(run));
        when(runs.save(any(HarnessRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(instances.findById(retryInstanceId)).thenReturn(Optional.of(instance1));
        when(hostSelection.selectCandidatesForTeam(teamId)).thenReturn(List.of(host1, host2));
        when(allocator.offer(eq(Constants.SERVICE_TYPE_CONVERSATION), eq(retryRunId),
                eq(Constants.SERVICE_TYPE_CONVERSATION), eq(teamId), eq(host2Id)))
                .thenReturn(Optional.of(retryNewSessionId));
    }

    private void beginSynchronization() {
        TransactionSynchronizationManager.initSynchronization();
    }

    private void endSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void duplicateInitFailureAfterReofferDoesNotCreateAnotherOffer() {
        UUID runId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID failedSessionId = UUID.randomUUID();
        UUID newSessionId = UUID.randomUUID();
        UUID host1Id = UUID.randomUUID();
        UUID host2Id = UUID.randomUUID();
        UUID host3Id = UUID.randomUUID();
        UUID instance1Id = UUID.randomUUID();

        AgentHost host1 = new AgentHost();
        host1.setId(host1Id);
        AgentHost host2 = new AgentHost();
        host2.setId(host2Id);
        AgentHost host3 = new AgentHost();
        host3.setId(host3Id);
        AgentHostInstance instance1 = mock(AgentHostInstance.class);
        when(instance1.getAgentHostId()).thenReturn(host1Id);

        HarnessRun run = new HarnessRun();
        run.setId(runId);
        run.setTeamId(teamId);
        run.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        run.setCurrentSessionId(failedSessionId);
        run.setInitAttemptCount(1);
        run.setInitTriedHostIds(List.of(host1Id.toString()));

        Session failedSession = new Session();
        failedSession.setId(failedSessionId);
        failedSession.setRefId(runId);
        failedSession.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        failedSession.setAllocationState(SessionAllocator.ALLOC_STATE_INITIALIZING);
        failedSession.setHostInstanceId(instance1Id);
        Session freshSession = new Session();
        freshSession.setId(newSessionId);

        when(sessions.findById(failedSessionId)).thenReturn(Optional.of(failedSession));
        when(sessions.findById(newSessionId)).thenReturn(Optional.of(freshSession));
        when(runs.findWithLockById(runId)).thenReturn(Optional.of(run));
        when(runs.save(any(HarnessRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(instances.findById(instance1Id)).thenReturn(Optional.of(instance1));
        when(hostSelection.selectCandidatesForTeam(teamId)).thenReturn(List.of(host1, host2, host3));
        when(allocator.offer(eq(Constants.SERVICE_TYPE_CONVERSATION), eq(runId),
                eq(Constants.SERVICE_TYPE_CONVERSATION), eq(teamId), eq(host2Id)))
                .thenReturn(Optional.of(newSessionId));

        service.onSessionInitFailed(failedSessionId, payload("spawn git ENOENT"), instance1Id);
        service.onSessionInitFailed(failedSessionId, payload("spawn git ENOENT"), instance1Id);

        verify(allocator).close(failedSessionId, SessionCloseReason.INITIALIZATION_FAILED);
        verify(hostHandler).sendSessionOffer(eq(newSessionId), eq(Constants.SERVICE_TYPE_CONVERSATION), eq(runId));
        assertEquals(2, run.getInitAttemptCount());
    }

    private JsonNode captureTerminalFrame() throws Exception {
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<UserFrame<String>> captor =
                org.mockito.ArgumentCaptor.forClass(UserFrame.class);
        verify(transport).sendToUser(captor.capture());
        UserFrame<String> frame = captor.getValue();
        assertTrue(frame.payload() instanceof ai.myrmec.engine.spi.transport.FramePayload.Raw);
        String raw = ((ai.myrmec.engine.spi.transport.FramePayload.Raw) frame.payload()).serialized();
        return objectMapper.readTree(raw);
    }

    private SessionInitFailedPayload payload(String message) {
        return new SessionInitFailedPayload("AGENT_INIT_FAILED", message, true, true, Instant.now());
    }

    private Fixture fixture(int attempts, List<String> triedHostIds) {
        UUID runId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID failedSessionId = UUID.randomUUID();
        UUID host1Id = UUID.randomUUID();
        UUID instanceId = UUID.randomUUID();
        List<String> hostIds = triedHostIds.stream()
                .map(value -> host1Id.toString().equals(value) || value.equals("host-1")
                        ? host1Id.toString() : value)
                .toList();

        HarnessRun run = new HarnessRun();
        run.setId(runId);
        run.setHarnessId(UUID.randomUUID());
        run.setTeamId(teamId);
        run.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        run.setCurrentSessionId(failedSessionId);
        run.setInitAttemptCount(attempts);
        run.setInitTriedHostIds(hostIds);

        Session failedSession = new Session();
        failedSession.setId(failedSessionId);
        failedSession.setRefId(runId);
        failedSession.setServiceType(Constants.SERVICE_TYPE_CONVERSATION);
        failedSession.setAllocationState(SessionAllocator.ALLOC_STATE_INITIALIZING);
        failedSession.setHostInstanceId(instanceId);

        AgentHostInstance instance = mock(AgentHostInstance.class);
        when(instance.getAgentHostId()).thenReturn(host1Id);
        when(sessions.findById(failedSessionId)).thenReturn(Optional.of(failedSession));
        when(runs.findWithLockById(runId)).thenReturn(Optional.of(run));
        when(runs.save(any(HarnessRun.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(hostSelection.selectCandidatesForTeam(teamId)).thenReturn(List.of());

        return new Fixture(run, failedSession, failedSessionId, teamId, instanceId);
    }

    private record Fixture(
            HarnessRun run,
            Session failedSession,
            UUID failedSessionId,
            UUID teamId,
            UUID instanceId) {}
}
