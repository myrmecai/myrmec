# Unified Working-Set Review Design

> **Status:** Approved design
> **Date:** 2026-12-15
> **Scope:** `@myrmec/agent-sdk`, `packages/mywork`, and the existing engine workspace query bridge
> **Related:** [resolveWorkspace.ts](../../../../agent-sdk/src/agent/workspace/resolveWorkspace.ts), [agent.ts](../../../../agent-sdk/src/agent/agent.ts), [WorkspaceQueryService.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryService.java), [useWorkspacePane.ts](../../../../packages/mywork/src/hooks/useWorkspacePane.ts)

## Goal

Make MyWork display workspace contents and review diffs for LOCAL workspaces, and unify LOCAL and MANAGED Git workspace review under one Copilot-like working-set model. After startup, both workspace kinds use the same live-tree, shadow-baseline, pending-review, and Keep/Undo behavior. Git remains only for MANAGED startup checkout, provenance, and Git tools.

## Decisions

- Use one writable live tree for both LOCAL and MANAGED Git.
- Use a session-scoped shadow baseline and pending-review journal for every workspace kind.
- v1 assumes exactly one active Agent worker per session; the journal is atomic and reloadable on worker restart/resume, not concurrently writable by multiple active workers. No cross-worker OS lock is required in v1.
- Use copy-before-first-write: shadow bytes are captured only for paths modified by supported SDK file edit tools.
- Keep pending edits saved in the live tree so tests, builds, and terminal commands see changed files.
- Generate diffs from shadow base bytes vs current live bytes, not from `git diff`, `HEAD`, or a physical base/agent worktree pair.
- Treat `workspace.review.apply` as **Keep** in working-set mode; `workspace.review.undo` remains **Undo**.
- Keep existing `worktree.*` SSE frame names and content-descriptor endpoints for protocol compatibility.
- Do not require Git for LOCAL tree or review.
- Do not implement a VS Code-native `IdeBridge`, unsaved editor-buffer integration, file watchers, or native VS Code working-set controls in v1.
- Do not implement cross-worker OS locking, concurrent active worker coordination, or multi-process write arbitration in v1.
- Keep `workspace.search` out of v1; the existing engine route remains but no new local search producer is added.
- Preserve the engine and generic workspace action bridge unchanged.
- Do not read, copy, log, or commit `.env` values.

## Architecture

The active model is:

```text
one writable live tree + one session-scoped shadow baseline + one working-set provider
```

For MANAGED Git, SDK startup fetches/checks out one repository into `livePath` and records `baseCommitSha`, `sourceBranch`, `targetBranch`, remote metadata, and workspace credential provenance. For LOCAL, the host supplies `livePath` as the user's already-open folder. After startup, both modes are identical.

The current physical two-worktree model is retired as the review primitive. [resolveWorkspace.ts](../../../../agent-sdk/src/agent/workspace/resolveWorkspace.ts) currently derives `baseWorktreePath` and `agentWorktreePath`; [WorkspaceWorktreeManager.ts](../../../../agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.ts) currently materializes them. This design refactors those paths to prepare one live checkout. Legacy fields may remain temporarily for compatibility but are not used by active review, tree, or diff producers.

`WorkspaceProvider` owns these existing interaction actions:

- `workspace.tree`
- `workspace.file`
- `workspace.review.list`
- `workspace.review.file`
- `workspace.review.apply`
- `workspace.review.undo`
- `list()` for the Git commit gate

The provider uses:

- `WorkingSetFilesystemBackend`, wrapping `FilesystemBackend({ rootDir: livePath, virtualMode: true })`;
- `FilesystemTreeReader`, replacing the active use of the Git-specific `WorktreeTreeReader`;
- the existing bounded file-read/content-descriptor path for `FILE` and `REVIEW_FILE`;
- `WorkingSetReviewService`, which reads base bytes from the shadow store and agent bytes from `livePath`;
- a persisted journal of pending paths, hashes, change kinds, and CAS tokens;
- a session-scoped shadow directory outside `livePath`.

[VsCodeBackend.ts](../../../../agent-sdk/src/agent/runtime/VsCodeBackend.ts) remains a stub in v1. The `WorkspaceProvider` seam permits a later VS Code-native `IdeBridge` provider without another engine or MyWork protocol redesign.

### Stack and official sources

Detected from [agent-sdk/package.json](../../../../agent-sdk/package.json): `@myrmec/agent-sdk` 1.0.0, `deepagents ^1.16.2`, `langchain ^1.5.20`, `@langchain/core ^1.3.2`, `@langchain/langgraph ^1.4.21`, `zod ^4.6.5`, `typescript ^7.0.2`, and `vitest ^5.0.4`. Detected from [packages/mywork/package.json](../../../../packages/mywork/package.json): React `^18.3.1`, TypeScript `^5.6.3`, and Vite `^5.4.8`.

Official sources:

- [Deep Agents JavaScript backends documentation](https://docs.langchain.com/oss/javascript/deepagents/backends.md): filesystem tools operate through a pluggable backend; custom backends are supported; `FilesystemBackend({ rootDir, virtualMode: true })` provides local-disk access with virtual-mode containment; `CompositeBackend` keeps internal agent artifacts separate from project files.
- [deepagents@1.16.2 BackendProtocolV2](https://raw.githubusercontent.com/langchain-ai/deepagentsjs/deepagents%401.16.2/libs/deepagents/src/backends/v2/protocol.ts): `BackendProtocolV2` extends the older backend shape while replacing `read`, `readRaw`, `grep`, `ls`, and `glob` result types.
- [deepagents@1.16.2 BackendProtocolV1](https://raw.githubusercontent.com/langchain-ai/deepagentsjs/deepagents%401.16.2/libs/deepagents/src/backends/v1/protocol.ts): inherited mutation methods include `write`, `edit`, optional `delete`, `uploadFiles`, and `downloadFiles`.
- [deepagents@1.16.2 FilesystemBackend](https://raw.githubusercontent.com/langchain-ai/deepagentsjs/deepagents%401.16.2/libs/deepagents/src/backends/filesystem.ts): real filesystem read/write and virtual-mode path containment.
- [VS Code review and revert agent changes](https://code.visualstudio.com/docs/agents/run/review-code-edits#_review-pending-edits-with-the-working-set): pending edits are already saved to disk, tests/builds use changed files, Git is not required, Keep retains changes and clears pending state, Undo reverts changes, and terminal/script/untracked-tool changes are outside the working set.
- [VS Code agent harnesses](https://code.visualstudio.com/docs/agents/run/agent-harnesses) and [VS Code API reference](https://code.visualstudio.com/api/references/vscode-api): context for a later native bridge.
- The npm package page returned HTTP 403 and was not used as evidence.

Documentation gap: VS Code's public documentation describes pending edits and Keep/Undo semantics but does not state when VS Code internally snapshots original bytes. Copy-before-first-write is Myrmec's explicit design choice, not a claim about VS Code internals.

## Storage and paths

The host derives a `sessionStateRoot` outside `livePath`. For MANAGED Git this may be under the session sandbox; for LOCAL it must be outside the user's project folder so it never appears in the workspace tree. A host setting such as `MYRMEC_SESSION_STATE_ROOT` is the explicit source; an OS-temp fallback is acceptable.

For each session:

```text
shadowPath  = sessionStateRoot/working-sets/<sessionId>/base
journalPath = sessionStateRoot/working-sets/<sessionId>/journal.json
```

The shadow directory starts empty. It stores only baseline bytes or `ABSENT` markers for paths touched by supported SDK edit tools. The journal is atomic and reloadable on worker restart/resume under the v1 assumption of exactly one active Agent worker per session; concurrent active writers are out of scope and require a future cross-worker lock design. No cross-worker OS lock is part of v1. At session terminal close, the SDK removes `shadowPath` and `journalPath`; stale state from a prior terminated session is ignored or deleted at startup. The engine does not persist these bytes. Existing `FILE` and `REVIEW_FILE` content descriptors remain session-scoped and TTL-bound.

## Components

### `WorkingSetFilesystemBackend`

Wraps the real local-disk backend. It intercepts `write`, `edit`, `delete`, and `uploadFiles` operations, snapshots original bytes once, and updates the working-set journal after successful mutations. Internal agent StateBackend paths wrapped by `CompositeBackend` are not treated as project files.

### `FilesystemTreeReader`

A common filesystem-backed tree reader for both LOCAL and MANAGED Git. It:

- reads bounded directory entries from `livePath`;
- supports `parent`, `depth`, `limit`, and `cursor`;
- reports files, directories, and symlinks without following symlinks;
- applies denied globs including `.git`, `node_modules`, `target`, `dist`, and swap files;
- overlays `changeStatus` from the working-set journal;
- returns `supported: true` for both workspace kinds;
- includes `baseCommitSha` only as Git-session metadata.

The active provider no longer uses `git ls-tree` or `git status --porcelain` for the tree. [WorktreeTreeReader.ts](../../../../agent-sdk/src/agent/workspace/WorktreeTreeReader.ts) may be deleted, renamed, or retained only as an unused legacy adapter for old tests; it is not part of the active path.

### `WorkingSetReviewService`

Produces the existing `ReviewListSnapshot`, `ReviewFileSnapshot`, and `ReviewMutationResult` shapes from the working set. The diff source is:

```text
base bytes  = copy-before-first-write shadow snapshot
agent bytes = current bytes in livePath
```

It reuses bounded text/binary handling and unified diff generation. The current [WorktreeReviewService.ts](../../../../agent-sdk/src/agent/workspace/WorktreeReviewService.ts) can be replaced or reduced to a compatibility adapter; its two-physical-root semantics are retired.

### `WorkspaceProvider`

The single runtime entry point used by [agent.ts](../../../../agent-sdk/src/agent/agent.ts) for workspace interaction responses and by [SessionContext.ts](../../../../agent-sdk/src/agent/execution/SessionContext.ts) for the Git commit gate. It owns provider lifecycle, journal loading, content upload coordination, and CAS validation.

## Data flow

### Session startup

1. MANAGED Git fetches/checks out one repository into `livePath`. LOCAL uses the host-provided `livePath`.
2. `sessionStateRoot`, `shadowPath`, and `journalPath` are derived/created.
3. `createSessionContext` passes `WorkingSetFilesystemBackend` into the agent via the backend seam in [backendFor](../../../../agent-sdk/src/agent/runtime/backend.ts).
4. `WorkspaceProvider` is installed on the session context.
5. The engine still sends generic workspace actions through [WorkspaceQueryService.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryService.java); [agent.ts](../../../../agent-sdk/src/agent/agent.ts) still answers those actions before the execution gate.

### Copy-before-first-write

For each supported SDK file mutation:

1. Normalize and validate the path with realpath-backed containment and denied globs.
2. If no pending journal entry exists for the path:
   - read current live bytes, or store `ABSENT` if the file does not exist;
   - stage those bytes under `shadowPath`;
   - stage a journal record with `baseHash`, original kind, mode metadata, and baseline revision.
3. Delegate the mutation to `FilesystemBackend`.
4. If the mutation fails, discard staged shadow/journal data.
5. If it succeeds, compute `agentHash`, kind, size, binary flag, and CAS token; atomically commit the shadow bytes and journal record.
6. For later writes to the same pending path, preserve the original baseline and refresh only `agentHash` and current metadata.

The agent modifies `livePath`; the shadow tree stores only baseline bytes.

### Tree and plain-file preview

`workspace.tree` returns a `TreeSnapshot` from `FilesystemTreeReader` with `supported: true` and working-set change overlays. `workspace.file` reads the current live file and uploads a `FILE` content descriptor. MyWork fetches descriptor bytes through the existing engine binary endpoint and uses its existing content handlers.

### Review list and diff

`workspace.review.list` loads the journal and, for each pending path:

- reads base bytes from `shadowPath`;
- reads agent bytes from `livePath`;
- recomputes hashes;
- drops entries whose hashes match;
- returns `ADDED`, `MODIFIED`, or `DELETED` items with refreshed CAS tokens.

`workspace.review.file` reads shadow base bytes and live agent bytes, generates base/agent content and unified diff, and uploads a `REVIEW_FILE` content descriptor. Diffs are not `git diff`, not `HEAD`, and not a physical worktree comparison.

### Keep and Undo

Protocol action names remain:

- `workspace.review.apply` means **Keep** in working-set mode.
- `workspace.review.undo` means **Undo**.

Keep:

1. Verify token and recompute `agentHash` from `livePath`.
2. If stale, return a refreshed review list and stale error.
3. If valid, clear the journal entry and delete its shadow baseline.
4. Return `worktree.review.apply.result` with `applied`, `remaining`, and `commitAllowed`.
5. Do not copy bytes, stage, or commit.

Undo:

1. Verify token and recompute `agentHash` from `livePath`.
2. If valid, restore shadow bytes into `livePath`, or unlink the live file when baseline was `ABSENT`.
3. Clear the journal entry and delete its shadow baseline.
4. Return `worktree.review.undo.result` with `undone`, `remaining`, and `commitAllowed`.

MyWork treats both `applied` and `undone` as changed paths. It settles matching open diff editors to plain mode, reloads matching open plain files, refreshes expanded tree ancestors, and refreshes the review list.

### MyWork capability metadata

`TreeSnapshot` and `ReviewListSnapshot` gain optional additive fields:

```ts
reviewMode?: "working-set" | "git-worktree";
acceptLabel?: "Keep" | "Apply";
```

Active providers return `reviewMode: "working-set"` and `acceptLabel: "Keep"`. Older snapshots without these fields default to current UI wording. [WorkspaceExplorer.tsx](../../../../packages/mywork/src/components/workspace/WorkspaceExplorer.tsx) renders **Keep** for working-set mode and keeps **Apply** only for legacy Git-worktree mode. `worktree.*` frame names remain protocol compatibility names.

### Git commit and push

Git tools operate on `livePath`. [gitTools.ts](../../../../agent-sdk/src/agent/tools/gitTools.ts) is rewired from `WorktreeReviewService.list()` to `WorkspaceProvider.list()`. `git_commit` refuses while pending review items exist, with message "Keep or undo pending files first." `git_commit` may still run `git status --porcelain`; external/untracked changes are outside the working set and must be reviewed separately. `git_create_branch`, `git_push`, remote URL, and token handling remain unchanged.

## Error handling

The provider fails closed and preserves existing SSE/interaction error shapes.

| Error | Cause | Result |
|---|---|---|
| `WORKSPACE_TREE_FAILED` | Tree read fails, path escapes containment, denied path requested, or journal cannot be decorated | `interaction.response ok:false`; `worktree.error`; UI tree error |
| `WORKSPACE_FILE_FAILED` / `WORKSPACE_FILE_UNAVAILABLE` | Plain file preview path invalid, unreadable, or uploader unavailable | Existing `worktree.error` behavior; editor file error |
| `WORKSPACE_REVIEW_UNAVAILABLE` | Session state root cannot be created, `livePath` missing, or provider not installed | `ok:false`; clean fallback may report `supported:false` |
| `WORKSPACE_REVIEW_STALE` | Current live bytes no longer match `agentHash`, or token mismatch | `ok:false` with refreshed `ReviewItem[]`; UI refreshes |
| `WORKSPACE_REVIEW_FORBIDDEN` | Unsupported path, duplicate paths, symlink, denied glob, oversize/binary unsupported operation, or unsafe relative path | `ok:false`; no mutation; path-only logging |
| `WORKSPACE_REVIEW_CONTENT_UNAVAILABLE` | `REVIEW_FILE` descriptor upload cannot start or uploader missing | `ok:false`; editor review content error |
| `WORKSPACE_REVIEW_KEEP_FAILED` / `WORKSPACE_REVIEW_UNDO_FAILED` | I/O failure clearing journal/shadow or restoring bytes | `ok:false`; pending item remains; no partial journal deletion |

The existing [WorktreeReviewErrors.ts](../../../../agent-sdk/src/agent/workspace/WorktreeReviewErrors.ts) `FORBIDDEN` and `RESOURCE_IN_USE` carriers remain compatible. A dedicated wire code such as `WORKSPACE_REVIEW_STALE` may be added while preserving `ok:false`, `error.code`, `error.message`, and refreshed items.

### Copy-before-write failure handling

1. Stage shadow bytes in a temporary file and journal record.
2. If staging fails, reject the SDK mutation with a backend result error and make no live-tree change.
3. Delegate the live mutation.
4. If live mutation fails, remove staged temporary data.
5. Only after successful live mutation, atomically commit shadow bytes and journal record.
6. If journal commit fails after a successful live mutation, retry once. If retry fails, log `WORKSPACE_REVIEW_STATE_FAILED`, keep the path in a recovery list that prevents Keep/Undo until refreshed, and do not claim the mutation failed.

The live file remains changed because it is already saved.

### Stale/external-change handling

For every review list, review file, Keep, and Undo:

- recompute current live hash;
- compare to the journal's `agentHash`;
- if different, refresh `agentHash` and CAS token, mark stale, and return a refreshed list;
- reject stale Keep/Undo tokens rather than deleting/restoring bytes.

If a tracked file is deleted externally, `agentHash` becomes `null` and kind becomes `DELETED` when base existed. Keep clears pending state and accepts the deletion; Undo restores base bytes. If an untracked new file disappears externally, the pending item is removed because there is no delta. Symlinks and paths escaping `livePath` are rejected with `FORBIDDEN`; symlinks are not followed for review writes or undo restores.

For MANAGED Git, checkout/fetch failures remain session-init failures. For LOCAL, a missing `.git` directory is not an error and `baseCommitSha` is `null`. Logs contain relative paths, session id, hash prefixes, and error codes only; never secrets.

## Testing

### Agent SDK tests

1. `WorkingSetFilesystemBackend`: snapshots original bytes on first write; preserves baseline across repeated writes/edits; records `ABSENT` for new files; expands directory deletes into file paths; rolls back staged state on mutation failure; ignores internal StateBackend paths; rejects traversal, symlinks, denied globs, and oversize files.
2. `WorkingSetReviewService`: empty initial list; `ADDED` / `MODIFIED` / `DELETED` items; correct hashes and CAS tokens; base/agent content and unified diff; binary files; Keep clears journal/shadow without copying live bytes; Undo restores or unlinks; stale hash rejects Keep/Undo and refreshes list; external deletion and vanished untracked file behavior.
3. `FilesystemTreeReader`: `supported:true` for LOCAL and MANAGED Git; bounded depth/pagination; working-set change overlay; symlinks reported without following; denied globs; absolute/traversing parent rejection; optional `baseCommitSha` metadata.
4. `WorkspaceProvider` integration in `agent.ts`: all tree/file/review actions route through the provider; LOCAL no longer emits `WORKSPACE_REVIEW_UNAVAILABLE`; LOCAL and MANAGED Git produce identical SSE shapes; content descriptors remain `FILE` / `REVIEW_FILE`.
5. Git refactor: `resolveWorkspace` produces one `livePath` and `checkout:true` for MANAGED Git; `WorkspaceWorktreeManager.prepare` creates one checkout; `createSessionContext` no longer constructs a `cwd`-fallback `WorktreeReviewService`; commit gate uses `WorkspaceProvider.list()`; git create branch/commit/push operate on `livePath`.
6. Regression: existing content-descriptor tests pass; repeated Keep/Undo cycles do not show stale "no changes"; opened diff editors settle after Keep/Undo; stale plain-file bytes cannot overwrite a re-entered diff editor.

### MyWork tests

1. `workspacePaneState`: `reviewMode:"working-set"` renders `acceptLabel:"Keep"`; legacy snapshots default to Apply; applied and undone paths trigger editor settlement, plain reload, and tree ancestor refresh; stale errors keep pending items visible; `supported:false` hides pane only for no-provider fallback.
2. `useWorkspacePane`: refresh after apply/undo results; refresh open diff editors from refreshed review items; refresh expanded tree ancestors; continue session-active gating for initial review refresh.
3. Typecheck and build with existing workspace tooling.

### Engine tests

No engine behavior should change. Run `mvn -pl engine-core clean test` from `control/engine` to prove generic workspace actions and content descriptor endpoints remain compatible.

### Manual/E2E validation

1. LOCAL non-Git folder: workspace pane shows files; agent edit produces review item; diff opens; Keep clears; edit again produces fresh diff; Undo restores original.
2. MANAGED Git folder: one live checkout; tracked/new file edits produce tree/diff/review; tests/builds see changed files; commit blocked until pending items resolved; after Keep, commit/push still work.
3. External changes: terminal modification of a pending file causes stale Keep/Undo and refreshed list; terminal-created file is not silently shown as a pending working-set item.

## Non-goals

- No engine REST or database schema changes.
- No Agent SDK source changes to the V2 `session.open` workspace schema.
- No `workspace.search` local producer in v1.
- No VS Code-native `IdeBridge`, unsaved editor-buffer integration, file watcher, or native VS Code working-set controls in v1.
- No cross-worker OS lock, concurrent active worker coordination, or multi-process write arbitration in v1.
- No new raw credentials, filesystem paths on the wire, or secrets in logs.
- No change to `Software Expert` model, profiles, sub-agents, or `git_push` behavior.
- No REST/draft API exposure for harness workspace specs.
