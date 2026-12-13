<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->

# Workspace Content Transfer with Session-Scoped Blob Handles

> **Status:** Approved design — implementation plan pending\
> **Date:** 2026-12-13\
> **Scope:** `@myrmec/agent-sdk`, Java engine, `packages/mywork`; all workspace file-content paths\
> **Related:** [Agent Workspace Live Review with Git Worktrees](./2026-12-12-agent-workspace-live-review-design.md), [Remote Workspace Review & Apply v2.0](../../../../myrmec-ee/docs/remote_workspace_protocol_specification.md), [Agent SDK Workspace Resolution & Tree View](../../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md)

---

## 1. Goal and problem

Workspace file and review-file responses currently embed bounded text, unified diff, and file content directly in one JSON `interaction.response` WebSocket text frame. The SDK serializes the entire frame with `JSON.stringify`; the engine uses Spring text WebSocket handling and fans the result to UI viewers as SSE JSON. A file snapshot with base content, agent content, and unified diff can exceed the decoded text-message buffer and close the Agent Channel with WebSocket code `1009`.

The goal is to move file bytes out of the live control plane into a session-scoped binary data plane while preserving the existing workspace tree, review list, apply/undo, editor, and SSE request correlation behavior.

This design covers all file-content paths:

- `workspace.file`;
- `workspace.review.file`;
- future large file/diff content results that currently risk embedding bytes in WebSocket or SSE.

It does not change the live review model, CAS tokens, apply/undo semantics, or commit gating.

---

## 2. Decisions locked by the human partner

1. Use **Solution 2**: agent uploads file content to the engine; UI reads it from the engine.
2. Do not force UI SSE and Agent WebSocket onto the same engine node. The protocol must be multi-node safe through shared storage.
3. Default storage is **DB-backed metadata + BlobStore bytes**, just like the existing attachment subsystem.
4. Redis and external object storage are optional implementation add-ons, not required for correctness.
5. Reuse the existing engine-side attachment storage as a **data-plane precedent**, not as the domain model.
6. Never store conversation IDs with workspace content.
7. Do not store harness-run IDs with workspace content. Harness-run/authorization scope is derived transiently from the active session.
8. The only persisted domain/authorization identifier is `sessionId`.
9. Technical metadata may be persisted, but no workspace path, request ID, CAS token, user ID, team ID, conversation ID, harness-run ID, or file bytes may be stored in the metadata row.
10. No gRPC, protobuf, RSocket, WebTransport, or custom WebSocket binary chunk protocol in v1.
11. v1 uses one bounded HTTP binary upload per content snapshot and one HTTP binary fetch by `contentId`.
12. No chunked/resumable uploads, object-store presigned URLs, or UI-side SSE chunk reassembly in v1.
13. No same-node affinity and no changes to apply/undo, live-diff review state, CAS semantics, commit/push, or target-branch behavior.
14. Engine workspace implementation classes live under `ai.myrmec.engine.harness.runtime.workspace`; DTOs live under `ai.myrmec.engine.harness.runtime.workspace.dto`; controllers remain under `ai.myrmec.engine._controllers`. Existing `WorkspaceQueryService` and review DTOs are migrated to the new package.

---

## 3. Root cause

The failing path is:

1. [WorktreeReviewService.ts](../../../../agent-sdk/src/agent/workspace/WorktreeReviewService.ts) returns a `ReviewFileSnapshot` with `baseContent`, `agentContent`, and `diff`.
2. [agent.ts](../../../../agent-sdk/src/agent/agent.ts) sends that full result as `interaction.response`.
3. [AgentChannel.ts](../../../../agent-sdk/src/agent/AgentChannel.ts) serializes the whole frame with `JSON.stringify(frame)` and sends it as one WebSocket text message.
4. The engine's text WebSocket handler receives the large message and fans the result to UI viewers as SSE JSON in [AgentChannelWebSocketHandler.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/websocket/AgentChannelWebSocketHandler.java).
5. A decoded text frame larger than the endpoint buffer closes the session with code `1009`.

The architecture error is using the session control plane as a file transport. A binary-capable engine/agent transport alone would not fix the engine-to-UI SSE leg; UI `EventSource` is text-oriented and should receive only descriptors.

---

## 4. Existing storage precedent

The engine already has a pluggable binary storage mechanism:

- [BlobStore.java](../../../control/engine/engine-spi/src/main/java/ai/myrmec/engine/spi/storage/BlobStore.java) with `put/get/delete`;
- [StoredBlob.java](../../../control/engine/engine-spi/src/main/java/ai/myrmec/engine/spi/storage/StoredBlob.java) with key, size, and SHA-256;
- [ConversationMessageAttachment.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/attachment/ConversationMessageAttachment.java) as the metadata-row pattern;
- [AttachmentService.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/attachment/AttachmentService.java) for size/hash/MIME handling;
- [AttachmentController.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/AttachmentController.java) and [AgentSessionController.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_controllers/runtime/AgentSessionController.java) for authenticated upload/download patterns.

This design reuses those patterns through a dedicated workspace-content service. It does **not** reuse `conversation_message_attachments`, the user attachment catalog, attachment scan status, attachment allowlists, or attachment-to-message binding. Workspace content is transient generated content, not a user attachment.

---

## 5. Architecture

### 5.0 Engine Java package layout

All engine-side workspace implementation classes use the package `ai.myrmec.engine.harness.runtime.workspace`:

- new workspace-content service, store, entity, records, repository, and cleanup sweeper;
- existing `WorkspaceQueryService`;
- existing `ReviewCasToken` and `ReviewMutationRequest` DTOs, moved to `ai.myrmec.engine.harness.runtime.workspace.dto`;
- corresponding unit tests.

Controllers remain in their existing controller packages:

- `ai.myrmec.engine._controllers.MyWorkController`;
- `ai.myrmec.engine._controllers.runtime.WorkspaceContentAgentController`;
- controller tests under `ai.myrmec.engine._controllers`.

No engine workspace implementation class remains under `ai.myrmec.engine.workspace` after the package migration. This is a structural package move only; REST paths, WebSocket/SSE frame types, database schema, and runtime behavior remain unchanged.

### 5.1 Storage abstraction

Introduce `WorkspaceContentStore` with the following behavior:

- `put(sessionId, bytes, technicalMetadata, ttl) -> contentId`;
- `get(contentId) -> bytes + technicalMetadata`;
- `delete(contentId)`;
- `deleteExpired(now)`.

Default implementation:

- `JpaBlobStoreWorkspaceContentStore` persists a `workspace_content_blobs` metadata row;
- bytes are written through `BlobStore` under an opaque key such as `workspace-content/{contentId}`;
- size and SHA-256 come from `StoredBlob`;
- the bundled local-filesystem `BlobStore` is acceptable for single-node/dev deployments;
- clustered deployments must configure a shared `BlobStore`, Redis, or external object-store implementation.

Optional implementations:

- Redis-backed content store;
- S3/MinIO/Azure/GCS-style external object store;
- shared filesystem `BlobStore`.

Changing implementations must not change the wire protocol or UI flow.

### 5.2 Default DB metadata

`workspace_content_blobs` stores safe technical and lifecycle metadata:

| Column | Meaning |
|---|---|
| `content_id` | Opaque UUID technical key |
| `session_id` | Only persisted domain/authorization identifier |
| `storage_key` | Opaque BlobStore key |
| `size_bytes` | Exact stored byte length |
| `sha256` | Lowercase hex SHA-256 of stored bytes |
| `media_type` | MIME type of stored bytes |
| `is_binary` | Binary detection result |
| `truncated` | Whether source content was bounded/truncated |
| `expires_at` | Expiry timestamp |
| `created_at` | Creation timestamp |
| `format_version` | Snapshot format version |

It explicitly does **not** store:

- conversation ID;
- harness-run ID;
- user ID;
- team ID;
- workspace path;
- request ID;
- CAS token;
- file bytes.

A Liquibase XML changelog with preConditions creates this table. There are no Team schema changes, no `harness_run` changes, no `conversation` changes, and no `conversation_message_attachments` changes. `docs/ERD.mmd` is updated because this design adds a table.

### 5.3 Content handle and descriptor

The `contentId` is opaque and is not a bearer capability by itself. UI download resolves:

```text
contentId → DB metadata → sessionId → active session → HarnessRun / access evaluator
```

Agent WS responses and UI SSE results carry only a descriptor:

- `contentId`;
- `sessionId` only as diagnostic/provenance metadata, never as an authorization grant;
- `requestId` as normal transient correlation metadata;
- `kind` (`FILE` or `REVIEW_FILE`);
- `sizeBytes`;
- `sha256`;
- `mediaType`;
- `isBinary`;
- `truncated`;
- `expiresAt`.

They never carry:

- `content`;
- `baseContent`;
- `agentContent`;
- `diff`;
- base64 file bytes;
- chunk arrays;
- conversation ID as content metadata.

Request IDs and CAS tokens remain transient control-plane metadata and are not persisted in `workspace_content_blobs`.

### 5.4 Components

| Component | Responsibility |
|---|---|
| SDK `WorkspaceContentUploader` | Read bounded bytes from the agent worktree; upload one raw binary HTTP body; return only the descriptor |
| Engine `WorkspaceContentController` | Agent upload and UI download endpoints; no conversation ID in path or body |
| Engine `WorkspaceContentService` | Compute size/hash/binary/MIME/expiry; persist metadata and blob bytes; enforce expiry and cleanup; stream bytes on UI fetch |
| Engine `AgentChannelWebSocketHandler` | Accept only small `interaction.response` descriptors; emit `worktree.file` / `worktree.review.file` SSE descriptor frames |
| MyWork client / workspace store | Fetch bytes by `contentId` over HTTP; bind content to editor/review tabs; render loading/binary/truncated/error/expired states |
| Cleanup sweeper | Delete expired metadata rows and blobs; support best-effort session-close cleanup by `sessionId` |

---

## 6. Data flow

1. UI requests `workspace.file` or `workspace.review.file`. Existing MyWork REST commands resolve the HarnessRun and current active session and send a small `interaction.request` to the SDK. No file bytes are requested through the control channel.
2. The `interaction.request` carries normal request correlation and content-upload capability information. It does not cause any conversation ID to be stored in content metadata.
3. SDK `WorkspaceContentUploader` reads bounded content from the agent worktree:
   - `workspace.file`: bounded raw file bytes;
   - `workspace.review.file`: serialized JSON content snapshot containing base text, agent text, and unified diff.
4. SDK uploads one bounded raw HTTP binary body to `POST /api/v1/agent/sessions/{sessionId}/workspace/content`. Auth is session-serving auth. No conversation ID appears in path or body.
5. Engine `WorkspaceContentService` computes size, SHA-256, binary detection, MIME type, expiry, and validates SDK-provided `truncated`. It writes bytes through `BlobStore`, persists a `workspace_content_blobs` row, and returns the descriptor.
6. SDK sends `interaction.response` with only the descriptor plus normal request correlation. It never sends `content`, `baseContent`, `agentContent`, or `diff` over WebSocket.
7. Engine `AgentChannelWebSocketHandler` maps the small response to `worktree.file` / `worktree.review.file` SSE. The SSE result contains the same descriptor, not bytes.
8. MyWork fetches `GET /api/v1/my-work/workspace/content/{contentId}` via normal HTTP binary fetch/stream.
9. The download endpoint resolves `contentId` → DB metadata → `sessionId` → active session → HarnessRun/access evaluator transiently. If the caller is authorized, content is unexpired, and hash/size match, the engine streams bytes from `BlobStore`.
10. MyWork binds fetched content:
    - `workspace.file`: raw bounded text or binary/truncated notice;
    - `workspace.review.file`: parsed JSON snapshot with base/agent text and diff.
    It performs no SSE chunk reassembly.

---

## 7. Protocol shape

The `workspace.file` and `workspace.review.file` result types become content descriptors. Existing `requestId` correlation remains. Existing review list, apply, undo, tree, search, and change/diff control semantics remain unchanged except that file/review-file results no longer embed bytes.

SDK `interaction.response` and engine SSE result frames for these two actions contain only:

```text
contentId
sessionId
requestId
kind
sizeBytes
sha256
mediaType
isBinary
truncated
expiresAt
```

No result frame contains file bytes or rendered content. No conversation ID is persisted or used as content metadata. A signed `contentHandle` is optional and not required in v1; if added later, the DB row remains authoritative.

---

## 8. Bounds and format

- v1 uses one bounded HTTP binary body per content snapshot.
- Default maximum stored content body is configurable; start with 10 MiB. Raising it does not change the protocol.
- Text previews remain bounded at 256 KiB and set `truncated=true` when truncated.
- If content exceeds the configured maximum, SDK uploads the bounded preview and marks it truncated; UI shows a truncation notice.
- Engine computes `sha256` over the exact stored bytes and validates `sizeBytes`.
- `isBinary` is detected from the first 8000 bytes.
- `mediaType` is `application/json` for review snapshots; `text/plain` or `application/octet-stream` for plain workspace content.
- BlobStore keys are opaque values such as `workspace-content/{contentId}`. They contain no path, request ID, CAS token, conversation ID, harness-run ID, user ID, or team ID.
- `expiresAt` TTL/sweeper deletes metadata plus blob bytes. Session close may best-effort delete workspace content by `sessionId`.
- Redis/external object store implementations keep the same bounds and descriptor contract.

---

## 9. Multi-node behavior

- Any engine node can accept the agent upload if it can write DB metadata and the configured `BlobStore`.
- Any engine node can emit the SSE descriptor.
- Any engine node can serve the UI download if it can read the same DB and `BlobStore`.
- Default local filesystem `BlobStore` is single-node/dev only. Clustered deployments configure Redis, external object storage, or a shared `BlobStore`.
- No same-node affinity is required between Agent WS and UI SSE at the protocol level.
- UI reconnect to another engine node works when shared storage is configured.
- File bytes never pass through the Agent Channel WebSocket or UI SSE stream.

---

## 10. Error handling

- Oversized source file: SDK uploads only the configured bounded preview and sets `truncated=true`; UI shows “preview truncated”.
- Binary file: SDK marks `isBinary=true`; UI fetches bytes but displays a binary notice instead of text.
- Hash/size mismatch at UI fetch: engine returns `VALIDATION_ERROR` or `INTERNAL_ERROR` with a bounded message; UI shows a retryable fetch error.
- Expired or missing `contentId`: UI download returns `RESOURCE_NOT_FOUND`; workspace store refreshes or clears editor/review content.
- Blob missing/corrupt: engine logs a technical error without file contents or secrets, returns `INTERNAL_ERROR`, and cleanup removes/updates metadata as appropriate.
- Upload rejection / inactive session: `UNAUTHORIZED` or `FORBIDDEN` using existing session-serving auth; no content is stored.
- WS/SSE descriptor only: large bytes never reach Agent WS or SSE; the original WebSocket `1009` failure mode is eliminated for file-content paths.
- UI HTTP fetch failure: editor tab stores `contentError` for plain files and `reviewContentError` for review snapshots; loading state is always cleared.
- Session close: best-effort delete workspace content by `sessionId`; TTL sweeper is the authoritative cleanup path.
- Storage unavailable: upload returns `INTERNAL_ERROR`; SDK sends a small `interaction.response` error descriptor, never a huge stack trace or file bytes.

---

## 11. Security

- No conversation ID, harness-run ID, user ID, team ID, workspace path, request ID, or CAS token is persisted in `workspace_content_blobs`.
- Only `sessionId` is persisted as the domain/authorization identifier.
- HarnessRun/access scope is derived transiently from active session → HarnessRun → access evaluator.
- Agent upload is authorized via `@sessionAccess.canServe(...)` or the equivalent active-session agent auth.
- UI download is authorized via session-derived HarnessRun/access evaluation; no client-supplied conversation ID is trusted for content scope.
- Storage keys and `contentId` values are opaque random values.
- Blob content is never logged; errors contain status/code/message only.
- No secrets, tokens, Authorization headers, file bytes, or raw signed handles are logged.
- Request IDs and CAS tokens remain transient control-plane metadata and are not stored with content.
- Expiry and cleanup bound data lifetime; session-close cleanup is best effort.
- Default local filesystem `BlobStore` is single-node/dev only; shared deployments must configure Redis, external object storage, or shared `BlobStore`.
- Apply/undo authorization remains unchanged and separate from content download.

---

## 12. Testing

SDK tests:

- `WorkspaceContentUploader` sends a bounded raw binary HTTP body and returns a descriptor;
- `workspace.file` and `workspace.review.file` responses contain no `content`, `baseContent`, `agentContent`, or `diff`;
- binary/truncated flags survive descriptor generation;
- oversized content becomes a bounded preview;
- upload errors become small `interaction.response` errors.

Engine tests:

- `WorkspaceContentService` persists metadata plus blob bytes and computes size/hash;
- default DB metadata has no forbidden identifiers;
- upload rejects inactive/wrong sessions;
- UI download authorizes through session-derived HarnessRun scope;
- expired/missing content returns `RESOURCE_NOT_FOUND`;
- hash/size mismatch and missing blob return bounded errors;
- TTL/session-close cleanup deletes metadata plus blob;
- Agent WS/SSE file/review-file frames contain descriptor only;
- multi-node/shared-store behavior is verified by reading from a second store or engine-node equivalent.

MyWork tests:

- `worktree.file` descriptor triggers HTTP binary fetch;
- `worktree.review.file` descriptor triggers fetch and renders base/agent/diff;
- loading, binary, truncated, error, and expired states;
- no SSE chunk reassembly;
- preview/pin editor behavior remains unchanged.

Integration tests:

- `workspace.tree`, `workspace.file`, and `workspace.review.file` paths no longer send file bytes over Agent WS;
- a file larger than the previous WS text buffer can be opened in UI;
- UI reconnect/fetch from a different engine node succeeds with shared storage;
- apply/undo and review list remain unchanged.

No test uses real secret material.

---

## 13. Non-goals and documentation updates

Non-goals:

- gRPC, protobuf, RSocket, WebTransport, or custom WebSocket binary chunk protocol in v1;
- same-node affinity between Agent WS and UI SSE;
- persisting conversation IDs or harness-run IDs with content;
- chunked/resumable uploads in v1;
- object-store presigned URLs in v1;
- changing apply/undo semantics;
- changing live-diff review state or CAS semantics;
- implementing commit/push or target-branch selection;
- storing CAS tokens, paths, or request IDs with content;
- reusing `conversation_message_attachments` or attachment malware-scan/catalog behavior.

Documentation to update during implementation:

- add a superseding note to the ChangeSet/file-transfer portions of [remote_workspace_protocol_specification.md](../../../../myrmec-ee/docs/remote_workspace_protocol_specification.md);
- update the Phase-1/next-phase note in [2026-12-09-workspace-resolution-tree-view.md](../../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md);
- update directly related MyWork workspace protocol notes;
- update `docs/ERD.mmd` for `workspace_content_blobs`;
- reference this design from the 2026-12-12 live-review design and plan.

---

## 14. Self-review notes

Completeness scan: every section contains concrete decisions, interfaces, data-flow steps, errors, and tests; no unresolved implementation instructions remain.

Internal consistency: all sections use default DB metadata plus BlobStore bytes, Redis/external object stores as optional add-ons, no stored conversation IDs, `sessionId` as the only persisted domain identifier, HarnessRun-derived authorization, small WS/SSE descriptors, and UI HTTP binary fetch by `contentId`.

Scope check: one implementation plan can cover SDK uploader/descriptor changes, engine content service/controller/schema/cleanup, and MyWork descriptor-driven fetch/rendering.

Ambiguity check: storage default, optional add-ons, forbidden persisted identifiers, protocol fields, bounds, endpoint shapes, authorization source, error handling, multi-node behavior, engine Java package layout, and non-goals are explicit.
