# Unified Working-Set Review Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make MyWork display LOCAL/Git workspace contents and review diffs by replacing the physical two-worktree review model with one writable live tree, a copy-before-first-write shadow baseline, and a unified working-set provider.

**Architecture:** For MANAGED Git, startup checks out one `livePath`; for LOCAL, the host supplies the existing `livePath`. After startup both modes are identical: SDK file mutations snapshot original bytes once into a session-scoped shadow store, diffs compare shadow base bytes with current live bytes, `workspace.review.apply` means Keep, and `workspace.review.undo` restores baseline bytes. Git is kept only for checkout/provenance and Git tools.

**Tech Stack:** Java 21 control engine; `@myrmec/agent-sdk` 1.0.0 on Node/TypeScript with `deepagents ^1.16.2`, `langchain ^1.5.20`, `@langchain/core ^1.3.2`, `@langchain/langgraph ^1.4.21`, `zod ^4.6.5`, `typescript ^7.0.2`, `vitest ^5.0.4`; `@myrmec/mywork` React `^18.3.1`, TypeScript `^5.6.3`, Vite `^5.4.8`, `node:test` through `tsx --test`.

## Global Constraints

- Work in place on the current branches; do not create worktrees.
- Use Ollama-only provider models when subagents are used; no non-Ollama fallback. Human decision: execute all remaining tasks inline in the main session with no further subagent reviews.
- Do not read, copy, log, or commit `.env` values.
- Every new source file starts with the two-line SPDX header for its language.
- Preserve unrelated pre-existing changes, especially in `myrmec-ee`.
- Keep existing `worktree.*` SSE frame names and content-descriptor endpoints.
- Do not change the V2 `session.open` workspace schema.
- Do not add engine REST or database schema changes.
- Do not add a `workspace.search` local producer in v1.
- Do not implement VS Code-native `IdeBridge`, unsaved editor-buffer integration, file watchers, or native VS Code working-set controls in v1.
- Do not implement cross-worker OS locking, concurrent active worker coordination, or multi-process write arbitration in v1.
- Use one writable live tree for both LOCAL and MANAGED Git.
- Use a session-scoped shadow baseline and pending-review journal for every workspace kind.
- v1 assumes exactly one active Agent worker per session; the journal is atomic and reloadable on worker restart/resume, not concurrently writable by multiple active workers. No cross-worker OS lock is required in v1.
- Use copy-before-first-write: shadow bytes are captured only for paths modified by supported SDK file edit tools.
- Keep pending edits saved in the live tree so tests, builds, and terminal commands see changed files.
- Generate diffs from shadow base bytes vs current live bytes, not from `git diff`, `HEAD`, or a physical base/agent worktree pair.
- Treat `workspace.review.apply` as **Keep** in working-set mode; `workspace.review.undo` remains **Undo**.
- Do not require Git for LOCAL tree or review.
- Preserve the engine and generic workspace action bridge unchanged.
- Use `MYRMEC_SESSION_STATE_ROOT` as the explicit host source with an OS-temp fallback.
- Store shadow/journal state outside `livePath`.
- Run `git diff --check` before every commit.
- Run SDK tests with `npm test -- <files>` from `C:\gitrepos\myrmecai\agent-sdk`.
- Run SDK typecheck/build with `npm run typecheck` and `npm run build`.
- Run MyWork tests with `npx --no-install tsx --test <files>` from `C:\gitrepos\myrmecai\packages\mywork`.
- Run MyWork typecheck with `npm run typecheck` from `C:\gitrepos\myrmecai\packages\mywork`.
- Run final Java verification with `mvn -pl engine-core clean test` from `C:\gitrepos\myrmecai\myrmec\control\engine`.

---

## File Structure

**Create in `agent-sdk`**

- `src/agent/workspace/WorkingSetTypes.ts` — persistent journal and baseline metadata types.
- `src/agent/workspace/WorkingSetStore.ts` — atomic journal/shadow storage.
- `src/agent/workspace/WorkingSetStore.test.ts`
- `src/agent/workspace/WorkingSetFilesystemBackend.ts` — backend wrapper implementing copy-before-first-write.
- `src/agent/workspace/WorkingSetFilesystemBackend.test.ts`
- `src/agent/workspace/FilesystemTreeReader.ts` — common live-tree reader.
- `src/agent/workspace/FilesystemTreeReader.test.ts`
- `src/agent/workspace/WorkingSetReviewService.ts` — review list/diff/Keep/Undo from journal + shadow.
- `src/agent/workspace/WorkingSetReviewService.test.ts`
- `src/agent/workspace/WorkspaceProvider.ts` — provider seam used by `agent.ts` and commit gate.
- `src/agent/workspace/WorkspaceProvider.test.ts`

**Modify in `agent-sdk`**

- `src/agent/agentProtocol.ts`
- `src/host/HostSupervisor.ts`
- `src/agent/workspace/resolveWorkspace.ts`
- `src/agent/workspace/resolveWorkspace.test.ts`
- `src/agent/workspace/WorkspaceWorktreeManager.ts`
- `src/agent/workspace/WorkspaceWorktreeManager.test.ts`
- `src/agent/runtime/backend.ts`
- `src/agent/execution/SessionContext.ts`
- `src/agent/agent.ts`
- `src/agent/tools/gitTools.ts`
- `src/agent/tools/gitTools.test.ts`
- `src/agent/agent.workspaceReview.test.ts`
- `src/agent/agent.workspaceReviewDescriptor.test.ts`
- `src/agent/agent.workspaceFile.test.ts`
- `src/index.ts` only when public provider symbols are exported; this plan does not require exporting them.

**Modify in `packages/mywork`**

- `src/client/types.ts`
- `src/hooks/workspacePaneState.ts`
- `src/hooks/workspacePaneState.test.ts`
- `src/hooks/useWorkspacePane.ts`
- `src/components/workspace/WorkspaceExplorer.tsx`

**Commit from `myrmec`**

- `docs/superpowers/plans/2026-12-15-unified-working-set-review.md`

---

### Task 1: Add session-state host plumbing

**Files:**
- Modify: `agent-sdk/src/agent/agentProtocol.ts`
- Modify: `agent-sdk/src/host/HostSupervisor.ts`
- Test: `agent-sdk/src/host/HostSupervisor.refresh.test.ts`

**Interfaces:**
- Consumes: `HeadlessAgentSupervisorOptions`, `AgentConfig`.
- Produces: `AgentConfig.sessionStateRoot?: string`; `HeadlessAgentSupervisorOptions.sessionStateRoot?: string`.

- [x] **Step 1: Write failing test for explicit session state root**

Add to `agent-sdk/src/host/HostSupervisor.refresh.test.ts`:

```ts
  it("passes an explicit session state root into AgentConfig", () => {
    class ConfigProbeSupervisor extends HostSupervisor {
      public config(): AgentConfig {
        const options = (this as unknown as {
          agentOptions: { config: () => AgentConfig };
        }).agentOptions;
        return options.config();
      }
    }
    const supervisor = new ConfigProbeSupervisor({
      engineUrl: "http://engine.test",
      registrationKey: "myr_agent_test",
      workspaceRoot: "C:\\workspace",
      sessionStateRoot: "C:\\state",
      connection: new FakeConnection(),
    });
    expect(supervisor.config().workspaceRoot).toBe("C:\\workspace");
    expect(supervisor.config().sessionStateRoot).toBe("C:\\state");
  });
```

Add this import to the test file:

```ts
import type { AgentConfig } from "../agent/agentProtocol.js";
```

The test uses the existing private `agentOptions.config()` thunk owned by `AbstractSupervisor`; no network call is made.

- [x] **Step 2: Run the failing test**

```powershell
Set-Location -LiteralPath 'C:\gitrepos\myrmecai\agent-sdk'
npm test -- src/host/HostSupervisor.refresh.test.ts
```

Expected: FAIL/compile error because `sessionStateRoot` is not a valid option.

- [x] **Step 3: Add the config fields**

In `agent-sdk/src/agent/agentProtocol.ts`, add to `AgentConfig`:

```ts
  /** Host-level root for per-session working-set journals and shadows. */
  sessionStateRoot?: string;
```

In `agent-sdk/src/host/HostSupervisor.ts`, add to `HeadlessAgentSupervisorOptions`:

```ts
  /** Root for per-session working-set journals and shadows. */
  sessionStateRoot?: string;
```

Add to the `AgentConfig` returned by the thunk:

```ts
          sessionStateRoot:
            options.sessionStateRoot ??
            process.env.MYRMEC_SESSION_STATE_ROOT ??
            (process.platform === "win32"
              ? `${process.env.TEMP ?? "C:\\Windows\\Temp"}\\myrmec-session-state`
              : "/tmp/myrmec-session-state"),
```

- [x] **Step 4: Run the test**

```powershell
npm test -- src/host/HostSupervisor.refresh.test.ts
```

Expected: PASS.

- [x] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/agentProtocol.ts src/host/HostSupervisor.ts src/host/HostSupervisor.refresh.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(agent): add session state root config"
```

---

### Task 2: Add `WorkingSetStore` with atomic journal and shadow files

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorkingSetTypes.ts`
- Create: `agent-sdk/src/agent/workspace/WorkingSetStore.ts`
- Create: `agent-sdk/src/agent/workspace/WorkingSetStore.test.ts`

**Interfaces:**
- Consumes: `node:fs/promises`, `node:path`, `createHash`.
- Produces:
  - `type ReviewMode = "working-set" | "git-worktree";`
  - `interface PendingEntry { path: string; baseHash: string | null; agentHash: string | null; baseSizeBytes: number | null; agentSizeBytes: number | null; isBinary: boolean; casToken: string; baselineFile: string | null; recoveryRequired?: boolean; }`
  - `interface WorkingSetJournal { version: 1; baseCommitSha: string | null; entries: Record<string, PendingEntry>; }`
  - `class WorkingSetStore { constructor(opts: { sessionId: string; sessionStateRoot: string; livePath: string; baseCommitSha?: string | null }); init(): Promise<void>; load(): Promise<WorkingSetJournal>; save(journal): Promise<void>; stageBaseline(relativePath, bytes|null): Promise<string | null>; discardBaseline(baselineFile): Promise<void>; readBaseline(entry): Promise<Buffer|null>; cleanup(): Promise<void>; paths: { root; shadowPath; journalPath }; }`
- v1 scope: exactly one active Agent worker per session. No cross-worker OS lock, lock directory, stale lock quarantine, or multi-process write arbitration is required. A per-instance promise queue is sufficient because a restarted worker reloads the persisted journal before accepting writes.

- [x] **Step 1: Replace Task 2 with the simplified single-worker store**

The current Task 2 implementation in `agent-sdk/src/agent/workspace/WorkingSetStore.ts` and `WorkingSetStore.test.ts` has accumulated a cross-worker OS-lock design that is out of scope. Replace both files with the simple single-worker implementation below. Keep `WorkingSetTypes.ts` unchanged except for any shape needed by the code below.

Create/overwrite `agent-sdk/src/agent/workspace/WorkingSetStore.test.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
import { describe, expect, it } from "vitest";
import { mkdir, mkdtemp, readFile, rm, stat } from "node:fs/promises";
import path from "node:path";
import { tmpdir } from "node:os";
import { WorkingSetStore } from "./WorkingSetStore.js";

describe("WorkingSetStore", () => {
  it("creates state outside the live path and round-trips journal/baseline bytes", async () => {
    const temp = await mkdtemp(path.join(tmpdir(), "working-set-store-"));
    const livePath = path.join(temp, "live");
    const stateRoot = path.join(temp, "state");
    const store = new WorkingSetStore({
      sessionId: "session-1",
      sessionStateRoot: stateRoot,
      livePath,
      baseCommitSha: "head",
    });
    await store.init();

    const baselineFile = await store.stageBaseline("a.ts", Buffer.from("before", "utf8"));
    const journal = await store.load();
    journal.entries["a.ts"] = {
      path: "a.ts",
      baseHash: "base",
      agentHash: "agent",
      baseSizeBytes: 6,
      agentSizeBytes: 5,
      isBinary: false,
      casToken: "a.ts:base:agent",
      baselineFile,
    };
    await store.save(journal);

    const reloaded = await store.load();
    const bytes = await store.readBaseline(reloaded.entries["a.ts"]);
    expect(bytes?.toString("utf8")).toBe("before");
    expect(reloaded.baseCommitSha).toBe("head");
    expect((await stat(store.paths.shadowPath)).isDirectory()).toBe(true);
    expect(store.paths.shadowPath.startsWith(livePath)).toBe(false);
    await store.cleanup();
    await expect(stat(store.paths.root)).rejects.toMatchObject({ code: "ENOENT" });
  });

  it("represents absent baselines with a null baselineFile", async () => {
    const temp = await mkdtemp(path.join(tmpdir(), "working-set-store-"));
    const store = new WorkingSetStore({
      sessionId: "session-2",
      sessionStateRoot: path.join(temp, "state"),
      livePath: path.join(temp, "live"),
    });
    await store.init();
    const baselineFile = await store.stageBaseline("new.ts", null);
    expect(baselineFile).toBeNull();
    await rm(temp, { recursive: true, force: true });
  });

  it("rejects a state root inside livePath", async () => {
    const temp = await mkdtemp(path.join(tmpdir(), "working-set-store-"));
    const livePath = path.join(temp, "live");
    await mkdir(livePath, { recursive: true });
    expect(() => new WorkingSetStore({
      sessionId: "session-3",
      sessionStateRoot: path.join(livePath, "state"),
      livePath,
    })).toThrow("outside livePath");
    await rm(temp, { recursive: true, force: true });
  });

  it("preserves the first baseline for a path", async () => {
    const temp = await mkdtemp(path.join(tmpdir(), "working-set-store-"));
    const store = new WorkingSetStore({
      sessionId: "session-4",
      sessionStateRoot: path.join(temp, "state"),
      livePath: path.join(temp, "live"),
    });
    await store.init();
    const first = await store.stageBaseline("a.ts", Buffer.from("first", "utf8"));
    const second = await store.stageBaseline("a.ts", Buffer.from("second", "utf8"));
    expect(second).toBe(first);
    const bytes = await store.readBaseline({ baselineFile: first });
    expect(bytes?.toString("utf8")).toBe("first");
    await rm(temp, { recursive: true, force: true });
  });
});
```

- [x] **Step 2: Run failing test**

Before replacing the current implementation, add the three regression tests named below so RED is meaningful:
- repeated `cleanup()` on an old handle does not delete state written by a fresh instance for the same session;
- state root containing `livePath` is rejected;
- `casToken: null` journal is rejected.

Run:

```powershell
npm test -- src/agent/workspace/WorkingSetStore.test.ts
```

Expected: RED for one or more of these three tests against the current implementation.

- [x] **Step 3: Implement types and store**

Create `agent-sdk/src/agent/workspace/WorkingSetTypes.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
export type ReviewMode = "working-set" | "git-worktree";

export interface PendingEntry {
  path: string;
  baseHash: string | null;
  agentHash: string | null;
  baseSizeBytes: number | null;
  agentSizeBytes: number | null;
  isBinary: boolean;
  casToken: string;
  baselineFile: string | null;
  recoveryRequired?: boolean;
}

export interface WorkingSetJournal {
  version: 1;
  baseCommitSha: string | null;
  entries: Record<string, PendingEntry>;
}
```

Overwrite `agent-sdk/src/agent/workspace/WorkingSetStore.ts` with the simplified single-worker store below. It uses a per-instance promise queue for same-worker async operations, validates the journal shape, enforces lexical containment outside `livePath`, rejects unsafe baselines, and preserves first baseline bytes. It intentionally does not implement cross-worker OS locks, stale lock quarantine, or multi-process write arbitration.

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
import { createHash, randomUUID } from "node:crypto";
import { mkdir, readFile, rename, rm, stat, writeFile } from "node:fs/promises";
import path from "node:path";
import type { PendingEntry, WorkingSetJournal } from "./WorkingSetTypes.js";

const HEX64_RE = /^[0-9a-f]{64}$/;

export interface WorkingSetStoreOptions {
  sessionId: string;
  sessionStateRoot: string;
  livePath: string;
  baseCommitSha?: string | null;
}

export class WorkingSetStore {
  readonly paths: { root: string; shadowPath: string; journalPath: string };
  private queue: Promise<void> = Promise.resolve();
  private closed = false;

  constructor(private readonly opts: WorkingSetStoreOptions) {
    if (opts.sessionId.trim() === "") throw new Error("sessionId is required");
    const livePath = path.resolve(opts.livePath);
    const stateRoot = path.resolve(opts.sessionStateRoot);
    assertDisjoint(stateRoot, livePath);
    const segment = makeRootSegment(opts.sessionId);
    const root = path.join(stateRoot, "working-sets", segment);
    assertDisjoint(root, livePath);
    this.paths = {
      root,
      shadowPath: path.join(root, "base"),
      journalPath: path.join(root, "journal.json"),
    };
  }

  async init(): Promise<void> {
    return this.enqueue(async () => {
      await mkdir(this.paths.shadowPath, { recursive: true });
      await this.loadUnlocked();
    });
  }

  async load(): Promise<WorkingSetJournal> {
    return this.enqueue(() => this.loadUnlocked());
  }

  async save(journal: WorkingSetJournal): Promise<void> {
    validateJournal(journal);
    return this.enqueue(() => this.saveUnlocked(journal));
  }

  async stageBaseline(relativePath: string, bytes: Buffer | null): Promise<string | null> {
    return this.enqueue(async () => {
      if (bytes === null) return null;
      const name = createHash("sha256").update(relativePath).digest("hex");
      const destination = path.join(this.paths.shadowPath, name);
      if (await exists(destination)) return name;
      await mkdir(this.paths.shadowPath, { recursive: true });
      const temp = `${destination}.${randomUUID()}.tmp`;
      await writeFile(temp, bytes);
      try {
        await rename(temp, destination);
      } finally {
        await rm(temp, { force: true });
      }
      return name;
    });
  }

  async discardBaseline(baselineFile: string | null): Promise<void> {
    return this.enqueue(async () => {
      if (baselineFile === null) return;
      if (!HEX64_RE.test(baselineFile)) throw new Error("Invalid baselineFile");
      await rm(path.join(this.paths.shadowPath, baselineFile), { force: true });
    });
  }

  async readBaseline(entry: { baselineFile: string | null }): Promise<Buffer | null> {
    return this.enqueue(async () => {
      if (entry.baselineFile === null) return null;
      if (!HEX64_RE.test(entry.baselineFile)) throw new Error("Invalid baselineFile");
      return readFile(path.join(this.paths.shadowPath, entry.baselineFile));
    });
  }

  async cleanup(): Promise<void> {
    if (this.closed) return;
    this.closed = true;
    const previous = this.queue;
    let release!: () => void;
    this.queue = new Promise<void>((resolve) => { release = resolve; });
    await previous.catch(() => undefined);
    try {
      await rm(this.paths.root, { recursive: true, force: true });
    } finally {
      release();
    }
  }

  private async enqueue<T>(fn: () => Promise<T>): Promise<T> {
    this.rejectIfClosed();
    const previous = this.queue;
    let release!: () => void;
    this.queue = new Promise<void>((resolve) => { release = resolve; });
    await previous.catch(() => undefined);
    try {
      this.rejectIfClosed();
      return await fn();
    } finally {
      release();
    }
  }

  private rejectIfClosed(): void {
    if (this.closed) throw new Error("WorkingSetStore is closed");
  }

  private async loadUnlocked(): Promise<WorkingSetJournal> {
    try {
      const text = await readFile(this.paths.journalPath, "utf8");
      try {
        return validateJournal(JSON.parse(text));
      } catch (err) {
        throw new Error(`Invalid journal: ${(err as Error).message}`, { cause: err });
      }
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== "ENOENT") throw err;
      const journal: WorkingSetJournal = {
        version: 1,
        baseCommitSha: this.opts.baseCommitSha ?? null,
        entries: {},
      };
      await this.saveUnlocked(journal);
      return journal;
    }
  }

  private async saveUnlocked(journal: WorkingSetJournal): Promise<void> {
    validateJournal(journal);
    await mkdir(this.paths.root, { recursive: true });
    const temp = `${this.paths.journalPath}.${randomUUID()}.tmp`;
    await writeFile(temp, JSON.stringify(journal, null, 2), "utf8");
    try {
      await rename(temp, this.paths.journalPath);
    } finally {
      await rm(temp, { force: true });
    }
  }
}

function assertDisjoint(candidate: string, livePath: string): void {
  const a = path.resolve(candidate);
  const b = path.resolve(livePath);
  const rel = path.relative(a, b);
  const liveInsideCandidate = rel === "" || (!path.isAbsolute(rel) && !rel.split(path.sep).includes(".."));
  const candidateRel = path.relative(b, a);
  const candidateInsideLive = candidateRel === "" || (!path.isAbsolute(candidateRel) && !candidateRel.split(path.sep).includes(".."));
  if (liveInsideCandidate || candidateInsideLive) {
    throw new Error(`Working-set state must be outside livePath: ${candidate}`);
  }
}

function makeRootSegment(sessionId: string): string {
  const safe = sessionId.replace(/[^a-zA-Z0-9_-]/g, "_");
  const hash = createHash("sha256").update(sessionId).digest("hex").slice(0, 12);
  return `${safe}-${hash}`;
}

function validateJournal(value: unknown): WorkingSetJournal {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error("journal must be an object");
  const journal = value as Record<string, unknown>;
  if (journal.version !== 1) throw new Error("unsupported journal version");
  if (journal.baseCommitSha !== null && typeof journal.baseCommitSha !== "string") throw new Error("baseCommitSha must be string or null");
  if (typeof journal.entries !== "object" || journal.entries === null || Array.isArray(journal.entries)) throw new Error("entries must be an object");
  for (const [key, entry] of Object.entries(journal.entries)) validateEntry(key, entry);
  return journal as unknown as WorkingSetJournal;
}

function validateEntry(key: string, value: unknown): void {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`entry ${key} must be an object`);
  const entry = value as Record<string, unknown>;
  const stringOrNull = ["baseHash", "agentHash", "baselineFile"] as const;
  for (const field of stringOrNull) {
    const v = entry[field];
    if (v !== null && typeof v !== "string") throw new Error(`entry ${key}.${field} must be string or null`);
  }
  if (typeof entry.path !== "string" || typeof entry.casToken !== "string") {
    throw new Error(`entry ${key}.path and entry ${key}.casToken must be strings`);
  }
  if (entry.path !== key) throw new Error(`entry ${key}.path must match key`);
  if (entry.baselineFile !== null && !HEX64_RE.test(entry.baselineFile as string)) throw new Error(`entry ${key}.baselineFile is invalid`);
  for (const field of ["baseSizeBytes", "agentSizeBytes"] as const) {
    const v = entry[field];
    if (v !== null && (!Number.isSafeInteger(v) || (v as number) < 0)) throw new Error(`entry ${key}.${field} must be a non-negative integer or null`);
  }
  if (typeof entry.isBinary !== "boolean") throw new Error(`entry ${key}.isBinary must be boolean`);
  if (entry.recoveryRequired !== undefined && typeof entry.recoveryRequired !== "boolean") throw new Error(`entry ${key}.recoveryRequired must be boolean`);
}

async function exists(file: string): Promise<boolean> {
  return stat(file).then(() => true, (err: NodeJS.ErrnoException) => {
    if (err.code === "ENOENT") return false;
    throw err;
  });
}

export type { WorkingSetJournal };
```

- [x] **Step 4: Run passing test**

```powershell
npm test -- src/agent/workspace/WorkingSetStore.test.ts
```

Expected: PASS, 12 tests. The four brief tests cover state outside `livePath`, absent baselines, inside-`livePath` rejection, and first-baseline preservation. Add eight focused tests covering synchronous cleanup close, queued-before-close rejection, invalid `baselineFile`, malformed journal, no cross-worker lock exports, repeated-cleanup idempotence/restart safety, livePath-inside-state-root rejection, and `casToken:null` rejection.

- [x] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/WorkingSetTypes.ts src/agent/workspace/WorkingSetStore.ts src/agent/workspace/WorkingSetStore.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "refactor(agent): simplify working-set store for one worker"
```

---

### Task 3: Add `WorkingSetFilesystemBackend` copy-before-first-write

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorkingSetFilesystemBackend.ts`
- Create: `agent-sdk/src/agent/workspace/WorkingSetFilesystemBackend.test.ts`
- Modify: `agent-sdk/src/agent/workspace/WorkingSetStore.ts`

**Interfaces:**
- Consumes: `BackendProtocolV2`, `FilesystemBackend`, `WorkingSetStore`, `WorktreePathGuard`.
- Produces: `class WorkingSetFilesystemBackend implements BackendProtocolV2` with constructor `(opts: { backend: BackendProtocolV2; livePath: string; store: WorkingSetStore; guard?: WorktreePathGuard })`.

- [x] **Step 1: Write failing backend test**

Create `agent-sdk/src/agent/workspace/WorkingSetFilesystemBackend.test.ts` with injected fake backend and real temp store. It must assert:

1. first `write` stages one baseline and adds one pending entry;
2. second `write` preserves original baseline and updates `agentHash`;
3. new file has `baselineFile: null`;
4. failed delegated mutation leaves no journal entry and no baseline file;
5. traversal is rejected with `ReviewForbiddenError`.

Use `createHash("node:crypto")`, `mkdtemp`, `readFile`, `mkdir`, `writeFile`, `rm` and a fake backend object whose typed methods return `{ filesUpdate: null }`.

- [x] **Step 2: Run failing test**

```powershell
npm test -- src/agent/workspace/WorkingSetFilesystemBackend.test.ts
```

Expected: FAIL because `WorkingSetFilesystemBackend` does not exist.

- [x] **Step 3: Implement backend wrapper**

Create `agent-sdk/src/agent/workspace/WorkingSetFilesystemBackend.ts` implementing the full `BackendProtocolV2` surface by delegating read/list/search methods to the wrapped backend and wrapping `write`, `edit`, `delete`, and `uploadFiles`.

Required helper signatures:

```ts
function sha256(bytes: Buffer | null): string | null;
function isBinaryBytes(bytes: Buffer | null): boolean;
function canonicalDelegatePath(livePath: string, filePath: string): { delegatePath: string; key: string; absolute: string };
```

The wrapper must use one canonical target rule. For `FilesystemBackend({ rootDir: livePath, virtualMode: true })`, the delegate resolves a key as `path.resolve(livePath, key.startsWith("/") ? key.slice(1) : key)`. The wrapper must:

1. Reject raw paths whose trimmed form differs, empty/root-only keys, Windows drive-relative/rooted forms, and traversal.
2. Compute `delegatePath = path.resolve(livePath, virtualKey)` using the exact production rule.
3. Compute `key = path.relative(livePath, delegatePath)` with `/` separators.
4. Reject when `delegatePath` is outside `livePath` or `key` is empty.
5. Pass `key` to `WorktreePathGuard`, `WorkingSetStore`, and `absolute()`.
6. Pass the ORIGINAL `filePath` to the delegate only after proving that `delegatePath` is the exact target; otherwise reject. This prevents the wrapper from journaling one file while the delegate writes another.
7. Reject equivalent-but-not-identical spellings (`./a.ts`, `//a.ts`, `dir//a.ts`) or canonicalize them to the same `key` before both staging and delegation. v1 should prefer rejection for all forms that would make the delegate target and canonical key differ from a simple `path.relative()` identity.

`failedPaths` for `uploadFiles` must map failures by input index/identity, not by re-normalizing arbitrary `result.path` strings from the delegate.

Required mutation algorithm:

```ts
private async beforeMutation(paths: string[]): Promise<PendingEntry[]> {
  const journal = await this.store.load();
  const staged: PendingEntry[] = [];
  for (const relative of paths) {
    const normalized = normalizeRelative(relative);
    await this.guard.resolve(this.livePath, normalized);
    const existing = journal.entries[normalized];
    if (existing !== undefined) {
      staged.push(existing);
      continue;
    }
    const absolute = path.join(this.livePath, ...normalized.split("/"));
    const bytes = await readFile(absolute).catch((err: NodeJS.ErrnoException) => {
      if (err.code === "ENOENT") return null;
      throw err;
    });
    const baselineFile = await this.store.stageBaseline(normalized, bytes);
    staged.push({
      path: normalized,
      baseHash: sha256(bytes),
      agentHash: sha256(bytes),
      baseSizeBytes: bytes?.length ?? null,
      agentSizeBytes: bytes?.length ?? null,
      isBinary: isBinaryBytes(bytes),
      casToken: `${normalized}:${sha256(bytes) ?? "absent"}:${sha256(bytes) ?? "absent"}`,
      baselineFile,
    });
  }
  return staged;
}

private async afterMutation(staged: PendingEntry[], ok: boolean): Promise<void> {
  if (!ok) {
    for (const entry of staged) await this.store.discardBaseline(entry.baselineFile);
    return;
  }
  const journal = await this.store.load();
  for (const entry of staged) {
    const absolute = path.join(this.livePath, ...entry.path.split("/"));
    const bytes = await readFile(absolute).catch((err: NodeJS.ErrnoException) => {
      if (err.code === "ENOENT") return null;
      throw err;
    });
    const agentHash = sha256(bytes);
    const baseHash = entry.baseHash;
    const current = journal.entries[entry.path] ?? entry;
    current.agentHash = agentHash;
    current.agentSizeBytes = bytes?.length ?? null;
    current.isBinary = entry.isBinary || isBinaryBytes(bytes);
    current.casToken = `${entry.path}:${baseHash ?? "absent"}:${agentHash ?? "absent"}`;
    current.baselineFile = entry.baselineFile;
    journal.entries[entry.path] = current;
  }
  await this.store.save(journal);
}
```

For `write`, `edit`, and `delete`, call `canonicalDelegatePath(livePath, filePath)` first, then `beforeMutation([canonical.key])`, delegate with the original path only when the canonical target was accepted, then `afterMutation(staged, result.error === undefined)`. For `uploadFiles`, canonicalize every input path first, call `beforeMutation(canonical.map(c => c.key))`, delegate, and map structured successes/failures by input index. Discard only freshly staged baselines for failed entries, preserving existing pending baselines.

- [x] **Step 4: Add `baselineBytes` helper to store**

Add this method to `WorkingSetStore` so backend tests can assert staged bytes directly:

```ts
  async baselineBytes(baselineFile: string | null): Promise<Buffer | null> {
    return this.readBaseline({ baselineFile });
  }
```

- [x] **Step 5: Run passing test**

```powershell
npm test -- src/agent/workspace/WorkingSetFilesystemBackend.test.ts
```

Expected: PASS, 5 tests.

- [x] **Step 6: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/WorkingSetFilesystemBackend.ts src/agent/workspace/WorkingSetFilesystemBackend.test.ts src/agent/workspace/WorkingSetStore.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(agent): snapshot working-set edits before writes"
```

---

### Task 4: Add `FilesystemTreeReader`

**Files:**
- Create: `agent-sdk/src/agent/workspace/FilesystemTreeReader.ts`
- Create: `agent-sdk/src/agent/workspace/FilesystemTreeReader.test.ts`

**Interfaces:**
- Consumes: `WorktreeTreeReader.TreeSnapshot`, `WorktreePathGuard`, `WorkingSetJournal`.
- Produces: `class FilesystemTreeReader { constructor(opts?: { readDir?: ...; stat?: ...; guard?: WorktreePathGuard }); readTree(opts: { repoPath: string; parent?: string; depth?: number; limit?: number; cursor?: string; journal?: WorkingSetJournal; baseCommitSha?: string | null }): Promise<TreeSnapshot>; }`.

- [x] **Step 1: Write failing tree reader test**

Create `agent-sdk/src/agent/workspace/FilesystemTreeReader.test.ts` with a real temp directory containing `a.ts`, `src/b.ts`, `node_modules/x.ts`, `.git/config`, `link` symlink only when symlink creation succeeds. Assert:

- `supported: true`;
- root depth 1 returns `a.ts`, `src/`, and `link` but not denied entries;
- `journal` overlay marks `a.ts` `MODIFIED`;
- pagination returns `truncated: true` and cursor `"1"` when `limit: 1`;
- absolute/`..` parent rejects;
- optional `baseCommitSha` is echoed.

- [x] **Step 2: Run failing test**

```powershell
npm test -- src/agent/workspace/FilesystemTreeReader.test.ts
```

Expected: FAIL because `FilesystemTreeReader` does not exist.

- [x] **Step 3: Implement reader**

Create `agent-sdk/src/agent/workspace/FilesystemTreeReader.ts`:

- import `readdir`, `lstat` from `node:fs/promises`;
- import `path` from `node:path`;
- import `createHash` from `node:crypto`;
- import `type { TreeEntry, TreeSnapshot }` from `./WorktreeTreeReader.js`;
- import `WorktreePathGuard` and `type WorkingSetJournal`.

Use bounded BFS over `parent` up to `depth`, with `DEFAULT_LIMIT = 200`, `MAX_LIMIT = 1000`, `MAX_DEPTH = 3`, and cursor as a numeric offset. Sort entries by path. For each `Dirent`:

```ts
const kind = entry.isDirectory() ? "DIRECTORY" : entry.isSymbolicLink() ? "SYMLINK" : "FILE";
const changeStatus = journal?.entries[rel] === undefined
  ? "UNCHANGED"
  : journal.entries[rel].baseHash === null
    ? "ADDED"
    : journal.entries[rel].agentHash === null
      ? "DELETED"
      : "MODIFIED";
const blobHash = kind === "FILE" ? createHash("sha256").update(rel).digest("hex") : null;
```

`blobHash` is a deterministic placeholder for UI identity; it is not used by working-set review. Do not read file bytes in the tree reader. Return `supported: true`, `baseCommitSha: opts.baseCommitSha ?? null`, `parent`, `entries`, `truncated`, `cursor`, `totalEntries`.

- [x] **Step 4: Run passing test**

```powershell
npm test -- src/agent/workspace/FilesystemTreeReader.test.ts
```

Expected: PASS.

- [x] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/FilesystemTreeReader.ts src/agent/workspace/FilesystemTreeReader.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(agent): add filesystem workspace tree reader"
```

---

### Task 5: Add `WorkingSetReviewService`

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorkingSetReviewService.ts`
- Create: `agent-sdk/src/agent/workspace/WorkingSetReviewService.test.ts`

**Interfaces:**
- Consumes: `WorkingSetStore`, `WorktreePathGuard`, `ReviewCasToken`, `ReviewItem`, `ReviewFileSnapshot`, `ReviewListSnapshot`, `ReviewMutationResult`, `casTokenFor`, `ReviewStaleError`, `ReviewForbiddenError`.
- Produces: `class WorkingSetReviewService { constructor(opts: { livePath: string; store: WorkingSetStore; guard?: WorktreePathGuard; maxBytes?: number }); list(): Promise<ReviewListSnapshot & { reviewMode: "working-set"; acceptLabel: "Keep" }>; file(relativePath): Promise<ReviewFileSnapshot>; keep(tokens): Promise<ReviewMutationResult>; undo(tokens): Promise<ReviewMutationResult>; }`.

- [x] **Step 1: Write failing review service test**

Create `agent-sdk/src/agent/workspace/WorkingSetReviewService.test.ts` with real temp dirs:

- seed journal with one baseline and modified live file, one absent-baseline added file, and one baseline with live file deleted;
- assert `list()` returns three items with correct kinds and refreshed CAS tokens and capability metadata;
- assert `file("a.ts")` contains `before`, `after`, and a unified diff;
- assert `keep([token])` clears journal/shadow and leaves live bytes unchanged;
- assert `undo([token])` restores `before` and clears journal/shadow;
- assert stale token throws `ReviewStaleError` with `current`;
- assert binary bytes produce `isBinary: true` and `diff: ""`.

- [x] **Step 2: Run failing test**

```powershell
npm test -- src/agent/workspace/WorkingSetReviewService.test.ts
```

Expected: FAIL because `WorkingSetReviewService` does not exist.

- [x] **Step 3: Implement service**

Create `agent-sdk/src/agent/workspace/WorkingSetReviewService.ts`:

- helper `sha256(bytes: Buffer | null): string | null`;
- helper `readLive(relative): Promise<Buffer | null>` using `readFile` and treating `ENOENT` as `null`;
- helper `readBase(entry)` using `store.readBaseline`;
- helper `kindOf(baseBytes, agentBytes)`;
- helper `isBinaryBytes(bytes)`;
- helper `unifiedDiff(filePath, base, agent)` copied from [WorktreeReviewService.ts](../../../../agent-sdk/src/agent/workspace/WorktreeReviewService.ts) with the same output shape.

`list()` must:

1. `journal = await store.load()`;
2. for each entry:
   - guard.resolve for live path;
   - read base/live bytes;
   - recompute hashes;
   - if both hashes are `null`, delete the entry;
   - if hashes are equal, delete the entry and discard baseline;
   - otherwise refresh `agentHash`, `agentSizeBytes`, `isBinary`, and `casToken`;
3. save journal once;
4. return `{ supported: true, items, baseCommitSha: journal.baseCommitSha, reviewMode: "working-set", acceptLabel: "Keep", commitAllowed: items.length === 0 }`.

`file(relativePath)` must call `list()`, find the item, read base/agent bytes, bound to `maxBytes ?? 256 * 1024`, and return `ReviewFileSnapshot`.

`keep(tokens)` and `undo(tokens)` must:

1. reject empty and duplicate tokens with `ReviewForbiddenError`;
2. call `list()`;
3. verify each `token.casToken === item.casToken`, otherwise throw `ReviewStaleError("Review token is stale", current.items)`;
4. for `keep`, delete journal entries and discard baselines;
5. for `undo`, reread live bytes, verify hash still equals `agentHash`, then atomically restore bytes with temp-file rename or `rm` when base is null;
6. save journal and return `ReviewMutationResult`.

- [x] **Step 4: Run passing test**

```powershell
npm test -- src/agent/workspace/WorkingSetReviewService.test.ts
```

Expected: PASS.

- [x] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/WorkingSetReviewService.ts src/agent/workspace/WorkingSetReviewService.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(agent): review diffs from working-set baseline"
```

---

### Task 6: Add `WorkspaceProvider`

**Files:**
- Create: `agent-sdk/src/agent/workspace/WorkspaceProvider.ts`
- Create: `agent-sdk/src/agent/workspace/WorkspaceProvider.test.ts`

**Interfaces:**
- Consumes: `WorkingSetStore`, `WorkingSetReviewService`, `FilesystemTreeReader`, `WorktreeFileReader`, `WorkspaceContentUploader`, `buildFileContent`, `buildReviewContentBytes`, `ReviewCasToken`.
- Produces: `class WorkspaceProvider { constructor(opts: { sessionId: string; livePath: string; store: WorkingSetStore; uploader?: WorkspaceContentUploader; reviewService?: WorkingSetReviewService; treeReader?: FilesystemTreeReader; fileReader?: WorktreeFileReader; baseCommitSha?: string | null }); init(): Promise<void>; tree(args): Promise<TreeSnapshot & { reviewMode; acceptLabel }>; file(path, requestId): Promise<WorkspaceContentDescriptor>; reviewList(): Promise<ReviewListSnapshot & { reviewMode; acceptLabel }>; reviewFile(path, requestId): Promise<WorkspaceContentDescriptor>; apply(tokens): Promise<ReviewMutationResult>; undo(tokens): Promise<ReviewMutationResult>; list(): Promise<ReviewListSnapshot>; cleanup(): Promise<void>; }`.

- [x] **Step 1: Write failing provider test**

Create `agent-sdk/src/agent/workspace/WorkspaceProvider.test.ts` using a fake uploader:

```ts
const uploader = {
  upload: vi.fn(async (opts) => ({
    contentId: "content-1",
    sessionId: opts.sessionId,
    requestId: opts.metadata.requestId,
    kind: opts.metadata.kind,
    sizeBytes: opts.bytes.length,
    sha256: "sha",
    mediaType: opts.metadata.mediaType,
    isBinary: opts.metadata.isBinary,
    truncated: opts.metadata.truncated,
    expiresAt: new Date(0).toISOString(),
  })),
};
```

Assert:

- `tree()` returns `supported: true`, `reviewMode: "working-set"`, `acceptLabel: "Keep"`;
- `file()` returns a `FILE` descriptor;
- `reviewFile()` returns a `REVIEW_FILE` descriptor;
- `apply()` calls `keep()`;
- `undo()` calls `undo()`;
- `list()` returns a `ReviewListSnapshot` for the commit gate.

- [x] **Step 2: Run failing test**

```powershell
npm test -- src/agent/workspace/WorkspaceProvider.test.ts
```

Expected: FAIL because `WorkspaceProvider` does not exist.

- [x] **Step 3: Implement provider**

Create `agent-sdk/src/agent/workspace/WorkspaceProvider.ts` with the interface above.

Implementation rules:

- `init()` calls `store.init()`.
- `tree(args)` calls `treeReader.readTree({ repoPath: livePath, parent, depth, limit, cursor, journal: await store.load(), baseCommitSha })`, then spreads `reviewMode: "working-set"`, `acceptLabel: "Keep"`.
- `file()` calls `fileReader.read({ repoPath: livePath, path })`, `buildFileContent`, and uploader `kind: "FILE"`.
- `reviewList()` calls `reviewService.list()`.
- `reviewFile()` calls `reviewService.file(path)`, `buildReviewContentBytes`, and uploader `kind: "REVIEW_FILE"`.
- `apply()` delegates to `reviewService.keep(tokens)`.
- `undo()` delegates to `reviewService.undo(tokens)`.
- `list()` returns `reviewService.list()`.
- Throw `WORKSPACE_CONTENT_UNAVAILABLE` when uploader is missing for descriptor actions.
- `cleanup()` calls `store.cleanup()`.

- [x] **Step 4: Run passing test**

```powershell
npm test -- src/agent/workspace/WorkspaceProvider.test.ts
```

Expected: PASS.

- [x] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/WorkspaceProvider.ts src/agent/workspace/WorkspaceProvider.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(agent): add unified workspace provider"
```

---

### Task 7: Refactor MANAGED Git to one live checkout

**Files:**
- Modify: `agent-sdk/src/agent/workspace/resolveWorkspace.ts`
- Modify: `agent-sdk/src/agent/workspace/resolveWorkspace.test.ts`
- Modify: `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.ts`
- Modify: `agent-sdk/src/agent/workspace/WorkspaceWorktreeManager.test.ts`

**Interfaces:**
- Consumes: `WorkspacePaths`, `WorkspaceChecker`.
- Produces: `WorkspacePaths.livePath?: string`; `WorkspaceWorktreeManager.prepare(source, paths): Promise<string>` prepares one checkout at `paths.livePath`.

- [x] **Step 1: Write failing resolver tests**

In `resolveWorkspace.test.ts`, replace the old two-worktree expectations with:

```ts
expect(r.livePath).toBe(path.join(repoDir, "checkout"));
expect(r.repoPath).toBe(r.livePath);
expect(r.agentWorktreePath).toBeUndefined();
expect(r.baseWorktreePath).toBeUndefined();
expect(r.checkout).toBe(true);
```

For LOCAL:

```ts
expect(r.livePath).toBe("/home/me/project");
expect(r.repoPath).toBe(r.livePath);
expect(r.checkout).toBe(false);
```

- [x] **Step 2: Run failing tests**

```powershell
npm test -- src/agent/workspace/resolveWorkspace.test.ts
```

Expected: FAIL on `livePath`.

- [x] **Step 3: Refactor resolver**

In `resolveWorkspace.ts`:

- add `livePath?: string` to `WorkspacePaths`;
- LOCAL branch sets `livePath: root`, `repoPath: root`, `checkout: false`;
- MANAGED Git branch sets:

```ts
const livePath = path.join(repoDir, "checkout");
return {
  workspaceRoot: root,
  workspacePath,
  repoPath: livePath,
  livePath,
  repoDir,
  gitDir: path.join(repoDir, "git"),
  baseCommitSha: opts.intent.source.sourceBaseCommit ?? null,
  checkout: true,
};
```

Remove `baseWorktreePath`, `agentWorktreePath` from active return values. Keep them in the interface as optional deprecated fields for compatibility.

- [x] **Step 4: Run resolver tests**

```powershell
npm test -- src/agent/workspace/resolveWorkspace.test.ts
```

Expected: PASS.

- [x] **Step 5: Write failing manager tests**

In `WorkspaceWorktreeManager.test.ts`, assert `prepare()`:

- creates `repoDir` and `livePath`;
- calls `git init` in `livePath`, fetches the source branch/commit into `FETCH_HEAD`, checks out the resolved SHA into `livePath`, and resolves `rev-parse HEAD`;
- writes `base-commit` under `repoDir`;
- never calls `worktree add`.

Remove `resetAgentFromBase` tests because there is no paired agent worktree.

- [x] **Step 6: Run failing manager tests**

```powershell
npm test -- src/agent/workspace/WorkspaceWorktreeManager.test.ts
```

Expected: FAIL because `prepare()` still adds two worktrees.

- [x] **Step 7: Refactor manager**

Replace `prepare()` with one ordinary working-tree checkout. Do not use a bare `--git-dir`/`--work-tree` checkout; the resulting tree must be a normal `.git` repository at `livePath` so existing Git tools work unchanged.

```ts
async prepare(source: GitSource, paths: WorkspacePaths): Promise<string> {
  if (!paths.repoDir || !paths.livePath) {
    throw new Error("workspace paths are incomplete");
  }
  await this.makeDirectory(paths.repoDir);
  await this.makeDirectory(paths.livePath);
  const marker = path.join(paths.repoDir, "base-commit");
  const stored = (await this.readText(marker).catch(() => "")).trim();
  if (stored !== "" && await this.pathExists(paths.livePath)) {
    const head = (await this.git(["rev-parse", "HEAD"], paths.livePath)).trim();
    if (head === stored) return stored;
  }
  await this.git(["init"], paths.livePath);
  const ref = source.sourceBaseCommit ?? source.sourceBranch;
  await this.git(["fetch", "--depth=1", source.repoUrl, ref], paths.livePath);
  const target = source.targetBranch ?? source.sourceBranch;
  await this.git(["checkout", "-B", target, "FETCH_HEAD"], paths.livePath);
  const sha = (await this.git(["rev-parse", "HEAD"], paths.livePath)).trim();
  await this.writeText(marker, sha);
  return sha;
}
```

`paths.gitDir` is no longer used by active checkout. Keep it optional in `WorkspacePaths` only for compatibility.

Delete `resetAgentFromBase`.

- [x] **Step 8: Run manager tests**

```powershell
npm test -- src/agent/workspace/WorkspaceWorktreeManager.test.ts
```

Expected: PASS.

- [x] **Step 9: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/resolveWorkspace.ts src/agent/workspace/resolveWorkspace.test.ts src/agent/workspace/WorkspaceWorktreeManager.ts src/agent/workspace/WorkspaceWorktreeManager.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "refactor(agent): use one live git checkout"
```

---

### Task 8: Wire working-set backend/provider into session context

**Files:**
- Modify: `agent-sdk/src/agent/runtime/backend.ts`
- Modify: `agent-sdk/src/agent/execution/SessionContext.ts`
- Modify: `agent-sdk/src/agent/agent.ts`
- Modify: `agent-sdk/src/agent/agent.workspaceFile.test.ts`
- Modify: `agent-sdk/src/agent/agent.workspaceReview.test.ts`
- Modify: `agent-sdk/src/agent/agent.workspaceReviewDescriptor.test.ts`

**Interfaces:**
- Consumes: `WorkingSetStore`, `WorkingSetFilesystemBackend`, `WorkspaceProvider`, `AgentConfig.sessionStateRoot`, `WorkspacePaths.livePath`.
- Produces: `SessionContext.workspaceProvider?: WorkspaceProvider`; `CreateSessionContextOptions.sessionStateRoot?: string`.

- [x] **Step 1: Write failing session context wiring tests**

Extend the three `agent.workspace*` tests to assert that a LOCAL session:

- has `context.workspaceProvider`;
- `workspace.tree` returns `supported: true` with `reviewMode: "working-set"`;
- `workspace.review.list` succeeds and does not emit `WORKSPACE_REVIEW_UNAVAILABLE`;
- `workspace.review.file` returns a descriptor when an uploader is configured.

Update test `SessionContext` paths to include `livePath` rather than paired worktree roots.

- [x] **Step 2: Run failing tests**

```powershell
npm test -- src/agent/agent.workspaceFile.test.ts src/agent/agent.workspaceReview.test.ts src/agent/agent.workspaceReviewDescriptor.test.ts
```

Expected: FAIL because `SessionContext` has no `workspaceProvider` and `agent.ts` still requires paired worktrees.

- [x] **Step 3: Update backend factory**

In `agent-sdk/src/agent/runtime/backend.ts`, import `WorkingSetFilesystemBackend` and add a new function:

```ts
export function workingSetBackendFor(opts: {
  paths: WorkspacePaths;
  hostType: HostType;
  store: WorkingSetStore;
  ide?: IdeBridge;
  roots?: string[];
}) {
  const inner = backendFor(opts.paths, opts.hostType, opts.ide, opts.roots);
  if (!opts.paths.livePath || !inner) return inner;
  return opts.roots && opts.roots.length > 1
    ? inner
    : new WorkingSetFilesystemBackend({
        backend: inner as BackendProtocolV2,
        livePath: opts.paths.livePath,
        store: opts.store,
      });
}
```

Multi-root LOCAL is outside v1. Add this concise code comment above the return:

```ts
// Multi-root LOCAL is unsupported by working-set tracking in v1; composite
// backends are intentionally not wrapped until per-root journals exist.
```

- [x] **Step 4: Update `SessionContext`**

Add to `SessionContext`:

```ts
  workspaceProvider?: WorkspaceProvider;
```

Add to `CreateSessionContextOptions`:

```ts
  sessionStateRoot?: string;
```

In `createSessionContext`, replace `cwd` fallback:

```ts
const livePath = paths.livePath ?? paths.repoPath ?? process.cwd();
const cwd = livePath;
```

Create the store and provider:

```ts
const stateRoot = opts.sessionStateRoot ?? path.join(
  process.platform === "win32"
    ? (process.env.TEMP ?? "C:\\Windows\\Temp")
    : "/tmp",
  "myrmec-session-state",
);
const store = new WorkingSetStore({
  sessionId,
  sessionStateRoot: stateRoot,
  livePath,
  baseCommitSha: paths.baseCommitSha ?? null,
});
await store.init();
const workspaceProvider = new WorkspaceProvider({
  sessionId,
  livePath,
  store,
  uploader: opts.workspaceContentUploader,
  baseCommitSha: paths.baseCommitSha ?? null,
});
```

Refactor `createSessionContext` to `export async function createSessionContext(...): Promise<SessionContext>` and update its single production caller in `agent.ts` to `await createSessionContext(...)`. Any test that calls `createSessionContext` directly must `await` it. `WorkingSetStore.init()` is idempotent and is awaited before provider construction.

Replace `WorktreeReviewService` construction with `workspaceProvider` for `gitTools` and `buildMyrmecTools` gate input. Pass `workingSetBackendFor({ paths, hostType, store, roots: opts.roots })` to `summarizationMiddleware` and `buildAgent`.

Add `workspaceProvider` to the returned context.

- [x] **Step 5: Update `Agent.init`**

In `agent.ts`:

- pass `sessionStateRoot: this.config.sessionStateRoot` into `createSessionContext`;
- `this.context = await createSessionContext(...)`;
- replace the `paths.baseWorktreePath && paths.agentWorktreePath` checkout condition with `paths.checkout && sessionData.workspace.kind === "git" && paths.livePath`;
- replace workspace interaction handlers with provider calls:
  - `answerWorkspaceTree` → `this.context.workspaceProvider.tree(args)`;
  - `answerWorkspaceFile` → `provider.file(path, requestId)`;
  - `answerWorkspaceReview` → `provider.reviewList()`, `provider.reviewFile()`, `provider.apply()`, `provider.undo()`;
- preserve `ok:false` error payloads and `ReviewStaleError` details;
- call `await this.context.workspaceProvider.cleanup()` in `onChannelClosed`.

- [x] **Step 6: Run passing session tests**

```powershell
npm test -- src/agent/agent.workspaceFile.test.ts src/agent/agent.workspaceReview.test.ts src/agent/agent.workspaceReviewDescriptor.test.ts
```

Expected: PASS.

- [x] **Step 7: Typecheck**

```powershell
npm run typecheck
```

Expected: PASS.

- [x] **Step 8: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/runtime/backend.ts src/agent/execution/SessionContext.ts src/agent/agent.ts src/agent/agent.workspaceFile.test.ts src/agent/agent.workspaceReview.test.ts src/agent/agent.workspaceReviewDescriptor.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(agent): wire unified workspace provider"
```

---

### Task 9: Rewire Git commit gate

**Files:**
- Modify: `agent-sdk/src/agent/tools/gitTools.ts`
- Modify: `agent-sdk/src/agent/tools/gitTools.test.ts`

**Interfaces:**
- Consumes: `WorkspaceProvider.list()` returning `ReviewListSnapshot`.
- Produces: `GitToolsDeps.workspaceProvider: Pick<WorkspaceProvider, "list">`; commit message `"Keep or undo pending files first."`.

- [x] **Step 1: Write failing git tool test**

In `gitTools.test.ts`, change the mock dependency name from `reviewService` to `workspaceProvider` and assert:

```ts
expect(result).toContain("Keep or undo pending files first.");
expect(workspaceProvider.list).toHaveBeenCalledOnce();
```

- [x] **Step 2: Run failing test**

```powershell
npm test -- src/agent/tools/gitTools.test.ts
```

Expected: FAIL because `GitToolsDeps` still declares `reviewService`.

- [x] **Step 3: Update git tools**

In `gitTools.ts`:

```ts
export interface GitToolsDeps {
  checkoutPath: string;
  remoteUrl?: string;
  workspaceProvider: Pick<WorkspaceProvider, "list">;
}
```

Replace `deps.reviewService.list()` with `deps.workspaceProvider.list()` and update the message to `"Keep or undo pending files first."`.

- [x] **Step 4: Run passing test**

```powershell
npm test -- src/agent/tools/gitTools.test.ts
```

Expected: PASS.

- [x] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/tools/gitTools.ts src/agent/tools/gitTools.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "refactor(agent): gate commits on working set"
```

---

### Task 10: Add MyWork capability metadata and Keep labels

**Files:**
- Modify: `packages/mywork/src/client/types.ts`
- Modify: `packages/mywork/src/hooks/workspacePaneState.ts`
- Modify: `packages/mywork/src/hooks/workspacePaneState.test.ts`
- Modify: `packages/mywork/src/hooks/useWorkspacePane.ts`
- Modify: `packages/mywork/src/components/workspace/WorkspaceExplorer.tsx`

**Interfaces:**
- Consumes: `TreeSnapshot`, `ReviewListSnapshot`, `ReviewMutationResult`.
- Produces: optional `reviewMode?: "working-set" | "git-worktree"` and `acceptLabel?: "Keep" | "Apply"`; state fields `reviewMode: "working-set" | "git-worktree"` and `acceptLabel: "Keep" | "Apply"`.

- [x] **Step 1: Write failing MyWork tests**

In `workspacePaneState.test.ts`, add:

```ts
it("stores working-set review capability from tree and review frames", () => {
  let state = initialWorkspacePaneState("c1");
  state = applyTreeFrame(state, {
    ...treeFrame("r1", "", []),
    result: {
      ...(treeFrame("r1", "", []).result as TreeSnapshot),
      reviewMode: "working-set",
      acceptLabel: "Keep",
    },
  });
  assert.equal(state.reviewMode, "working-set");
  assert.equal(state.acceptLabel, "Keep");
});
```

Add reducer tests that `settleAppliedEditors(state, ["a.ts"])` and the undo-result equivalent both settle diff editors and reload plain editors/tree ancestors. Because `settleAppliedEditors` currently takes applied paths only, add a pure helper `settleResolvedEditors(state, paths)` and use it for both apply and undo results.

- [x] **Step 2: Run failing tests**

```powershell
Set-Location -LiteralPath 'C:\gitrepos\myrmecai\packages\mywork'
npx --no-install tsx --test src/hooks/workspacePaneState.test.ts
```

Expected: FAIL because `reviewMode` and `settleResolvedEditors` do not exist.

- [x] **Step 3: Update types**

In `client/types.ts`, add to `TreeSnapshot` and `ReviewListSnapshot`:

```ts
  reviewMode?: "working-set" | "git-worktree";
  acceptLabel?: "Keep" | "Apply";
```

- [x] **Step 4: Update reducer state**

In `workspacePaneState.ts`:

- add `reviewMode` and `acceptLabel` to `WorkspacePaneState`;
- default them in `initialWorkspacePaneState()` to `"git-worktree"` and `"Apply"` for backward compatibility;
- in `applyTreeFrame`, set state from `snapshot.reviewMode` / `snapshot.acceptLabel` when present;
- in `applyReviewFrame` for `worktree.review.list`, set state from `snapshot.reviewMode` / `snapshot.acceptLabel` when present;
- add `settleResolvedEditors(state, paths)` with the current `settleAppliedEditors` logic and make `settleAppliedEditors` delegate to it;
- in `applyReviewFrame` for both apply and undo results, include `applied` and `undone` in the paths passed to follow-up refresh helpers.

- [x] **Step 5: Update `useWorkspacePane`**

In `handleFrame`, compute:

```ts
const resolvedPaths = [
  ...(applyResult?.applied ?? []),
  ...(undoResult?.undone ?? []),
];
```

Use `resolvedPaths` for `settleResolvedEditors`, open plain editor reloads, `expandedTreeParentsForPaths`, and review refresh. Keep review refresh on both result frame types.

- [x] **Step 6: Update labels**

In `WorkspaceExplorer.tsx`, derive:

```tsx
const acceptLabel = state.acceptLabel ?? "Apply";
```

Replace visible strings `"Apply All"` and `` `Apply ${item.path}` `` with `` `${acceptLabel} All` `` and `` `${acceptLabel} ${item.path}` ``. Keep the underlying `applyReview` method name unchanged.

- [x] **Step 7: Run passing tests and typecheck**

```powershell
npx --no-install tsx --test src/hooks/workspacePaneState.test.ts
npm run typecheck
```

Expected: PASS.

- [x] **Step 8: Commit**

```powershell
git -C C:\gitrepos\myrmecai\packages diff --check
git -C C:\gitrepos\myrmecai\packages add mywork/src/client/types.ts mywork/src/hooks/workspacePaneState.ts mywork/src/hooks/workspacePaneState.test.ts mywork/src/hooks/useWorkspacePane.ts mywork/src/components/workspace/WorkspaceExplorer.tsx
git -C C:\gitrepos\myrmecai\packages commit -m "feat(mywork): support working-set Keep and Undo"
```

`C:\gitrepos\myrmecai\packages` is the git root that owns `mywork`; stage only the five named files.

---

### Task 11: Full verification and documentation commit

**Files:**
- Modify: `myrmec/docs/superpowers/plans/2026-12-15-unified-working-set-review.md`
- No schema or ERD update: this implementation changes no database schema.
- No `myrmec-ee` decision-log update: the committed design spec is the decision artifact.

**Interfaces:**
- Consumes: all prior tasks.
- Produces: verified implementation and committed plan.

- [x] **Step 1: Run full Agent SDK suite**

```powershell
Set-Location -LiteralPath 'C:\gitrepos\myrmecai\agent-sdk'
npm test
```

Expected: PASS, 0 failures.

- [x] **Step 2: Run Agent SDK typecheck and build**

```powershell
npm run typecheck
npm run build
```

Expected: both PASS.

- [x] **Step 3: Run focused MyWork tests**

```powershell
Set-Location -LiteralPath 'C:\gitrepos\myrmecai\packages\mywork'
npx --no-install tsx --test src/hooks/workspacePaneState.test.ts src/hooks/workspacePaneSessionGate.test.ts
npm run typecheck
```

Expected: PASS.

- [x] **Step 4: Run Vite build**

```powershell
npx --no-install vite build
```

Expected: PASS.

- [x] **Step 5: Run Java verification**

```powershell
Set-Location -LiteralPath 'C:\gitrepos\myrmecai\myrmec\control\engine'
mvn -pl engine-core clean test
```

Expected: `BUILD SUCCESS`, `Tests run: ... Failures: 0, Errors: 0`.

- [x] **Step 6: Run whitespace check**

```powershell
git -C C:\gitrepos\myrmecai\myrmec diff --check
git -C C:\gitrepos\myrmecai\agent-sdk diff --check
git -C C:\gitrepos\myrmecai\packages\mywork diff --check
```

Expected: no output.

- [x] **Step 7: Commit the plan from `myrmec`**

```powershell
git -C C:\gitrepos\myrmecai\myrmec add docs/superpowers/plans/2026-12-15-unified-working-set-review.md
git -C C:\gitrepos\myrmecai\myrmec commit -m "docs: plan unified working-set review"
```

---

## Self-Review Notes

- Spec coverage: Tasks 1–2 add host state root and store; Task 3 implements copy-before-first-write; Task 4 replaces active Git tree reading; Task 5 implements working-set diffs and Keep/Undo; Task 6 provides the provider seam; Task 7 collapses MANAGED Git to one live checkout; Task 8 wires provider/backend into session context and `agent.ts`; Task 9 rewires the commit gate; Task 10 adds MyWork capability metadata and labels; Task 11 verifies SDK, MyWork, Java, and build.
- Placeholder scan: no `TBD`, `TODO`, `implement later`, or unspecified implementation steps remain. Where a test file uses an existing private constructor pattern, the plan names the file and exact assertion.
- Type consistency: `WorkingSetStore`, `WorkingSetJournal`, `PendingEntry`, `WorkspaceProvider`, `sessionStateRoot`, `livePath`, `reviewMode`, `acceptLabel`, `settleResolvedEditors`, `applied`, and `undone` are used consistently.
- Known implementation risk: `createSessionContext` must become async or `WorkingSetStore.init()` must be lazy; Task 8 explicitly chooses async and updates its single caller.
- State-root resolution: the global constraint wins over the earlier Task 8 fallback. `createSessionContext` uses `opts.sessionStateRoot` or an OS-temp `myrmec-session-state` fallback, never a directory under `livePath`; `WorkingSetStore` enforces containment outside `livePath`.
- v1 concurrency scope: exactly one active Agent worker per session. Task 2 intentionally uses a per-instance promise queue and persisted journal for restart/resume; no cross-worker OS lock, stale lock quarantine, or multi-process write arbitration is required.
- Known v1 limitation: multi-root LOCAL returns an unwrapped CompositeBackend. This does not satisfy working-set tracking for multiple folders; Task 8 adds the explicit code comment that composite backends are intentionally not wrapped until per-root journals exist. Task 11 verifies the full suite with this limitation documented.
