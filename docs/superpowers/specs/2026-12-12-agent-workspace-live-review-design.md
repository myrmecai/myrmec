<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->

# Agent Workspace Live Review with Git Worktrees

> **Status:** Approved design — implementation plan pending\
> **Date:** 2026-12-12\
> **Scope:** `@myrmec/agent-sdk`, Java engine, `packages/mywork`; MANAGED `git` workspaces only\
> **Related:** [Remote Workspace Review & Apply v2.0](../../../../myrmec-ee/docs/remote_workspace_protocol_specification.md), [Agent SDK Workspace Resolution & Tree View](../../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md)

> **File-content transport note (2026-12-13):** review-file content bytes are transported via the [Workspace Content Transfer design](./2026-12-13-workspace-content-transfer-design.md), not inline in WebSocket or SSE result frames.

---

## 1. Goal and product behavior

A MANAGED `git` agent keeps editing files in an isolated workspace. The user sees a persistent, live, per-file review queue in the workspace area, similar to Copilot. The original/base files are not overwritten during agent execution. After a turn completes, the UI requests the list of edited files. The user may:

- review a file,
- apply one file or all files,
- undo one file or all files,
- do nothing and leave those files in the review area,
- give further instructions so the agent continues editing the same or new files,
- later ask the agent to commit files, but only after applying or undoing every changed file.

This design supersedes the immutable per-turn ChangeSet model for this workflow. There is no approval ledger. A Git worktree is used for workspace isolation; it is not a commit and does not imply `git add`, `git commit`, `git push`, or target-branch update.

### Decisions locked by the human partner

1. MANAGED `git` workspaces only.
2. Persistent live, per-file review across turns.
3. The base-worktree ↔ agent-worktree hash diff is the review state.
4. No approval ledger and no per-turn immutable ChangeSets.
5. Use Git worktrees for agent-side workspace isolation.
6. Apply copies reviewed agent-worktree bytes into the base worktree as uncommitted changes.
7. Undo copies base-worktree bytes into the agent worktree, or removes the agent-side file when the base file is absent.
8. Commit is blocked while the live diff is non-empty.
9. `sourceBaseCommit` and `targetBranch` remain optional runtime fields. A missing `sourceBaseCommit` means branch checkout from `sourceBranch`. A missing `targetBranch` means the local checkout branch is `sourceBranch`; target-branch selection is deferred to the later explicit commit command.
10. No Team schema changes, no `harness_run` changes, no new database tables, and no `ERD.mmd` update.

---

## 2. Current context

Phase 1 currently resolves a single MANAGED `git` working tree:

`workspaceRoot/sessions/<sessionId>/repos/<repoKey>` → `repoPath`.

[resolveWorkspace.ts](../../../../agent-sdk/src/agent/workspace/resolveWorkspace.ts) returns `workspaceRoot`, `workspacePath`, `repoPath`, and `checkout`. [WorktreeTreeReader.ts](../../../../agent-sdk/src/agent/workspace/WorktreeTreeReader.ts) reads a shallow tree from `repoPath`. [WorktreeFileReader.ts](../../../../agent-sdk/src/agent/workspace/WorktreeFileReader.ts) reads bounded file content from `repoPath`. The engine forwards workspace queries as `interaction.request` frames, and SSE results are consumed raw by `packages/mywork`.

The current single working tree is insufficient for the desired review behavior because the agent's edits and the user's original files would be the same bytes. The workspace resolver must therefore expose two worktrees and a shared Git metadata directory.

---

## 3. Architecture

### 3.1 Worktree layout

For `hostType = MANAGED` and `workspace.kind = "git"`, `session.open` creates two linked worktrees backed by one Git object database:

```text
<workspaceRoot>/
  sessions/
    <sessionId>/                         workspacePath
      repos/
        <repoKey>/
          git/                           shared Git object database / metadata
          base/                          baseWorktreePath
          agent/                         agentWorktreePath
      tmp/                              scratch files outside both worktrees
```

| Field | Meaning | Agent writes |
|---|---|---|
| `workspaceRoot` | Host-level containment boundary from host config | No |
| `workspacePath` | Per-session sandbox | No |
| `repoDir` | `<workspacePath>/repos/<repoKey>` | No |
| `gitDir` | Shared Git object database and metadata | Internal only |
| `baseWorktreePath` | Original/user-facing worktree; approved changes land here as uncommitted changes | No |
| `agentWorktreePath` | Linked worktree exposed to tools, backend, tree reader, and file reader | Yes |

Both worktrees start from the same concrete `baseCommitSha`. When `sourceBaseCommit` is absent, `WorkspaceChecker` fetches `sourceBranch`, resolves it to a commit SHA, and uses that SHA for both worktrees. Private-repo credentials continue to use sealed `WORKSPACE_TOKEN` resolution and Git `http.extraHeader` environment injection; tokens never appear in URLs, command arguments, logs, errors, or SSE payloads.

`targetBranch` is not used to create a branch in this design. It remains an optional runtime field for the later explicit commit command.

### 3.2 Tool and reader roots

The agent backend, `cwd`, `WorktreeTreeReader`, and `WorktreeFileReader` are rooted at `agentWorktreePath`. The UI sees repo-relative paths; `workspaceRoot`, `workspacePath`, `repoDir`, `gitDir`, `base`, and `agent` are internal path details.

`WorktreeTreeReader` may continue to use Git metadata for browsing the agent-side tree, but review state must not use `git status` against `HEAD`. The base worktree can contain uncommitted applied changes; `HEAD` is therefore not the source of truth for review.

### 3.3 No review ledger

No `PENDING`, `APPLIED`, or `UNDONE` state is persisted. The live diff between `baseWorktreePath` and `agentWorktreePath` is the only review state.

A short-lived CAS token is returned with review data:

```text
path + baseHash + agentHash
```

`baseHash` and `agentHash` are SHA-256 hashes of the two worktree file bytes, or `null` when the file is absent on that side. The CAS token is a safety guard against stale clicks; it is not durable review state. Apply/undo recomputes both hashes and rejects the action if either differs from the token.

---

## 4. Live diff and review items

At review-list generation time, the SDK enumerates the union of repo-relative paths under both worktrees, excluding `.git`, symlinks, and the existing denied-path set (`node_modules`, `target`, `dist`, editor swap files, and absolute/parent-traversal paths). mtime and size may be used only as a fast prefilter after directory enumeration; SHA-256 content equality is the sole correctness decision.

Derived entries:

| Base | Agent | Review kind |
|---|---|---|
| absent | present | `ADDED` |
| present | absent | `DELETED` |
| present | present, different hash | `MODIFIED` |
| present | present, same hash | no review item |
| absent | absent | no review item |

The review list is empty exactly when every enumerated path has equal bytes on both sides. This is also the commit gate.

Binary files are listed and can be applied/undone using their bytes, but the file viewer displays a binary notice instead of text. Text viewing remains bounded and reports `truncated`; the current 256 KB file-content cap remains the viewer cap. Review list and CAS calculation use hashes over file bytes, not rendered text.

---

## 5. Lifecycle and behavior

### 5.1 Session open

`Agent.init()` prepares `gitDir`, `baseWorktreePath`, and `agentWorktreePath` before `session.opened`. Failure follows the existing `session.init.failed` path and closes the session with `INITIALIZATION_FAILED`; no half-open workspace is exposed to tools.

Preparation is idempotent across host resume. If both worktrees and `gitDir` exist at the expected `baseCommitSha`, startup reuses them. Stale linked worktrees are pruned.

### 5.2 Agent execution

The agent edits only `agentWorktreePath`. `baseWorktreePath` is never exposed as a write target to filesystem tools. The original remote repository is not contacted for writes during execution.

### 5.3 Turn completion and review refresh

The UI's existing terminal SSE event `message.complete` triggers the UI to request `workspace.review.list`. The SDK computes the live diff and returns review items with CAS tokens. The UI may also request a manual refresh. Review items remain in the workspace area across turns without any state transition.

### 5.4 Apply one or all

Apply validates each CAS token, then copies the reviewed `agentWorktreePath` bytes into `baseWorktreePath`:

- `ADDED` and `MODIFIED`: write the agent-side bytes to the base-side path.
- `DELETED`: remove the base-side path.
- Atomic replacement uses a temporary file in the same destination worktree followed by rename; the source is never removed first.
- The operation creates uncommitted changes in the base worktree only.
- No `git add`, `git commit`, `git push`, branch update, or `targetBranch` selection occurs.
- After a successful apply, the path disappears from the live diff.

If an applied file is edited again later, the base and agent bytes differ again and the file naturally returns to Review Items.

### 5.5 Undo one or all

Undo validates each CAS token, then copies `baseWorktreePath` bytes into `agentWorktreePath`:

- Base file present: write/copy the base-side bytes into the agent-side path.
- Base file absent: remove the agent-side path.
- Atomic replacement follows the same source-safe rule.
- After a successful undo, the path disappears from the live diff.

Undo does not modify `baseWorktreePath`, does not create a commit, and does not contact the remote.

### 5.6 Do nothing and continue editing

If the user takes no action, the path remains in the live diff and stays visible in Review Items. On further instructions, the agent continues editing `agentWorktreePath`. The next review-list request shows stale pending paths, updated pending paths, and new paths through the same diff computation.

### 5.7 Commit gate and later commit command

The first implementation phase specifies a pure commit gate but does not implement commit or push. The later explicit commit command must call the gate and refuse to proceed while the live diff is non-empty.

When that later commit command is implemented:

1. It commits the uncommitted changes in `baseWorktreePath`.
2. It does not commit from `agentWorktreePath`.
3. After the commit succeeds, `WorkspaceWorktreeManager` recreates or resets `agentWorktreePath` from the new base HEAD.
4. The live diff is empty again, so the next turn starts from a clean review state.

---

## 6. Protocol and components

### 6.1 Transport

The feature reuses the existing transient workspace-query pipeline:

```text
MyWork REST  →  Engine  →  interaction.request  →  SDK
MyWork SSE   ←  Engine  ←  interaction.response ←  SDK
```

- UI → engine: REST commands under `/api/v1/my-work/workspace/review`.
- Engine → SDK: dedicated Agent Channel `interaction.request` / `interaction.response`.
- Engine → UI: `worktree.*` SSE frames via `MessageTransport.sendToUser`.
- No new WebSocket endpoint, no new session model, no durable conversation rows for review items, and no approval ledger.

Commands return `202` with `requestId`; results arrive over SSE with the same `requestId`, matching the existing tree/search/file pattern.

### 6.2 REST commands

| Command | Method and path | Result |
|---|---|---|
| List review items | `GET /review?conversationId=` | `worktree.review.list` |
| Review file/diff | `GET /review/file?conversationId=&path=` | `worktree.review.file` |
| Apply one/all | `POST /review/apply` | `worktree.review.apply.result` |
| Undo one/all | `POST /review/undo` | `worktree.review.undo.result` |
| Commit | not implemented in the first phase | later command calls the commit gate |

Apply/undo request bodies carry `conversationId`, `requestId`, and one or more CAS tokens; `all: true` is allowed and uses tokens from the latest review list.

### 6.3 Interaction actions and SSE frame types

SDK interaction actions:

- `workspace.review.list`
- `workspace.review.file`
- `workspace.review.apply`
- `workspace.review.undo`

Engine `HostProtocol` action constants mirror those strings. Engine `MessageType` constants include:

- `worktree.review.list`
- `worktree.review.file`
- `worktree.review.apply.result`
- `worktree.review.undo.result`
- existing `worktree.error`

`workspace.review.commit` is reserved for the later commit command and is not implemented in the first phase.

### 6.4 Component boundaries

| Component | Responsibility |
|---|---|
| `WorkspaceWorktreeManager` | Prepare shared Git metadata, base worktree, and linked agent worktree; idempotent reuse; prune; post-commit agent reset |
| `WorktreeReviewService` | Enumerate live diff, compute hashes/CAS tokens, validate stale tokens, read bounded review content, apply/undo bytes |
| `WorkspaceChecker` | Normalize optional runtime source fields and fetch/check out the base commit for both worktrees |
| `WorktreeTreeReader` | Browse the agent-side tree, rooted at `agentWorktreePath` |
| `WorktreeFileReader` | Read bounded agent-side file content, rooted at `agentWorktreePath` |
| Engine `WorkspaceQueryService` / `MyWorkController` | Validate conversation/session, mint `requestId`, forward review commands to the live session |
| Engine `AgentChannelWebSocketHandler` | Route `interaction.response` actions to `worktree.*` SSE frames |
| MyWork client / workspace store | Request lists, render Review Items, issue apply/undo, refresh after results and the UI's terminal SSE event `message.complete`, disable commit while pending |

---

## 7. Error handling and security

- Stale CAS token: `RESOURCE_IN_USE` with the current base/agent hashes; UI refreshes Review Items.
- No live session or workspace unavailable: existing workspace-query `RESOURCE_NOT_FOUND` / `CapacityException` behavior.
- Absolute path, `..`, path outside either worktree, symlink target, or `.git` access: `FORBIDDEN`; log the repo-relative attempted path only.
- Oversized or unsupported file for review content: `VALIDATION_ERROR` with a bounded error message; the review list still reports the path and hash.
- Binary file: no text is rendered; apply/undo can still operate on the bytes.
- Worktree preparation failure: `session.init.failed`; close the allocation with `INITIALIZATION_FAILED`.
- Apply/undo write failure: `INTERNAL_ERROR`; atomic replacement prevents partial destination bytes.
- Commit gate with non-empty live diff: clear “apply or undo pending files first” error from the later commit command.
- Every outbound payload passes the existing secret-leak handling. No Git URL credential, bearer token, Authorization header, Git env secret, or raw token appears in logs, errors, command arguments, or SSE.
- All file operations use repo-relative paths, canonicalize with realpath containment, and never follow symlinks out of either worktree.

---

## 8. Testing

SDK tests with injected Git and filesystem seams:

- `WorkspaceWorktreeManager`: base checkout, linked agent worktree, shared object database, idempotent session reopen, stale worktree prune, post-commit agent reset.
- `WorktreeReviewService`: added/modified/deleted entries, same-content mtime differences, binary files, denied paths, symlink rejection, path traversal rejection, CAS token validity, stale CAS rejection.
- Apply/undo: exact byte copy, deletion behavior, atomic destination replacement, no Git commit/push command.
- `WorkspaceChecker`: optional `sourceBaseCommit` branch resolution, optional `targetBranch`, sealed-token environment injection.

Engine tests:

- Review REST endpoint routing, action constants, `requestId` correlation, and `worktree.*` SSE mapping.
- No live session and stale/path error mappings.

MyWork tests:

- Review Item refresh after the UI's terminal SSE event `message.complete`.
- Apply/undo removes resolved paths.
- No-op leaves pending paths visible across turns.
- Commit disabled while review list is non-empty.
- Bounded content, binary, truncated, and error rendering.

Manual validation with a MANAGED host:

1. Start a session with a seeded `git` workspace.
2. Edit a file through the agent.
3. Confirm the file appears in Review Items after `message.complete`.
4. Review, apply one, undo another, leave another pending.
5. Give a further instruction that edits the same and new files.
6. Confirm the live diff reflects the current bytes.
7. Confirm the commit command is blocked while any diff remains.

No test uses a real private repository or real secret material.

---

## 9. Non-goals and documentation updates

Non-goals:

- LOCAL/VS Code open-folder mutation handling.
- Per-turn immutable ChangeSets.
- Approval ledger or durable review-item rows.
- Commit or push implementation in the first implementation phase.
- `targetBranch` selection or user prompt in this phase.
- Multi-repo workspace support.
- New Team columns or `harness_run` columns.
- `ERD.mmd` update.

Documentation to update during implementation:

- Add a superseding note to the ChangeSet/apply portions of [remote_workspace_protocol_specification.md](../../../../myrmec-ee/docs/remote_workspace_protocol_specification.md): MANAGED live review uses this document's live-diff model.
- Update the Phase-1 note in [2026-12-09-workspace-resolution-tree-view.md](../../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md) so its next-phase section points to this design instead of immutable ChangeSets.
- Update directly related SDK design notes when `repoPath` is replaced by base/agent worktree paths.

---

## 10. Self-review notes

Placeholder scan: no placeholder text or incomplete implementation instructions.

Internal consistency: all sections use two Git worktrees, live base-vs-agent hash diff as the only review state, short-lived CAS tokens only for stale-click protection, apply/undo as byte-copy operations, and commit gating on an empty diff.

Scope check: one implementation plan can cover SDK worktree management/review service, engine REST/SSE actions, and MyWork review UI.

Ambiguity check: apply and undo semantics, deleted/added files, binary/oversized behavior, no-op persistence, continued edits across turns, optional runtime source fields, target-branch deferral, and commit gating are explicit.


---

## 11. Pre-flight execution amendments (2026-12-12)

These amendments were approved before implementation planning handoff and govern the implementation plan:

1. Work may proceed in place in the existing repositories with explicit human consent; no isolated development worktree is created for the implementation session. Preserve all pre-existing uncommitted changes and stage only files named by the active task.
2. The UI refreshes the live review list on its existing terminal SSE event `message.complete`; no new engine `execution.complete` SSE frame is added for this workflow.
3. Review list and review file endpoints use `@conversationAccess.canView(...)`; the mutating apply/undo endpoints use `@conversationAccess.canEdit(...)`.
4. The existing `git_commit` tool is blocked while the live base-vs-agent diff is non-empty. When that diff is empty, the existing commit tool may run; no new commit or push command is introduced in this phase.
