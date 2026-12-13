# Workspace Content Transfer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move workspace file and review-file bytes out of Agent WebSocket/SSE JSON frames into a session-scoped, default DB-backed BlobStore data plane, with UI fetching binary content by `contentId`.

**Architecture:** The SDK uploads one bounded binary HTTP body per `workspace.file` or `workspace.review.file` snapshot to the engine. The engine persists a `workspace_content_blobs` metadata row plus bytes in the existing `BlobStore`, then returns only a small descriptor over Agent WebSocket and UI SSE. MyWork fetches the bytes over normal HTTP from any engine node, with authorization derived transiently from `contentId` to `sessionId` to active session to HarnessRun.

**Tech Stack:** TypeScript ESM (`@myrmec/agent-sdk`, React/TypeScript MyWork), Vitest and `node:test`, Java 21 / Spring Boot 3, Maven/JUnit/Mockito, Liquibase XML, JPA, PostgreSQL/H2, Spring `Resource`/HTTP streaming. Redis and external BlobStore implementations are optional deployment add-ons and are not implemented in this plan.

## Global Constraints

- Approved spec: `myrmec/docs/superpowers/specs/2026-12-13-workspace-content-transfer-design.md`, commit `5c90971`.

- Use Solution 2: agent uploads file content to the engine; UI reads it from the engine.

- Default storage is DB-backed metadata + `BlobStore` bytes, just like the existing attachment subsystem.

- Redis and external object storage are optional implementation add-ons, not required for correctness.

- Reuse the existing engine-side attachment storage as a data-plane precedent, not as the domain model.

- Never store conversation IDs with workspace content.

- Do not store harness-run IDs with workspace content. Harness-run/authorization scope is derived transiently from the active session.

- The only persisted domain/authorization identifier is `sessionId`.

- Technical metadata may be persisted, but no workspace path, request ID, CAS token, user ID, team ID, conversation ID, harness-run ID, or file bytes may be stored in the metadata row.

- No gRPC, protobuf, RSocket, WebTransport, or custom WebSocket binary chunk protocol in v1.

- v1 uses one bounded HTTP binary upload per content snapshot and one HTTP binary fetch by `contentId`.

- No chunked/resumable uploads, object-store presigned URLs, or UI-side SSE chunk reassembly in v1.

- No same-node affinity and no changes to apply/undo, live-diff review state, CAS semantics, commit/push, or target-branch behavior.

- `workspace.file` and `workspace.review.file` WS/SSE results must not contain `content`, `baseContent`, `agentContent`, `diff`, base64 bytes, or chunk arrays.

- `contentId` is opaque and is not a bearer capability by itself.

- `sessionId` is the only persisted domain identifier. `requestId` and CAS tokens remain transient control-plane metadata.

- Default maximum stored content body is configurable; start with 10 MiB.

- Text previews remain bounded at 256 KiB and set `truncated=true` when truncated.

- Engine computes `sha256` over exact stored bytes and validates `sizeBytes`.

- `isBinary` is detected from the first 8000 bytes.

- `mediaType` is `application/json` for review snapshots; `text/plain` or `application/octet-stream` for plain workspace file content.

- BlobStore keys are opaque values such as `workspace-content/{contentId}` and contain no forbidden identifiers.

- `expiresAt` TTL/sweeper deletes metadata plus blob bytes. Session-close cleanup is best effort and is not implemented in this plan.

- Default local filesystem `BlobStore` is single-node/dev only. Clustered deployments configure Redis, external object storage, or a shared `BlobStore`.

- No same-node affinity is required between Agent WS and UI SSE at the protocol level.

- All REST endpoints remain under `/api/v1/`.

- Request/response JSON remains camelCase.

- Every new TypeScript, TSX, Java, or XML source file starts with the two-line SPDX header. Liquibase XML places the header after the XML declaration.

- Preserve all pre-existing uncommitted changes. Stage only the files named in each task.

- Include `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>` in every commit unless the human partner explicitly says not to.

- Work in place in the existing repositories; the human explicitly approved in-place work.

- Paths beginning with `myrmec/` belong to `C:/gitrepos/myrmecai/myrmec`; `agent-sdk/` belongs to `C:/gitrepos/myrmecai/agent-sdk`; `packages/mywork/` belongs to `C:/gitrepos/myrmecai/packages/mywork`; `myrmec-ee/` belongs to `C:/gitrepos/myrmecai/myrmec-ee`.

- `packages/mywork` is in the `C:/gitrepos/myrmecai/packages` Git repository.

- Engine workspace implementation classes live under `ai.myrmec.engine.harness.runtime.workspace`; DTOs live under `ai.myrmec.engine.harness.runtime.workspace.dto`; controllers remain under `ai.myrmec.engine._controllers`. Existing `WorkspaceQueryService` and review DTOs are migrated to the new package in Task 8.

- User preference: do not dispatch subagents; execute directly in this session.

---

## File Structure

### `agent-sdk`

- Create `src/agent/workspace/WorkspaceContentTypes.ts`: descriptor and upload metadata types.

- Create `src/agent/workspace/WorkspaceContentSnapshot.ts`: raw plain-file bytes helper and review-snapshot JSON bytes helper.

- Create `src/agent/workspace/WorkspaceContentSnapshot.test.ts`: helper tests.

- Modify `src/agent/workspace/WorktreeFileReader.ts` and `src/agent/workspace/WorktreeFileReader.test.ts`: bound returned text to `maxBytes`.

- Modify `src/transport/engineApiClient.ts`: add `uploadWorkspaceContent(...)`.

- Create `src/transport/engineApiClient.workspaceContent.test.ts`.

- Create `src/agent/workspace/WorkspaceContentUploader.ts` and `src/agent/workspace/WorkspaceContentUploader.test.ts`.

- Modify `src/agent/execution/SessionContext.ts`: expose `workspaceContentUploader`.

- Modify `src/agent/agent.ts`: optional `AgentChannel` constructor seam, uploader construction, descriptor-only `workspace.file` and `workspace.review.file` responses.

- Create `src/agent/agent.workspaceFile.test.ts` and `src/agent/agent.workspaceReviewDescriptor.test.ts`.

### `myrmec/control/engine/engine-core`

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentBlob.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentBlobRepository.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentDescriptor.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentUploadCommand.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentDownload.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentStore.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/JpaBlobStoreWorkspaceContentStore.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentService.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentCleanupSweeper.java`.

- Create `src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/WorkspaceContentUploadResponse.java`.

- Create `src/main/java/ai/myrmec/engine/_controllers/runtime/WorkspaceContentAgentController.java`.

- Modify `src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java`.

- Create `src/main/resources/db/changelog/changes/042-workspace-content-blobs.xml`.

- Create `src/test/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentServiceTest.java`.

- Create `src/test/java/ai/myrmec/engine/_controllers/WorkspaceContentControllerTest.java`.

- Modify `src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`.

### `packages/mywork`

- Modify `src/client/types.ts`: add `WorkspaceContentDescriptor`, `WorkspaceContentKind`, `ContentRequest`, and editor descriptor fields.

- Modify `src/client/mywork-client.ts`: add binary `getBytes(...)` and `workspaceContent(...)`.

- Modify `src/hooks/workspacePaneState.ts`: descriptor fetch state and pure reducers.

- Modify `src/hooks/workspacePaneState.test.ts`: descriptor/fetch/error tests.

- Modify `src/hooks/useWorkspacePane.ts`: fetch bytes after descriptor frames and apply pure reducers.

### Documentation

- Modify `myrmec-ee/docs/ERD.mmd`.

- Modify `myrmec-ee/docs/remote_workspace_protocol_specification.md`.

- Modify `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`.

- Modify `myrmec/docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md`.

- Modify `myrmec/docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md`.

---

## Task 1: Add SDK content descriptors, snapshot bytes, and exact text bounds

**Files:**

- Create: `agent-sdk/src/agent/workspace/WorkspaceContentTypes.ts`

- Create: `agent-sdk/src/agent/workspace/WorkspaceContentSnapshot.ts`

- Create: `agent-sdk/src/agent/workspace/WorkspaceContentSnapshot.test.ts`

- Modify: `agent-sdk/src/agent/workspace/WorktreeFileReader.ts`

- Modify: `agent-sdk/src/agent/workspace/WorktreeFileReader.test.ts`

**Interfaces:**

- Consumes: `FileContentSnapshot` from `WorktreeFileReader.ts`, `ReviewFileSnapshot` from `WorktreeReviewTypes.ts`.

- Produces:

  - `WorkspaceContentKind = "FILE" | "REVIEW_FILE"`.

  - `WorkspaceContentUploadMetadata = { requestId: string; kind: WorkspaceContentKind; mediaType: string; isBinary: boolean; truncated: boolean }`.

  - `WorkspaceContentDescriptor = { contentId: string; sessionId: string; requestId: string; kind: WorkspaceContentKind; sizeBytes: number; sha256: string; mediaType: string; isBinary: boolean; truncated: boolean; expiresAt: string }`.

  - `RawWorkspaceFile = { bytes: Buffer; mediaType: "text/plain" | "application/octet-stream"; isBinary: boolean; truncated: boolean }`.

  - `buildFileContent(snapshot: FileContentSnapshot): RawWorkspaceFile`.

  - `buildReviewContentBytes(snapshot: ReviewFileSnapshot): Buffer`.

- [ ] **Step 1: Write failing helper and bounds tests**

Create `agent-sdk/src/agent/workspace/WorkspaceContentSnapshot.test.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import { describe, expect, it } from "vitest";

import type { ReviewFileSnapshot } from "./WorktreeReviewTypes.js";

import type { FileContentSnapshot } from "./WorktreeFileReader.js";

import { buildFileContent, buildReviewContentBytes } from "./WorkspaceContentSnapshot.js";

const textSnapshot: FileContentSnapshot = {

  path: "src/main.ts",

  content: "hello\n",

  encoding: "utf8",

  truncated: false,

  sizeBytes: 6,

  isBinary: false,

};

const binarySnapshot: FileContentSnapshot = {

  path: "image.bin",

  content: null,

  encoding: null,

  truncated: false,

  sizeBytes: 3,

  isBinary: true,

};

const reviewSnapshot: ReviewFileSnapshot = {

  path: "src/main.ts",

  kind: "MODIFIED",

  baseHash: "base",

  agentHash: "agent",

  baseContent: "one\n",

  agentContent: "two\n",

  diff: "-one\n+two\n",

  isBinary: false,

  truncated: false,

  sizeBytes: 8,

};

describe("WorkspaceContentSnapshot", () => {

  it("returns raw text bytes with text/plain metadata", () => {

    const result = buildFileContent(textSnapshot);

    expect(result.bytes.toString("utf8")).toBe("hello\n");

    expect(result.mediaType).toBe("text/plain");

    expect(result.isBinary).toBe(false);

    expect(result.truncated).toBe(false);

  });

  it("returns an empty binary body with octet-stream metadata", () => {

    const result = buildFileContent(binarySnapshot);

    expect(result.bytes).toHaveLength(0);

    expect(result.mediaType).toBe("application/octet-stream");

    expect(result.isBinary).toBe(true);

  });

  it("encodes review file snapshots as JSON bytes", () => {

    const bytes = buildReviewContentBytes(reviewSnapshot);

    expect(JSON.parse(bytes.toString("utf8"))).toEqual(reviewSnapshot);

  });

});

```

Add this test to `agent-sdk/src/agent/workspace/WorktreeFileReader.test.ts`:

```ts

  it("bounds returned text to maxBytes while reporting truncation", async () => {

    const reader = new WorktreeFileReader(

      async (_absolute, maxBytes) => Buffer.alloc(maxBytes, 0x61),

      async (absolute) => absolute,

      4,

    );

    const result = await reader.read({ repoPath: root, path: "large.txt" });

    expect(result.content).toBe("aaaa");

    expect(result.truncated).toBe(true);

  });

```

- [ ] **Step 2: Run tests to verify they fail**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/agent/workspace/WorkspaceContentSnapshot.test.ts src/agent/workspace/WorktreeFileReader.test.ts

```

Expected: FAIL with module not found for `./WorkspaceContentSnapshot.js`. After resolving that module, the bounds test must fail with `"aaaaa"` instead of `"aaaa"` until `WorktreeFileReader.ts` is changed.

- [ ] **Step 3: Implement descriptor types**

Create `agent-sdk/src/agent/workspace/WorkspaceContentTypes.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

export type WorkspaceContentKind = "FILE" | "REVIEW_FILE";

export interface WorkspaceContentUploadMetadata {

  requestId: string;

  kind: WorkspaceContentKind;

  mediaType: string;

  isBinary: boolean;

  truncated: boolean;

}

export interface WorkspaceContentDescriptor {

  contentId: string;

  sessionId: string;

  requestId: string;

  kind: WorkspaceContentKind;

  sizeBytes: number;

  sha256: string;

  mediaType: string;

  isBinary: boolean;

  truncated: boolean;

  expiresAt: string;

}

export interface RawWorkspaceFile {

  bytes: Buffer;

  mediaType: "text/plain" | "application/octet-stream";

  isBinary: boolean;

  truncated: boolean;

}

```

- [ ] **Step 4: Implement snapshot helpers**

Create `agent-sdk/src/agent/workspace/WorkspaceContentSnapshot.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import type { FileContentSnapshot } from "./WorktreeFileReader.js";

import type { ReviewFileSnapshot } from "./WorktreeReviewTypes.js";

import type { RawWorkspaceFile } from "./WorkspaceContentTypes.js";

export function buildFileContent(snapshot: FileContentSnapshot): RawWorkspaceFile {

  if (snapshot.isBinary || snapshot.content === null) {

    return {

      bytes: Buffer.alloc(0),

      mediaType: "application/octet-stream",

      isBinary: true,

      truncated: snapshot.truncated,

    };

  }

  return {

    bytes: Buffer.from(snapshot.content, "utf8"),

    mediaType: "text/plain",

    isBinary: false,

    truncated: snapshot.truncated,

  };

}

export function buildReviewContentBytes(snapshot: ReviewFileSnapshot): Buffer {

  return Buffer.from(JSON.stringify(snapshot), "utf8");

}

```

- [ ] **Step 5: Bound WorktreeFileReader text**

In `agent-sdk/src/agent/workspace/WorktreeFileReader.ts`, replace:

```ts

    const bytes = await this.readBytes(resolved, this.maxBytes + 1);

    const isBinary = bytes.subarray(0, 8000).includes(0);

    return {

      path: relative,

      content: isBinary ? null : bytes.toString("utf8"),

      encoding: isBinary ? null : "utf8",

      truncated: bytes.length > this.maxBytes,

      sizeBytes: bytes.length,

      isBinary,

    };

```

with:

```ts

    const bytes = await this.readBytes(resolved, this.maxBytes + 1);

    const bounded = bytes.subarray(0, this.maxBytes);

    const isBinary = bounded.subarray(0, 8000).includes(0);

    return {

      path: relative,

      content: isBinary ? null : bounded.toString("utf8"),

      encoding: isBinary ? null : "utf8",

      truncated: bytes.length > this.maxBytes,

      sizeBytes: bytes.length,

      isBinary,

    };

```

- [ ] **Step 6: Run tests and typecheck**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/agent/workspace/WorkspaceContentSnapshot.test.ts src/agent/workspace/WorktreeFileReader.test.ts

npm run typecheck

```

Expected: PASS with 3 snapshot tests and all existing `WorktreeFileReader` tests; typecheck clean.

- [ ] **Step 7: Commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

git add src/agent/workspace/WorkspaceContentTypes.ts src/agent/workspace/WorkspaceContentSnapshot.ts src/agent/workspace/WorkspaceContentSnapshot.test.ts src/agent/workspace/WorktreeFileReader.ts src/agent/workspace/WorktreeFileReader.test.ts

git commit -m "feat(sdk): add workspace content descriptors" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 2: Add SDK binary upload client

**Files:**

- Modify: `agent-sdk/src/transport/engineApiClient.ts`

- Create: `agent-sdk/src/transport/engineApiClient.workspaceContent.test.ts`

- Create: `agent-sdk/src/agent/workspace/WorkspaceContentUploader.ts`

- Create: `agent-sdk/src/agent/workspace/WorkspaceContentUploader.test.ts`

**Interfaces:**

- Consumes: `WorkspaceContentUploadMetadata`, `WorkspaceContentDescriptor` from Task 1.

- Produces: `EngineApiClient.uploadWorkspaceContent(...)` and `WorkspaceContentUploader.upload(...)`.

- [ ] **Step 1: Write failing upload client test**

Create `agent-sdk/src/transport/engineApiClient.workspaceContent.test.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import { afterEach, describe, expect, it, vi } from "vitest";

import { EngineApiClient } from "./engineApiClient.js";

afterEach(() => vi.unstubAllGlobals());

describe("EngineApiClient.uploadWorkspaceContent", () => {

  it("posts raw bytes with technical metadata headers and returns a descriptor", async () => {

    const descriptor = {

      contentId: "content-1",

      sessionId: "session-1",

      requestId: "request-1",

      kind: "FILE",

      sizeBytes: 5,

      sha256: "hash",

      mediaType: "text/plain",

      isBinary: false,

      truncated: false,

      expiresAt: "2026-12-13T12:00:00Z",

    };

    const fetchMock = vi.fn(async () => new Response(JSON.stringify(descriptor), {

      status: 200,

      headers: { "Content-Type": "application/json" },

    }));

    vi.stubGlobal("fetch", fetchMock);

    const client = new EngineApiClient({

      engineUrl: "http://engine",

      getAccessToken: () => "token",

    });

    const result = await client.uploadWorkspaceContent("session-1", Buffer.from("hello"), {

      requestId: "request-1",

      kind: "FILE",

      mediaType: "text/plain",

      isBinary: false,

      truncated: false,

    });

    expect(result).toEqual(descriptor);

    expect(fetchMock).toHaveBeenCalledOnce();

    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];

    expect(url).toBe("http://engine/api/v1/agent/sessions/session-1/workspace/content");

    expect(init.method).toBe("POST");

    const headers = new Headers(init.headers);

    expect(headers.get("Authorization")).toBe("Bearer token");

    expect(headers.get("Content-Type")).toBe("application/octet-stream");

    expect(headers.get("X-Workspace-Content-Request-Id")).toBe("request-1");

    expect(headers.get("X-Workspace-Content-Kind")).toBe("FILE");

    expect(headers.get("X-Workspace-Content-Media-Type")).toBe("text/plain");

    expect(headers.get("X-Workspace-Content-Is-Binary")).toBe("false");

    expect(headers.get("X-Workspace-Content-Truncated")).toBe("false");

  });

});

```

- [ ] **Step 2: Run client test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/transport/engineApiClient.workspaceContent.test.ts

```

Expected: FAIL with `uploadWorkspaceContent is not a function`.

- [ ] **Step 3: Implement upload client method**

At the top of `agent-sdk/src/transport/engineApiClient.ts`, add:

```ts

import type {

  WorkspaceContentDescriptor,

  WorkspaceContentUploadMetadata,

} from "../agent/workspace/WorkspaceContentTypes.js";

```

Add this public method after `fetchAttachmentContent(...)`:

```ts

  async uploadWorkspaceContent(

    sessionId: string,

    bytes: Uint8Array,

    metadata: WorkspaceContentUploadMetadata,

  ): Promise<WorkspaceContentDescriptor> {

    return this.postBytes<WorkspaceContentDescriptor>(

      `/api/v1/agent/sessions/${sessionId}/workspace/content`,

      bytes,

      {

        "Content-Type": "application/octet-stream",

        "X-Workspace-Content-Request-Id": metadata.requestId,

        "X-Workspace-Content-Kind": metadata.kind,

        "X-Workspace-Content-Media-Type": metadata.mediaType,

        "X-Workspace-Content-Is-Binary": String(metadata.isBinary),

        "X-Workspace-Content-Truncated": String(metadata.truncated),

      },

    );

  }

```

Add this private method after `post(...)`:

```ts

  private async postBytes<T>(

    path: string,

    bytes: Uint8Array,

    extraHeaders: Record<string, string>,

  ): Promise<T> {

    const controller = new AbortController();

    const timer = setTimeout(() => controller.abort(), this.timeoutMs);

    try {

      const headers = await this.authHeaders();

      const response = await fetch(`${this.engineUrl}${path}`, {

        method: "POST",

        headers: { ...headers, ...extraHeaders },

        body: Buffer.from(bytes) as BodyInit,

        signal: controller.signal,

      });

      const text = await response.text();

      if (!response.ok) {

        throw new EngineHttpError(response.status, path, text);

      }

      return (text ? JSON.parse(text) : {}) as T;

    } finally {

      clearTimeout(timer);

    }

  }

```

- [ ] **Step 4: Run client test**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/transport/engineApiClient.workspaceContent.test.ts

```

Expected: PASS with 1 test.

- [ ] **Step 5: Write failing uploader test**

Create `agent-sdk/src/agent/workspace/WorkspaceContentUploader.test.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import { describe, expect, it, vi } from "vitest";

import { WorkspaceContentUploader } from "./WorkspaceContentUploader.js";

import type { EngineApiClient } from "../../transport/engineApiClient.js";

import type { WorkspaceContentDescriptor } from "./WorkspaceContentTypes.js";

describe("WorkspaceContentUploader", () => {

  it("passes bytes and metadata to EngineApiClient", async () => {

    const descriptor: WorkspaceContentDescriptor = {

      contentId: "content-1",

      sessionId: "session-1",

      requestId: "request-1",

      kind: "FILE",

      sizeBytes: 5,

      sha256: "hash",

      mediaType: "text/plain",

      isBinary: false,

      truncated: false,

      expiresAt: "2026-12-13T12:00:00Z",

    };

    const uploadWorkspaceContent = vi.fn(async () => descriptor);

    const client = { uploadWorkspaceContent } as unknown as EngineApiClient;

    const uploader = new WorkspaceContentUploader(client);

    const result = await uploader.upload({

      sessionId: "session-1",

      bytes: Buffer.from("hello"),

      metadata: {

        requestId: "request-1",

        kind: "FILE",

        mediaType: "text/plain",

        isBinary: false,

        truncated: false,

      },

    });

    expect(result).toEqual(descriptor);

    expect(uploadWorkspaceContent).toHaveBeenCalledWith(

      "session-1",

      new Uint8Array(Buffer.from("hello")),

      {

        requestId: "request-1",

        kind: "FILE",

        mediaType: "text/plain",

        isBinary: false,

        truncated: false,

      },

    );

  });

});

```

- [ ] **Step 6: Run uploader test to verify it fails**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/agent/workspace/WorkspaceContentUploader.test.ts

```

Expected: FAIL with module not found for `./WorkspaceContentUploader.js`.

- [ ] **Step 7: Implement uploader**

Create `agent-sdk/src/agent/workspace/WorkspaceContentUploader.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import type { EngineApiClient } from "../../transport/engineApiClient.js";

import type {

  WorkspaceContentDescriptor,

  WorkspaceContentUploadMetadata,

} from "./WorkspaceContentTypes.js";

export class WorkspaceContentUploader {

  constructor(private readonly client: EngineApiClient) {}

  async upload(opts: {

    sessionId: string;

    bytes: Buffer;

    metadata: WorkspaceContentUploadMetadata;

  }): Promise<WorkspaceContentDescriptor> {

    return this.client.uploadWorkspaceContent(

      opts.sessionId,

      new Uint8Array(opts.bytes),

      opts.metadata,

    );

  }

}

```

- [ ] **Step 8: Run focused tests, typecheck, full SDK suite, commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/transport/engineApiClient.workspaceContent.test.ts src/agent/workspace/WorkspaceContentUploader.test.ts src/agent/workspace/WorkspaceContentSnapshot.test.ts src/agent/workspace/WorktreeFileReader.test.ts

npm run typecheck

npm test

git add src/transport/engineApiClient.ts src/transport/engineApiClient.workspaceContent.test.ts src/agent/workspace/WorkspaceContentUploader.ts src/agent/workspace/WorkspaceContentUploader.test.ts

git commit -m "feat(sdk): upload workspace content as binary" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

Expected: focused tests pass, typecheck clean, full SDK suite passes.

---

## Task 3: Wire SDK Agent responses to descriptors only

**Files:**

- Modify: `agent-sdk/src/agent/execution/SessionContext.ts`

- Modify: `agent-sdk/src/agent/agent.ts`

- Create: `agent-sdk/src/agent/agent.workspaceFile.test.ts`

- Create: `agent-sdk/src/agent/agent.workspaceReviewDescriptor.test.ts`

**Interfaces:**

- Consumes: `WorkspaceContentUploader`, `WorkspaceContentDescriptor`, `buildFileContent`, `buildReviewContentBytes`, `EngineApiClient`.

- Produces: `SessionContext.workspaceContentUploader: WorkspaceContentUploader`; `Agent` constructor accepts an optional `AgentChannel` override; `workspace.file` and `workspace.review.file` responses contain only `WorkspaceContentDescriptor`.

- [ ] **Step 1: Write failing workspace.file descriptor test**

Create `agent-sdk/src/agent/agent.workspaceFile.test.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import { describe, expect, it, vi } from "vitest";

import { mkdtemp, mkdir, writeFile } from "node:fs/promises";

import { tmpdir } from "node:os";

import path from "node:path";

import { Agent } from "./agent.js";

import type { AgentConfig, ToHost } from "./agentProtocol.js";

import type { AgentChannel } from "./AgentChannel.js";

import type { SessionContext } from "./execution/SessionContext.js";

import type { WorkspaceContentDescriptor } from "./workspace/WorkspaceContentTypes.js";

function config(): AgentConfig {

  return {

    sessionId: "session-1",

    sessionData: {

      workspace: { kind: "none" },

      channel: { endpoint: "ws://unused", token: "token" },

    },

  } as AgentConfig;

}

describe("workspace.file content descriptors", () => {

  it("uploads bounded raw bytes and returns only the descriptor", async () => {

    const root = await mkdtemp(path.join(tmpdir(), "workspace-file-"));

    const agentRoot = path.join(root, "agent");

    await mkdir(agentRoot, { recursive: true });

    await writeFile(path.join(agentRoot, "main.ts"), "hello\n", "utf8");

    const sent: Array<{ type: string; payload: unknown }> = [];

    const channel = {

      connect: vi.fn(async () => undefined),

      open: vi.fn(async () => true),

      send: vi.fn(async (type: string, payload: unknown) => { sent.push({ type, payload }); }),

      close: vi.fn(),

    } as unknown as AgentChannel;

    const descriptor: WorkspaceContentDescriptor = {

      contentId: "content-1",

      sessionId: "session-1",

      requestId: "request-1",

      kind: "FILE",

      sizeBytes: 6,

      sha256: "hash",

      mediaType: "text/plain",

      isBinary: false,

      truncated: false,

      expiresAt: "2026-12-13T12:00:00Z",

    };

    const upload = vi.fn(async () => descriptor);

    const uploader = { upload } as unknown as NonNullable<SessionContext["workspaceContentUploader"]>;

    const agent = new Agent(config(), {} as ToHost, channel);

    const seam = agent as unknown as {

      context: SessionContext;

      onChannelFrame(frame: unknown): void;

    };

    seam.context = {

      sessionId: "session-1",

      paths: {

        agentWorktreePath: agentRoot,

        baseWorktreePath: agentRoot,

        repoPath: agentRoot,

        checkout: false,

      },

      workspaceContentUploader: uploader,

    } as unknown as SessionContext;

    seam.onChannelFrame({

      type: "interaction.request",

      messageId: "msg-1",

      payload: {

        action: "workspace.file",

        args: { requestId: "request-1", path: "main.ts" },

      },

    });

    await new Promise((resolve) => setTimeout(resolve, 0));

    expect(upload).toHaveBeenCalledOnce();

    const response = sent.find((s) => s.type === "interaction.response");

    expect(response).toBeDefined();

    expect(response.payload).toMatchObject({ ok: true, result: descriptor });

    expect(JSON.stringify(response.payload)).not.toContain("hello");

    const call = upload.mock.calls[0] as unknown as [unknown];

    expect((call[0] as { bytes: Buffer }).bytes.toString("utf8")).toBe("hello\n");

  });

});

```

- [ ] **Step 2: Write failing workspace.review.file descriptor test**

Create `agent-sdk/src/agent/agent.workspaceReviewDescriptor.test.ts`:

```ts

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

import { describe, expect, it, vi } from "vitest";

import { mkdtemp, mkdir, writeFile } from "node:fs/promises";

import { tmpdir } from "node:os";

import path from "node:path";

import { Agent } from "./agent.js";

import type { AgentConfig, ToHost } from "./agentProtocol.js";

import type { AgentChannel } from "./AgentChannel.js";

import type { SessionContext } from "./execution/SessionContext.js";

import type { WorkspaceContentDescriptor } from "./workspace/WorkspaceContentTypes.js";

function config(): AgentConfig {

  return {

    sessionId: "session-1",

    sessionData: {

      workspace: { kind: "none" },

      channel: { endpoint: "ws://unused", token: "token" },

    },

  } as AgentConfig;

}

describe("workspace.review.file content descriptors", () => {

  it("uploads a JSON review snapshot and returns only the descriptor", async () => {

    const root = await mkdtemp(path.join(tmpdir(), "workspace-review-"));

    const base = path.join(root, "base");

    const agentRoot = path.join(root, "agent");

    await mkdir(base, { recursive: true });

    await mkdir(agentRoot, { recursive: true });

    await writeFile(path.join(base, "main.ts"), "base text\n", "utf8");

    await writeFile(path.join(agentRoot, "main.ts"), "agent text\n", "utf8");

    const sent: Array<{ type: string; payload: unknown }> = [];

    const channel = {

      connect: vi.fn(async () => undefined),

      open: vi.fn(async () => true),

      send: vi.fn(async (type: string, payload: unknown) => { sent.push({ type, payload }); }),

      close: vi.fn(),

    } as unknown as AgentChannel;

    const descriptor: WorkspaceContentDescriptor = {

      contentId: "content-review-1",

      sessionId: "session-1",

      requestId: "request-review-1",

      kind: "REVIEW_FILE",

      sizeBytes: 123,

      sha256: "review-hash",

      mediaType: "application/json",

      isBinary: false,

      truncated: false,

      expiresAt: "2026-12-13T12:00:00Z",

    };

    const upload = vi.fn(async () => descriptor);

    const uploader = { upload } as unknown as NonNullable<SessionContext["workspaceContentUploader"]>;

    const agent = new Agent(config(), {} as ToHost, channel);

    const seam = agent as unknown as {

      context: SessionContext;

      onChannelFrame(frame: unknown): void;

    };

    seam.context = {

      sessionId: "session-1",

      paths: {

        baseWorktreePath: base,

        agentWorktreePath: agentRoot,

        repoPath: agentRoot,

        baseCommitSha: null,

        checkout: false,

      },

      workspaceContentUploader: uploader,

    } as unknown as SessionContext;

    seam.onChannelFrame({

      type: "interaction.request",

      messageId: "msg-review-1",

      payload: {

        action: "workspace.review.file",

        args: { requestId: "request-review-1", path: "main.ts" },

      },

    });

    await new Promise((resolve) => setTimeout(resolve, 0));

    expect(upload).toHaveBeenCalledOnce();

    const response = sent.find((s) => s.type === "interaction.response");

    expect(response).toBeDefined();

    expect(response.payload).toMatchObject({ ok: true, result: descriptor });

    const payloadJson = JSON.stringify(response.payload);

    expect(payloadJson).not.toContain("base text");

    expect(payloadJson).not.toContain("agent text");

    expect(payloadJson).not.toContain("-base text");

    const call = upload.mock.calls[0] as unknown as [unknown];

    const uploaded = JSON.parse((call[0] as { bytes: Buffer }).bytes.toString("utf8"));

    expect(uploaded.baseContent).toContain("base text");

    expect(uploaded.agentContent).toContain("agent text");

    expect(uploaded.diff).toContain("-base text");

  });

});

```

- [ ] **Step 3: Run tests to verify they fail**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/agent/agent.workspaceFile.test.ts src/agent/agent.workspaceReviewDescriptor.test.ts

```

Expected: FAIL because `Agent` constructor does not accept a third channel argument and `SessionContext.workspaceContentUploader` is absent.

- [ ] **Step 4: Add optional AgentChannel constructor seam**

In `agent-sdk/src/agent/agent.ts`, change:

```ts

  constructor(config: AgentConfig, toHost: ToHost) {

```

to:

```ts

  constructor(config: AgentConfig, toHost: ToHost, channelOverride?: AgentChannel) {

```

Replace:

```ts

    this.channel = new AgentChannel({

      getAccessToken: () => Promise.resolve(this.accessToken),

      onFrame: (frame: AgentFrame) => this.onChannelFrame(frame),

      onClosed: (reason: string) => this.onChannelClosed(reason)

    });

```

with:

```ts

    this.channel = channelOverride ?? new AgentChannel({

      getAccessToken: () => Promise.resolve(this.accessToken),

      onFrame: (frame: AgentFrame) => this.onChannelFrame(frame),

      onClosed: (reason: string) => this.onChannelClosed(reason)

    });

```

- [ ] **Step 5: Add uploader to SessionContext**

In `agent-sdk/src/agent/execution/SessionContext.ts`, add this import:

```ts

import type { WorkspaceContentUploader } from "../workspace/WorkspaceContentUploader.js";

```

Add this field to `SessionContext`:

```ts

  /** Uploads bounded binary workspace content to the engine. */

  workspaceContentUploader?: WorkspaceContentUploader;

```

Add this field to `CreateSessionContextOptions`:

```ts

  workspaceContentUploader?: WorkspaceContentUploader;

```

Replace the final return object of `createSessionContext(...)` with:

```ts

  return {

    session, sessionId, channel, model, checkpointer, agent, secretResolver,

    paths, hostType, workspaceIntent: session.workspace,

    ...(opts.workspaceContentUploader ? { workspaceContentUploader: opts.workspaceContentUploader } : {}),

  };

```

- [ ] **Step 6: Construct uploader in Agent.init**

In `agent-sdk/src/agent/agent.ts`, add these imports:

```ts

import { WorkspaceContentUploader } from "./workspace/WorkspaceContentUploader.js";

import { buildFileContent, buildReviewContentBytes } from "./workspace/WorkspaceContentSnapshot.js";

```

Immediately before `this.context = createSessionContext(...)`, add:

```ts

    const workspaceContentUploader = this.engineApi

      ? new WorkspaceContentUploader(this.engineApi)

      : undefined;

```

Add this option to the `createSessionContext` call:

```ts

      ...(workspaceContentUploader  { workspaceContentUploader } : {}),

```

- [ ] **Step 7: Replace answerWorkspaceFile body**

In `agent-sdk/src/agent/agent.ts`, replace the try/catch body of `answerWorkspaceFile(...)`, from the first `try {` through the final `}` of the catch, with:

```ts

    const uploader = this.context?.workspaceContentUploader;

    if (!uploader) {

      void this.channel.send(MessageType.INTERACTION_RESPONSE, {

        ...meta, ok: false,

        error: { code: "WORKSPACE_CONTENT_UNAVAILABLE", message: "Workspace content uploader is not available" },

      });

      return;

    }

    try {

      const snapshot = await new WorktreeFileReader().read({ repoPath, path: relativePath });

      const file = buildFileContent(snapshot);

      const result = await uploader.upload({

        sessionId: this.context?.sessionId ?? "",

        bytes: file.bytes,

        metadata: {

          requestId: requestId ?? "",

          kind: "FILE",

          mediaType: file.mediaType,

          isBinary: file.isBinary,

          truncated: file.truncated,

        },

      });

      void this.channel.send(MessageType.INTERACTION_RESPONSE, { ...meta, ok: true, result });

    } catch (err) {

      void this.channel.send(MessageType.INTERACTION_RESPONSE, {

        ...meta, ok: false,

        error: {

          code: "WORKSPACE_FILE_FAILED",

          message: err instanceof Error ? err.message : String(err),

        },

      });

    }

```

- [ ] **Step 8: Replace workspace.review.file result path**

In `answerWorkspaceReview(...)`, replace:

```ts

      else if (action === MessageType.WORKSPACE_REVIEW_FILE) {

        const relativePath = typeof args.path === "string" ? args.path : "";

        result = await service.file(relativePath);

      }

```

with:

```ts

      else if (action === MessageType.WORKSPACE_REVIEW_FILE) {

        const relativePath = typeof args.path === "string" ? args.path : "";

        const snapshot = await service.file(relativePath);

        const uploader = this.context?.workspaceContentUploader;

        if (!uploader) {

          throw new Error("WORKSPACE_CONTENT_UNAVAILABLE");

        }

        result = await uploader.upload({

          sessionId: this.context?.sessionId ?? "",

          bytes: buildReviewContentBytes(snapshot),

          metadata: {

            requestId: requestId ?? "",

            kind: "REVIEW_FILE",

            mediaType: "application/json",

            isBinary: snapshot.isBinary,

            truncated: snapshot.truncated,

          },

        });

      }

```

- [ ] **Step 9: Run focused tests, typecheck, full SDK suite, build**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test -- --run src/agent/agent.workspaceFile.test.ts src/agent/agent.workspaceReviewDescriptor.test.ts src/agent/agent.workspaceReview.test.ts

npm run typecheck

npm test

npm run build

```

Expected: all tests pass; typecheck and build clean.

- [ ] **Step 10: Commit**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

git add src/agent/agent.ts src/agent/execution/SessionContext.ts src/agent/agent.workspaceFile.test.ts src/agent/agent.workspaceReviewDescriptor.test.ts

git commit -m "feat(sdk): return workspace content descriptors" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 4: Add engine DB metadata, BlobStore-backed content service, Liquibase migration, and ERD

**Files:**

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentBlob.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentBlobRepository.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentDescriptor.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentUploadCommand.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentDownload.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentStore.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/JpaBlobStoreWorkspaceContentStore.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentService.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentCleanupSweeper.java`

- Create: `myrmec/control/engine/engine-core/src/main/resources/db/changelog/changes/042-workspace-content-blobs.xml`

- Modify: `myrmec-ee/docs/ERD.mmd`

- Create: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentServiceTest.java`

**Interfaces:**

- Consumes: `BlobStore`, `StoredBlob`, `SessionRepository`, `HarnessRunRepository`, `Session`, `ConversationAccessEvaluator`.

- Produces: `WorkspaceContentBlob`, `WorkspaceContentDescriptor`, `WorkspaceContentUploadCommand`, `WorkspaceContentDownload`, `WorkspaceContentStore`, `JpaBlobStoreWorkspaceContentStore`, `WorkspaceContentService`, `WorkspaceContentCleanupSweeper`.

- [ ] **Step 1: Write failing service test**

Create `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentServiceTest.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.mockito.ArgumentMatchers.any;

import static org.mockito.ArgumentMatchers.eq;

import static org.mockito.ArgumentMatchers.same;

import static org.mockito.Mockito.mock;

import static org.mockito.Mockito.verify;

import static org.mockito.Mockito.when;

import ai.myrmec.engine._system.security.ConversationAccessEvaluator;

import ai.myrmec.engine.harness.runtime.run.HarnessRun;

import ai.myrmec.engine.harness.runtime.run.HarnessRunRepository;

import ai.myrmec.engine.harness.runtime.session.Session;

import ai.myrmec.engine.harness.runtime.session.SessionRepository;

import java.time.Instant;

import java.util.List;

import java.util.Optional;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import org.springframework.security.core.Authentication;

class WorkspaceContentServiceTest {

    private final WorkspaceContentStore store = mock(WorkspaceContentStore.class);

    private final SessionRepository sessions = mock(SessionRepository.class);

    private final HarnessRunRepository runs = mock(HarnessRunRepository.class);

    private final ConversationAccessEvaluator access = mock(ConversationAccessEvaluator.class);

    private final WorkspaceContentService service =

            new WorkspaceContentService(store, sessions, runs, access, 10L * 1024 * 1024);

    private WorkspaceContentBlob row(UUID contentId, UUID sessionId) {

        WorkspaceContentBlob row = new WorkspaceContentBlob();

        row.setContentId(contentId);

        row.setSessionId(sessionId);

        row.setStorageKey("workspace-content/" + contentId);

        row.setSizeBytes(5L);

        row.setSha256("hash");

        row.setMediaType("text/plain");

        row.setBinary(false);

        row.setTruncated(false);

        row.setExpiresAt(Instant.now().plusSeconds(300));

        row.setCreatedAt(Instant.now());

        row.setFormatVersion(1);

        return row;

    }

    private Session activeSession(UUID sessionId, UUID conversationId) {

        Session session = new Session();

        session.setId(sessionId);

        session.setRefId(conversationId);

        session.setStatus("ACTIVE");

        session.setServiceType("CONVERSATION");

        return session;

    }

    @Test

    void uploadStoresOnlySessionIdAsDomainIdentifier() {

        UUID sessionId = UUID.randomUUID();

        UUID contentId = UUID.randomUUID();

        WorkspaceContentUploadCommand command = new WorkspaceContentUploadCommand(

                "request-1", "FILE", "text/plain", false, false);

        WorkspaceContentBlob persisted = row(contentId, sessionId);

        when(sessions.findByIdAndStatus(eq(sessionId), eq("ACTIVE")))

                .thenReturn(Optional.of(activeSession(sessionId, UUID.randomUUID())));

        when(store.put(eq(sessionId), any(byte[].class), same(command))).thenReturn(persisted);

        WorkspaceContentDescriptor descriptor =

                service.upload(sessionId, command, "hello".getBytes());

        assertEquals(contentId, descriptor.contentId());

        assertEquals(sessionId, descriptor.sessionId());

        assertEquals("request-1", descriptor.requestId());

        assertEquals("FILE", descriptor.kind());

        for (String forbidden : List.of("conversationId", "harnessRunId", "workspacePath",

                "requestId", "casToken", "userId", "teamId")) {

            assertThrows(NoSuchFieldException.class,

                    () -> WorkspaceContentBlob.class.getDeclaredField(forbidden));

        }

    }

    @Test

    void downloadAuthorizesThroughSessionDerivedHarnessRunScope() {

        UUID contentId = UUID.randomUUID();

        UUID sessionId = UUID.randomUUID();

        UUID conversationId = UUID.randomUUID();

        WorkspaceContentBlob metadata = row(contentId, sessionId);

        Session session = activeSession(sessionId, conversationId);

        HarnessRun run = new HarnessRun();

        run.setCurrentSessionId(sessionId);

        Authentication authentication = mock(Authentication.class);

        when(store.load(contentId)).thenReturn(

                new WorkspaceContentStore.Payload("hello".getBytes(), metadata));

        when(sessions.findByIdAndStatus(sessionId, "ACTIVE")).thenReturn(Optional.of(session));

        when(runs.findById(conversationId)).thenReturn(Optional.of(run));

        when(access.canView(eq(conversationId), same(authentication))).thenReturn(true);

        WorkspaceContentDownload download = service.download(contentId, authentication);

        assertArrayEquals("hello".getBytes(), download.bytes());

        assertEquals(5L, download.sizeBytes());

        assertEquals("text/plain", download.mediaType());

        verify(access).canView(eq(conversationId), same(authentication));

    }

}

```

- [ ] **Step 2: Run focused Java test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test '-Dtest=WorkspaceContentServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false'

```

Expected: FAIL to compile because the workspace content package is absent.

- [ ] **Step 3: Create Liquibase migration**

Create `myrmec/control/engine/engine-core/src/main/resources/db/changelog/changes/042-workspace-content-blobs.xml`:

```xml

<xml version="1.0" encoding="UTF-8">

<!-- SPDX-License-Identifier: Apache-2.0 -->

<!-- Copyright 2026 The Myrmec Authors -->

<databaseChangeLog

        xmlns="http://www.liquibase.org/xml/ns/dbchangelog"

        xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"

        xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog https://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.20.xsd">

    <changeSet id="042-workspace-content-blobs" author="myrmec">

        <preConditions onFail="MARK_RAN">

            <not>

                <tableExists tableName="workspace_content_blobs" />

            </not>

        </preConditions>

        <createTable tableName="workspace_content_blobs">

            <column name="content_id" type="uuid">

                <constraints primaryKey="true" nullable="false" />

            </column>

            <column name="session_id" type="uuid">

                <constraints nullable="false" />

            </column>

            <column name="storage_key" type="varchar(512)">

                <constraints nullable="false" />

            </column>

            <column name="size_bytes" type="bigint">

                <constraints nullable="false" />

            </column>

            <column name="sha256" type="varchar(64)">

                <constraints nullable="false" />

            </column>

            <column name="media_type" type="varchar(150)">

                <constraints nullable="false" />

            </column>

            <column name="is_binary" type="boolean">

                <constraints nullable="false" />

            </column>

            <column name="truncated" type="boolean">

                <constraints nullable="false" />

            </column>

            <column name="expires_at" type="timestamp with time zone">

                <constraints nullable="false" />

            </column>

            <column name="created_at" type="timestamp with time zone">

                <constraints nullable="false" />

            </column>

            <column name="format_version" type="int">

                <constraints nullable="false" />

            </column>

        </createTable>

        <createIndex tableName="workspace_content_blobs" indexName="idx_workspace_content_blobs_session_id">

            <column name="session_id" />

        </createIndex>

        <createIndex tableName="workspace_content_blobs" indexName="idx_workspace_content_blobs_expires_at">

            <column name="expires_at" />

        </createIndex>

    </changeSet>

</databaseChangeLog>

```

- [ ] **Step 4: Create entity and repository**

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentBlob.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import jakarta.persistence.Column;

import jakarta.persistence.Entity;

import jakarta.persistence.Id;

import jakarta.persistence.PrePersist;

import jakarta.persistence.Table;

import java.time.Instant;

import java.util.UUID;

import lombok.Getter;

import lombok.NoArgsConstructor;

import lombok.Setter;

@Entity

@Table(name = "workspace_content_blobs")

@Getter

@Setter

@NoArgsConstructor

public class WorkspaceContentBlob {

    @Id

    @Column(name = "content_id", nullable = false, updatable = false)

    private UUID contentId;

    @Column(name = "session_id", nullable = false, updatable = false)

    private UUID sessionId;

    @Column(name = "storage_key", nullable = false, length = 512)

    private String storageKey;

    @Column(name = "size_bytes", nullable = false)

    private long sizeBytes;

    @Column(name = "sha256", nullable = false, length = 64)

    private String sha256;

    @Column(name = "media_type", nullable = false, length = 150)

    private String mediaType;

    @Column(name = "is_binary", nullable = false)

    private boolean binary;

    @Column(name = "truncated", nullable = false)

    private boolean truncated;

    @Column(name = "expires_at", nullable = false)

    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)

    private Instant createdAt;

    @Column(name = "format_version", nullable = false)

    private int formatVersion;

    @PrePersist

    void onCreate() {

        if (createdAt == null) {

            createdAt = Instant.now();

        }

    }

}

```

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentBlobRepository.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;

import java.util.List;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceContentBlobRepository extends JpaRepository<WorkspaceContentBlob, UUID> {

    List<WorkspaceContentBlob> findByExpiresAtBefore(Instant now);

    List<WorkspaceContentBlob> findBySessionId(UUID sessionId);

}

```

- [ ] **Step 5: Create records**

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentDescriptor.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;

import java.util.UUID;

public record WorkspaceContentDescriptor(

        UUID contentId,

        UUID sessionId,

        String requestId,

        String kind,

        long sizeBytes,

        String sha256,

        String mediaType,

        boolean isBinary,

        boolean truncated,

        Instant expiresAt) {}

```

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentUploadCommand.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

public record WorkspaceContentUploadCommand(

        String requestId,

        String kind,

        String mediaType,

        boolean isBinary,

        boolean truncated) {}

```

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentDownload.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;

public record WorkspaceContentDownload(

        byte[] bytes,

        String mediaType,

        long sizeBytes,

        String sha256,

        boolean isBinary,

        boolean truncated,

        Instant expiresAt) {}

```

- [ ] **Step 6: Create store interface and default implementation**

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentStore.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;

import java.util.UUID;

public interface WorkspaceContentStore {

    WorkspaceContentBlob put(UUID sessionId, byte[] bytes, WorkspaceContentUploadCommand command);

    Payload load(UUID contentId);

    void delete(WorkspaceContentBlob row);

    void deleteExpired(Instant now);

    record Payload(byte[] bytes, WorkspaceContentBlob metadata) {}

}

```

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/JpaBlobStoreWorkspaceContentStore.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import ai.myrmec.engine._system.exception.BadRequestException;

import ai.myrmec.engine._system.exception.ResourceNotFoundException;

import ai.myrmec.engine.spi.storage.BlobNotFoundException;

import ai.myrmec.engine.spi.storage.BlobStore;

import ai.myrmec.engine.spi.storage.StoredBlob;

import java.security.MessageDigest;

import java.security.NoSuchAlgorithmException;

import java.time.Instant;

import java.util.HexFormat;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.stereotype.Component;

@Component

public class JpaBlobStoreWorkspaceContentStore implements WorkspaceContentStore {

    private final WorkspaceContentBlobRepository repository;

    private final BlobStore blobStore;

    private final long ttlSeconds;

    public JpaBlobStoreWorkspaceContentStore(

            WorkspaceContentBlobRepository repository,

            BlobStore blobStore,

            @Value("${myrmec.workspace.content.ttl-seconds:900}") long ttlSeconds) {

        this.repository = repository;

        this.blobStore = blobStore;

        this.ttlSeconds = ttlSeconds;

    }

    @Override

    public WorkspaceContentBlob put(UUID sessionId, byte[] bytes, WorkspaceContentUploadCommand command) {

        if (bytes == null) {

            throw new BadRequestException("Workspace content bytes must not be null");

        }

        UUID contentId = UUID.randomUUID();

        String key = "workspace-content/" + contentId;

        StoredBlob stored = blobStore.put(key, bytes, command.mediaType());

        WorkspaceContentBlob row = new WorkspaceContentBlob();

        row.setContentId(contentId);

        row.setSessionId(sessionId);

        row.setStorageKey(stored.key());

        row.setSizeBytes(stored.sizeBytes());

        row.setSha256(stored.sha256());

        row.setMediaType(command.mediaType());

        row.setBinary(command.isBinary());

        row.setTruncated(command.truncated());

        row.setExpiresAt(Instant.now().plusSeconds(ttlSeconds));

        row.setFormatVersion(1);

        return repository.save(row);

    }

    @Override

    public Payload load(UUID contentId) {

        WorkspaceContentBlob row = repository.findById(contentId)

                .orElseThrow(() -> ResourceNotFoundException.of("WorkspaceContentBlob", contentId));

        if (!row.getExpiresAt().isAfter(Instant.now())) {

            throw ResourceNotFoundException.of("WorkspaceContentBlob", contentId);

        }

        byte[] bytes;

        try {

            bytes = blobStore.get(row.getStorageKey());

        } catch (BlobNotFoundException e) {

            throw ResourceNotFoundException.of("WorkspaceContentBlob", contentId);

        }

        if (bytes.length != row.getSizeBytes() || !sha256(bytes).equals(row.getSha256())) {

            throw new BadRequestException("Workspace content hash/size mismatch");

        }

        return new Payload(bytes, row);

    }

    @Override

    public void delete(WorkspaceContentBlob row) {

        blobStore.delete(row.getStorageKey());

        repository.delete(row);

    }

    @Override

    public void deleteExpired(Instant now) {

        repository.findByExpiresAtBefore(now).forEach(this::delete);

    }

    private static String sha256(byte[] bytes) {

        try {

            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));

        } catch (NoSuchAlgorithmException e) {

            throw new IllegalStateException("SHA-256 unavailable", e);

        }

    }

}

```

- [ ] **Step 7: Create service and sweeper**

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentService.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import ai.myrmec.engine._system.exception.BadRequestException;

import ai.myrmec.engine._system.security.ConversationAccessEvaluator;

import ai.myrmec.engine.harness.runtime.run.HarnessRun;

import ai.myrmec.engine.harness.runtime.run.HarnessRunRepository;

import ai.myrmec.engine.harness.runtime.session.Session;

import ai.myrmec.engine.harness.runtime.session.SessionRepository;

import java.util.Set;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.http.HttpStatus;

import org.springframework.security.core.Authentication;

import org.springframework.stereotype.Service;

import org.springframework.web.server.ResponseStatusException;

@Service

public class WorkspaceContentService {

    private static final Set<String> KINDS = Set.of("FILE", "REVIEW_FILE");

    private static final Set<String> MEDIA_TYPES = Set.of(

            "application/json", "text/plain", "application/octet-stream");

    private final WorkspaceContentStore store;

    private final SessionRepository sessions;

    private final HarnessRunRepository runs;

    private final ConversationAccessEvaluator conversationAccess;

    private final long maxSizeBytes;

    public WorkspaceContentService(

            WorkspaceContentStore store,

            SessionRepository sessions,

            HarnessRunRepository runs,

            ConversationAccessEvaluator conversationAccess,

            @Value("${myrmec.workspace.content.max-size-bytes:10485760}") long maxSizeBytes) {

        this.store = store;

        this.sessions = sessions;

        this.runs = runs;

        this.conversationAccess = conversationAccess;

        this.maxSizeBytes = maxSizeBytes;

    }

    public WorkspaceContentDescriptor upload(

            UUID sessionId,

            WorkspaceContentUploadCommand command,

            byte[] bytes) {

        if (bytes == null || command.requestId().isBlank()

                || !KINDS.contains(command.kind())

                || !MEDIA_TYPES.contains(command.mediaType())

                || bytes.length > maxSizeBytes) {

            throw new BadRequestException("Invalid workspace content upload");

        }

        Session session = sessions.findByIdAndStatus(sessionId, "ACTIVE")

                .orElseThrow(() -> new BadRequestException("Session is not active"));

        if (!"CONVERSATION".equals(session.getServiceType())) {

            throw new BadRequestException("Session is not a conversation session");

        }

        WorkspaceContentBlob row = store.put(sessionId, bytes, command);

        return new WorkspaceContentDescriptor(

                row.getContentId(), row.getSessionId(), command.requestId(), command.kind(),

                row.getSizeBytes(), row.getSha256(), row.getMediaType(),

                row.isBinary(), row.isTruncated(), row.getExpiresAt());

    }

    public WorkspaceContentDownload download(UUID contentId, Authentication authentication) {

        WorkspaceContentStore.Payload payload = store.load(contentId);

        WorkspaceContentBlob row = payload.metadata();

        Session session = sessions.findByIdAndStatus(row.getSessionId(), "ACTIVE")

                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Content session not found"));

        if (!"CONVERSATION".equals(session.getServiceType())) {

            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");

        }

        HarnessRun run = runs.findById(session.getRefId())

                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied"));

        if (!session.getId().equals(run.getCurrentSessionId())) {

            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");

        }

        if (!conversationAccess.canView(session.getRefId(), authentication)) {

            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");

        }

        return new WorkspaceContentDownload(

                payload.bytes(), row.getMediaType(), row.getSizeBytes(), row.getSha256(),

                row.isBinary(), row.isTruncated(), row.getExpiresAt());

    }

}

```

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceContentCleanupSweeper.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace;

import java.time.Instant;

import org.springframework.scheduling.annotation.Scheduled;

import org.springframework.stereotype.Component;

@Component

public class WorkspaceContentCleanupSweeper {

    private final WorkspaceContentStore store;

    public WorkspaceContentCleanupSweeper(WorkspaceContentStore store) {

        this.store = store;

    }

    @Scheduled(fixedDelayString = "${myrmec.workspace.content.cleanup-ms:300000}")

    public void deleteExpired() {

        store.deleteExpired(Instant.now());

    }

}

```

- [ ] **Step 8: Update ERD**

In `myrmec-ee/docs/ERD.mmd`, use the edit tool to replace:

```md

erDiagram

    MODEL_INFO {

```

with:

```md

erDiagram

    WORKSPACE_CONTENT_BLOBS {

        uuid content_id PK

        uuid session_id "only persisted domain identifier"

        varchar storage_key "opaque BlobStore key"

        bigint size_bytes

        varchar sha256 "lowercase hex SHA-256"

        varchar media_type

        boolean is_binary

        boolean truncated

        timestamptz expires_at

        timestamptz created_at

        int format_version

    }

    MODEL_INFO {

```

- [ ] **Step 9: Run focused Java test and full Java tests**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test '-Dtest=WorkspaceContentServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false'

mvn -pl engine-core clean test

```

Expected: focused test PASS; full suite `BUILD SUCCESS`.

- [ ] **Step 10: Commit**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell

git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace control/engine/engine-core/src/main/resources/db/changelog/changes/042-workspace-content-blobs.xml control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace

git commit -m "feat(engine): add workspace content blob store" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

Run from `C:/gitrepos/myrmecai/myrmec-ee`:

```powershell

git add docs/ERD.mmd

git commit -m "docs: add workspace content blob ERD entity" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 5: Add engine upload/download REST endpoints

**Files:**

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/WorkspaceContentUploadResponse.java`

- Create: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/WorkspaceContentAgentController.java`

- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java`

- Create: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/WorkspaceContentControllerTest.java`

- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`

**Interfaces:**

- Consumes: `WorkspaceContentService`, `WorkspaceContentDescriptor`, `WorkspaceContentUploadCommand`, `WorkspaceContentDownload`.

- Produces: `POST /api/v1/agent/sessions/{sessionId}/workspace/content` and `GET /api/v1/my-work/workspace/content/{contentId}`.

- [ ] **Step 1: Write failing controller test**

Create `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/WorkspaceContentControllerTest.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine._controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.mockito.ArgumentMatchers.any;

import static org.mockito.ArgumentMatchers.eq;

import static org.mockito.Mockito.mock;

import static org.mockito.Mockito.verify;

import static org.mockito.Mockito.when;

import ai.myrmec.engine._controllers.runtime.WorkspaceContentAgentController;

import ai.myrmec.engine.mywork.MyWorkService;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceQueryService;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDescriptor;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDownload;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentUploadCommand;

import ai.myrmec.engine.harness.runtime.workspace.dto.WorkspaceContentUploadResponse;

import java.nio.charset.StandardCharsets;

import java.time.Instant;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import org.springframework.core.io.ByteArrayResource;

import org.springframework.core.io.Resource;

import org.springframework.http.MediaType;

import org.springframework.http.ResponseEntity;

import org.springframework.security.core.Authentication;

class WorkspaceContentControllerTest {

    @Test

    void agentUploadReturnsDescriptor() {

        WorkspaceContentService service = mock(WorkspaceContentService.class);

        WorkspaceContentAgentController controller = new WorkspaceContentAgentController(service);

        UUID sessionId = UUID.randomUUID();

        UUID contentId = UUID.randomUUID();

        Instant expiresAt = Instant.now().plusSeconds(900);

        WorkspaceContentDescriptor descriptor = new WorkspaceContentDescriptor(

                contentId, sessionId, "request-1", "FILE", 5L, "hash",

                "text/plain", false, false, expiresAt);

        WorkspaceContentUploadCommand command = new WorkspaceContentUploadCommand(

                "request-1", "FILE", "text/plain", false, false);

        when(service.upload(eq(sessionId), eq(command), any(byte[].class))).thenReturn(descriptor);

        WorkspaceContentUploadResponse response = controller.upload(

                sessionId, "request-1", "FILE", "text/plain", false, false, "hello".getBytes());

        assertEquals(contentId, response.contentId());

        assertEquals("request-1", response.requestId());

        verify(service).upload(eq(sessionId), eq(command), any(byte[].class));

    }

    @Test

    void uiDownloadReturnsBinaryResource() throws Exception {

        WorkspaceContentService service = mock(WorkspaceContentService.class);

        MyWorkController controller = new MyWorkController(

                mock(MyWorkService.class), mock(WorkspaceQueryService.class), service);

        UUID contentId = UUID.randomUUID();

        Authentication authentication = mock(Authentication.class);

        when(service.download(eq(contentId), eq(authentication))).thenReturn(

                new WorkspaceContentDownload("hello".getBytes(), "text/plain", 5L,

                        "hash", false, false, Instant.now().plusSeconds(900)));

        ResponseEntity<Resource> response = controller.workspaceContent(contentId, authentication);

        assertEquals(200, response.getStatusCode().value());

        assertEquals(MediaType.TEXT_PLAIN, response.getHeaders().getContentType());

        assertEquals("hello",

                ((ByteArrayResource) response.getBody()).getContentAsString(StandardCharsets.UTF_8));

    }

}

```

- [ ] **Step 2: Run focused Java test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test '-Dtest=WorkspaceContentControllerTest' '-Dsurefire.failIfNoSpecifiedTests=false'

```

Expected: FAIL to compile because controller and DTO are absent, and `MyWorkController` has no three-argument constructor.

- [ ] **Step 3: Create upload response DTO**

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/WorkspaceContentUploadResponse.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine.harness.runtime.workspace.dto;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDescriptor;

import java.time.Instant;

import java.util.UUID;

public record WorkspaceContentUploadResponse(

        UUID contentId,

        UUID sessionId,

        String requestId,

        String kind,

        long sizeBytes,

        String sha256,

        String mediaType,

        boolean isBinary,

        boolean truncated,

        Instant expiresAt) {

    public static WorkspaceContentUploadResponse from(WorkspaceContentDescriptor descriptor) {

        return new WorkspaceContentUploadResponse(

                descriptor.contentId(), descriptor.sessionId(), descriptor.requestId(),

                descriptor.kind(), descriptor.sizeBytes(), descriptor.sha256(),

                descriptor.mediaType(), descriptor.isBinary(), descriptor.truncated(),

                descriptor.expiresAt());

    }

}

```

- [ ] **Step 4: Create agent upload controller**

Create `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/WorkspaceContentAgentController.java`:

```java

// SPDX-License-Identifier: Apache-2.0

// Copyright 2026 The Myrmec Authors

package ai.myrmec.engine._controllers.runtime;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentUploadCommand;

import ai.myrmec.engine.harness.runtime.workspace.dto.WorkspaceContentUploadResponse;

import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.http.MediaType;

import org.springframework.security.access.prepost.PreAuthorize;

import org.springframework.web.bind.annotation.PathVariable;

import org.springframework.web.bind.annotation.PostMapping;

import org.springframework.web.bind.annotation.RequestBody;

import org.springframework.web.bind.annotation.RequestHeader;

import org.springframework.web.bind.annotation.RequestMapping;

import org.springframework.web.bind.annotation.RestController;

@RestController

@RequestMapping("/api/v1/agent/sessions/{sessionId}/workspace/content")

@RequiredArgsConstructor

public class WorkspaceContentAgentController {

    private final WorkspaceContentService workspaceContentService;

    @PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)

    @PreAuthorize("@sessionAccess.canServe(#sessionId, authentication)")

    public WorkspaceContentUploadResponse upload(

            @PathVariable UUID sessionId,

            @RequestHeader("X-Workspace-Content-Request-Id") String requestId,

            @RequestHeader("X-Workspace-Content-Kind") String kind,

            @RequestHeader("X-Workspace-Content-Media-Type") String mediaType,

            @RequestHeader("X-Workspace-Content-Is-Binary") boolean isBinary,

            @RequestHeader("X-Workspace-Content-Truncated") boolean truncated,

            @RequestBody byte[] bytes) {

        WorkspaceContentUploadCommand command = new WorkspaceContentUploadCommand(

                requestId, kind, mediaType, isBinary, truncated);

        return WorkspaceContentUploadResponse.from(

                workspaceContentService.upload(sessionId, command, bytes));

    }

}

```

- [ ] **Step 5: Add UI download endpoint and constructor dependency**

In `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java`, add these imports:

```java

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDownload;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;

import org.springframework.core.io.ByteArrayResource;

import org.springframework.core.io.Resource;

import org.springframework.http.MediaType;

import org.springframework.web.bind.annotation.PathVariable;

```

Add this field:

```java

    private final WorkspaceContentService workspaceContentService;

```

Add this method before the final `}` of the class:

```java

    @GetMapping("/workspace/content/{contentId}")

    @Operation(summary = "Download workspace file/review content by opaque content id")

    public ResponseEntity<Resource> workspaceContent(

            @PathVariable UUID contentId,

            Authentication authentication) {

        WorkspaceContentDownload download =

                workspaceContentService.download(contentId, authentication);

        return ResponseEntity.ok()

                .contentType(MediaType.parseMediaType(download.mediaType()))

                .body(new ByteArrayResource(download.bytes()));

    }

```

Do not add a `@PreAuthorize` expression using a conversation ID. Authorization is performed in `WorkspaceContentService` via session-derived HarnessRun/access evaluation.

- [ ] **Step 6: Update MyWorkReviewControllerTest constructor**

In `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`, add this import:

```java

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;

```

Replace:

```java

        MyWorkController controller = new MyWorkController(mock(MyWorkService.class), query);

```

with:

```java

        MyWorkController controller = new MyWorkController(

                mock(MyWorkService.class), query, mock(WorkspaceContentService.class));

```

- [ ] **Step 7: Run focused controller tests and full Java suite**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test '-Dtest=WorkspaceContentControllerTest,MyWorkReviewControllerTest' '-Dsurefire.failIfNoSpecifiedTests=false'

mvn -pl engine-core clean test

```

Expected: focused tests PASS; full suite `BUILD SUCCESS`.

- [ ] **Step 8: Commit**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell

git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/WorkspaceContentUploadResponse.java control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/WorkspaceContentAgentController.java control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/WorkspaceContentControllerTest.java control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java

git commit -m "feat(engine): expose workspace content upload and download" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 6: Add MyWork descriptor types, binary content client, and pure reducers

**Files:**

- Modify: `packages/mywork/src/client/types.ts`

- Modify: `packages/mywork/src/client/mywork-client.ts`

- Modify: `packages/mywork/src/hooks/workspacePaneState.ts`

- Modify: `packages/mywork/src/hooks/workspacePaneState.test.ts`

**Interfaces:**

- Consumes: `WorkspaceContentDescriptor` from engine.

- Produces: `WorkspaceContentDescriptor`, `ContentRequest`, `MyWorkClient.myWork.workspaceContent(contentId)`, `pendingContentRequests`, `applyContentDescriptorFrame`, `applyContentBytes`, `applyContentError`.

- [ ] **Step 1: Write failing reducer tests**

Add these imports to `packages/mywork/src/hooks/workspacePaneState.test.ts`:

```ts

  applyContentBytes,

  applyContentDescriptorFrame,

  applyContentError,

  registerReviewRequest,

```

Add this describe block before `describe("reveal vs folder expand", ...)`:

```ts

describe("workspace content descriptors", () => {

  const descriptor: import("../client/index.js").WorkspaceContentDescriptor = {

    contentId: "content-1",

    sessionId: "session-1",

    requestId: "request-1",

    kind: "FILE",

    sizeBytes: 5,

    sha256: "hash",

    mediaType: "text/plain",

    isBinary: false,

    truncated: false,

    expiresAt: "2026-12-13T12:00:00Z",

  };

  it("registers a content request from a descriptor frame", () => {

    let state = openEditor(initialWorkspacePaneState(), { path: "main.ts", openMode: "open" });

    state = registerFileRequest(state, "request-1", "main.ts");

    state = applyContentDescriptorFrame(state, {

      type: "worktree.file", requestId: "request-1", action: "workspace.file", ok: true,

      result: descriptor, error: null,

    });

    assert.equal(state.pendingContentRequests.get("request-1").path, "main.ts");

    assert.equal(state.openEditors[0].contentLoading, true);

  });

  it("applies fetched plain text bytes", () => {

    let state = openEditor(initialWorkspacePaneState(), { path: "main.ts", openMode: "open" });

    state = registerFileRequest(state, "request-1", "main.ts");

    state = applyContentDescriptorFrame(state, {

      type: "worktree.file", requestId: "request-1", action: "workspace.file", ok: true,

      result: descriptor, error: null,

    });

    state = applyContentBytes(state, "request-1", new TextEncoder().encode("hello"));

    assert.equal(state.openEditors[0].content, "hello");

    assert.equal(state.openEditors[0].contentLoading, false);

    assert.equal(state.pendingContentRequests.has("request-1"), false);

  });

  it("parses review snapshot bytes", () => {

    let state = openEditor(initialWorkspacePaneState(), {

      path: "main.ts", openMode: "diff", reviewItem: {

        path: "main.ts", kind: "MODIFIED", baseHash: "b", agentHash: "a",

        baseSizeBytes: 1, agentSizeBytes: 1, isBinary: false, casToken: "main.ts:b:a",

      }, reviewContentLoading: true,

    });

    state = registerReviewRequest(state, "review-1", "file:main.ts");

    state = applyContentDescriptorFrame(state, {

      type: "worktree.review.file", requestId: "review-1", action: "workspace.review.file", ok: true,

      result: { ...descriptor, requestId: "review-1", kind: "REVIEW_FILE", mediaType: "application/json" },

      error: null,

    });

    const snapshot: import("../client/index.js").ReviewFileSnapshot = {

      path: "main.ts", kind: "MODIFIED", baseHash: "b", agentHash: "a",

      baseContent: "base", agentContent: "agent", diff: "-base\n+agent",

      isBinary: false, truncated: false, sizeBytes: 8,

    };

    state = applyContentBytes(state, "review-1", new TextEncoder().encode(JSON.stringify(snapshot)));

    assert.equal(state.openEditors[0].reviewContent.diff, "-base\n+agent");

    assert.equal(state.openEditors[0].reviewContentLoading, false);

  });

  it("clears loading on content fetch error", () => {

    let state = openEditor(initialWorkspacePaneState(), { path: "main.ts", openMode: "open" });

    state = registerFileRequest(state, "request-1", "main.ts");

    state = applyContentDescriptorFrame(state, {

      type: "worktree.file", requestId: "request-1", action: "workspace.file", ok: true,

      result: descriptor, error: null,

    });

    state = applyContentError(state, "request-1", "fetch failed");

    assert.equal(state.openEditors[0].contentError, "fetch failed");

    assert.equal(state.openEditors[0].contentLoading, false);

  });

});

```

- [ ] **Step 2: Run reducer tests to verify they fail**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell

node --import tsx --test src/hooks/workspacePaneState.test.ts

```

Expected: FAIL because descriptor reducers/types are absent.

- [ ] **Step 3: Add client types**

In `packages/mywork/src/client/types.ts`, add after `ReviewMutationResult`:

```ts

export type WorkspaceContentKind = "FILE" | "REVIEW_FILE";

export interface WorkspaceContentDescriptor {

  contentId: string;

  sessionId: string;

  requestId: string;

  kind: WorkspaceContentKind;

  sizeBytes: number;

  sha256: string;

  mediaType: string;

  isBinary: boolean;

  truncated: boolean;

  expiresAt: string;

}

export interface ContentRequest {

  path: string;

  kind: WorkspaceContentKind;

  mediaType: string;

  isBinary: boolean;

  truncated: boolean;

}

```

Add these fields to `RevealTarget`:

```ts

  contentDescriptor: WorkspaceContentDescriptor | null;

  reviewContentDescriptor: WorkspaceContentDescriptor | null;

```

Replace `WorkspaceFrame.result` union with:

```ts

  result:

    | TreeSnapshot

    | { files: SearchHit[] }

    | FileContentSnapshot

    | { entries: ChangeEntry[] }

    | ReviewListSnapshot

    | ReviewFileSnapshot

    | ReviewMutationResult

    | WorkspaceContentDescriptor

    | null;

```

- [ ] **Step 4: Add binary client method**

In `packages/mywork/src/client/mywork-client.ts`, add this private method to `ClientCore` after `request(...)`:

```ts

  private async getBytes(path: string): Promise<{ bytes: Uint8Array; mediaType: string }> {

    const res = await fetch(this.url(path), {

      method: "GET",

      headers: await this.headers(false),

    });

    if (!res.ok) throw await this.parseError(res);

    const buffer = await res.arrayBuffer();

    return {

      bytes: new Uint8Array(buffer),

      mediaType: res.headers.get("Content-Type")  "application/octet-stream",

    };

  }

```

Add this method to the `myWork` object after `workspaceUndo(...)`:

```ts

    workspaceContent: (contentId: string): Promise<{ bytes: Uint8Array; mediaType: string }> =>

      this.core.getBytes(`/my-work/workspace/content/${encodeURIComponent(contentId)}`),

```

- [ ] **Step 5: Add reducer state and functions**

In `packages/mywork/src/hooks/workspacePaneState.ts`, add `ContentRequest`, `ReviewFileSnapshot`, and `WorkspaceContentDescriptor` to the type import from `../client/index.js`.

Add this field to `WorkspacePaneState`:

```ts

  pendingContentRequests: Map<string, ContentRequest>;

```

Add this field to `initialWorkspacePaneState`:

```ts

    pendingContentRequests: new Map(),

```

Add this field to `clone`:

```ts

    pendingContentRequests: new Map(state.pendingContentRequests),

```

Add these functions after `applyFileFrame(...)`:

```ts

function isWorkspaceContentDescriptor(value: unknown): value is WorkspaceContentDescriptor {

  if (typeof value !== "object" || value === null) return false;

  const d = value as Record<string, unknown>;

  return typeof d.contentId === "string"

    && typeof d.sessionId === "string"

    && typeof d.requestId === "string"

    && (d.kind === "FILE" || d.kind === "REVIEW_FILE")

    && typeof d.sizeBytes === "number"

    && typeof d.sha256 === "string"

    && typeof d.mediaType === "string"

    && typeof d.isBinary === "boolean"

    && typeof d.truncated === "boolean"

    && typeof d.expiresAt === "string";

}

function pathForDescriptorRequest(

  state: WorkspacePaneState,

  requestId: string | null,

): string | null {

  if (requestId === null) return null;

  const file = state.pendingFileRequests.get(requestId);

  if (file !== undefined) return file;

  const reviewKind = state.pendingReviewRequests.get(requestId);

  if (reviewKind !== undefined && reviewKind.startsWith("file:")) {

    return reviewKind.slice("file:".length);

  }

  return null;

}

export function applyContentDescriptorFrame(

  state: WorkspacePaneState,

  frame: WorkspaceFrame,

): WorkspacePaneState {

  if (frame.type !== "worktree.file" && frame.type !== "worktree.review.file") return state;

  if (!isWorkspaceContentDescriptor(frame.result)) return state;

  const descriptor = frame.result;

  const requestId = descriptor.requestId;

  const path = pathForDescriptorRequest(state, requestId);

  if (path === null) return state;

  const next = clone(state);

  next.pendingContentRequests.set(requestId, {

    path,

    kind: descriptor.kind,

    mediaType: descriptor.mediaType,

    isBinary: descriptor.isBinary,

    truncated: descriptor.truncated,

  });

  next.pendingFileRequests.delete(requestId);

  next.pendingReviewRequests.delete(requestId);

  const editor = next.openEditors.find((t) => t.path === path);

  if (editor !== undefined) {

    if (descriptor.kind === "FILE") {

      editor.contentDescriptor = descriptor;

      editor.contentLoading = true;

      editor.contentError = null;

    } else {

      editor.reviewContentDescriptor = descriptor;

      editor.reviewContentLoading = true;

      editor.reviewContentError = null;

    }

  }

  return next;

}

export function applyContentBytes(

  state: WorkspacePaneState,

  requestId: string,

  bytes: Uint8Array,

): WorkspacePaneState {

  const request = state.pendingContentRequests.get(requestId);

  if (request === undefined) return state;

  const next = clone(state);

  next.pendingContentRequests.delete(requestId);

  const editor = next.openEditors.find((t) => t.path === request.path);

  if (editor === undefined) return next;

  const text = new TextDecoder().decode(bytes);

  if (request.kind === "FILE") {

    editor.content = request.isBinary ? null : text;

    editor.contentEncoding = request.isBinary ? null : "utf8";

    editor.contentBinary = request.isBinary;

    editor.contentTruncated = request.truncated;

    editor.contentLoading = false;

    editor.contentError = null;

    return next;

  }

  try {

    editor.reviewContent = JSON.parse(text) as ReviewFileSnapshot;

    editor.reviewContentLoading = false;

    editor.reviewContentError = null;

  } catch {

    editor.reviewContentLoading = false;

    editor.reviewContentError = "Workspace review content is invalid.";

  }

  return next;

}

export function applyContentError(

  state: WorkspacePaneState,

  requestId: string,

  message: string,

): WorkspacePaneState {

  const request = state.pendingContentRequests.get(requestId);

  if (request === undefined) return state;

  const next = clone(state);

  next.pendingContentRequests.delete(requestId);

  const editor = next.openEditors.find((t) => t.path === request.path);

  if (editor === undefined) return next;

  if (request.kind === "FILE") {

    editor.contentLoading = false;

    editor.contentError = message;

  } else {

    editor.reviewContentLoading = false;

    editor.reviewContentError = message;

  }

  return next;

}

```

- [ ] **Step 6: Run reducer tests and typecheck**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell

node --import tsx --test src/hooks/workspacePaneState.test.ts

npm run typecheck

```

Expected: PASS; typecheck clean.

- [ ] **Step 7: Commit**

Run from `C:/gitrepos/myrmecai/packages`:

```powershell

git add mywork/src/client/types.ts mywork/src/client/mywork-client.ts mywork/src/hooks/workspacePaneState.ts mywork/src/hooks/workspacePaneState.test.ts

git commit -m "feat(mywork): add workspace content descriptors" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 7: Wire MyWork descriptor fetch lifecycle

**Files:**

- Modify: `packages/mywork/src/hooks/useWorkspacePane.ts`

**Interfaces:**

- Consumes: Task 6 descriptor reducers and `MyWorkClient.myWork.workspaceContent`.

- Produces: descriptor-driven content fetch; UI no longer expects file bytes in WS/SSE frames.

- [ ] **Step 1: Add imports**

In `packages/mywork/src/hooks/useWorkspacePane.ts`, add `WorkspaceContentDescriptor` to the existing type import from `../client/index.js`:

```ts

  WorkspaceContentDescriptor,

```

Add these imports to the import from `./workspacePaneState.js`:

```ts

  applyContentBytes,

  applyContentDescriptorFrame,

  applyContentError,

```

- [ ] **Step 2: Add `fetchWorkspaceContent` callback**

Add this callback immediately after `const refreshReviewRef = useRef(refreshReview); refreshReviewRef.current = refreshReview;`:

```ts

  const fetchWorkspaceContent = useCallback(async (

    descriptor: WorkspaceContentDescriptor,

  ): Promise<void> => {

    try {

      const result = await client.myWork.workspaceContent(descriptor.contentId);

      setState((prev) => applyContentBytes(

        ensureConversation(prev, id),

        descriptor.requestId,

        result.bytes,

      ));

    } catch (err) {

      const message = err instanceof Error  err.message : "Workspace content fetch failed.";

      setState((prev) => applyContentError(

        ensureConversation(prev, id),

        descriptor.requestId,

        message,

      ));

    }

  }, [client, id]);

```

- [ ] **Step 3: Route descriptor frames in `handleFrame`**

In `useWorkspacePane.ts`, inside `handleFrame`, immediately after the `message.complete` branch and before `if (!frame.type.startsWith("worktree.")) return false;`, insert:

```ts

    if (frame.type === "worktree.file" || frame.type === "worktree.review.file") {

      const p = frame.payload;

      const result = p.result;

      if (typeof result === "object" && result !== null

        && typeof (result as Record<string, unknown>).contentId === "string") {

        const descriptor = result as WorkspaceContentDescriptor;

        const wsFrame: WorkspaceFrame = {

          type: frame.type as WorkspaceFrame["type"],

          requestId: typeof p.requestId === "string"  p.requestId : null,

          action: typeof p.action === "string"  p.action : null,

          ok: p.ok === true,

          result: descriptor,

          error: null,

        };

        setState((prev) => applyContentDescriptorFrame(

          ensureConversation(prev, id),

          wsFrame,

        ));

        void fetchWorkspaceContent(descriptor);

        return true;

      }

    }

```

Add `fetchWorkspaceContent` to the `handleFrame` dependency array:

```ts

  }, [id, fetchWorkspaceContent]);

```

- [ ] **Step 4: Run MyWork verification**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell

node --import tsx --test src/hooks/workspacePaneState.test.ts

npm run typecheck

npx vite build

```

Expected: reducer tests pass, typecheck passes, Vite build succeeds. Only the pre-existing chunk-size warning is acceptable.

- [ ] **Step 5: Commit**

Run from `C:/gitrepos/myrmecai/packages`:

```powershell

git add mywork/src/hooks/useWorkspacePane.ts

git commit -m "feat(mywork): fetch workspace content by descriptor" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 8: Migrate existing workspace Java classes to the harness runtime package

**Files:**

- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/WorkspaceQueryService.java` -> `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryService.java`

- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewCasToken.java` -> `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/ReviewCasToken.java`

- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewMutationRequest.java` -> `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/ReviewMutationRequest.java`

- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/workspace/WorkspaceQueryServiceTest.java` -> `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryServiceTest.java`

- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/MyWorkController.java`

- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`

- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryServiceTest.java`

- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java`

**Interfaces:**

- Consumes: existing `WorkspaceQueryService`, `ReviewCasToken`, `ReviewMutationRequest`, and `WorkspaceQueryServiceTest` from the prior `ai.myrmec.engine.workspace` package.

- Produces: the same classes under `ai.myrmec.engine.harness.runtime.workspace` and `ai.myrmec.engine.harness.runtime.workspace.dto`. All controllers remain under `_controllers`.

- [ ] **Step 1: Write a failing package-migration compile check**

Update `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers/MyWorkReviewControllerTest.java` to import:

```java

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceQueryService;

import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken;

import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewMutationRequest;

```

Remove the old imports:

```java

import ai.myrmec.engine.workspace.WorkspaceQueryService;

import ai.myrmec.engine.workspace.dto.ReviewCasToken;

import ai.myrmec.engine.workspace.dto.ReviewMutationRequest;

```

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test '-Dtest=MyWorkReviewControllerTest' '-Dsurefire.failIfNoSpecifiedTests=false'

```

Expected: FAIL to compile because the old package is still present and the new package/imports do not exist.

- [ ] **Step 2: Move service and DTO source files**

Use `git mv` for each source and test file. From `C:/gitrepos/myrmecai/myrmec`:

```powershell

git mv control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/WorkspaceQueryService.java control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryService.java

git mv control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewCasToken.java control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/ReviewCasToken.java

git mv control/engine/engine-core/src/main/java/ai/myrmec/engine/workspace/dto/ReviewMutationRequest.java control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace/dto/ReviewMutationRequest.java

git mv control/engine/engine-core/src/test/java/ai/myrmec/engine/workspace/WorkspaceQueryServiceTest.java control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace/WorkspaceQueryServiceTest.java

```

Create the destination directories first with `New-Item -ItemType Directory -Force` if they do not exist.

- [ ] **Step 3: Update package declarations**

In `WorkspaceQueryService.java`, replace:

```java

package ai.myrmec.engine.workspace;

```

with:

```java

package ai.myrmec.engine.harness.runtime.workspace;

```

In `ReviewCasToken.java` and `ReviewMutationRequest.java`, replace:

```java

package ai.myrmec.engine.workspace.dto;

```

with:

```java

package ai.myrmec.engine.harness.runtime.workspace.dto;

```

In `WorkspaceQueryServiceTest.java`, replace:

```java

package ai.myrmec.engine.workspace;

```

with:

```java

package ai.myrmec.engine.harness.runtime.workspace;

```

- [ ] **Step 4: Update all Java imports**

In every Java source/test file under `control/engine/engine-core`, replace imports:

```java

import ai.myrmec.engine.workspace.WorkspaceQueryService;

import ai.myrmec.engine.workspace.dto.ReviewCasToken;

import ai.myrmec.engine.workspace.dto.ReviewMutationRequest;

```

with:

```java

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceQueryService;

import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken;

import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewMutationRequest;

```

Also update fully-qualified references such as `new ai.myrmec.engine.workspace.dto.ReviewCasToken(...)` to `new ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken(...)`.

- [ ] **Step 5: Update the plan/spec file references**

This task is part of the approved package restructuring. Ensure no remaining Java source, test, or documentation reference points to `ai.myrmec.engine.workspace` or `ai/myrmec/engine/workspace` for engine implementation classes.

- [ ] **Step 6: Run focused Java tests**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test '-Dtest=WorkspaceQueryServiceTest,MyWorkReviewControllerTest,WorkspaceContentControllerTest' '-Dsurefire.failIfNoSpecifiedTests=false'

```

Expected: PASS.

- [ ] **Step 7: Run full Java tests**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test

```

Expected: `BUILD SUCCESS`, no failures.

- [ ] **Step 8: Commit package migration**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell

git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/workspace control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/workspace control/engine/engine-core/src/test/java/ai/myrmec/engine/_controllers

git commit -m "refactor(engine): move workspace services to harness runtime" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Task 9: Documentation and cross-component verification

**Files:**

- Modify: `myrmec-ee/docs/remote_workspace_protocol_specification.md`

- Modify: `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`

- Modify: `myrmec/docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md`

- Modify: `myrmec/docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md`

- [ ] **Step 1: Add superseding protocol note**

In `myrmec-ee/docs/remote_workspace_protocol_specification.md`, add after the header:

```md

> **Workspace file-content transfer (2026-12-13):** `workspace.file` and `workspace.review.file` no longer embed bytes in WebSocket or SSE JSON frames. They return a session-scoped `WorkspaceContentDescriptor`; UI fetches bytes through the engine's binary content endpoint. See `myrmec/docs/superpowers/specs/2026-12-13-workspace-content-transfer-design.md`.

```

- [ ] **Step 2: Update SDK Phase-1 design note**

In `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`, replace the next-phase file/diff note with:

```md

4. **Implemented direction:** workspace file/review content is transferred by session-scoped binary content descriptors backed by engine DB metadata plus BlobStore bytes. See [2026-12-13 Workspace Content Transfer](../../../myrmec/docs/superpowers/specs/2026-12-13-workspace-content-transfer-design.md) and its implementation plan.

```

- [ ] **Step 3: Reference content-transfer design from live-review docs**

Add this note to `myrmec/docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md`:

```md

> **File-content transport note (2026-12-13):** review-file content bytes are transported via the [Workspace Content Transfer design](./2026-12-13-workspace-content-transfer-design.md), not inline in WebSocket or SSE result frames.

```

Add this note to `myrmec/docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md`:

```md

> **File-content transport note (2026-12-13):** review-file content bytes are transported via the [Workspace Content Transfer plan](./2026-12-13-workspace-content-transfer.md), not inline in WebSocket or SSE result frames.

```

- [ ] **Step 4: Run SDK full verification**

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

npm test

npm run typecheck

npm run build

```

Expected: all tests pass, no TypeScript errors, build succeeds.

- [ ] **Step 5: Run Java full verification**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell

mvn -pl engine-core clean test

```

Expected: `BUILD SUCCESS`, no failures.

- [ ] **Step 6: Run MyWork full verification**

Run from `C:/gitrepos/myrmecai/packages/mywork`:

```powershell

node --import tsx --test src/hooks/workspacePaneState.test.ts

npm run typecheck

npx vite build

```

Expected: reducer tests pass, typecheck passes, Vite build succeeds. Only the pre-existing chunk-size warning is acceptable.

- [ ] **Step 7: Status and whitespace checks**

Run from each repository root:

```powershell

git --no-pager diff --check

git --no-pager status --short

```

Expected: no whitespace errors; only intentionally changed files plus pre-existing uncommitted changes remain.

- [ ] **Step 8: Commit documentation**

Run from `C:/gitrepos/myrmecai/myrmec-ee`:

```powershell

git add docs/remote_workspace_protocol_specification.md

git commit -m "docs: describe workspace content transfer" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

Run from `C:/gitrepos/myrmecai/agent-sdk`:

```powershell

git add docs/design/2026-12-09-workspace-resolution-tree-view.md

git commit -m "docs: point workspace content to blob handles" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell

git add docs/superpowers/specs/2026-12-12-agent-workspace-live-review-design.md docs/superpowers/plans/2026-12-12-agent-workspace-live-review.md

git commit -m "docs: reference workspace content transfer" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"

```

---

## Manual End-to-End Validation

1. Start a MANAGED session with a seeded `git` workspace.

2. Open a plain file and confirm `worktree.file` SSE result contains a descriptor, not `content`.

3. Confirm file bytes are fetched by `GET /api/v1/my-work/workspace/content/{contentId}` and rendered.

4. Open a review item and confirm `worktree.review.file` SSE result contains a descriptor, not `baseContent`, `agentContent`, or `diff`.

5. Confirm review JSON bytes are fetched and base/agent/diff render.

6. Simulate a file larger than the previous WebSocket text buffer and confirm the Agent Channel stays open.

7. Confirm no `1009` close occurs.

8. Confirm expired `contentId` returns `RESOURCE_NOT_FOUND` and UI clears loading.

9. Confirm no conversation ID, harness-run ID, path, request ID, CAS token, user ID, or team ID appears in `workspace_content_blobs` rows.

10. Confirm no file bytes or secrets appear in engine logs, WebSocket traces, or SSE frames.

---

## Self-Review Notes

Completeness scan: every task contains exact file paths, code or exact edit instructions, commands, expected results, and commits. The plan implements the default DB metadata plus BlobStore bytes path; Redis and external object stores remain optional deployment-provided implementations of `WorkspaceContentStore`.

Spec coverage: Sections 1-4 are implemented by Tasks 1-5 and documentation; Section 5 storage abstraction and engine package layout by Tasks 4 and 8; Section 6 data flow by Tasks 2, 3, 5, 6, 7; Section 7 protocol shape by Tasks 1, 3, 6; Section 8 bounds by Tasks 1, 2, 4, 6; Section 9 multi-node behavior by Tasks 4 and 5; Sections 10-11 errors/security by Tasks 4, 5, 6, 7; Section 12 testing by every task plus manual validation; Section 13 non-goals/docs by Task 9.

Type consistency: `WorkspaceContentDescriptor`, `WorkspaceContentUploadMetadata`, `WorkspaceContentKind`, `WorkspaceContentUploadCommand`, `WorkspaceContentDownload`, `WorkspaceContentUploadResponse`, `applyContentDescriptorFrame`, `applyContentBytes`, and `applyContentError` are named consistently. `requestId` remains transient; `sessionId` remains the only persisted domain identifier; `contentId` is opaque.
