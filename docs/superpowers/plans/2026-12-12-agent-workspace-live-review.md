# Agent Workspace Live Review Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement Copilot-style live per-file review for MANAGED Git agent workspaces with two linked worktrees, persistent live diffs, apply/undo, and a commit gate.

**Architecture:** The SDK prepares a shared bare Git metadata directory plus a user-facing `base` worktree and an agent-facing `agent` worktree. A live base-vs-agent byte hash diff is the only review state; REST/interaction requests expose review list, bounded review content, apply, and undo to MyWork over existing transient `worktree.*` SSE frames. The existing `git_commit` tool is blocked while that live diff is non-empty. No review ledger, per-turn ChangeSet, database table, or commit implementation is added.

**Tech Stack:** TypeScript ESM (`@myrmec/agent-sdk`, React/TypeScript MyWork), Vitest and `node:test`, Java 21 / Spring Boot 3 (`engine-core`), Maven/JUnit/Mockito, Git worktrees, REST + WebSocket interaction envelopes, SSE, CSS modules.

> **File-content transport note (2026-12-13):** review-file content bytes are transported via the [Workspace Content Transfer plan](./2026-12-13-workspace-content-transfer.md), not inline in WebSocket or SSE result frames.

## Global Constraints

- Approved spec: `myrmec/docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md`, commit `00aad7d`.
- MANAGED `git` workspaces only; LOCAL/VS Code open-folder mutation handling is out of scope.
- Persistent live per-file review across turns; no approval ledger and no per-turn immutable ChangeSets.
- The base-worktree ↔ agent-worktree hash diff is the review state.
- Use Git worktrees for agent-side workspace isolation.
- Apply copies reviewed agent-worktree bytes into the base worktree as uncommitted changes.
- Undo copies base-worktree bytes into the agent worktree, or removes the agent-side file when the base file is absent.
- Commit is blocked while the live diff is non-empty.
- `sourceBaseCommit` and `targetBranch` remain optional runtime fields. A missing `sourceBaseCommit` means branch checkout from `sourceBranch`. A missing `targetBranch` means the local checkout branch is `sourceBranch`; target-branch selection is deferred to the later explicit commit command.
- No Team schema changes, no `harness_run` changes, no new database tables, and no `ERD.mmd` update.
- No `git add`, `git commit`, `git push`, branch update, or `targetBranch` selection is performed by apply/undo.
- The first implementation phase specifies a pure commit gate and does not implement a new commit or push command. The existing `git_commit` tool remains registered, but its callback checks the live diff first: with pending items it returns `Commit blocked: Apply or undo pending files first.`; with an empty diff, the existing commit tool may run. This prevents commits while review items are pending without introducing a new commit command.
- Both worktrees start from the same concrete `baseCommitSha`; when `sourceBaseCommit` is absent, `WorkspaceChecker` fetches `sourceBranch`, resolves it to a commit SHA, and uses that SHA for both worktrees.
- Private-repo credentials continue to use sealed `WORKSPACE_TOKEN` resolution and Git `http.extraHeader` environment injection; tokens never appear in URLs, command arguments, logs, errors, or SSE payloads.
- Worktree preparation failure follows `session.init.failed` and closes the allocation with `INITIALIZATION_FAILED`; no half-open workspace is exposed to tools.
- Review state must not use `git status` against `HEAD` because the base worktree can contain uncommitted applied changes.
- mtime and size may be used only as a fast prefilter after directory enumeration; SHA-256 content equality is the sole correctness decision.
- `path + baseHash + agentHash` is a short-lived CAS token, not durable review state.
- Binary files are listed and can be applied/undone using their bytes, but the file viewer displays a binary notice instead of text.
- Text viewing remains bounded and reports `truncated`; the current 256 KB file-content cap remains the viewer cap.
- Review list and CAS calculation use hashes over full file bytes, not rendered text.
- All file operations use repo-relative paths, canonicalize with realpath containment, and never follow symlinks out of either worktree.
- Absolute path, `..`, path outside either worktree, symlink target, or `.git` access: `FORBIDDEN`; log the repo-relative attempted path only.
- Every outbound payload passes existing secret-leak handling. No Git URL credential, bearer token, Authorization header, Git env secret, or raw token appears in logs, errors, command arguments, or SSE.
- Every new TypeScript, TSX, Java, XML, or Python source file starts with the two-line SPDX header; Markdown plan/spec files are documentation, not source files.
- Request/response JSON remains camelCase.
- All REST endpoints remain under `/api/v1/`.
- Run commands from the repository roots shown in each task. Paths beginning with `myrmec/` belong to `C:/gitrepos/myrmecai/myrmec`; `agent-sdk/` belongs to `C:/gitrepos/myrmecai/agent-sdk`; `packages/mywork/` belongs to `C:/gitrepos/myrmecai/packages/mywork`; `myrmec-ee/` belongs to `C:/gitrepos/myrmecai/myrmec-ee`.
- `packages/mywork` is in the `C:/gitrepos/myrmecai/packages` Git repository, not the `myrmec` repository.
- Preserve pre-existing uncommitted changes. Each commit command stages only the files explicitly listed for that task.
- Include `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>` in every git commit unless the human partner explicitly says not to.

---

## File Structure

### `agent-sdk` — Git worktrees and review service

- Modify `agent-sdk/src/agent/workspace/resolveWorkspace.ts`: extend `WorkspacePaths` with `repoDir`, `gitDir`, `baseWorktreePath`, `agentWorktreePath`, and `baseCommitSha`; keep `repoPath` as a compatibility alias for `agentWorktreePath`.
- Create `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.ts`: prepare shared bare Git metadata, fetch the concrete base SHA, add/prune/reuse both detached worktrees, and reset the agent worktree after a later commit.
- Modify `agent-sdk/src/agent/workspace/WorkspaceChecker.ts`: expose `fetchCommit` as the git fetch/resolve seam used by the manager; keep `ensure` for LOCAL/legacy callers.
- Create `agent-sdk/src/agent/workspace/WorktreePathGuard.ts`: validate and canonicalize repo-relative paths under either worktree, reject `.git`, denied paths, traversal, symlinks, and escapes.
- Create `agent-sdk/src/agent/workspace/WorktreeReviewService.ts`: enumerate both worktrees, hash bytes, derive live review items and CAS tokens, read bounded review content, and byte-copy apply/undo.
- Create `agent-sdk/src/agent/workspace/WorktreeReviewErrors.ts`: typed `ReviewStaleError` and `ReviewForbiddenError` with stable `RESOURCE_IN_USE` / `FORBIDDEN` codes.
- Modify `agent-sdk/src/agent/agent.ts`: initialize worktrees in `Agent.init()`, root tree/file readers at `agentWorktreePath`, and answer four review interaction actions.
- Modify `agent-sdk/src/agent/execution/SessionContext.ts`: derive `cwd` from `agentWorktreePath ?? repoPath` and pass a `WorktreeReviewService` into `createGitTools` only when both worktrees exist.
- Modify `agent-sdk/src/agent/tools/gitTools.ts`: accept a required `WorktreeReviewService`; refuse `git_commit` while the live diff is non-empty and allow the existing commit behavior when that diff is empty.
- Modify `agent-sdk/src/protocol/common.ts`, `agent-sdk/src/protocol/agentFrames.ts`: add four review action constants and widen the interaction-action schema.
- Create `agent-sdk/src/agent/workspace/WorktreeReviewTypes.ts`: shared review item, CAS token, list/file/apply/undo result types; the SDK commit gate is computed from `list()` without a protocol action.
- Create/modify co-located Vitest files for all new/changed SDK behavior.

### `myrmec` — Engine transient protocol bridge

- Modify `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/HostProtocol.java`: add `WORKSPACE_ACTION_REVIEW_LIST`, `WORKSPACE_ACTION_REVIEW_FILE`, `WORKSPACE_ACTION_REVIEW_APPLY`, and `WORKSPACE_ACTION_REVIEW_UNDO`.
- Modify `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/MessageType.java`: add four `worktree.review.*` SSE frame types.
- Modify `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/WorkspaceQueryService.java`: add four request methods, DTO validation, bounded token/path lists, and `requestId` correlation.
- Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewCasToken.java`: request DTO for one CAS token.
- Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewMutationRequest.java`: request DTO for apply/undo.
- Modify `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java`: add `GET /review`, `GET /review/file`, `POST /review/apply`, and `POST /review/undo` endpoints; read endpoints use `@conversationAccess.canView(...)`, and apply/undo use `@conversationAccess.canEdit(...)`.
- Modify `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/websocket/AgentChannelWebSocketHandler.java`: map review actions to review SSE frame types; map stale-CAS errors to `RESOURCE_IN_USE` and forbidden errors to `FORBIDDEN`.
- Modify/add JUnit tests in `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/workspace/WorkspaceQueryServiceTest.java` and a new controller/handler mapping test.

### `packages/mywork` — Review UI and live state

- Modify `packages/mywork/src/client/types.ts`: add `ReviewItem`, `ReviewCasToken`, `ReviewListSnapshot`, `ReviewFileSnapshot`, `ReviewMutationResult`, and extend `WorkspaceFrame`.
- Modify `packages/mywork/src/client/mywork-client.ts`: add `workspaceReview`, `workspaceReviewFile`, `workspaceApply`, and `workspaceUndo`.
- Modify `packages/mywork/src/hooks/workspacePaneState.ts`: replace `changes: ChangeEntry[]` with `reviewItems: ReviewItem[]` plus `commitAllowed`, `reviewLoading`, `reviewError`, pending review requests, and pure frame reducers.
- Modify `packages/mywork/src/hooks/useWorkspacePane.ts`: request review list on mount, after the UI's terminal SSE event `message.complete`, after apply/undo results, and manually; add `applyReview`, `undoReview`, `refreshReview`, and derive `commitAllowed` from the live review list.
- Modify `packages/mywork/src/components/workspace/WorkspaceExplorer.tsx`: render live Review Items with per-item Apply/Undo and Apply All/Undo All/Refresh controls; preserve no-op pending behavior.
- Modify `packages/mywork/src/components/workspace/DiffViewer.tsx`: render `ReviewFileSnapshot` base/agent text and unified diff, binary/truncated/error/loading states.
- Modify `packages/mywork/src/components/workspace/WorkspacePane.tsx`: pass review file content/diff into `DiffViewer`; keep existing splitter/tab behavior unchanged.
- Modify `packages/mywork/src/components/workspace/WorkspacePane.module.css`: add review action row/button/diff-two-column styles without changing existing pane geometry.
- Modify `packages/mywork/src/hooks/workspacePaneState.test.ts`: add focused reducer tests with `node:test` + `tsx`.

### Documentation

- Modify `myrmec-ee/docs/remote_workspace_protocol_specification.md`: add a superseding note that MANAGED live review uses the 2026-12-12 live-diff design instead of immutable ChangeSets/apply-to-target-branch.
- Modify `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`: replace the Phase-2 ChangeSet note with the two-worktree live-review plan.
- Create `myrmec/docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md`: this plan.

---

## Task 1: Define review protocol types and path resolution

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorktreeReviewTypes.ts`
- Create: `agent-sdk/src/agent/workspace/WorktreeReviewErrors.ts`
- Create: `agent-sdk/src/agent/workspace/WorktreePathGuard.ts`
- Create: `agent-sdk/src/agent/workspace/WorktreePathGuard.test.ts`
- Modify: `agent-sdk/src/agent/workspace/resolveWorkspace.ts`
- Modify: `agent-sdk/src/agent/workspace/resolveWorkspace.test.ts`
- Test: `agent-sdk/src/agent/workspace/resolveWorkspace.test.ts`
- Test: `agent-sdk/src/agent/workspace/WorktreePathGuard.test.ts`

**Interfaces:**
- Consumes: existing `WorkspaceRequest` from `agent-sdk/src/protocol/sessionOpenV2.js` and Node `fs/promises`.
- Produces:
  - `WorkspacePaths` with `repoPath?: string`, `repoDir?: string`, `gitDir?: string`, `baseWorktreePath?: string`, `agentWorktreePath?: string`, `baseCommitSha?: string`, `checkout: boolean`.
  - `ReviewKind = "ADDED" | "MODIFIED" | "DELETED"`.
  - `ReviewItem = { path: string; kind: ReviewKind; baseHash: string | null; agentHash: string | null; baseSizeBytes: number | null; agentSizeBytes: number | null; isBinary: boolean; casToken: string }`.
  - `ReviewCasToken = { path: string; baseHash: string | null; agentHash: string | null; casToken: string }`.
  - `ReviewListSnapshot = { supported: boolean; items: ReviewItem[]; baseCommitSha: string | null }`.
  - `ReviewFileSnapshot = { path: string; kind: ReviewKind; baseHash: string | null; agentHash: string | null; baseContent: string | null; agentContent: string | null; diff: string; isBinary: boolean; truncated: boolean; sizeBytes: number }`.
  - `ReviewMutationResult = { applied: string[]; undone: string[]; remaining: ReviewItem[]; commitAllowed: boolean }`.
  - `ReviewStaleError extends Error` with `code = "RESOURCE_IN_USE"` and `current: ReviewItem[]`.
  - `ReviewForbiddenError extends Error` with `code = "FORBIDDEN"`.
  - `WorktreePathGuard.resolve(root: string, relativePath: string): Promise<string>` and `WorktreePathGuard.isDenied(relativePath: string): boolean`.

- [ ] **Step 1: Write failing tests for the two-worktree layout**

Add to `agent-sdk/src/agent/workspace/resolveWorkspace.test.ts` inside the existing `describe("resolveWorkspace", ...)`:

```ts
  it("MANAGED + git resolves shared metadata plus base and agent worktrees", () => {
    const r = resolveWorkspace({
      hostType: "MANAGED",
      workspaceRoot: "/data",
      sessionId: "s1",
      intent: gitIntent,
    });
    const repoDir = path.join("/data", "sessions", "s1", "repos", repoKeyOf(gitIntent.source.repoUrl));
    expect(r.repoDir).toBe(repoDir);
    expect(r.gitDir).toBe(path.join(repoDir, "git"));
    expect(r.baseWorktreePath).toBe(path.join(repoDir, "base"));
    expect(r.agentWorktreePath).toBe(path.join(repoDir, "agent"));
    expect(r.repoPath).toBe(r.agentWorktreePath);
    expect(r.baseCommitSha).toBe(gitIntent.source.sourceBaseCommit ?? null);
    expect(r.checkout).toBe(true);
  });

  it("MANAGED + git without sourceBaseCommit leaves baseCommitSha null", () => {
    const source = { ...gitIntent.source } as Record<string, unknown>;
    delete source.sourceBaseCommit;
    const r = resolveWorkspace({
      hostType: "MANAGED",
      workspaceRoot: "/data",
      sessionId: "s1",
      intent: { kind: "git", source: source as typeof gitIntent.source },
    });
    expect(r.baseCommitSha).toBeNull();
    expect(r.checkout).toBe(true);
  });
```

- [ ] **Step 2: Run resolver test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/resolveWorkspace.test.ts
```

Expected: FAIL because `repoDir`, `gitDir`, `baseWorktreePath`, `agentWorktreePath`, and `baseCommitSha` are absent.

- [ ] **Step 3: Write failing tests for path containment**

Create `agent-sdk/src/agent/workspace/WorktreePathGuard.test.ts` with:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { describe, expect, it } from "vitest";
import path from "node:path";
import { ReviewForbiddenError } from "./WorktreeReviewErrors.js";
import { WorktreePathGuard } from "./WorktreePathGuard.js";

const root = process.platform === "win32" ? "C:\\repo\\base" : "/repo/base";
const child = path.join(root, "src", "main.ts");

describe("WorktreePathGuard", () => {
  it("resolves a safe repo-relative path", async () => {
    const guard = new WorktreePathGuard(async (absolute) => absolute);
    await expect(guard.resolve(root, "src/main.ts")).resolves.toBe(child);
  });

  it("rejects absolute paths, traversal, .git, and denied build paths", async () => {
    const guard = new WorktreePathGuard(async (absolute) => absolute);
    for (const p of ["/etc/passwd", "../secret", ".git/config", "node_modules/pkg/a.js", "target/a.class", "dist/a.js", "src/a.swp"]) {
      await expect(guard.resolve(root, p)).rejects.toBeInstanceOf(ReviewForbiddenError);
    }
  });

  it("rejects a symlink whose real path escapes the worktree", async () => {
    const guard = new WorktreePathGuard(async (absolute) =>
      absolute === child ? (process.platform === "win32" ? "C:\\outside\\secret" : "/outside/secret") : absolute,
    );
    await expect(guard.resolve(root, "src/main.ts")).rejects.toThrow("escapes workspace root");
  });
});
```

- [ ] **Step 4: Run path-guard test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/WorktreePathGuard.test.ts
```

Expected: FAIL with module not found for `./WorktreePathGuard.js`.

- [ ] **Step 5: Implement review types and errors**

Create `agent-sdk/src/agent/workspace/WorktreeReviewTypes.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

export type ReviewKind = "ADDED" | "MODIFIED" | "DELETED";

export interface ReviewItem {
  path: string;
  kind: ReviewKind;
  baseHash: string | null;
  agentHash: string | null;
  baseSizeBytes: number | null;
  agentSizeBytes: number | null;
  isBinary: boolean;
  casToken: string;
}

export interface ReviewCasToken {
  path: string;
  baseHash: string | null;
  agentHash: string | null;
  casToken: string;
}

export interface ReviewListSnapshot {
  supported: boolean;
  items: ReviewItem[];
  baseCommitSha: string | null;
}

export interface ReviewFileSnapshot {
  path: string;
  kind: ReviewKind;
  baseHash: string | null;
  agentHash: string | null;
  baseContent: string | null;
  agentContent: string | null;
  diff: string;
  isBinary: boolean;
  truncated: boolean;
  sizeBytes: number;
}

export interface ReviewMutationResult {
  applied: string[];
  undone: string[];
  remaining: ReviewItem[];
  commitAllowed: boolean;
}

export function casTokenFor(
  path: string,
  baseHash: string | null,
  agentHash: string | null,
): string {
  return `${path}:${baseHash ?? "absent"}:${agentHash ?? "absent"}`;
}
```

Create `agent-sdk/src/agent/workspace/WorktreeReviewErrors.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import type { ReviewItem } from "./WorktreeReviewTypes.js";

export class ReviewForbiddenError extends Error {
  readonly code = "FORBIDDEN";
  constructor(message: string) {
    super(message);
    this.name = "ReviewForbiddenError";
  }
}

export class ReviewStaleError extends Error {
  readonly code = "RESOURCE_IN_USE";
  constructor(
    message: string,
    readonly current: ReviewItem[],
  ) {
    super(message);
    this.name = "ReviewStaleError";
  }
}
```

- [ ] **Step 6: Implement the path guard**

Create `agent-sdk/src/agent/workspace/WorktreePathGuard.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import path from "node:path";
import { realpath } from "node:fs/promises";
import { ReviewForbiddenError } from "./WorktreeReviewErrors.js";

export type ResolveRealPath = (absolutePath: string) => Promise<string>;

const DENIED = [
  /^\.git(\/|$)/,
  /(^|\/)node_modules(\/|$)/,
  /(^|\/)target(\/|$)/,
  /(^|\/)dist(\/|$)/,
  /\.swp$/,
];

export class WorktreePathGuard {
  constructor(private readonly resolveRealPath: ResolveRealPath = realpath) {}

  isDenied(relativePath: string): boolean {
    return DENIED.some((re) => re.test(relativePath));
  }

  async resolve(root: string, relativePath: string): Promise<string> {
    const relative = relativePath.trim().replace(/\\/g, "/");
    if (relative === ""
      || path.posix.isAbsolute(relative)
      || relative.split("/").includes("..")
      || this.isDenied(relative)) {
      throw new ReviewForbiddenError("path is not reviewable");
    }
    const realRoot = await this.resolveRealPath(root);
    const absolute = path.resolve(realRoot, ...relative.split("/"));
    let resolved: string;
    try {
      resolved = await this.resolveRealPath(absolute);
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== "ENOENT") throw err;
      const parent = await this.resolveRealPath(path.dirname(absolute)).catch(() => realRoot);
      const parentRel = path.relative(realRoot, parent);
      if (parentRel.startsWith("..") || path.isAbsolute(parentRel)) {
        throw new ReviewForbiddenError("path escapes workspace root");
      }
      resolved = absolute;
    }
    const rel = path.relative(realRoot, resolved);
    if (rel.startsWith("..") || path.isAbsolute(rel)) {
      throw new Error("path escapes workspace root");
    }
    return resolved;
  }
}
```

- [ ] **Step 7: Modify `resolveWorkspace.ts`**

Replace the `WorkspacePaths` interface and MANAGED Git return block with:

```ts
export interface WorkspacePaths {
  workspaceRoot?: string;
  workspacePath?: string;
  /** Legacy alias for agentWorktreePath. All new readers must use explicit paths. */
  repoPath?: string;
  repoDir?: string;
  gitDir?: string;
  baseWorktreePath?: string;
  agentWorktreePath?: string;
  baseCommitSha?: string | null;
  /** True only for MANAGED + git intent: two worktrees must be prepared at session open. */
  checkout: boolean;
}
```

```ts
  // MANAGED: session-scoped sandbox + shared bare Git metadata + two linked worktrees.
  const root = opts.workspaceRoot ?? process.cwd();
  const workspacePath = path.join(root, "sessions", opts.sessionId);
  const repoDir = path.join(workspacePath, "repos", repoKeyOf(opts.intent.source.repoUrl));
  const agentWorktreePath = path.join(repoDir, "agent");
  return {
    workspaceRoot: root,
    workspacePath,
    repoPath: agentWorktreePath,
    repoDir,
    gitDir: path.join(repoDir, "git"),
    baseWorktreePath: path.join(repoDir, "base"),
    agentWorktreePath,
    baseCommitSha: opts.intent.source.sourceBaseCommit ?? null,
    checkout: true,
  };
```

Keep the existing `none` and LOCAL branches unchanged.

- [ ] **Step 8: Run focused SDK tests**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/resolveWorkspace.test.ts src/agent/workspace/WorktreePathGuard.test.ts
```

Expected: PASS with 7 resolver tests and 3 path-guard tests.

- [ ] **Step 9: Commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
git add src/agent/workspace/WorktreeReviewTypes.ts src/agent/workspace/WorktreeReviewErrors.ts src/agent/workspace/WorktreePathGuard.ts src/agent/workspace/WorktreePathGuard.test.ts src/agent/workspace/resolveWorkspace.ts src/agent/workspace/resolveWorkspace.test.ts
git commit -m "feat: define live review worktree paths and guards" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Task 2: Prepare two shared Git worktrees at session open

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.ts`
- Create: `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.test.ts`
- Modify: `agent-sdk/src/agent/workspace/WorkspaceChecker.ts`
- Modify: `agent-sdk/src/agent/workspace/WorkspaceChecker.test.ts`
- Modify: `agent-sdk/src/agent/agent.ts`
- Test: `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.test.ts`
- Test: `agent-sdk/src/agent/workspace/WorkspaceChecker.test.ts`

**Interfaces:**
- Consumes: `WorkspacePaths` and `WorktreePathGuard` from Task 1; `GitSource` from `sessionOpenV2.js`; injected `GitExec`, `MakeDirectory`, `PathExists`, `ReadFile`, and `RemovePath` seams.
- Produces:
  - `WorkspaceChecker.fetchCommit(source: GitSource, cwd: string): Promise<string>`.
  - `WorkspaceWorktreeManager.prepare(source: GitSource, paths: WorkspacePaths): Promise<string>` returning the concrete `baseCommitSha`.
  - `WorkspaceWorktreeManager.resetAgentFromBase(paths: WorkspacePaths): Promise<void>`.

- [ ] **Step 1: Write failing tests for `fetchCommit`**

Add to `agent-sdk/src/agent/workspace/WorkspaceChecker.test.ts`:

```ts
describe("WorkspaceChecker.fetchCommit", () => {
  it("uses sourceBaseCommit when present", async () => {
    const checker = new WorkspaceChecker(async () => "");
    await expect(checker.fetchCommit(source, "/safe/repo")).resolves.toBe("a".repeat(40));
  });

  it("fetches sourceBranch and resolves FETCH_HEAD when sourceBaseCommit is absent", async () => {
    const cmds: string[][] = [];
    const checker = new WorkspaceChecker(async (args) => {
      cmds.push(args);
      return args[0] === "rev-parse" ? "b".repeat(40) : "";
    }, () => undefined);
    const sha = await checker.fetchCommit(branchSource, "/safe/repo");
    expect(sha).toBe("b".repeat(40));
    expect(cmds.find((c) => c[0] === "fetch")).toContain("main");
    expect(cmds).toContainEqual(["rev-parse", "FETCH_HEAD"]);
  });

  it("injects the token through env config for branch fetch", async () => {
    const envs: Array<NodeJS.ProcessEnv | undefined> = [];
    const checker = new WorkspaceChecker(async (_args, _cwd, env) => {
      envs.push(env);
      return "c".repeat(40);
    }, () => "test-token");
    await checker.fetchCommit(branchSource, "/safe/repo");
    expect(envs[0]?.GIT_CONFIG_VALUE_0).toBe("Authorization: Bearer test-token");
  });
});
```

- [ ] **Step 2: Run checker test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/WorkspaceChecker.test.ts
```

Expected: FAIL with `checker.fetchCommit is not a function`.

- [ ] **Step 3: Write failing tests for worktree preparation**

Create `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.test.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { describe, expect, it, vi } from "vitest";
import path from "node:path";
import type { GitSource } from "../../protocol/sessionOpenV2.js";
import type { WorkspacePaths } from "./resolveWorkspace.js";
import { WorkspaceWorktreeManager } from "./WorkspaceWorktreeManager.js";

const source: GitSource = {
  repoUrl: "https://github.com/acme/myrmecai.git",
  sourceBranch: "main",
  credentialRef: null,
};

const paths = (): WorkspacePaths => {
  const repoDir = path.join("/data", "sessions", "s1", "repos", "repo-key");
  return {
    workspacePath: path.join("/data", "sessions", "s1"),
    repoDir,
    gitDir: path.join(repoDir, "git"),
    baseWorktreePath: path.join(repoDir, "base"),
    agentWorktreePath: path.join(repoDir, "agent"),
    baseCommitSha: null,
    checkout: true,
  };
};

function manager(overrides: {
  exists?: (p: string) => Promise<boolean>;
  read?: (p: string) => Promise<string>;
  headSha?: string;
} = {}) {
  const commands: string[][] = [];
  const mkdirs: string[] = [];
  const removals: string[] = [];
  const writes: Array<[string, string]> = [];
  const worktrees = new Map<string, string>();
  const headSha = overrides.headSha ?? "d".repeat(40);
  const instance = new WorkspaceWorktreeManager(
    async (args) => {
      commands.push(args);
      if (args[0] === "rev-parse" && args[1] === "FETCH_HEAD") return headSha;
      if (args[0] === "rev-parse" && args[1] === "HEAD") return headSha;
      if (args[0] === "worktree" && args[1] === "list") {
        return [...worktrees.entries()].map(([p, sha]) => `worktree ${p}\nHEAD ${sha}\ndetached\n`).join("\n");
      }
      if (args[0] === "worktree" && args[1] === "add") {
        worktrees.set(args[3], args[4]);
      }
      return "";
    },
    async (p) => { mkdirs.push(p); },
    async (p) => overrides.exists?.(p) ?? false,
    async (p) => overrides.read?.(p) ?? "",
    async (p, value) => { writes.push([p, value]); },
    async (p) => { removals.push(p); worktrees.delete(p); },
  );
  return { instance, commands, mkdirs, removals, writes };
}

describe("WorkspaceWorktreeManager.prepare", () => {
  it("initializes bare metadata, fetches the concrete SHA, and adds two detached worktrees", async () => {
    const { instance, commands, mkdirs, writes } = manager();
    const sha = await instance.prepare(source, paths());
    expect(sha).toBe("d".repeat(40));
    expect(mkdirs).toContain(path.join("/data", "sessions", "s1", "repos", "repo-key"));
    expect(commands).toContainEqual(["init", "--bare", path.join("/data", "sessions", "s1", "repos", "repo-key", "git")]);
    expect(commands).toContainEqual(["fetch", "--depth=1", source.repoUrl, "main"]);
    expect(commands).toContainEqual(["rev-parse", "FETCH_HEAD"]);
    expect(commands).toContainEqual(["worktree", "add", "--detach", path.join("/data", "sessions", "s1", "repos", "repo-key", "base"), "d".repeat(40)]);
    expect(commands).toContainEqual(["worktree", "add", "--detach", path.join("/data", "sessions", "s1", "repos", "repo-key", "agent"), "d".repeat(40)]);
    expect(writes).toContainEqual([path.join("/data", "sessions", "s1", "repos", "repo-key", "base-commit"), "d".repeat(40)]);
  });

  it("reuses healthy worktrees at the stored SHA without re-adding them", async () => {
    const p = paths();
    p.baseCommitSha = "d".repeat(40);
    const { instance, commands } = manager({
      exists: async (value) => value === p.gitDir
        || value === p.baseWorktreePath
        || value === p.agentWorktreePath
        || value.endsWith("base-commit"),
      read: async () => "d".repeat(40),
    });
    const sha = await instance.prepare(source, p);
    expect(sha).toBe("d".repeat(40));
    expect(commands.some((c) => c[0] === "fetch")).toBe(false);
    expect(commands.some((c) => c[0] === "worktree" && c[1] === "add")).toBe(false);
    expect(commands).toContainEqual(["worktree", "prune"]);
  });
});

describe("WorkspaceWorktreeManager.resetAgentFromBase", () => {
  it("prunes, removes, and recreates the agent worktree from the new base HEAD", async () => {
    const p = paths();
    const { instance, commands, removals } = manager({
      exists: async (value) => value === p.agentWorktreePath,
    });
    await instance.resetAgentFromBase(p);
    expect(removals).toContain(p.agentWorktreePath);
    expect(commands).toContainEqual(["rev-parse", "HEAD"]);
    expect(commands).toContainEqual(["worktree", "add", "--detach", p.agentWorktreePath, "d".repeat(40)]);
  });
});
```

- [ ] **Step 4: Run worktree-manager test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/WorkspaceWorktreeManager.test.ts
```

Expected: FAIL with module not found for `./WorkspaceWorktreeManager.js`.

- [ ] **Step 5: Add `WorkspaceChecker.fetchCommit`**

Add this public method to `WorkspaceChecker` in `agent-sdk/src/agent/workspace/WorkspaceChecker.ts`:

```ts
  /** Fetch and resolve the concrete base commit into an existing bare metadata dir. */
  async fetchCommit(source: GitSource, cwd: string): Promise<string> {
    const env = this.envFor(this.resolveToken(source.credentialRef));
    if (source.sourceBaseCommit !== undefined && source.sourceBaseCommit !== null) {
      await this.git(
        ["fetch", "--depth=1", this.urlFor(source.repoUrl), source.sourceBaseCommit],
        cwd,
        env,
      );
      return source.sourceBaseCommit;
    }
    await this.git(
      ["fetch", "--depth=1", this.urlFor(source.repoUrl), source.sourceBranch],
      cwd,
      env,
    );
    return (await this.git(["rev-parse", "FETCH_HEAD"], cwd, env)).trim();
  }
```

Keep `ensure` and `envFor` unchanged.

- [ ] **Step 6: Implement `WorkspaceWorktreeManager`**

Create `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import path from "node:path";
import * as fs from "node:fs/promises";
import type { GitSource } from "../../protocol/sessionOpenV2.js";
import { WorkspaceChecker, type GitExec, type MakeDirectory } from "./WorkspaceChecker.js";
import type { WorkspacePaths } from "./resolveWorkspace.js";

export type PathExists = (p: string) => Promise<boolean>;
export type ReadText = (p: string) => Promise<string>;
export type WriteText = (p: string, value: string) => Promise<void>;
export type RemovePath = (p: string) => Promise<void>;

export class WorkspaceWorktreeManager {
  constructor(
    private readonly git: GitExec,
    private readonly makeDirectory: MakeDirectory,
    private readonly pathExists: PathExists,
    private readonly readText: ReadText,
    private readonly writeText: WriteText,
    private readonly removePath: RemovePath,
  ) {}

  static forRuntime(
    git: GitExec,
    makeDirectory: MakeDirectory,
  ): WorkspaceWorktreeManager {
    return new WorkspaceWorktreeManager(
      git,
      makeDirectory,
      async (p) => fs.stat(p).then(() => true, () => false),
      (p) => fs.readFile(p, "utf8"),
      (p, value) => fs.writeFile(p, value, "utf8"),
      (p) => fs.rm(p, { recursive: true, force: true }),
    );
  }

  async prepare(source: GitSource, paths: WorkspacePaths): Promise<string> {
    const required = [paths.repoDir, paths.gitDir, paths.baseWorktreePath, paths.agentWorktreePath];
    if (required.some((p) => p === undefined)) {
      throw new Error("workspace paths are incomplete");
    }
    const repoDir = paths.repoDir!;
    const gitDir = paths.gitDir!;
    const base = paths.baseWorktreePath!;
    const agent = paths.agentWorktreePath!;
    await this.makeDirectory(repoDir);
    const marker = path.join(repoDir, "base-commit");
    const bareExists = await this.pathExists(gitDir);

    if (bareExists && await this.pathExists(base) && await this.pathExists(agent)) {
      const stored = (await this.readText(marker).catch(() => "")).trim();
      const expected = paths.baseCommitSha ?? stored;
      if (stored !== "" && (expected === null || stored === expected)) {
        await this.git(["worktree", "prune"], gitDir);
        return stored;
      }
    }

    if (!bareExists) await this.git(["init", "--bare", gitDir], repoDir);
    const checker = new WorkspaceChecker(this.git);
    const sha = await checker.fetchCommit(source, gitDir);
    await this.git(["worktree", "prune"], gitDir);
    if (await this.pathExists(base)) await this.removePath(base);
    if (await this.pathExists(agent)) await this.removePath(agent);
    await this.git(["worktree", "add", "--detach", base, sha], gitDir);
    await this.git(["worktree", "add", "--detach", agent, sha], gitDir);
    await this.writeText(marker, sha);
    return sha;
  }

  async resetAgentFromBase(paths: WorkspacePaths): Promise<void> {
    const gitDir = paths.gitDir;
    const base = paths.baseWorktreePath;
    const agent = paths.agentWorktreePath;
    if (!gitDir || !base || !agent) throw new Error("workspace paths are incomplete");
    await this.git(["worktree", "prune"], gitDir);
    const sha = (await this.git(["rev-parse", "HEAD"], base)).trim();
    if (await this.pathExists(agent)) await this.removePath(agent);
    await this.git(["worktree", "add", "--detach", agent, sha], gitDir);
  }
}
```

The complete code block above is ESM: it uses a top-level `import * as fs from "node:fs/promises";`, not `require`. The `forRuntime` factory is kept for callers that only want to inject `GitExec` and `MakeDirectory`; `Agent.init()` uses the full constructor with explicit filesystem seams.

- [ ] **Step 7: Wire `Agent.init()` to the manager**

In `agent-sdk/src/agent/agent.ts`, add imports:

```ts
import { WorkspaceWorktreeManager } from "./workspace/WorkspaceWorktreeManager.js";
import { defaultGitExec } from "./workspace/WorkspaceChecker.js";
import { rm, stat, readFile, writeFile } from "node:fs/promises";
```

Replace the checkout block in `init()` with one complete block. It resolves the sealed workspace token once, binds it into a `GitExec` through Git env config only, and passes that executor to `WorkspaceWorktreeManager`:

```ts
    if (paths.checkout
      && sessionData.workspace.kind === "git"
      && paths.baseWorktreePath
      && paths.agentWorktreePath) {
      const resolver = createSecretResolver(sessionData, sessionId, this.config.psk);
      const token = resolver?.(sessionData.workspace.source.credentialRef);
      const tokenEnv = token === undefined || token === ""
        ? undefined
        : {
            GIT_TERMINAL_PROMPT: "0",
            GIT_CONFIG_COUNT: "1",
            GIT_CONFIG_KEY_0: "http.extraHeader",
            GIT_CONFIG_VALUE_0: `Authorization: Bearer ${token}`,
          };
      const gitExec: typeof defaultGitExec = tokenEnv === undefined
        ? defaultGitExec
        : (args, cwd) => defaultGitExec(args, cwd, tokenEnv);
      const manager = new WorkspaceWorktreeManager(
        gitExec,
        async (p) => { await mkdir(p, { recursive: true }); },
        async (p) => stat(p).then(() => true, () => false),
        (p) => readFile(p, "utf8"),
        (p, value) => writeFile(p, value, "utf8"),
        (p) => rm(p, { recursive: true, force: true }),
      );
      const sha = await manager.prepare(sessionData.workspace.source, paths);
      paths.baseCommitSha = sha;
    }
```

Remove the old `WorkspaceChecker` construction in `init()` but keep `createSecretResolver` imported and used by `createSessionContext`. `WorkspaceChecker.fetchCommit` uses its default token resolver (undefined), while the bound executor injects `tokenEnv` on every git call. Tokens remain only in the environment object; no command argument, URL, log, or error contains them.

- [ ] **Step 8: Run focused SDK tests**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/WorkspaceChecker.test.ts src/agent/workspace/WorkspaceWorktreeManager.test.ts src/agent/workspace/resolveWorkspace.test.ts
```

Expected: PASS. The reuse test's `exists` mock returns true only for `gitDir`, `base`, `agent`, and the marker; the reset test returns true only for the existing `agent` directory. Do not weaken the production reuse or removal checks.

- [ ] **Step 9: Run SDK typecheck**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm run typecheck
```

Expected: PASS with no TypeScript errors.

- [ ] **Step 10: Commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
git add src/agent/workspace/WorkspaceWorktreeManager.ts src/agent/workspace/WorkspaceWorktreeManager.test.ts src/agent/workspace/WorkspaceChecker.ts src/agent/workspace/WorkspaceChecker.test.ts src/agent/agent.ts
git commit -m "feat: prepare paired agent and base worktrees" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Task 3: Implement live diff, CAS apply/undo, bounded review content, and commit gate

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorktreeReviewService.ts`
- Create: `agent-sdk/src/agent/workspace/WorktreeReviewService.test.ts`
- Modify: `agent-sdk/src/agent/runtime/backend.ts`
- Modify: `agent-sdk/src/agent/execution/SessionContext.ts`
- Modify: `agent-sdk/src/agent/tools/gitTools.ts`
- Create: `agent-sdk/src/agent/tools/gitTools.test.ts`
- Test: `agent-sdk/src/agent/workspace/WorktreeReviewService.test.ts`
- Test: `agent-sdk/src/agent/tools/gitTools.test.ts`

**Interfaces:**
- Consumes: `WorktreePathGuard`, `ReviewItem`, `ReviewListSnapshot`, `ReviewFileSnapshot`, `ReviewMutationResult`, `casTokenFor`, `ReviewStaleError`, `ReviewForbiddenError` from Tasks 1–2.
- Produces:
  - `WorktreeReviewService.list(): Promise<ReviewListSnapshot>`.
  - `WorktreeReviewService.file(relativePath: string): Promise<ReviewFileSnapshot>`.
  - `WorktreeReviewService.apply(tokens: ReviewCasToken[]): Promise<ReviewMutationResult>`.
  - `WorktreeReviewService.undo(tokens: ReviewCasToken[]): Promise<ReviewMutationResult>`.
  - The existing `git_commit` tool uses `WorktreeReviewService.list()` as its SDK-internal commit gate.

- [ ] **Step 1: Write the failing live-diff and apply/undo tests**

Create `agent-sdk/src/agent/workspace/WorktreeReviewService.test.ts` with an in-memory file-system seam:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { describe, expect, it } from "vitest";
import { createHash } from "node:crypto";
import path from "node:path";
import { ReviewStaleError } from "./WorktreeReviewErrors.js";
import { WorktreeReviewService } from "./WorktreeReviewService.js";
import type { ReviewCasToken } from "./WorktreeReviewTypes.js";

interface Vfs {
  base: Map<string, Buffer>;
  agent: Map<string, Buffer>;
}

function sha(bytes: Buffer): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function service(vfs: Vfs, maxBytes = 256 * 1024) {
  const roots = new Map([
    [process.platform === "win32" ? "C:\\base" : "/base", vfs.base],
    [process.platform === "win32" ? "C:\\agent" : "/agent", vfs.agent],
  ]);
  const paths = [...roots.keys()] as [string, string];
  return new WorktreeReviewService(
    {
      baseWorktreePath: paths[0],
      agentWorktreePath: paths[1],
      baseCommitSha: "head",
    },
    {
      listFiles: async (root) => [...(roots.get(root) ?? new Map<string, Buffer>()).keys()],
      isDirectory: async () => false,
      isSymlink: async () => false,
      readBytes: async (absolute) => {
        const root = paths.find((candidate) => absolute.startsWith(candidate + path.sep));
        const table = root === undefined ? undefined : roots.get(root);
        const relative = root === undefined ? "" : absolute.slice(root.length + 1).replace(/\\/g, "/");
        const value = table?.get(relative);
        if (value === undefined) throw Object.assign(new Error("ENOENT"), { code: "ENOENT" });
        return value;
      },
      writeBytesAtomic: async (root, relative, bytes) => {
        const table = roots.get(root);
        if (table === undefined) throw new Error("unknown root");
        if (bytes === null) table.delete(relative);
        else table.set(relative, Buffer.from(bytes));
      },
      maxBytes,
    },
  );
}

describe("WorktreeReviewService", () => {
  it("reports added, modified, and deleted live review items", async () => {
    const vfs: Vfs = {
      base: new Map([["same.txt", Buffer.from("same")], ["modified.txt", Buffer.from("base")], ["deleted.txt", Buffer.from("gone")]]),
      agent: new Map([["same.txt", Buffer.from("same")], ["modified.txt", Buffer.from("agent")], ["added.txt", Buffer.from("new")]]),
    };
    const result = await service(vfs).list();
    expect(result.supported).toBe(true);
    expect(result.items.map((i) => [i.path, i.kind])).toEqual([
      ["added.txt", "ADDED"], ["deleted.txt", "DELETED"], ["modified.txt", "MODIFIED"],
    ]);
    const modified = result.items.find((i) => i.path === "modified.txt")!;
    expect(modified.baseHash).toBe(sha(Buffer.from("base")));
    expect(modified.agentHash).toBe(sha(Buffer.from("agent")));
  });

  it("uses content hashes, not mtime or size, as the correctness decision", async () => {
    const vfs: Vfs = {
      base: new Map([["a.txt", Buffer.from("equal")]]),
      agent: new Map([["a.txt", Buffer.from("equal")]]),
    };
    const result = await service(vfs).list();
    expect(result.items).toEqual([]);
  });

  it("rejects .git, build output, and swap files", async () => {
    const vfs: Vfs = {
      base: new Map(),
      agent: new Map([[".git/config", Buffer.from("x")], ["node_modules/a.js", Buffer.from("x")], ["dist/a.js", Buffer.from("x")], ["a.swp", Buffer.from("x")]]),
    };
    expect((await service(vfs).list()).items).toEqual([]);
  });

  it("applies exact agent bytes into base and removes the item from the live diff", async () => {
    const vfs: Vfs = {
      base: new Map([["a.txt", Buffer.from("base")]]),
      agent: new Map([["a.txt", Buffer.from("agent")], ["new.bin", Buffer.from([1, 0, 2])]]),
    };
    const svc = service(vfs);
    const tokens = (await svc.list()).items.map((i): ReviewCasToken => ({
      path: i.path, baseHash: i.baseHash, agentHash: i.agentHash, casToken: i.casToken,
    }));
    const result = await svc.apply(tokens);
    expect(result.applied.sort()).toEqual(["a.txt", "new.bin"]);
    expect(vfs.base.get("a.txt")?.toString()).toBe("agent");
    expect(vfs.base.get("new.bin")).toEqual(Buffer.from([1, 0, 2]));
    expect(result.remaining).toEqual([]);
    expect(result.commitAllowed).toBe(true);
  });

  it("undoes from base into agent, deleting agent-side additions", async () => {
    const vfs: Vfs = {
      base: new Map([["a.txt", Buffer.from("base")]]),
      agent: new Map([["a.txt", Buffer.from("agent")], ["new.txt", Buffer.from("new")]]),
    };
    const svc = service(vfs);
    const tokens = (await svc.list()).items.map((i): ReviewCasToken => ({
      path: i.path, baseHash: i.baseHash, agentHash: i.agentHash, casToken: i.casToken,
    }));
    const result = await svc.undo(tokens);
    expect(result.undone.sort()).toEqual(["a.txt", "new.txt"]);
    expect(vfs.agent.get("a.txt")?.toString()).toBe("base");
    expect(vfs.agent.has("new.txt")).toBe(false);
    expect(result.remaining).toEqual([]);
  });

  it("rejects a stale CAS token and returns current items", async () => {
    const vfs: Vfs = {
      base: new Map([["a.txt", Buffer.from("base")]]),
      agent: new Map([["a.txt", Buffer.from("agent")]]),
    };
    const svc = service(vfs);
    const stale: ReviewCasToken = { path: "a.txt", baseHash: "old", agentHash: "old", casToken: "a.txt:old:old" };
    await expect(svc.apply([stale])).rejects.toBeInstanceOf(ReviewStaleError);
  });

  it("returns a bounded side-by-side snapshot and unified diff for text", async () => {
    const vfs: Vfs = {
      base: new Map([["a.txt", Buffer.from("one\ntwo\n")]]),
      agent: new Map([["a.txt", Buffer.from("one\nTWO\n")]]),
    };
    const result = await service(vfs, 1024).file("a.txt");
    expect(result.baseContent).toBe("one\ntwo\n");
    expect(result.agentContent).toBe("one\nTWO\n");
    expect(result.diff).toContain("-two");
    expect(result.diff).toContain("+TWO");
    expect(result.isBinary).toBe(false);
  });

  it("reports binary review files without text", async () => {
    const vfs: Vfs = {
      base: new Map([["a.bin", Buffer.from([1, 0, 2])]]),
      agent: new Map([["a.bin", Buffer.from([1, 0, 3])]]),
    };
    const result = await service(vfs).file("a.bin");
    expect(result.isBinary).toBe(true);
    expect(result.baseContent).toBeNull();
    expect(result.agentContent).toBeNull();
  });

  it("list reports the pending items the SDK commit gate uses", async () => {
    const vfs: Vfs = { base: new Map(), agent: new Map([["a.txt", Buffer.from("x")]]) };
    const result = await service(vfs).list();
    expect(result.items.map((item) => item.path)).toEqual(["a.txt"]);
    expect(result.items.length > 0).toBe(true);
  });
});
```

- [ ] **Step 2: Run review-service test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/WorktreeReviewService.test.ts
```

Expected: FAIL with module not found for `./WorktreeReviewService.js`.

- [ ] **Step 3: Write a failing git commit gate test**

Create `agent-sdk/src/agent/tools/gitTools.test.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { describe, expect, it, vi } from "vitest";
import { createGitTools } from "./gitTools.js";
import type { ReviewListSnapshot } from "../workspace/WorktreeReviewTypes.js";

vi.mock("../workspace/gitExec.js", () => ({
  git: vi.fn(async () => ""),
}));

function reviewService(items: ReviewListSnapshot["items"]) {
  return {
    list: vi.fn(async (): Promise<ReviewListSnapshot> => ({
      supported: true,
      items,
      baseCommitSha: "head",
    })),
  };
}

describe("git_commit review gate", () => {
  it("refuses to commit while live review items remain", async () => {
    const service = reviewService([{
      path: "a.ts",
      kind: "MODIFIED",
      baseHash: "b",
      agentHash: "a",
      baseSizeBytes: 1,
      agentSizeBytes: 1,
      isBinary: false,
      casToken: "a.ts:b:a",
    }]);
    const [createBranch, commit, push] = createGitTools({
      checkoutPath: "/agent",
      reviewService: service,
    });
    expect(createBranch.name).toBe("git_create_branch");
    expect(push.name).toBe("git_push");
    const result = await commit.invoke({ message: "feat: unsafe" });
    expect(result).toContain("Apply or undo pending files first.");
    expect(service.list).toHaveBeenCalledOnce();
  });

  it("allows the existing commit tool when the live diff is empty", async () => {
    const service = reviewService([]);
    const [, commit] = createGitTools({ checkoutPath: "/agent", reviewService: service });
    const result = await commit.invoke({ message: "feat: gate clear" });
    expect(result).toContain("Nothing to commit (working tree clean)");
    expect(service.list).toHaveBeenCalledOnce();
  });
});
```

- [ ] **Step 4: Run git-tools test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/tools/gitTools.test.ts
```

Expected: FAIL to compile before `GitToolsDeps.reviewService` exists, then fail behaviorally because the mocked clean status returns `"Nothing to commit (working tree clean)"`.

- [ ] **Step 5: Implement `WorktreeReviewService`**

Create `agent-sdk/src/agent/workspace/WorktreeReviewService.ts` with exact imports, interfaces, and methods:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { createHash } from "node:crypto";
import path from "node:path";
import { stat, readdir, readFile, writeFile, rename, mkdir, rm, realpath, lstat } from "node:fs/promises";
import { WorktreePathGuard } from "./WorktreePathGuard.js";
import { ReviewForbiddenError, ReviewStaleError } from "./WorktreeReviewErrors.js";
import {
  casTokenFor,
  type ReviewCasToken,
  type ReviewFileSnapshot,
  type ReviewItem,
  type ReviewListSnapshot,
  type ReviewMutationResult,
} from "./WorktreeReviewTypes.js";

export interface ReviewWorktreePaths {
  baseWorktreePath: string;
  agentWorktreePath: string;
  baseCommitSha: string | null;
}

export interface ReviewFs {
  listFiles(root: string): Promise<string[]>;
  isDirectory(absolute: string): Promise<boolean>;
  isSymlink(absolute: string): Promise<boolean>;
  readBytes(absolute: string): Promise<Buffer>;
  writeBytesAtomic(root: string, relative: string, bytes: Buffer | null): Promise<void>;
  maxBytes: number;
}

const REVIEW_TEXT_LIMIT = 256 * 1024;

export class WorktreeReviewService {
  private readonly guard = new WorktreePathGuard();

  constructor(
    private readonly paths: ReviewWorktreePaths,
    private readonly fs: ReviewFs = defaultReviewFs(),
  ) {}

  async list(): Promise<ReviewListSnapshot> {
    const [basePaths, agentPaths] = await Promise.all([
      this.fs.listFiles(this.paths.baseWorktreePath),
      this.fs.listFiles(this.paths.agentWorktreePath),
    ]);
    const candidates = [...new Set([...basePaths, ...agentPaths])]
      .filter((p) => !this.guard.isDenied(p) && !p.split("/").includes(".."))
      .sort();
    const items: ReviewItem[] = [];
    for (const relative of candidates) {
      if (await this.fs.isSymlink(path.join(this.paths.baseWorktreePath, relative))
        || await this.fs.isSymlink(path.join(this.paths.agentWorktreePath, relative))) {
        continue;
      }
      const [baseBytes, agentBytes] = await Promise.all([
        this.readMaybe(this.paths.baseWorktreePath, relative),
        this.readMaybe(this.paths.agentWorktreePath, relative),
      ]);
      const baseHash = baseBytes === null ? null : sha256(baseBytes);
      const agentHash = agentBytes === null ? null : sha256(agentBytes);
      if (baseHash === agentHash) continue;
      const kind = baseBytes === null ? "ADDED" : agentBytes === null ? "DELETED" : "MODIFIED";
      const isBinary = isBinaryBytes(baseBytes ?? agentBytes ?? Buffer.alloc(0));
      items.push({
        path: relative,
        kind,
        baseHash,
        agentHash,
        baseSizeBytes: baseBytes?.length ?? null,
        agentSizeBytes: agentBytes?.length ?? null,
        isBinary,
        casToken: casTokenFor(relative, baseHash, agentHash),
      });
    }
    return { supported: true, items, baseCommitSha: this.paths.baseCommitSha };
  }

  async file(relativePath: string): Promise<ReviewFileSnapshot> {
    const item = await this.itemFor(relativePath);
    const baseBytes = await this.readMaybe(this.paths.baseWorktreePath, relativePath);
    const agentBytes = await this.readMaybe(this.paths.agentWorktreePath, relativePath);
    const isBinary = isBinaryBytes(baseBytes ?? agentBytes ?? Buffer.alloc(0));
    const limit = this.fs.maxBytes;
    const truncated = (baseBytes?.length ?? 0) > limit || (agentBytes?.length ?? 0) > limit;
    const baseContent = isBinary || baseBytes === null ? null : baseBytes.subarray(0, limit).toString("utf8");
    const agentContent = isBinary || agentBytes === null ? null : agentBytes.subarray(0, limit).toString("utf8");
    return {
      path: relativePath,
      kind: item.kind,
      baseHash: item.baseHash,
      agentHash: item.agentHash,
      baseContent,
      agentContent,
      diff: isBinary ? "" : unifiedDiff(relativePath, baseContent ?? "", agentContent ?? ""),
      isBinary,
      truncated,
      sizeBytes: Math.max(baseBytes?.length ?? 0, agentBytes?.length ?? 0),
    };
  }

  async apply(tokens: ReviewCasToken[]): Promise<ReviewMutationResult> {
    return this.mutate(tokens, "apply");
  }

  async undo(tokens: ReviewCasToken[]): Promise<ReviewMutationResult> {
    return this.mutate(tokens, "undo");
  }

  private async mutate(
    tokens: ReviewCasToken[],
    mode: "apply" | "undo",
  ): Promise<ReviewMutationResult> {
    if (tokens.length === 0) throw new ReviewForbiddenError("no review tokens supplied");
    const seen = new Set<string>();
    for (const token of tokens) {
      if (seen.has(token.path)) throw new ReviewForbiddenError("duplicate review path");
      seen.add(token.path);
      await this.guard.resolve(this.paths.baseWorktreePath, token.path);
      await this.guard.resolve(this.paths.agentWorktreePath, token.path);
      if (token.casToken !== casTokenFor(token.path, token.baseHash, token.agentHash)) {
        throw new ReviewStaleError("Review token is stale", (await this.list()).items);
      }
    }
    const current = (await this.list()).items;
    const byPath = new Map(current.map((item) => [item.path, item]));
    for (const token of tokens) {
      const item = byPath.get(token.path);
      if (item === undefined
        || item.baseHash !== token.baseHash
        || item.agentHash !== token.agentHash
        || item.casToken !== token.casToken) {
        throw new ReviewStaleError("Review token is stale", current);
      }
    }
    for (const token of tokens) {
      const sourceRoot = mode === "apply" ? this.paths.agentWorktreePath : this.paths.baseWorktreePath;
      const destinationRoot = mode === "apply" ? this.paths.baseWorktreePath : this.paths.agentWorktreePath;
      const bytes = await this.readMaybe(sourceRoot, token.path);
      await this.fs.writeBytesAtomic(destinationRoot, token.path, bytes);
    }
    const remaining = (await this.list()).items;
    return {
      applied: mode === "apply" ? tokens.map((t) => t.path) : [],
      undone: mode === "undo" ? tokens.map((t) => t.path) : [],
      remaining,
      commitAllowed: remaining.length === 0,
    };
  }

  private async itemFor(relativePath: string): Promise<ReviewItem> {
    await this.guard.resolve(this.paths.baseWorktreePath, relativePath);
    await this.guard.resolve(this.paths.agentWorktreePath, relativePath);
    const item = (await this.list()).items.find((i) => i.path === relativePath);
    if (item === undefined) throw new ReviewForbiddenError("path has no live review item");
    return item;
  }

  private async readMaybe(root: string, relative: string): Promise<Buffer | null> {
    try {
      return await this.fs.readBytes(path.join(root, ...relative.split("/")));
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code === "ENOENT") return null;
      throw err;
    }
  }
}

function sha256(bytes: Buffer): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function isBinaryBytes(bytes: Buffer): boolean {
  return bytes.subarray(0, 8000).includes(0);
}

function unifiedDiff(filePath: string, base: string, agent: string): string {
  const a = base.split("\n");
  const b = agent.split("\n");
  const lines = [`--- a/${filePath}`, `+++ b/${filePath}`, "@@"];
  const max = Math.max(a.length, b.length);
  for (let i = 0; i < max; i++) {
    if (a[i] === b[i]) lines.push(` ${a[i] ?? ""}`);
    else {
      if (a[i] !== undefined) lines.push(`-${a[i]}`);
      if (b[i] !== undefined) lines.push(`+${b[i]}`);
    }
  }
  return lines.join("\n");
}

function defaultReviewFs(): ReviewFs {
  return {
    listFiles: async (root) => {
      const out: string[] = [];
      const visit = async (relative: string): Promise<void> => {
        const absolute = path.join(root, relative);
        const entries = await readdir(absolute, { withFileTypes: true }).catch(() => []);
        for (const entry of entries) {
          const child = relative === "" ? entry.name : `${relative}/${entry.name}`;
          if (entry.name === ".git") continue;
          if (entry.isDirectory()) await visit(child);
          else out.push(child.replace(/\\/g, "/"));
        }
      };
      await visit("");
      return out;
    },
    isDirectory: async (absolute) => stat(absolute).then((s) => s.isDirectory(), () => false),
    isSymlink: async (absolute) => lstat(absolute).then((s) => s.isSymbolicLink(), () => false),
    readBytes: (absolute) => readFile(absolute),
    writeBytesAtomic: async (root, relative, bytes) => {
      const destination = path.join(root, ...relative.split("/"));
      if (bytes === null) {
        await rm(destination, { force: true });
        return;
      }
      await mkdir(path.dirname(destination), { recursive: true });
      const temp = `${destination}.review-${process.pid}-${Date.now()}.tmp`;
      await writeFile(temp, bytes);
      try {
        await rename(temp, destination);
      } catch (err) {
        await rm(temp, { force: true });
        throw err;
      }
      const realRoot = await realpath(root);
      const resolved = await realpath(destination).catch(() => destination);
      const rel = path.relative(realRoot, resolved);
      if (rel.startsWith("..") || path.isAbsolute(rel)) {
        throw new ReviewForbiddenError("path escapes workspace root");
      }
    },
    maxBytes: REVIEW_TEXT_LIMIT,
  };
}
```

Task 1's `WorktreePathGuard.resolve` already handles `ENOENT` for `ADDED`/`DELETED` paths by checking the lexical parent with realpath containment. Task 3 adds the focused test below; no second production change is needed.

- [ ] **Step 6: Add the absent-path regression test**

Add to `WorktreePathGuard.test.ts`:

```ts
  it("allows an absent safe path and rejects an absent lexical escape", async () => {
    const missing = path.join(root, "new", "file.txt");
    const guard = new WorktreePathGuard(async (absolute) => {
      if (absolute === root || absolute === path.dirname(missing)) return absolute;
      throw Object.assign(new Error("ENOENT"), { code: "ENOENT" });
    });
    await expect(guard.resolve(root, "new/file.txt")).resolves.toBe(missing);
    await expect(guard.resolve(root, "../outside/file.txt")).rejects.toBeInstanceOf(ReviewForbiddenError);
  });
```

- [ ] **Step 7: Add commit gate to `createGitTools`**

In `agent-sdk/src/agent/tools/gitTools.ts`, add:

```ts
import type { WorktreeReviewService } from "../workspace/WorktreeReviewService.js";
```

Extend the interface so `reviewService` is required. Every `createGitTools` caller in `SessionContext` must pass the review service; if a session has no paired worktrees, pass a harmless service whose `list()` returns `{ supported: false, items: [], baseCommitSha: null }`. This prevents the commit tool from falling through to the removed legacy commit behavior when no service is supplied:

```ts
export interface GitToolsDeps {
  checkoutPath: string;
  remoteUrl?: string;
  reviewService: Pick<WorktreeReviewService, "list">;
}
```

At the top of the `gitCommit` tool callback, before `git status`:

```ts
      const pending = (await deps.reviewService.list()).items;
      if (pending.length > 0) {
        return `Commit blocked: Apply or undo pending files first.\n${
          pending.map((item) => `- ${item.path}`).join("\n")
        }`;
      }

```

Keep the legacy `git status`/`git add`/`git commit` body after the pending-items gate; leave `git_create_branch` and `git_push` unchanged. This blocks commits while review items are pending and allows the existing commit tool when the live diff is empty. `reviewService` is required so the gate cannot be bypassed.

- [ ] **Step 8: Root the agent backend/cwd at `agentWorktreePath` and inject the review service**

In `agent-sdk/src/agent/runtime/backend.ts`, replace:

```ts
  const effectiveRoots = roots && roots.length > 0 ? roots : [paths.repoPath];
```

with:

```ts
  const effectiveRoots = roots && roots.length > 0
    ? roots
    : [paths.agentWorktreePath ?? paths.repoPath!];
```

In `agent-sdk/src/agent/execution/SessionContext.ts`, add imports:

```ts
import { WorktreeReviewService } from "../workspace/WorktreeReviewService.js";
```

Replace `const cwd = paths.repoPath ?? process.cwd();` with:

```ts
  const cwd = paths.agentWorktreePath ?? paths.repoPath ?? process.cwd();
```

Immediately before `buildMyrmecTools(...)`, create the review service:

```ts
  const reviewService = new WorktreeReviewService({
    baseWorktreePath: paths.baseWorktreePath ?? cwd,
    agentWorktreePath: paths.agentWorktreePath ?? cwd,
    baseCommitSha: paths.baseCommitSha ?? null,
  });
```

Add `reviewService: Pick<WorktreeReviewService, "list">` as a required parameter to `buildMyrmecTools`. Pass it into `createGitTools`:

```ts
  const gitTools = createGitTools({
    checkoutPath: cwd,
    reviewService,
  });
```

Use the same `reviewService` variable when calling `buildMyrmecTools(...)`:

```ts
  const myrmecTools = buildMyrmecTools(
    session.profile.tools,
    cwd,
    session.policy.commandTemplates,
    opts.engineApi
      ? { sessionId, client: opts.engineApi, visionOfCaller }
      : undefined,
    session.policy.commandPolicy != null,
    reviewService,
  );
```

Add the required parameter to the `buildMyrmecTools` signature. `WorktreeReviewService` is already imported as a value; use `Pick<WorktreeReviewService, "list">` without another import. For a session without paired worktrees, both roots are `cwd`, so `list()` reads the same bytes from each side and returns an empty live diff; the phase-one `gitCommit` callback still returns the explicit not-implemented message.

- [ ] **Step 9: Run focused SDK tests**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/agent/workspace/WorktreePathGuard.test.ts src/agent/workspace/WorktreeReviewService.test.ts src/agent/tools/gitTools.test.ts
```

Expected: PASS with path guard, review service, and commit gate tests.

- [ ] **Step 10: Run SDK typecheck**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm run typecheck
```

Expected: PASS.

- [ ] **Step 11: Commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
git add src/agent/workspace/WorktreeReviewService.ts src/agent/workspace/WorktreeReviewService.test.ts src/agent/workspace/WorktreePathGuard.ts src/agent/workspace/WorktreePathGuard.test.ts src/agent/runtime/backend.ts src/agent/execution/SessionContext.ts src/agent/tools/gitTools.ts src/agent/tools/gitTools.test.ts
git commit -m "feat: add live worktree review and commit gate" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Task 4: Wire SDK review interaction actions

**Files:**
- Modify: `agent-sdk/src/protocol/common.ts`
- Modify: `agent-sdk/src/protocol/agentFrames.ts`
- Create: `agent-sdk/src/protocol/agentFrames.test.ts`
- Modify: `agent-sdk/src/agent/agent.ts`
- Test: `agent-sdk/src/protocol/agentFrames.test.ts`
- Test: `agent-sdk/src/agent/workspace/WorktreeReviewService.test.ts`

**Interfaces:**
- Consumes: `WorktreeReviewService`, `ReviewCasToken`, `ReviewStaleError`, `ReviewForbiddenError`, `MessageType`, `InteractionRequestPayload`.
- Produces: SDK handles actions `workspace.review.list`, `workspace.review.file`, `workspace.review.apply`, and `workspace.review.undo`; every response echoes `replyTo`, `action`, `requestId`, `ok`, and either `result` or `error { code, message, details? }`.

- [ ] **Step 1: Write failing protocol action tests**

Create `agent-sdk/src/protocol/agentFrames.test.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { describe, expect, it } from "vitest";
import { interactionRequestPayloadSchema } from "./agentFrames.js";

describe("interactionRequestPayloadSchema review actions", () => {
  for (const action of [
    "workspace.review.list",
    "workspace.review.file",
    "workspace.review.apply",
    "workspace.review.undo",
  ]) {
    it(`accepts ${action}`, () => {
      expect(interactionRequestPayloadSchema.parse({ action, args: { requestId: "r1" } }).action).toBe(action);
    });
  }

  it("rejects an unknown review action", () => {
    expect(() => interactionRequestPayloadSchema.parse({ action: "workspace.review.unknown" })).toThrow();
  });
});
```

- [ ] **Step 2: Run protocol test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/protocol/agentFrames.test.ts
```

Expected: FAIL on the first review action because the enum does not include it.

- [ ] **Step 3: Add protocol constants and schema actions**

In `agent-sdk/src/protocol/common.ts` add to `MessageType` after `WORKSPACE_FILE`:

```ts
  WORKSPACE_REVIEW_LIST: "workspace.review.list",
  WORKSPACE_REVIEW_FILE: "workspace.review.file",
  WORKSPACE_REVIEW_APPLY: "workspace.review.apply",
  WORKSPACE_REVIEW_UNDO: "workspace.review.undo",
```

In `agent-sdk/src/protocol/agentFrames.ts`, replace the action enum with:

```ts
  action: z.enum([
    "status", "todos", "hold", "continue",
    "workspace.tree", "workspace.file",
    "workspace.review.list", "workspace.review.file",
    "workspace.review.apply", "workspace.review.undo",
  ]),
```

- [ ] **Step 4: Add review interaction handling to `Agent`**

In `agent-sdk/src/agent/agent.ts`, add imports:

```ts
import { WorktreeReviewService } from "./workspace/WorktreeReviewService.js";
import { ReviewForbiddenError, ReviewStaleError } from "./workspace/WorktreeReviewErrors.js";
import type { ReviewCasToken } from "./workspace/WorktreeReviewTypes.js";
```

Widen `handleInteraction` payload action to the `InteractionRequestPayload["action"]` type by importing that type from `./../protocol/agentFrames.js`:

```ts
import type {
  AgentFrame,
  ExecutionStartPayload,
  InteractionMessagePayload,
  InteractionRequestPayload,
} from "../protocol/agentFrames.js";
```

```ts
    payload: InteractionRequestPayload,
```

Replace the `workspace.tree`/`workspace.file` early-return block with:

```ts
    if (payload.action === "workspace.tree") {
      void this.answerWorkspaceTree(replyTo, payload.args ?? {});
      return;
    }
    if (payload.action === "workspace.file") {
      void this.answerWorkspaceFile(replyTo, payload.args ?? {});
      return;
    }
    if (payload.action.startsWith("workspace.review.")) {
      void this.answerWorkspaceReview(replyTo, payload.action, payload.args ?? {});
      return;
    }
```

Change `answerWorkspaceTree` and `answerWorkspaceFile` to use `this.context?.paths?.agentWorktreePath ?? this.context?.paths?.repoPath`.

Add this method to `Agent`:

```ts
  private async answerWorkspaceReview(
    replyTo: string,
    action: string,
    args: Record<string, unknown>,
  ): Promise<void> {
    const requestId = typeof args.requestId === "string" ? args.requestId : undefined;
    const meta = { replyTo, action, ...(requestId ? { requestId } : {}) };
    const paths = this.context?.paths;
    if (!paths?.baseWorktreePath || !paths.agentWorktreePath) {
      void this.channel.send(MessageType.INTERACTION_RESPONSE, {
        ...meta,
        ok: false,
        error: { code: "WORKSPACE_REVIEW_UNAVAILABLE", message: "Workspace review is not available" },
      });
      return;
    }
    const service = new WorktreeReviewService({
      baseWorktreePath: paths.baseWorktreePath,
      agentWorktreePath: paths.agentWorktreePath,
      baseCommitSha: paths.baseCommitSha ?? null,
    });
    try {
      let result: unknown;
      if (action === MessageType.WORKSPACE_REVIEW_LIST) result = await service.list();
      else if (action === MessageType.WORKSPACE_REVIEW_FILE) {
        const relativePath = typeof args.path === "string" ? args.path : "";
        result = await service.file(relativePath);
      } else if (action === MessageType.WORKSPACE_REVIEW_APPLY) {
        result = await service.apply(this.parseReviewTokens(args));
      } else if (action === MessageType.WORKSPACE_REVIEW_UNDO) {
        result = await service.undo(this.parseReviewTokens(args));
      } else {
        throw new ReviewForbiddenError("unsupported review action");
      }
      void this.channel.send(MessageType.INTERACTION_RESPONSE, { ...meta, ok: true, result });
    } catch (err) {
      const code = err instanceof ReviewStaleError || err instanceof ReviewForbiddenError
        ? err.code
        : "WORKSPACE_REVIEW_FAILED";
      const message = err instanceof Error ? err.message : String(err);
      const details = err instanceof ReviewStaleError ? { current: err.current } : undefined;
      void this.channel.send(MessageType.INTERACTION_RESPONSE, {
        ...meta,
        ok: false,
        error: { code, message, ...(details ? { details } : {}) },
      });
    }
  }

  private parseReviewTokens(args: Record<string, unknown>): ReviewCasToken[] {
    const raw = args.tokens;
    if (!Array.isArray(raw) || raw.length === 0) {
      throw new ReviewForbiddenError("no review tokens supplied");
    }
    return raw.map((value) => {
      if (typeof value !== "object" || value === null) throw new ReviewForbiddenError("invalid review token");
      const token = value as Record<string, unknown>;
      if (typeof token.path !== "string"
        || typeof token.casToken !== "string"
        || (token.baseHash !== null && typeof token.baseHash !== "string")
        || (token.agentHash !== null && typeof token.agentHash !== "string")) {
        throw new ReviewForbiddenError("invalid review token");
      }
      return {
        path: token.path,
        casToken: token.casToken,
        baseHash: token.baseHash as string | null,
        agentHash: token.agentHash as string | null,
      };
    });
  }
```

Add `details?: unknown` to `interactionResponsePayloadSchema.error` in `agentFrames.ts` so stale CAS details survive validation:

```ts
  error: z.object({
    code: z.string(),
    message: z.string(),
    details: z.unknown().optional(),
  }).optional(),
```

- [ ] **Step 5: Run focused SDK tests**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test -- --run src/protocol/agentFrames.test.ts src/agent/workspace/WorktreeReviewService.test.ts
```

Expected: PASS.

- [ ] **Step 6: Run SDK typecheck and full tests**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm run typecheck
npm test
npm run build
```

Expected: PASS. Baseline is 139 tests plus new tests; no failures.

- [ ] **Step 7: Commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
git add src/protocol/common.ts src/protocol/agentFrames.ts src/protocol/agentFrames.test.ts src/agent/agent.ts
git commit -m "feat: expose worktree review interactions" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Task 5: Add Java REST commands and SSE frame routing

**Files:**
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/HostProtocol.java`
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/MessageType.java`
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/payload/InteractionResponsePayload.java`
- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_protocol/payload/InteractionResponsePayloadTest.java`
- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewCasToken.java`
- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewMutationRequest.java`
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/WorkspaceQueryService.java`
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java`
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/websocket/AgentChannelWebSocketHandler.java`
- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/workspace/WorkspaceQueryServiceTest.java`
- Create: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`
- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/workspace/WorkspaceQueryServiceTest.java`
- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`
- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_protocol/payload/InteractionResponsePayloadTest.java`

**Interfaces:**
- Consumes: `WorkspaceQueryService.send(...)`, `ExecutionCommandSender.sendInteractionRequest(...)`, `InteractionResponsePayload`, `MessageTransport.sendToUser(...)`, and `@conversationAccess.canView`.
- Produces:
  - REST `GET /api/v1/my-work/workspace/review?conversationId=...`.
  - REST `GET /api/v1/my-work/workspace/review/file?conversationId=...&path=...`.
  - REST `POST /api/v1/my-work/workspace/review/apply` and `/undo`.
  - Engine action constants `workspace.review.list`, `workspace.review.file`, `workspace.review.apply`, and `workspace.review.undo`.
  - SSE types `worktree.review.list`, `worktree.review.file`, `worktree.review.apply.result`, and `worktree.review.undo.result`.

- [ ] **Step 1: Add failing Java service tests**

Add to `WorkspaceQueryServiceTest.java` before the final `}`:

```java
    @Test
    void requestReviewListSendsListActionAndRequestId() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        UUID requestId = service.requestReviewList(conv);
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_REVIEW_LIST), captor.capture());
        assertEquals(requestId.toString(), captor.getValue().get("requestId"));
    }

    @Test
    void requestReviewFileValidatesPathAndSendsAction() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        UUID requestId = service.requestReviewFile(conv, "src/main.ts");
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_REVIEW_FILE), captor.capture());
        assertEquals("src/main.ts", captor.getValue().get("path"));
        assertEquals(requestId.toString(), captor.getValue().get("requestId"));
        assertThrows(BadRequestException.class, () -> service.requestReviewFile(conv, "../secret"));
    }

    @Test
    void requestApplyValidatesTokensAndSendsAction() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        UUID requestId = service.requestApply(conv, List.of(
                new ai.myrmec.engine.workspace.dto.ReviewCasToken("a.ts", "base", "agent", "a.ts:base:agent")));
        ArgumentCaptor<Map<String, Object>> captor = argsCaptor();
        verify(sender).sendInteractionRequest(eq(sess),
                eq(HostProtocol.WORKSPACE_ACTION_REVIEW_APPLY), captor.capture());
        assertEquals(requestId.toString(), captor.getValue().get("requestId"));
        assertThrows(BadRequestException.class, () -> service.requestApply(conv, List.of()));
    }

    @Test
    void requestApplyRejectsTraversalAndTooManyTokens() {
        UUID conv = UUID.randomUUID(), sess = UUID.randomUUID();
        liveSession(conv, sess);
        assertThrows(BadRequestException.class, () -> service.requestApply(conv, List.of(
                new ai.myrmec.engine.workspace.dto.ReviewCasToken("../secret", null, "agent", "x"))));
        List<ai.myrmec.engine.workspace.dto.ReviewCasToken> tooMany = java.util.stream.IntStream.range(0, 1001)
                .mapToObj(i -> new ai.myrmec.engine.workspace.dto.ReviewCasToken("a" + i, null, "h", "t"))
                .toList();
        assertThrows(BadRequestException.class, () -> service.requestApply(conv, tooMany));
    }
```

Add `import java.util.List;` to the test file.

- [ ] **Step 2: Run the Java service test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
.\mvnw.cmd -pl engine-core clean test '-Dtest=WorkspaceQueryServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL to compile because the review constants, DTO, and service methods are absent.

- [ ] **Step 3: Add failing controller test**

Create `MyWorkReviewControllerTest.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.mywork.MyWorkService;
import ai.myrmec.engine.workspace.WorkspaceQueryService;
import ai.myrmec.engine.workspace.dto.ReviewCasToken;
import ai.myrmec.engine.workspace.dto.ReviewMutationRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class MyWorkReviewControllerTest {

    @Test
    void reviewEndpointsReturnAcceptedWithRequestId() {
        WorkspaceQueryService query = mock(WorkspaceQueryService.class);
        MyWorkController controller = new MyWorkController(mock(MyWorkService.class), query);
        UUID conv = UUID.randomUUID();
        UUID listId = UUID.randomUUID();
        UUID applyId = UUID.randomUUID();
        when(query.requestReviewList(eq(conv))).thenReturn(listId);
        when(query.requestApply(eq(conv), eq(List.of(
                new ReviewCasToken("a.ts", "base", "agent", "a.ts:base:agent")))))
                .thenReturn(applyId);

        ResponseEntity<Map<String, Object>> list = controller.workspaceReviewList(conv);
        assertEquals(202, list.getStatusCode().value());
        assertEquals(listId.toString(), list.getBody().get("requestId"));

        ResponseEntity<Map<String, Object>> apply = controller.workspaceReviewApply(
                new ReviewMutationRequest(conv, List.of(
                        new ReviewCasToken("a.ts", "base", "agent", "a.ts:base:agent"))));
        assertEquals(202, apply.getStatusCode().value());
        assertEquals(applyId.toString(), apply.getBody().get("requestId"));
    }
}
```

- [ ] **Step 4: Run controller test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
.\mvnw.cmd -pl engine-core clean test '-Dtest=MyWorkReviewControllerTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL to compile because controller methods and DTO constructors are absent.

- [ ] **Step 5: Add failing payload details test**

Add to `InteractionResponsePayloadTest.java`:

```java
    @Test
    void deserializesStaleReviewErrorDetails() throws Exception {
        String json = """
                {
                  "replyTo": "msg-1",
                  "action": "workspace.review.apply",
                  "requestId": "request-1",
                  "ok": false,
                  "result": null,
                  "error": {
                    "code": "RESOURCE_IN_USE",
                    "message": "Review token is stale",
                    "details": {"current": [{"path": "a.ts"}]}
                  }
                }
                """;
        InteractionResponsePayload payload = new ObjectMapper()
                .readValue(json, InteractionResponsePayload.class);
        assertEquals("RESOURCE_IN_USE", payload.error().code());
        org.junit.jupiter.api.Assertions.assertNotNull(payload.error().details());
    }
```

Add a static import for `assertNotNull` or use the fully qualified reference shown.

- [ ] **Step 6: Run payload test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
.\mvnw.cmd -pl engine-core clean test '-Dtest=InteractionResponsePayloadTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL to compile because `ErrorDetail` has no `details()` accessor.

- [ ] **Step 7: Add Java constants**

In `HostProtocol.java`, add next to existing workspace action constants:

```java
    public static final String WORKSPACE_ACTION_REVIEW_LIST = "workspace.review.list";
    public static final String WORKSPACE_ACTION_REVIEW_FILE = "workspace.review.file";
    public static final String WORKSPACE_ACTION_REVIEW_APPLY = "workspace.review.apply";
    public static final String WORKSPACE_ACTION_REVIEW_UNDO = "workspace.review.undo";
```

In `MessageType.java`, add next to `WORKTREE_ERROR`:

```java
    /** Engine → UI SSE viewers. Current live review items. */
    public static final String WORKTREE_REVIEW_LIST = "worktree.review.list";
    /** Engine → UI SSE viewers. Bounded review content and diff. */
    public static final String WORKTREE_REVIEW_FILE = "worktree.review.file";
    /** Engine → UI SSE viewers. Result of applying review tokens. */
    public static final String WORKTREE_REVIEW_APPLY_RESULT = "worktree.review.apply.result";
    /** Engine → UI SSE viewers. Result of undoing review tokens. */
    public static final String WORKTREE_REVIEW_UNDO_RESULT = "worktree.review.undo.result";
```

- [ ] **Step 8: Add Java DTOs and details field**

Create `ReviewCasToken.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workspace.dto;

public record ReviewCasToken(
        String path,
        String baseHash,
        String agentHash,
        String casToken) {}
```

Create `ReviewMutationRequest.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workspace.dto;

import java.util.List;
import java.util.UUID;

public record ReviewMutationRequest(
        UUID conversationId,
        List<ReviewCasToken> tokens) {}
```

Change `InteractionResponsePayload.ErrorDetail` to:

```java
    public record ErrorDetail(String code, String message, Object details) {}
```

Add `import java.util.Map;` to `AgentChannelWebSocketHandler.java` only if the file does not already have it; it currently does. In `handleInteractionResponse`, replace `body.put("error", payload.error());` with:

```java
            if (payload.error() != null && "RESOURCE_IN_USE".equals(payload.error().code())) {
                body.put("errorCode", "RESOURCE_IN_USE");
            } else if (payload.error() != null && "FORBIDDEN".equals(payload.error().code())) {
                body.put("errorCode", "FORBIDDEN");
            }
            body.put("error", payload.error());
```

- [ ] **Step 9: Add service request methods**

In `WorkspaceQueryService.java`, add imports:

```java
import ai.myrmec.engine.workspace.dto.ReviewCasToken;
import java.util.ArrayList;
import java.util.List;
```

Add these public methods above `private UUID send(...)`:

```java
    public UUID requestReviewList(UUID conversationId) {
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_LIST, new LinkedHashMap<>());
    }

    public UUID requestReviewFile(UUID conversationId, String path) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("path", sanitizeFilePath(path));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_FILE, args);
    }

    public UUID requestApply(UUID conversationId, List<ReviewCasToken> tokens) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("tokens", validateTokens(tokens));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_APPLY, args);
    }

    public UUID requestUndo(UUID conversationId, List<ReviewCasToken> tokens) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("tokens", validateTokens(tokens));
        return send(conversationId, HostProtocol.WORKSPACE_ACTION_REVIEW_UNDO, args);
    }

```

Add this private method:

```java
    private List<Map<String, Object>> validateTokens(List<ReviewCasToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new BadRequestException("At least one review token is required");
        }
        if (tokens.size() > 1000) {
            throw new BadRequestException("Too many review tokens");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ReviewCasToken token : tokens) {
            if (token == null || token.path() == null || token.casToken() == null) {
                throw new BadRequestException("Review token path and casToken are required");
            }
            String path = sanitizeFilePath(token.path());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", path);
            item.put("baseHash", token.baseHash());
            item.put("agentHash", token.agentHash());
            item.put("casToken", token.casToken());
            out.add(item);
        }
        return out;
    }
```

- [ ] **Step 10: Add controller endpoints**

In `MyWorkController.java`, add imports:

```java
import ai.myrmec.engine.workspace.dto.ReviewCasToken;
import ai.myrmec.engine.workspace.dto.ReviewMutationRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import java.util.List;
```

Add methods after `workspaceFile(...)`:

```java
    @GetMapping("/workspace/review")
    @Operation(summary = "Request live workspace review items (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewList(
            @RequestParam UUID conversationId) {
        UUID requestId = workspaceQueryService.requestReviewList(conversationId);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @GetMapping("/workspace/review/file")
    @Operation(summary = "Request bounded base/agent review content (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewFile(
            @RequestParam UUID conversationId,
            @RequestParam String path) {
        UUID requestId = workspaceQueryService.requestReviewFile(conversationId, path);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @PostMapping("/workspace/review/apply")
    @Operation(summary = "Apply one or all reviewed files (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canEdit(#request.conversationId(), authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewApply(
            @RequestBody ReviewMutationRequest request) {
        UUID requestId = workspaceQueryService.requestApply(request.conversationId(), request.tokens());
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @PostMapping("/workspace/review/undo")
    @Operation(summary = "Undo one or all reviewed files (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canEdit(#request.conversationId(), authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewUndo(
            @RequestBody ReviewMutationRequest request) {
        UUID requestId = workspaceQueryService.requestUndo(request.conversationId(), request.tokens());
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

```

Remove the unused `List<ReviewCasToken>` import if the compiler warns; the file already imports `java.util.List` for other endpoints, so keep it.

- [ ] **Step 11: Route review interaction responses to SSE**

In `AgentChannelWebSocketHandler.handleInteractionResponse`, replace the `type` selection block with:

```java
            String type;
            if (!payload.ok()) {
                type = MessageType.WORKTREE_ERROR;
            } else if (HostProtocol.WORKSPACE_ACTION_SEARCH.equals(payload.action())) {
                type = MessageType.WORKTREE_SEARCH;
            } else if (HostProtocol.WORKSPACE_ACTION_FILE.equals(payload.action())) {
                type = MessageType.WORKTREE_FILE;
            } else if (HostProtocol.WORKSPACE_ACTION_REVIEW_LIST.equals(payload.action())) {
                type = MessageType.WORKTREE_REVIEW_LIST;
            } else if (HostProtocol.WORKSPACE_ACTION_REVIEW_FILE.equals(payload.action())) {
                type = MessageType.WORKTREE_REVIEW_FILE;
            } else if (HostProtocol.WORKSPACE_ACTION_REVIEW_APPLY.equals(payload.action())) {
                type = MessageType.WORKTREE_REVIEW_APPLY_RESULT;
            } else if (HostProtocol.WORKSPACE_ACTION_REVIEW_UNDO.equals(payload.action())) {
                type = MessageType.WORKTREE_REVIEW_UNDO_RESULT;
            } else {
                type = MessageType.WORKTREE_TREE;
            }
```

Keep existing `acknowledge` and `transport.sendToUser` behavior.

- [ ] **Step 12: Run focused Java tests**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
.\mvnw.cmd -pl engine-core clean test '-Dtest=WorkspaceQueryServiceTest,MyWorkReviewControllerTest,InteractionResponsePayloadTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS with all focused tests.

- [ ] **Step 13: Run full Java tests**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
.\mvnw.cmd -pl engine-core clean test
```

Expected: PASS with the previous 32-test baseline plus new tests.

- [ ] **Step 14: Commit**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/HostProtocol.java control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/MessageType.java control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/payload/InteractionResponsePayload.java control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewCasToken.java control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewMutationRequest.java control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/WorkspaceQueryService.java control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/websocket/AgentChannelWebSocketHandler.java control/engine/engine-core/src/test/java/ai/myrmec/engine/workspace/WorkspaceQueryServiceTest.java control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java control/engine/engine-core/src/test/java/ai/myrmec/engine/_protocol/payload/InteractionResponsePayloadTest.java
git commit -m "feat: bridge live workspace review commands" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Task 6: Add MyWork review types, client methods, and pure reducer state

**Files:**
- Modify: `packages/mywork/src/client/types.ts`
- Modify: `packages/mywork/src/client/mywork-client.ts`
- Modify: `packages/mywork/src/hooks/workspacePaneState.ts`
- Modify: `packages/mywork/src/hooks/workspacePaneState.test.ts`
- Test: `packages/mywork/src/hooks/workspacePaneState.test.ts`

**Interfaces:**
- Consumes: engine REST endpoints and SSE frame types from Task 5.
- Produces:
  - `ReviewItem`, `ReviewCasToken`, `ReviewListSnapshot`, `ReviewFileSnapshot`, `ReviewMutationResult`.
  - `MyWorkClient.myWork.workspaceReview`, `workspaceReviewFile`, `workspaceApply`, and `workspaceUndo`.
  - `WorkspacePaneState.reviewItems`, `commitAllowed`, `reviewLoading`, `reviewError`, `pendingReviewRequests`.
  - Pure functions `registerReviewRequest`, `applyReviewFrame`, `applyReviewErrorFrame`, `setReviewLoading`, and `setCommitAllowed`.

- [ ] **Step 1: Write failing reducer tests**

Add imports to `packages/mywork/src/hooks/workspacePaneState.test.ts`:

```ts
  applyReviewErrorFrame,
  applyReviewFrame,
  registerReviewRequest,
  setReviewLoading,
```

Add this block before the final `describe("reveal vs folder expand"...)` or at the end of the file:

```ts
describe("live review state", () => {
  const item: import("../client/index.js").ReviewItem = {
    path: "a.ts",
    kind: "MODIFIED",
    baseHash: "b",
    agentHash: "a",
    baseSizeBytes: 1,
    agentSizeBytes: 1,
    isBinary: false,
    casToken: "a.ts:b:a",
  };

  it("applies a review list and clears loading", () => {
    let state = registerReviewRequest(initialWorkspacePaneState(), "r1", "list");
    state = setReviewLoading(state, true);
    state = applyReviewFrame(state, {
      type: "worktree.review.list", requestId: "r1", action: "workspace.review.list", ok: true,
      result: { supported: true, items: [item], baseCommitSha: "head" }, error: null,
    });
    assert.deepEqual(state.reviewItems, [item]);
    assert.equal(state.reviewLoading, false);
    assert.equal(state.commitAllowed, false);
    assert.equal(state.pendingReviewRequests.has("r1"), false);
  });

  it("leaves pending items visible on a no-op turn", () => {
    let state = initialWorkspacePaneState();
    state = { ...state, reviewItems: [item], commitAllowed: false };
    const next = applyReviewFrame(state, {
      type: "worktree.review.list", requestId: "ignored", action: "workspace.review.list", ok: true,
      result: { supported: true, items: [item], baseCommitSha: "head" }, error: null,
    });
    assert.deepEqual(next.reviewItems, [item]);
  });

  it("apply result replaces the live list and enables commit when empty", () => {
    let state = initialWorkspacePaneState();
    state = { ...state, reviewItems: [item] };
    const next = applyReviewFrame(state, {
      type: "worktree.review.apply.result", requestId: "r2", action: "workspace.review.apply", ok: true,
      result: { applied: ["a.ts"], undone: [], remaining: [], commitAllowed: true }, error: null,
    });
    assert.deepEqual(next.reviewItems, []);
    assert.equal(next.commitAllowed, true);
  });

  it("stale error stores a refreshable message", () => {
    let state = registerReviewRequest(initialWorkspacePaneState(), "r4", "apply");
    state = applyReviewErrorFrame(state, {
      type: "worktree.error", requestId: "r4", action: "workspace.review.apply", ok: false,
      result: null, error: { code: "RESOURCE_IN_USE", message: "Review token is stale" },
    });
    assert.equal(state.reviewError, "Review token is stale");
    assert.equal(state.reviewLoading, false);
  });
});
```

- [ ] **Step 2: Run reducer tests to verify they fail**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell
node --import tsx --test src/hooks/workspacePaneState.test.ts
```

Expected: FAIL to compile because `ReviewItem` and review reducers are absent.

- [ ] **Step 3: Add client types**

Add to `packages/mywork/src/client/types.ts` after `FileContentSnapshot`:

```ts
export type ReviewKind = "ADDED" | "MODIFIED" | "DELETED";

export interface ReviewCasToken {
  path: string;
  baseHash: string | null;
  agentHash: string | null;
  casToken: string;
}

export interface ReviewItem extends ReviewCasToken {
  kind: ReviewKind;
  baseSizeBytes: number | null;
  agentSizeBytes: number | null;
  isBinary: boolean;
}

export interface ReviewListSnapshot {
  supported: boolean;
  items: ReviewItem[];
  baseCommitSha: string | null;
}

export interface ReviewFileSnapshot {
  path: string;
  kind: ReviewKind;
  baseHash: string | null;
  agentHash: string | null;
  baseContent: string | null;
  agentContent: string | null;
  diff: string;
  isBinary: boolean;
  truncated: boolean;
  sizeBytes: number;
}

export interface ReviewMutationResult {
  applied: string[];
  undone: string[];
  remaining: ReviewItem[];
  commitAllowed: boolean;
}
```

Extend `RevealTarget` with:

```ts
  reviewItem?: ReviewItem;
  reviewContent?: ReviewFileSnapshot | null;
  reviewContentLoading?: boolean;
  reviewContentError?: string | null;
```

Replace `WorkspaceFrame.type` and `result` with:

```ts
export interface WorkspaceFrame {
  type:
    | "worktree.tree"
    | "worktree.search"
    | "worktree.file"
    | "worktree.error"
    | "worktree.changeSet"
    | "worktree.review.list"
    | "worktree.review.file"
    | "worktree.review.apply.result"
    | "worktree.review.undo.result";
  requestId: string | null;
  action: string | null;
  ok: boolean;
  result:
    | TreeSnapshot
    | { files: SearchHit[] }
    | FileContentSnapshot
    | { entries: ChangeEntry[] }
    | ReviewListSnapshot
    | ReviewFileSnapshot
    | ReviewMutationResult
    | null;
  error: { code: string; message: string; details?: unknown } | null;
}
```

- [ ] **Step 4: Add client methods**

Add these types to the import in `mywork-client.ts`: `ReviewCasToken`.

Add methods to the `myWork` object after `workspaceFile`:

```ts
    workspaceReview: (opts: { conversationId: string }): Promise<WorkspaceQueryResponse> =>
      this.core.get(`/my-work/workspace/review${qs(opts)}`),
    workspaceReviewFile: (opts: {
      conversationId: string;
      path: string;
    }): Promise<WorkspaceQueryResponse> =>
      this.core.get(`/my-work/workspace/review/file${qs(opts)}`),
    workspaceApply: (opts: {
      conversationId: string;
      tokens: ReviewCasToken[];
    }): Promise<WorkspaceQueryResponse> =>
      this.core.post(`/my-work/workspace/review/apply`, {
        conversationId: opts.conversationId,
        tokens: opts.tokens,
      }),
    workspaceUndo: (opts: {
      conversationId: string;
      tokens: ReviewCasToken[];
    }): Promise<WorkspaceQueryResponse> =>
      this.core.post(`/my-work/workspace/review/undo`, {
        conversationId: opts.conversationId,
        tokens: opts.tokens,
      }),
```

- [ ] **Step 5: Add review state and reducers**

In `workspacePaneState.ts`, import `ReviewFileSnapshot`, `ReviewItem`, `ReviewListSnapshot`, and `ReviewMutationResult`.

Replace `changes: ChangeEntry[]` in `WorkspacePaneState` with:

```ts
  reviewItems: ReviewItem[];
  commitAllowed: boolean;
  reviewLoading: boolean;
  reviewError: string | null;
  pendingReviewRequests: Map<string, "list" | "file" | "apply" | "undo" | string>;
```

Initialize them in `initialWorkspacePaneState`:

```ts
    reviewItems: [],
    commitAllowed: true,
    reviewLoading: false,
    reviewError: null,
    pendingReviewRequests: new Map(),
```

Include `pendingReviewRequests` in `clone`:

```ts
    pendingReviewRequests: new Map(state.pendingReviewRequests),
```

Keep `changes` as a deprecated optional field only if other files still reference it during this task; by the end of Task 7 no source file should reference `state.changes`. For this task, remove it from the interface and replace `changes: [...state.changes]` in `clone` with no-op; update `setChanges` to:

```ts
export function setChanges(state: WorkspacePaneState, changes: ChangeEntry[]): WorkspacePaneState {
  const next = clone(state);
  next.reviewItems = changes.map((change) => ({
    path: change.path,
    kind: change.changeStatus === "UNCHANGED" ? "MODIFIED" : change.changeStatus,
    baseHash: change.blobHash,
    agentHash: change.blobHash,
    baseSizeBytes: null,
    agentSizeBytes: null,
    isBinary: false,
    casToken: `${change.path}:${change.blobHash ?? "absent"}:${change.blobHash ?? "absent"}`,
  }));
  next.commitAllowed = next.reviewItems.length === 0;
  return next;
}
```

Add the pure reducers:

```ts
export function setReviewLoading(state: WorkspacePaneState, loading: boolean): WorkspacePaneState {
  return { ...clone(state), reviewLoading: loading };
}

export function setCommitAllowed(state: WorkspacePaneState, allowed: boolean): WorkspacePaneState {
  return { ...clone(state), commitAllowed: allowed };
}

export function registerReviewRequest(
  state: WorkspacePaneState,
  requestId: string,
  kind: "list" | "file" | "apply" | "undo" | string,
): WorkspacePaneState {
  const next = clone(state);
  next.pendingReviewRequests.set(requestId, kind);
  next.reviewLoading = true;
  next.reviewError = null;
  return next;
}

function clearReviewRequest(state: WorkspacePaneState, requestId: string | null): void {
  if (requestId !== null) {
    state.pendingReviewRequests.delete(requestId);
    state.pendingRequests.delete(requestId);
    state.pendingFileRequests.delete(requestId);
  }
  state.reviewLoading = false;
}

export function applyReviewFrame(
  state: WorkspacePaneState,
  frame: WorkspaceFrame,
): WorkspacePaneState {
  if (!frame.type.startsWith("worktree.review.")) return state;
  const next = clone(state);
  clearReviewRequest(next, frame.requestId);
  if (frame.result === null) return next;
  if (frame.type === "worktree.review.list") {
    const snapshot = frame.result as ReviewListSnapshot;
    next.reviewItems = snapshot.items;
    next.commitAllowed = snapshot.items.length === 0;
    next.reviewError = null;
    return next;
  }
  if (frame.type === "worktree.review.file") {
    const snapshot = frame.result as ReviewFileSnapshot;
    const editor = next.openEditors.find((t) => t.path === snapshot.path);
    if (editor !== undefined) {
      editor.reviewContent = snapshot;
      editor.reviewContentLoading = false;
      editor.reviewContentError = null;
    }
    return next;
  }
  if (frame.type === "worktree.review.apply.result" || frame.type === "worktree.review.undo.result") {
    const result = frame.result as ReviewMutationResult;
    next.reviewItems = result.remaining;
    next.commitAllowed = result.commitAllowed;
    next.reviewError = null;
    return next;
  }
  return next;
}

export function applyReviewErrorFrame(
  state: WorkspacePaneState,
  frame: WorkspaceFrame,
): WorkspacePaneState {
  const next = clone(state);
  clearReviewRequest(next, frame.requestId);
  next.reviewError = frame.error?.message ?? "Workspace review failed.";
  next.reviewLoading = false;
  return next;
}
```

Roll forward `openEditor` state: when `revealTarget.reviewItem` is present, initialize `reviewContentLoading` to `true` and `reviewContent` to `null`.

- [ ] **Step 6: Run reducer tests**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell
node --import tsx --test src/hooks/workspacePaneState.test.ts
```

Expected: PASS with the existing 18 tests plus 4 live-review tests.

- [ ] **Step 7: Run MyWork typecheck**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell
npm run typecheck
```

Expected: PASS. If Task 7 has not yet updated `WorkspaceExplorer.tsx`, typecheck will fail on `state.changes`; proceed immediately to Task 7 and do not commit Task 6 separately with a broken typecheck.

- [ ] **Step 8: Commit Tasks 6 and 7 together only after Task 7 verification**

No commit yet; Tasks 6 and 7 form one independently compiling UI deliverable.

---

## Task 7: Connect MyWork review UI, refresh lifecycle, and commit gating

**Files:**
- Modify: `packages/mywork/src/hooks/useWorkspacePane.ts`
- Modify: `packages/mywork/src/components/workspace/WorkspaceExplorer.tsx`
- Modify: `packages/mywork/src/components/workspace/WorkspacePane.tsx`
- Modify: `packages/mywork/src/components/workspace/DiffViewer.tsx`
- Modify: `packages/mywork/src/components/workspace/WorkspacePane.module.css`
- Modify: `packages/mywork/src/hooks/workspacePaneState.test.ts`
- Test: `packages/mywork/src/hooks/workspacePaneState.test.ts`

**Interfaces:**
- Consumes: client methods and reducer from Task 6; engine `worktree.review.*` and `worktree.error` SSE frames.
- Produces:
  - `UseWorkspacePaneResult.refreshReview()`, `applyReview(tokens)`, `undoReview(tokens)`, `reviewFile(path)`, `commitAllowed`.
  - Review list refresh on mount, after the UI's terminal SSE event `message.complete`, and after apply/undo results.
  - Review Items with Apply/Undo per item, Apply All/Undo All/Refresh, and no-op persistence.
  - `DiffViewer` renders `ReviewFileSnapshot` base/agent contents and unified diff.

- [ ] **Step 1: Add failing review lifecycle reducer tests**

Add to the `live review state` block in `workspacePaneState.test.ts`:

```ts
  it("review file frame binds bounded content to its editor", () => {
    let state = openEditor(initialWorkspacePaneState(), {
      path: "a.ts", openMode: "diff", reviewItem: item, reviewContentLoading: true,
    });
    const snapshot: import("../client/index.js").ReviewFileSnapshot = {
      path: "a.ts", kind: "MODIFIED", baseHash: "b", agentHash: "a",
      baseContent: "base", agentContent: "agent", diff: "-base\n+agent",
      isBinary: false, truncated: false, sizeBytes: 8,
    };
    state = applyReviewFrame(state, {
      type: "worktree.review.file", requestId: "rf", action: "workspace.review.file", ok: true,
      result: snapshot, error: null,
    });
    assert.equal(state.openEditors[0].reviewContent?.diff, "-base\n+agent");
    assert.equal(state.openEditors[0].reviewContentLoading, false);
  });
```

- [ ] **Step 2: Run tests to verify failure**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell
node --import tsx --test src/hooks/workspacePaneState.test.ts
```

Expected: FAIL until `RevealTarget.reviewItem`, `reviewContentLoading`, and `applyReviewFrame` file handling from Task 6 are present.

- [ ] **Step 3: Extend `useWorkspacePane`**

Extend `UseWorkspacePaneResult`:

```ts
  refreshReview: () => Promise<void>;
  reviewFile: (path: string) => Promise<void>;
  applyReview: (tokens: ReviewCasToken[]) => Promise<void>;
  undoReview: (tokens: ReviewCasToken[]) => Promise<void>;
  commitAllowed: boolean;
```

Import `ReviewCasToken`, `setReviewLoading`, `registerReviewRequest`, `applyReviewFrame`, and `applyReviewErrorFrame`. Add a shared `sendReview` helper that uses `setReviewLoading` on failure without touching reducer internals:

```ts
  const sendReview = useCallback(async (
    kind: "list" | "file" | "apply" | "undo",
    invoke: () => Promise<{ requestId: string }>,
  ): Promise<void> => {
    if (id === null) return;
    try {
      const res = await invoke();
      setState((prev) => registerReviewRequest(ensureConversation(prev, id), res.requestId, kind));
    } catch (err) {
      const message = err instanceof Error ? err.message : "Workspace review request failed.";
      setState((prev) => ({
        ...setReviewLoading(ensureConversation(prev, id), false),
        reviewError: message,
      }));
    }
  }, [id]);
```

Add callbacks:

```ts
  const refreshReview = useCallback(async (): Promise<void> => sendReview("list", () =>
    client.myWork.workspaceReview({ conversationId: id! })), [client, id, sendReview]);

  const reviewFile = useCallback(async (path: string): Promise<void> => sendReview("file", () =>
    client.myWork.workspaceReviewFile({ conversationId: id!, path })), [client, id, sendReview]);

  const applyReview = useCallback(async (tokens: ReviewCasToken[]): Promise<void> =>
    sendReview("apply", () => client.myWork.workspaceApply({
      conversationId: id!, tokens,
    })), [client, id, sendReview]);

  const undoReview = useCallback(async (tokens: ReviewCasToken[]): Promise<void> =>
    sendReview("undo", () => client.myWork.workspaceUndo({
      conversationId: id!, tokens,
    })), [client, id, sendReview]);
```

Use `id!` only inside closures guarded by `sendReview`'s `if (id === null) return`. Add a `refreshReviewRef` and a mount refresh effect:

```ts
  const refreshReviewRef = useRef(refreshReview);
  refreshReviewRef.current = refreshReview;

  useEffect(() => {
    if (id === null) return;
    void refreshReviewRef.current();
  }, [id]);
```

The existing root-tree cold-start retry remains unchanged. If a review-list request is rejected because the session channel is not live yet, retry it with the same bounded 12-attempt / 5-second pattern used by `loadRoot`; do not create a second SSE subscription.

Extend `handleFrame` accepted types to every `worktree.review.*` plus `worktree.error`. For the UI's terminal SSE event `message.complete`, call `void refreshReviewRef.current()` before returning `false`; do not consume the frame because the chat reducer also needs it. Because `useChatStream` currently forwards only `worktree.*` frames to `onRawFrame`, also forward `message.complete` to the raw tap before calling `applyChatFrame`:

```ts
    if (frame.type === "message.complete") void refreshReviewRef.current();
```

In the `setState` reducer inside `handleFrame`:

```ts
      if (frame.type === "worktree.review.list"
        || frame.type === "worktree.review.file"
        || frame.type === "worktree.review.apply.result"
        || frame.type === "worktree.review.undo.result") {
        next = applyReviewFrame(next, wsFrame);
      } else if (frame.type === "worktree.error") {
        const action = typeof p.action === "string" ? p.action : null;
        next = action !== null && action.startsWith("workspace.review.")
          ? applyReviewErrorFrame(next, wsFrame)
          : applyErrorFrame(next, wsFrame);
      }
```

After an apply/undo result frame, refresh the canonical list once:

```ts
    if (frame.type === "worktree.review.apply.result"
      || frame.type === "worktree.review.undo.result") {
      void refreshReviewRef.current();
    }
```

Add `commitAllowed: state.commitAllowed` to the returned object and expose the new callbacks.

- [ ] **Step 4: Wire `reveal` to review-file requests**

In `reveal`, when `target.reviewItem !== undefined` and `id !== null`, call `reviewFile(target.path)` after opening the editor. Keep the existing plain `workspaceFile` request for ordinary tree/search `openMode: "open"` targets:

```ts
    if (target.reviewItem !== undefined) {
      void reviewFile(target.path);
    } else if (id !== null && target.openMode === "open") {
```

Add `reviewFile` to the `reveal` dependency array.

- [ ] **Step 5: Update `WorkspaceExplorer`**

Add imports:

```ts
import { RefreshCw, Check, Undo2 } from "lucide-react";
import type { ReviewCasToken, ReviewItem } from "../../client/index.js";
```

Add `reviewActions`, `reviewAction`, `reviewActionPrimary`, `reviewRow`, `reviewEmpty` to the `c` style map.

Replace `changeClick` with:

```ts
  const tokenOf = (item: ReviewItem): ReviewCasToken => ({
    path: item.path,
    baseHash: item.baseHash,
    agentHash: item.agentHash,
    casToken: item.casToken,
  });

  const reviewClick = (item: ReviewItem, keepOpen = false): void => {
    void pane.reveal({
      path: item.path,
      openMode: "diff",
      changeStatus: item.kind,
      reviewItem: item,
      reviewContentLoading: true,
    }, keepOpen);
  };
```

Replace the `state.changes` accordion body with:

```tsx
        <div className={c.accordionBody}>
          <div className={c.reviewActions}>
            <button type="button" className={c.reviewAction} onClick={() => void pane.refreshReview()} title="Refresh Review Items">
              <RefreshCw size={12} aria-hidden="true" />
            </button>
            <button
              type="button"
              className={c.reviewAction}
              disabled={state.reviewItems.length === 0 || state.reviewLoading}
              onClick={() => void pane.applyReview(state.reviewItems.map(tokenOf))}
            >Apply All</button>
            <button
              type="button"
              className={c.reviewAction}
              disabled={state.reviewItems.length === 0 || state.reviewLoading}
              onClick={() => void pane.undoReview(state.reviewItems.map(tokenOf))}
            >Undo All</button>
          </div>
          {state.reviewLoading && <div className={c.reviewEmpty}>Refreshing Review Items…</div>}
          {state.reviewError !== null && <div className={c.error}>{state.reviewError}</div>}
          {state.reviewItems.length === 0 && !state.reviewLoading && <div className={c.reviewEmpty}>No review items yet.</div>}
          {state.reviewItems.map((item) => {
            const mark = statusMark(item.kind);
            return (
              <div key={item.path} className={c.reviewRow}>
                <button type="button" className={c.treeRow} onClick={() => reviewClick(item)} onDoubleClick={() => reviewClick(item, true)}>
                  <span className={c.treeChevron} />
                  <span className={c.treeName} title={item.path}>{item.path}</span>
                  {mark && <span className={`${c.statusDot} ${mark.cls}`}>{mark.text}</span>}
                </button>
                <button type="button" className={c.reviewActionPrimary} title={`Apply ${item.path}`} onClick={() => void pane.applyReview([tokenOf(item)])}>
                  <Check size={12} aria-hidden="true" />
                </button>
                <button type="button" className={c.reviewAction} title={`Undo ${item.path}`} onClick={() => void pane.undoReview([tokenOf(item)])}>
                  <Undo2 size={12} aria-hidden="true" />
                </button>
              </div>
            );
          })}
        </div>
```

Remove `ChangeEntry` from the import list.

- [ ] **Step 6: Route review content into `DiffViewer`**

In `WorkspacePane.tsx`, change the active editor render to:

```tsx
          {active !== null && (
            <DiffViewer
              target={active}
              diff={active.reviewContent?.diff ?? null}
              review={active.reviewContent ?? null}
              reviewLoading={active.reviewContentLoading === true}
              reviewError={active.reviewContentError ?? null}
            />
          )}
```

- [ ] **Step 7: Extend `DiffViewer`**

Add imports:

```ts
import type { ReviewFileSnapshot } from "../../client/index.js";
```

Extend props:

```ts
  review?: ReviewFileSnapshot | null;
  reviewLoading?: boolean;
  reviewError?: string | null;
```

Add `fileScroll` and `reviewColumns` to the CSS type map. Before existing `target.contentError` handling, add:

```tsx
  if (reviewError !== null && reviewError !== undefined) {
    return <div className={c.error} data-testid="review-error">{reviewError}</div>;
  }
  if (reviewLoading === true) {
    return <div className={c.viewerEmpty} data-testid="review-loading">Loading review for {target.path}…</div>;
  }
  if (review !== null && review !== undefined) {
    if (review.isBinary) {
      return <div className={c.viewerEmpty} data-testid="review-binary">Binary review file: {review.path}</div>;
    }
    return (
      <div className={c.fileContent} data-testid="review-content">
        <div className={c.reviewColumns}>
          <pre className={c.diffPre} data-testid="review-base">{review.baseContent ?? ""}</pre>
          <pre className={c.diffPre} data-testid="review-agent">{review.agentContent ?? ""}</pre>
        </div>
        <pre className={c.diffPre} data-testid="review-diff">
          {review.diff.split("\n").map((line, i) => (
            <span key={i} className={line.startsWith("+") && !line.startsWith("+++") ? c.diffAdd
              : line.startsWith("-") && !line.startsWith("---") ? c.diffDel : c.diffLine}>
              {line || " "}{"\n"}
            </span>
          ))}
        </pre>
        {review.truncated && <div className={c.viewerEmpty}>Review preview truncated to the first 256 KB.</div>}
      </div>
    );
  }
```

- [ ] **Step 8: Add CSS**

Add to `WorkspacePane.module.css`:

```css
.reviewActions {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: var(--space-1);
  padding: var(--space-1) var(--space-2);
}

.reviewAction,
.reviewActionPrimary {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 1.25rem;
  padding: 0 var(--space-1);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background-color: transparent;
  color: var(--muted-foreground);
  font-size: 0.625rem;
  cursor: pointer;
}

.reviewActionPrimary {
  color: var(--primary);
}

.reviewAction:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.reviewRow {
  display: flex;
  align-items: center;
  gap: var(--space-0-5);
  padding-right: var(--space-1);
}

.reviewRow > .treeRow {
  flex: 1 1 auto;
  min-width: 0;
}

.reviewEmpty {
  padding: var(--space-1) var(--space-2);
  color: var(--muted-foreground);
  font-size: var(--text-xs);
}

.reviewColumns {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  min-width: 100%;
  border-bottom: 1px solid var(--border);
}

.reviewColumns > .diffPre {
  min-width: 0;
  overflow: auto;
}
```

- [ ] **Step 9: Update `useWorkspacePane` frame filtering**

Ensure `handleFrame` returns `false` for `message.complete` after scheduling the refresh, and returns `true` only for `worktree.*` frames. Keep the existing `Chat.tsx` raw tap unchanged; `useChatStream` must continue passing `message.complete` to `applyChatFrame`.

- [ ] **Step 10: Verify UI**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell
node --import tsx --test src/hooks/workspacePaneState.test.ts
npm run typecheck
npx vite build
```

Expected: PASS for 23 reducer tests, no TypeScript errors, and Vite build success. The existing chunk-size warning is pre-existing and acceptable.

- [ ] **Step 11: Manual UI smoke with a local harness**

Start the existing MyWork dev harness from `C:/gitrepos/myrmecai/packages/mywork` with:

```powershell
npm run dev
```

Then use the browser page to confirm: Review Items accordion shows a refresh/apply/undo control row; empty state reads `No review items yet.`; a review item click opens a preview tab and shows the review loading state; horizontal/vertical scrollbars remain in the editor; resizers still work; no console errors. Stop the dev server after the check. If no live engine is available, verify the loading/empty states and use the browser console to dispatch synthetic `worktree.review.list`, `worktree.review.file`, and `worktree.review.apply.result` frames through the existing SSE tap only if the harness exposes it; otherwise record that end-to-end manual validation remains pending.

- [ ] **Step 12: Commit Tasks 6 and 7**

Run from `C:/gitrepos/myrmecai/packages`:

```powershell
git add mywork/src/client/types.ts mywork/src/client/mywork-client.ts mywork/src/hooks/workspacePaneState.ts mywork/src/hooks/workspacePaneState.test.ts mywork/src/hooks/useWorkspacePane.ts mywork/src/components/workspace/WorkspaceExplorer.tsx mywork/src/components/workspace/WorkspacePane.tsx mywork/src/components/workspace/DiffViewer.tsx mywork/src/components/workspace/WorkspacePane.module.css
git commit -m "feat: add live review items and apply undo UI" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Task 8: Update documentation and perform cross-component verification

**Files:**
- Modify: `myrmec-ee/docs/remote_workspace_protocol_specification.md`
- Modify: `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`
- Create: `myrmec/docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md`
- Test: all focused/full commands below

**Interfaces:**
- Consumes: completed SDK, engine, and MyWork implementations from Tasks 1–7.
- Produces: a superseded ChangeSet note, an updated Phase-1 next-phase note, and a committed implementation plan with final verification evidence.

- [ ] **Step 1: Add a superseding note to the v2.0 protocol spec**

Insert immediately after the title/version/status/date header in `myrmec-ee/docs/remote_workspace_protocol_specification.md`:

```md
> **Superseded for MANAGED live review (2026-12-12):** The immutable ChangeSet and apply-to-target-branch portions of this v2.0 draft do not describe the current MANAGED Git workflow. That workflow uses two linked Git worktrees, a live base-vs-agent hash diff, short-lived CAS tokens, uncommitted apply/undo byte copies, and a commit gate. See `myrmec/docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md`. The remainder of this document remains useful as historical protocol background.
```

- [ ] **Step 2: Replace the SDK Phase-1 ChangeSet next-phase note**

In `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`, replace item 4 in `## 10. Open items for the next phases (not blockers)`:

```md
4. ChangeSets, lazy diff, apply/undo per [remote_workspace_protocol_specification.md](../../../myrmec-ee/docs/remote_workspace_protocol_specification.md) §4–§5.
```

with:

```md
4. **Implemented direction:** MANAGED live review uses paired base/agent Git worktrees and a live hash diff, not immutable ChangeSets. See [2026-12-12 Agent Workspace Live Review with Git Worktrees](../../../myrmec/docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md) and its implementation plan. The v2.0 ChangeSet/apply model is retained only as historical protocol background.
```

- [ ] **Step 3: Save this plan**

The plan file is `myrmec/docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md`. Confirm it exists and starts with the required `# Agent Workspace Live Review Implementation Plan` header.

- [ ] **Step 4: Run SDK full verification**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
npm test
npm run typecheck
npm run build
```

Expected: PASS all tests, no TypeScript errors, and successful `tsc -p tsconfig.build.json` build.

- [ ] **Step 5: Run Java full verification**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
.\mvnw.cmd -pl engine-core clean test
```

Expected: PASS full engine-core suite with no failures; resolve all compile/test failures before continuing.

- [ ] **Step 6: Run MyWork full verification**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell
node --import tsx --test src/hooks/workspacePaneState.test.ts
npm run typecheck
npx vite build
```

Expected: PASS reducer tests, TypeScript, and Vite build; only the pre-existing chunk-size warning is acceptable.

- [ ] **Step 7: Check repository status and whitespace**

Run from each repository root:

```powershell
git --no-pager diff --check
git --no-pager status --short
```

Expected: no whitespace errors; only the files intentionally changed by this plan plus pre-existing uncommitted changes remain.

- [ ] **Step 8: Commit documentation and plan**

Run from `C:/gitrepos/myrmecai/myrmec-ee`:

```powershell
git add docs/remote_workspace_protocol_specification.md
git commit -m "docs: supersede changeset remote review model" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell
git add docs/design/2026-12-09-workspace-resolution-tree-view.md
git commit -m "docs: point workspace phase 1 to live review" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git add docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md
git commit -m "docs: add agent workspace live review plan" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Manual End-to-End Validation

Run only after all automated verification passes and a MANAGED host with a seeded `git` workspace is available:

1. Start a session with a seeded `git` workspace.
2. Confirm `gitDir`, `base`, and `agent` exist under `<workspaceRoot>/sessions/<sessionId>/repos/<repoKey>/` and both worktrees start at the same concrete SHA.
3. Edit one existing file, add one file, and delete one file through the agent; confirm tools and tree/file reads are rooted at `agent`.
4. Confirm `message.complete` refreshes Review Items and that all three paths appear with `ADDED`, `MODIFIED`, and `DELETED` markers.
5. Open each item; confirm bounded base/agent content and a unified diff for text, and a binary notice for binary files.
6. Apply one, undo one, and leave one pending; confirm Apply All/Undo All control the remaining list; confirm no `git add`, `git commit`, `git push`, or remote contact occurs.
7. Give a further instruction that edits the same pending file and a new file; confirm the live list reflects current bytes and the no-op item remains visible until it changes.
8. Invoke `git_commit` through the agent while any item is pending; confirm the tool result contains `Apply or undo pending files first.` and no commit is created.
9. Apply or undo all pending items; invoke `git_commit` again; confirm the existing commit tool is no longer blocked by pending review items. Do not require a successful commit for phase-one validation.
10. Confirm no token, Authorization header, or Git env secret appears in browser network frames, engine logs, or error messages.

No test uses a real private repository or real secret material.

---

## Self-Review Notes

Placeholder scan: every implementation step contains concrete file paths, code, commands, and expected outcomes; no unresolved placeholder or unfinished step remains.

Internal consistency: SDK, Java, and MyWork actions use exactly `workspace.review.list`, `workspace.review.file`, `workspace.review.apply`, and `workspace.review.undo`; SSE result types use exactly `worktree.review.list`, `worktree.review.file`, `worktree.review.apply.result`, and `worktree.review.undo.result`. CAS token shape is `path`, `baseHash`, `agentHash`, `casToken`; server validates and forwards the same shape. Apply/undo return `applied`, `undone`, `remaining`, `commitAllowed`; UI derives `commitAllowed` from that result and from the review list.

Type consistency: SDK and UI `ReviewItem`, `ReviewListSnapshot`, `ReviewFileSnapshot`, and `ReviewMutationResult` fields match. `WorktreeReviewService` is used by both interaction handlers and `git_commit` commit gating. `WorkspacePaths.repoPath` remains an alias for `agentWorktreePath`; new code uses explicit agent/base paths. `InteractionResponsePayload.ErrorDetail.details` and SDK `interactionResponsePayloadSchema.error.details` both carry stale CAS `current` items.

Spec coverage: §3 two-worktree layout is Tasks 1–2; §3.3 no ledger and CAS is Tasks 1/3; §4 live diff/kinds/binary/bounded text is Task 3; §5 lifecycle is Tasks 2/3/7; §5.7 commit gate is Task 3; §6 transport, REST, actions, SSE, and component boundaries are Tasks 4–7; §7 errors/security are Tasks 1/3/5; §8 automated/manual testing is every task plus this final section; §9 documentation updates are Task 8.

Scope check: one implementation plan covers SDK worktree management/review service, engine REST/SSE actions, and MyWork review UI. No database schema, ERD, LOCAL mutation, multi-repo, commit/push implementation, target-branch prompt, or durable review ledger is added. A post-commit agent reset helper is specified for the later commit phase but no new commit command invokes it here.

Ambiguity check: apply and undo semantics, added/modified/deleted files, binary/oversized behavior, no-op persistence, continued edits across turns, optional runtime source fields, target-branch deferral, and commit gating are explicit. The first phase does not implement a new commit command; the existing `git_commit` tool is blocked while the live diff is non-empty and is permitted to run through its existing behavior when that diff is empty.
