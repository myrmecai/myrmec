<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->

# Agent Init Failure Propagation and Host Retry Design

> **Status:** Approved design — implementation plan pending
> **Date:** 2026-12-11
> **Scope:** `agent-sdk`, Java engine (`myrmec`), and `packages/mywork` session-failure UI
> **Related:** [2026-12-11-java-optional-workspace-seed-design-v2.md](./2026-12-11-java-optional-workspace-seed-design-v2.md), [2026-12-11-java-optional-workspace-seed-plan.md](../plans/2026-12-11-java-optional-workspace-seed-plan.md)

---

## 1. Goal & product context

The Java optional workspace seed now allows a real engine to issue a `kind: "git"` `session.open`. Manual testing exposed two tightly coupled defects:

1. `Agent.init()` can fail with `spawn git ENOENT` when `WorkspaceChecker` runs `git init` with `cwd: repoPath` before that directory exists. On Windows/Node, a missing `cwd` produces `spawn git ENOENT` even when the `git` executable is installed.
2. The failure is not propagated to the engine or UI. `agent-entry.ts` posts a worker `failed` message, `AgentSession` forwards it, and `AbstractSupervisor.handleAgentFailed` only logs and removes the local worker. The engine remains `INITIALIZING` until a timeout sweep; the UI does not receive a timely `session.failed` with the real reason.

A single host's init failure should not be treated as a conversation-wide failure when multiple agent hosts are available. The selected design treats it as a **host-local initialization failure**, closes only that failed allocation, and re-offers the session on another eligible host up to a hard cap of **3 total attempts**. Terminal `session.failed` is emitted only after the third failure or when no untried eligible host remains.

### Decisions locked by the human partner

1. Fix both propagation and the missing `repoPath` cwd creation in one scope.
2. Use an intelligent multi-host retry design rather than immediately marking the whole session failed.
3. Hard cap total host attempts at **3** (initial offer + at most two re-offers).
4. Persist retry state in durable `harness_run` columns via Liquibase.
5. Do not reuse `session.reject` for post-accept initialization failure.
6. Keep the UI in `STARTING` during re-offer; emit terminal `session.failed` only on exhaustion.
7. Do not update obsolete `ERD.mmd`.
8. Do not add workspace runtime fields to Teams.

### Root-cause evidence

- [agent-entry.ts](../../../agent-sdk/src/agent/agent-entry.ts) posts `{ kind: "failed", error, fatal }` on `Agent.init()` failure.
- [AgentSession.ts](../../../agent-sdk/src/host/AgentSession.ts) forwards the worker message to `onFailed`.
- [AbstractSupervisor.ts](../../../agent-sdk/src/host/AbstractSupervisor.ts) `handleAgentFailed(...)` logs and deletes the local `AgentSession`; it sends no host-control frame.
- Engine [SessionAllocator.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionAllocator.java) `reject(...)` only accepts `OFFERED` sessions. A post-`session.open` failure is `INITIALIZING`, so a late `session.reject` is ignored.
- Node `execFile("git", ..., { cwd: "C:\\definitely-missing-cwd" })` fails with `spawn git ENOENT` in this environment; `git --version` succeeds from a valid cwd.
- `MYRMEC_WORKSPACE_ROOT=/temp` exists, but `/temp/sessions/9943a80b-8f6d-4d30-9f81-c88a31e0b3f4/repos/...` did not exist. The observed `spawn git ENOENT` is consistent with a missing `cwd`, not a missing `git` executable.
- `useChatStream.ts` already handles `session.failed` by setting `sessionState: "FAILED"`; it does not currently consume a `reason` field.

---

## 2. Architecture

### 2.1 New host-control frame

Add `session.init.failed` (host → engine, host-control socket).

Payload:

| Field | Type | Meaning |
|---|---|---|
| `reasonCode` | string | Stable code, e.g. `AGENT_INIT_FAILED` |
| `message` | string | Sanitized error text, no token/secret material |
| `retryable` | boolean | Host’s opinion; engine remains authoritative |
| `fatal` | boolean | Mirrors the worker’s `AgentFailedMessage.fatal` |
| `at` | ISO timestamp | Failure time |

`sessionId` remains on the envelope, as with all session allocation frames.

`session.reject` remains an OFFERED-state refusal. A dedicated frame avoids changing its state machine semantics and clearly represents failure after `session.accept` / `session.open` while the engine session is `INITIALIZING`.

### 2.2 Durable retry state

Add three columns to `harness_run` via `041-harness-run-init-retry.xml`:

| Column | Type | Purpose |
|---|---|---|
| `init_attempt_count` | integer, not null, default `0` | Number of host attempts in the current start cycle |
| `init_tried_host_ids` | text/JSONB, nullable | Host IDs already tried in this cycle |
| `init_attempt_updated_at` | timestamp with time zone, nullable | Freshness marker / operational TTL |

The initial explicit `start()` sets `init_attempt_count = 1` and stores the first host ID. Each `session.init.failed` for `run.currentSessionId` increments the count and adds the failed host ID. A new explicit `start()` resets the cycle. Stale retry state from an older cycle cannot advance because the failure frame’s `sessionId` must equal `run.currentSessionId`.

This durable state works across engine nodes in HTTP mesh/Redis deployments; in-memory retry state would not.

### 2.3 Engine retry sequence

On `session.init.failed`:

```text
1. Validate the frame and resolve the session/run.
2. Ignore/ack duplicate or stale frames whose sessionId != run.currentSessionId
   or whose session is already CLOSED/ACTIVE.
3. Close the failed INITIALIZING session:
     allocationState = CLOSED
     closeReason = INITIALIZATION_FAILED
4. Discard any pending execution.start for that failed session id.
5. Add the failed host id to init_tried_host_ids.
6. If init_attempt_count >= 3 OR no eligible untried host remains:
     emit SSE session.failed with a sanitized reason
     clear run.currentSessionId
     do not send another offer
   else:
     increment init_attempt_count
     select the next host from selectCandidatesForTeam(teamId), excluding tried ids
     allocate/offer a fresh session via MessageTransport.sendToHost(...)
     keep UI in STARTING
```

Candidate selection uses `HostSelectionService.selectCandidatesForTeam(UUID)` rather than `selectForTeam(UUID)`, because retry needs the ordered candidate list and must exclude hosts already tried. The cap is exactly 3 total attempts: initial offer, re-offer 1, re-offer 2.

### 2.4 Workspace path fix

`WorkspaceChecker.ensure(source, repoPath)` creates `repoPath` recursively before any Git command:

```ts
await mkdir(repoPath, { recursive: true });
```

This prevents the avoidable `spawn git ENOENT` caused by a missing `cwd`. Git auth remains through `GIT_CONFIG_*` env header injection only; no token in URLs, command args, logs, or errors.

### 2.5 UI behavior

No new UI frame type. The existing `session.failed` SSE frame is the terminal signal. `useChatStream` will consume `payload.reason` when present and store it in `sessionError`; `sessionState` remains `FAILED`. During re-offers, no `session.failed` is emitted, so the UI remains `STARTING`.

---

## 3. Components and files

### 3.1 Agent SDK

- Modify [WorkspaceChecker.ts](../../../agent-sdk/src/agent/workspace/WorkspaceChecker.ts): recursively create `repoPath` before `git`.
- Modify [WorkspaceChecker.test.ts](../../../agent-sdk/src/agent/workspace/WorkspaceChecker.test.ts): prove directory creation occurs before the first git command without executing real git.
- Modify [AbstractSupervisor.ts](../../../agent-sdk/src/host/AbstractSupervisor.ts): `handleAgentFailed(...)` sends `session.init.failed` through `HostControlClient`.
- Modify [HostControlClient.ts](../../../agent-sdk/src/host/HostControlClient.ts): add `sendSessionInitFailed(...)`.
- Modify [common.ts](../../../agent-sdk/src/protocol/common.ts): add `SESSION_INIT_FAILED`.
- Modify [hostFrames.ts](../../../agent-sdk/src/protocol/hostFrames.ts): add `sessionInitFailedPayloadSchema` and host frame union entry.
- Add or extend focused host/protocol tests.

### 3.2 Java engine

- Modify [HostProtocol.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/HostProtocol.java): add `SESSION_INIT_FAILED`.
- Create `_protocol/payload/SessionInitFailedPayload.java`.
- Modify [HostChannelWebSocketHandler.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/websocket/HostChannelWebSocketHandler.java): handle `SESSION_INIT_FAILED`, parse payload, delegate, and ack.
- Modify [HarnessRun.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/run/HarnessRun.java): add retry fields.
- Create `control/engine/engine-core/src/main/resources/db/changelog/changes/041-harness-run-init-retry.xml` with XML SPDX header and `preConditions`.
- Modify [HarnessRunService.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/run/HarnessRunService.java): reset retry state on explicit start; implement `onSessionInitFailed(...)`; terminal `session.failed`; candidate selection with exclusions; bounded re-offer.
- Modify or helper-extend [SessionAllocator.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionAllocator.java): safely close the failed `INITIALIZING` session with `INITIALIZATION_FAILED`.
- Modify [ExecutionCommandSender.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/execution/ExecutionCommandSender.java) only if a new discard/requeue helper is needed; otherwise call existing `discardPendingStart(...)`.
- Add focused JUnit/Mockito tests for handler delegation and retry state transitions.

### 3.3 MyWork UI

- Modify [useChatStream.ts](../../../packages/mywork/src/hooks/useChatStream.ts): store `payload.reason` as `sessionError` on `session.failed`.
- Add a focused reducer test if a test runner is practical; otherwise typecheck/build plus manual validation.

### 3.4 Documentation

- Add this spec.
- Update directly related remote workspace/protocol status notes if the implementation plan finds a stable section for `session.init.failed` and the 3-attempt cap.
- Do not update `ERD.mmd`; it is obsolete and requires a complete overhaul.

---

## 4. Error handling

- `repoPath` creation failures are propagated through the same host-init failure path with a clear path error.
- Terminal `session.failed` reason is sanitized: no raw Git URL with embedded credentials, no bearer token, PAT, `GIT_CONFIG_VALUE_0`, or `Authorization` header.
- Low-level errors are wrapped as `AGENT_INIT_FAILED` with a short safe message.
- `retryable: true` participates in retry; `retryable: false` still invalidates the current host but may retry another host until the cap is reached; engine remains authoritative.
- Duplicate/stale `session.init.failed` frames are idempotent: a frame for a session that is no longer current or no longer `INITIALIZING` is acknowledged without advancing retry state.
- Only a frame whose `sessionId` equals `HarnessRun.currentSessionId` can advance retry state.
- Re-offer closes the old session, stages a fresh session id, and discards the old pending start. The fresh offer and terminal `session.failed` fan-out are emitted after the retry-state transaction commits, so a fast `session.accept` cannot race an uncommitted session row.
- `session.init.failed` requests `expectedReply: "ACK"`; the SDK resends the same `messageId` until the engine acknowledges or the bounded send cap is reached.
- The already-posted USER row remains persisted. Existing “session starting — resend in a moment” / client retry behavior is unchanged.
- On exhaustion, no new offer is sent, terminal `session.failed` is emitted once, and `run.currentSessionId` is cleared so a new user action can reset the cycle.
- Multi-node behavior uses durable DB state; `MessageTransport.sendToHost` routes the new offer.

---

## 5. Testing and verification

### Automated tests

1. SDK `WorkspaceChecker`: creates `repoPath` before first git command; branch checkout still works; token injection remains Git env config only.
2. SDK host protocol / supervisor: `handleAgentFailed` sends `session.init.failed` with sanitized message and cleans up the local agent; `sendSessionInitFailed` frame parses through `parseHostFrame`.
3. Engine `HarnessRunService.onSessionInitFailed`:
   - first two failures re-offer to distinct untried hosts and do not emit `session.failed`;
   - third failure emits terminal `session.failed` with sanitized reason and clears current session;
   - duplicate/stale failure is ignored;
   - no eligible untried host emits terminal failure immediately.
4. Engine websocket handler: accepts `session.init.failed` and delegates to `HarnessRunService`.
5. UI `useChatStream`: `session.failed` payload reason is stored in `sessionError` while `sessionState` becomes `FAILED`; if no test runner is practical, typecheck/build plus manual validation suffices.

### Verification commands

- Java targeted tests, then `mvn -pl engine-core -am clean test`.
- SDK `npm test`, `npm run typecheck`, `npm run build`.
- `packages/mywork` typecheck/build if UI reducer changed.
- Manual: start engine + two MANAGED hosts, configure one host without `git` or with an inaccessible workspace root, send a message, observe retry on the healthy host; repeat exhaustion with three failing hosts to see terminal `session.failed`.

---

## 6. Non-goals

- No Team schema changes for retry state beyond `harness_run`.
- No new workspace runtime fields on Teams.
- No change to `sourceBaseCommit` / `targetBranch` semantics.
- No `ERD.mmd` update.
- No change to `session.reject` semantics.
- No `workspace.search`, change-set, diff/apply implementation.
- No automatic infinite scan over all available hosts.

---

## 7. Self-review notes

- Placeholder scan: no TBD, TODO-as-implementation-placeholder, "fill in", "appropriate", or vague "handle edge cases" instructions.
- Internal consistency: all sections use a dedicated `session.init.failed` frame, durable `harness_run` retry state, a 3-attempt cap, host exclusions, and terminal `session.failed` only on exhaustion.
- Scope check: one implementation plan can cover SDK protocol/checkout, engine retry state/handler/service, and UI reason display.
- Ambiguity check: attempt count, retry state reset, tried-host storage, re-offer flow, non-terminal vs terminal UI behavior, and error sanitization are explicit.
