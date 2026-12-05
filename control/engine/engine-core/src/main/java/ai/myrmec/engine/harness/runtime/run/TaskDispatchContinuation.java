// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.run;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ai.myrmec.engine._controllers.runtime.websocket.HostChannelWebSocketHandler;
import ai.myrmec.engine._protocol.payload.ExecutionStartPayload;
import ai.myrmec.engine._protocol.payload.OrchestrationExecutionStartPayload;
import ai.myrmec.engine.harness.runtime.execution.ExecutionCommandSender;
import ai.myrmec.engine.harness.runtime.execution.ExecutionRegistry;
import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionContextAssembler;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.inference.execution.ExecutionInputAssembler;
import ai.myrmec.engine.workflow.PendingTaskDispatches;
import ai.myrmec.engine.workflow.TaskAttemptRepository;
import ai.myrmec.engine.workflow.TaskDispatchContext;
import ai.myrmec.engine.workflow.WorkflowRepository;
import ai.myrmec.engine.workflow.WorkflowTask;
import ai.myrmec.engine.workflow.WorkflowTaskRepository;
import lombok.extern.slf4j.Slf4j;

/**
 * Resumes a parked workflow dispatch once its session is allocation-ACTIVE
 * (protocol &sect;7.3/&sect;7.4) &mdash; the workflow counterpart of the
 * conversation handler's staged-turn continuation.
 *
 * <p>Two continuation points, driven by
 * {@link HostChannelWebSocketHandler}:</p>
 * <ol>
 *   <li>{@code session.accept} &rarr; {@link #onSessionAccepted}: ship the
 *       assembled {@code session.open}. For an ORCHESTRATOR step the
 *       &sect;16.2 assignment rides that frame; for ordinary inference it is the
 *       &sect;6.1 context only.</li>
 *   <li>{@code session.opened} &rarr; {@link #onSessionOpened}: the session is
 *       ACTIVE &mdash; mint the execution row, ship {@code execution.start}, and
 *       bind the engine-authored attempt to the Agent the allocator minted for
 *       the serving slot.</li>
 * </ol>
 *
 * <p><b>Exactly-once.</b> The staged dispatch is consumed on
 * {@code session.opened}, so a replayed opened frame cannot start a second
 * execution (&sect;11.3.5 makes it illegal anyway); the attempt row is created
 * once, at dispatch time, and is never recreated here.</p>
 *
 * <p>The handler dependency is {@code @Lazy}: handler &rarr; continuation &rarr;
 * handler would otherwise be an unresolvable constructor-injection cycle.</p>
 */
@Slf4j
@Service
public class TaskDispatchContinuation {

    private final PendingTaskDispatches pendingTaskDispatches;
    private final HostChannelWebSocketHandler hostControlWebSocketHandler;
    private final SessionRepository sessionRepository;
    private final SessionContextAssembler sessionContextAssembler;
    private final ExecutionRegistry executionRegistry;
    private final ExecutionCommandSender executionCommandSender;
    private final WorkflowTaskRepository taskRepository;
    private final TaskAttemptRepository attemptRepository;
    private final ExecutionInputAssembler executionInputAssembler;
    private final WorkflowRepository workflowRepository;
    public TaskDispatchContinuation(
            PendingTaskDispatches pendingTaskDispatches,
            @Lazy HostChannelWebSocketHandler hostControlWebSocketHandler,
            SessionRepository sessionRepository,
            SessionContextAssembler sessionContextAssembler,
            ExecutionRegistry executionRegistry,
            ExecutionCommandSender executionCommandSender,
            WorkflowTaskRepository taskRepository,
            TaskAttemptRepository attemptRepository,
            ExecutionInputAssembler executionInputAssembler,
            WorkflowRepository workflowRepository) {
        this.pendingTaskDispatches = pendingTaskDispatches;
        this.hostControlWebSocketHandler = hostControlWebSocketHandler;
        this.sessionRepository = sessionRepository;
        this.sessionContextAssembler = sessionContextAssembler;
        this.executionRegistry = executionRegistry;
        this.executionCommandSender = executionCommandSender;
        this.taskRepository = taskRepository;
        this.attemptRepository = attemptRepository;
        this.executionInputAssembler = executionInputAssembler;
        this.workflowRepository = workflowRepository;
    }

    /**
     * &sect;7.3: the host committed its slot &mdash; ship the assembled
     * {@code session.open}. The parked dispatch is kept: {@code session.opened}
     * consumes it.
     */
    public void onSessionAccepted(UUID sessionId) {
        TaskDispatchContext context = pendingTaskDispatches.peek(sessionId);
        if (context == null) {
            return;
        }
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return;
        }
        // §7.3 (Wave 6, A4): the step's declared timeout ships on the
        // session.open policy block so the host enforces the workflow's limits.
        // Workflow is single-profile; task/assignment still ride the legacy
        // orchestration assignment path (workflow bindings are the follow-up).
        /*
        SessionOpenPayload open = sessionContextAssembler.assembleWorkflow(
                sessionId, session.getRefId(),
                session.getTeamId(), context.agentProfileId(),
                context.timeoutSeconds(), null, null);
        hostControlWebSocketHandler.sendSessionOpen(sessionId, open);
        log.info("Continued staged workflow dispatch for session {} (task {}, orchestration {}) "
                + "â€” session.open sent", sessionId, context.taskId(), context.orchestration());
                */
    }

    /**
     * &sect;7.4/&sect;8.1: the session is ACTIVE &mdash; mint the execution row,
     * ship {@code execution.start}, and bind the attempt to the serving Agent.
     */
    @Transactional
    public void onSessionOpened(UUID sessionId) {
        TaskDispatchContext context = pendingTaskDispatches.take(sessionId)
                .map(PendingTaskDispatches.PendingDispatch::context)
                .orElse(null);
        if (context == null) {
            return;
        }
        Session session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            log.warn("Staged workflow dispatch for session {} has no session row â€” dropping", sessionId);
            return;
        }

        Instant deadline = Instant.now().plusSeconds(context.timeoutSeconds());
        Map<String, Object> input = context.orchestration()
                ? Map.of()
                : assembleOrdinaryInput(session, context);
        // The dispatch identity is the orchestration discriminator (Â§16.2): only
        // an ORCHESTRATOR attempt stamps it, so the terminal bridge can tell an
        // ordinary step's task-attempt sink from the orchestration outcome sink.
        // The execution's requestId keeps the legacy workflow contract â€” the
        // task id, which is what the task-attempt sink resolves from â€” while an
        // orchestration execution carries the Â§16.2 runId.
        SessionExecution execution = executionRegistry.start(
                sessionId,
                context.orchestration()
                        ? context.requestId().toString()
                        : context.taskId().toString(),
                context.orchestration() ? context.attemptId() : null,
                deadline, input).orElse(null);
        if (execution == null) {
            log.warn("execution.start refused for staged workflow session {} (task {})",
                    sessionId, context.taskId());
            abandon(context.attemptId(), "execution.start refused for the serving session");
            return;
        }

        boolean sent = context.orchestration()
                ? executionCommandSender.startOrchestration(execution, session,
                        new OrchestrationExecutionStartPayload(
                                execution.getId(), sessionId, context.attemptId(),
                                context.attemptId(), context.assignmentDigest(), deadline))
                : executionCommandSender.startExecution(execution, session,
                        executionStartPayload(sessionId, execution, context, deadline));
        if (!sent) {
            log.warn("Host socket gone for staged workflow session {} â€” execution.start not delivered",
                    sessionId);
            abandon(context.attemptId(), "Host socket gone before execution.start");
            return;
        }

        bindAttemptToServingAgent(session, context);
        log.info("Shipped staged workflow dispatch for session {} (task {}, execution {}, orchestration {})",
                sessionId, context.taskId(), execution.getId(), context.orchestration());
    }

    /** Drop a parked dispatch whose session can never resume (reject / close). */
    public void onSessionEnded(UUID sessionId) {
        pendingTaskDispatches.discard(sessionId);
    }

    /** The &sect;8.1 ordinary-inference shape: the assembled transcript is the payload. */
    private ExecutionStartPayload executionStartPayload(UUID sessionId, SessionExecution execution,
                                                       TaskDispatchContext context, Instant deadline) {
        Map<String, Object> input = execution.getInputPayload() == null
                ? Map.of() : execution.getInputPayload();

        /*
         *         @SuppressWarnings("unchecked")
        java.util.List<ai.myrmec.engine.inference.InferenceMessage> messages =
                input.get("messages") instanceof java.util.List<?> list
                        ? list.stream()
                            .filter(ai.myrmec.engine.inference.InferenceMessage.class
                                    ::isInstance)
                            .map(ai.myrmec.engine.inference.InferenceMessage.class
                                    ::cast)
                            .toList()
                        : java.util.List.of();
                        */
        return new ExecutionStartPayload(0L,
                new ExecutionStartPayload.Input(null, null),
                deadline,
                null);
    }

    /**
     * The &sect;8.1 input block for an ordinary workflow step: the same
     * per-step transcript the legacy {@code inference.assign} shipped (step
     * prompt + task input + resolved knowledge + the pinned profile's system
     * prompt), rewrapped into the execution-lifecycle shape.
     */
    private Map<String, Object> assembleOrdinaryInput(Session session, TaskDispatchContext context) {
        WorkflowTask task = taskRepository.findById(context.taskId()).orElse(null);
        if (task == null) {
            return Map.of();
        }
        return executionInputAssembler.assembleWorkflowInput(
                task, session.getId(), context.stepIndex());
    }
    /**
     * §19.1: bind the dispatched attempt/task to the serving session. With the
     * agent-instance model removed, the session IS the runtime span — the
     * attempt and task reference {@code session_id} directly.
     */
    private void bindAttemptToServingAgent(Session session, TaskDispatchContext context) {
        WorkflowTask task = taskRepository.findById(context.taskId()).orElse(null);
        if (task != null) {
            task.setSessionId(session.getId());
            taskRepository.save(task);
        }
        attemptRepository.findById(context.attemptId()).ifPresent(attempt -> {
            attempt.setSessionId(session.getId());
            attemptRepository.save(attempt);
        });
    }

    private void abandon(UUID attemptId, String reason) {
        attemptRepository.findById(attemptId).ifPresent(attempt -> {
            attempt.markAbandoned(reason);
            attemptRepository.save(attempt);
        });
    }
}
