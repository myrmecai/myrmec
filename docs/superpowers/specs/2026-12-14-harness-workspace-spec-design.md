# Harness Workspace Spec Design

> **Status:** Approved design
> **Date:** 2026-12-14
> **Scope:** Java control engine, optional-data seed, and the existing V2 `session.open` workspace contract
> **Related:** [Harness.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/Harness.java), [SessionContextAssembler.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java), [assistants.json](../../../control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json), [sessionOpenV2.ts](../../../../agent-sdk/src/protocol/sessionOpenV2.ts)

## Goal

Store the complete, reusable workspace specification on the generic `Harness` entity so an assistant version or a future workflow-task version can override the Team-derived workspace. Seed `Software Expert` with the full `local` workspace spec. Keep filesystem paths on the Agent Host, never in engine configuration or `session.open`.

## Decisions

- The workspace spec is a per-harness setting, not a field on `AssistantVersion` or a special case in the seed.
- `Harness` owns the spec because `harness.id` is already the published owner-version id for assistants and is intended to serve workflow owners as well.
- Add one nullable `workspace_spec_json` TEXT column to `harness`, mapped by `JsonMapConverter`; do not add a separate table in v1.
- `null` means inherit the current Team-derived `none` or `git` workspace. A non-null spec is an explicit override.
- `Software Expert` stores `{"kind":"local"}`. `Fullstack Developer` remains `null` and continues to inherit Team configuration.
- The engine stores the same discriminated shape that the Agent SDK accepts: `none`, `git`, or `local`, with only branch-specific fields present.
- Local workspace specs contain no filesystem path. The LOCAL host supplies its workspace root from `HostSupervisor.workspaceRoot`, `MYRMEC_WORKSPACE_ROOT`, or `--workspace-root`.
- Git workspace specs may contain a symbolic `credentialRef`, but never a raw token. The engine resolves and seals the Team workspace credential only when the effective workspace is `git`.
- Normal assistant create/publish lifecycle creates harness rows and copies the previous harness spec when opening a draft. This makes the feature usable outside the optional seed. Broad assistant-binding lifecycle repairs are a separate concern.
- An idempotent optional-seed reconciliation updates the already-published seeded `Software Expert` harness so an existing local database gets the local spec without requiring a fresh database.
- v1 does not add REST/draft API exposure for `workspaceSpec`, does not change command-policy generation or the normal assistant binding lifecycle, does not convert workflow tasks to the V2 harness-run path, and does not implement multi-root workspaces.

## Architecture

### Ownership

`harness` is the version-scoped common runtime configuration entity. Its migration remarks already describe `id` as the version id of an assistant or workflow owner. Agent bindings, context bindings, and command policies are keyed by `harnessId`. The workspace spec joins those harness-scoped settings.

`HarnessRunService.createRun(Conversation)` uses `conversation.getAssistantVersionId()` as `harnessId` and passes it to `buildInitialPayload(...)`. Therefore the runtime already has the key required to load a harness workspace override. A future workflow V2 task version can use the same key and resolver without a second workspace model.

Current source has a harness-row lifecycle gap: `OptionalDataSeedService` creates harness rows, while the normal assistant create/publish path does not. This design creates harness rows on initial draft and cloned draft and copies the previous harness spec, so the new field is usable outside the optional seed. The normal assistant binding lifecycle has a separate pre-existing gap and is outside this design; no arbitrary historical assistant data is repaired except seed-owned assistants. Workflow tasks remain outside v1's conversion scope, but the storage and resolver are deliberately generic so that the workflow conversion does not need a data-model migration.

### Persistence

Add Liquibase change `20261214-01-harness-workspace-spec.xml` with an `addColumn` changeSet for:

- table: `harness`
- column: `workspace_spec_json`
- type: `text`
- nullable: `true`

Use a `columnExists` precondition with `onFail="MARK_RAN"` so repeated startup is safe. The repository uses the same `addColumn` pattern in `041-harness-run-init-retry.xml`; the date-prefixed filename follows the engine coding standards.

Map the column on `Harness` as `Map<String, Object> workspaceSpec` with `@Convert(converter = JsonMapConverter.class)` and `@Column(name = "workspace_spec_json", columnDefinition = "text")`. This follows the mandatory engine coding standard that JSON columns use TEXT and a custom JPA converter for PostgreSQL/H2 compatibility. A nullable database column maps to a `null` Java map through JPA; an empty or blank converter value is treated as absent by the resolver.

Detected stack:

- Spring Boot `3.3.0` and Java `21` from `control/engine/pom.xml`.
- Spring Boot 3.3 managed versions include Jackson `2.17.3` and Liquibase `4.27.0`: <https://docs.spring.io/spring-boot/3.3/appendix/dependency-versions/coordinates.html>.
- The mandatory [engine-standards.instructions.md](../../../../.github/instructions/engine-standards.instructions.md) requires XML Liquibase changesets, date-prefixed filenames, `preConditions`, and TEXT plus `JsonMapConverter` for JSON columns.
- Liquibase's `addColumn` reference describes adding a column to an existing table: <https://docs.liquibase.com/change-types/add-column.html>.
- The existing [JsonMapConverter.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_system/common/JsonMapConverter.java) is the project's database-agnostic `Map<String, Object>` converter.

### Spec shape and validation

The JSON uses camelCase and mirrors `SessionOpenPayload.Workspace` and the SDK's strict Zod discriminated union:

```json
{ "kind": "none" }
```

```json
{ "kind": "local" }
```

```json
{
  "kind": "local",
  "sourceBaseCommit": "0123456789abcdef0123456789abcdef01234567",
  "targetBranch": "review/example",
  "subPath": "packages/example"
}
```

```json
{
  "kind": "git",
  "source": {
    "repoUrl": "https://example.invalid/repo.git",
    "sourceBranch": "main",
    "sourceBaseCommit": null,
    "targetBranch": null,
    "credentialRef": null
  }
}
```

Branch rules:

- `none`: only `kind`.
- `local`: `kind`, optional `sourceBaseCommit` as a full 40-character lowercase SHA, optional non-empty `targetBranch`, and optional relative `subPath`. Null-valued optional fields may be stored but are omitted on the wire. No `source`, no filesystem path, and no token.
- `git`: `kind`, a complete `source`, and optional relative `subPath`. `source.repoUrl` and `source.sourceBranch` are required. `source.sourceBaseCommit`, `source.targetBranch`, and `source.credentialRef` are nullable; `credentialRef` must be present as `null` in the canonical stored spec when no credential is used. `accessToken` and raw credentials are forbidden.
- Unknown keys, branch-inappropriate keys, malformed commit SHAs, absolute `subPath`, parent-directory traversal, and unsupported `kind` values are rejected.

The engine validates the spec when the seed loads it and when `SessionContextAssembler` converts it. Rejecting at resolution time protects already-running data and prevents silently downgrading a broken override to Team behavior. Exact wire serialization is validated by Java payload JSON tests rather than assumed from annotations: the `Workspace` record is annotated `@JsonInclude(NON_NULL)`, while nested `GitSource` is a separate unannotated record. Jackson's annotation documentation says `@JsonInclude` applies to the annotated class or property, and `NON_NULL` means only properties with non-null values are included. The SDK's `gitSourceSchema` declares `credentialRef` as `z.string().min(1).nullable()`, so the engine must explicitly emit `"credentialRef": null` when no credential is used.

The Agent SDK uses Zod `^4.6.5` from `agent-sdk/package.json`; its current strict discriminated schema is the authoritative wire contract. Official Zod 4 documentation states that `z.strictObject()` throws on unknown keys and that `z.discriminatedUnion()` uses a discriminator key for efficient parsing: <https://zod.dev/api#zstrictobject>, <https://zod.dev/api#discriminated-unions>. The Jackson `JsonInclude` 2.17.3 source documents class/property scope and `NON_NULL`: <https://github.com/FasterXML/jackson-annotations/blob/jackson-annotations-2.17.3/src/main/java/com/fasterxml/jackson/annotation/JsonInclude.java>.

## Components and data flow

1. `AssistantSeed` gains an optional `workspaceSpec` map. `assistants.json` supplies the `Software Expert` local spec.
2. `OptionalDataSeedService` creates or updates the draft harness row with `ownerType="assistant"` and persists the seed's workspace spec before publishing. It leaves its existing agent-binding and command-policy behavior unchanged.
3. `AssistantService.createAssistant` creates the initial draft harness row through `HarnessService`. `AssistantVersionService.openDraft` creates the new draft harness row and copies the previous harness's `workspaceSpec`, re-keyed to the new draft version id by using that id as the new harness id. No binding or command-policy lifecycle behavior changes in v1.
4. `HarnessRunService.createRun(...)` continues to pass `harnessId` into `SessionContextAssembler.buildInitialPayload(...)`.
5. `SessionContextAssembler.resolveWorkspace(harnessId, teamId)`:
   - loads `Harness` through `HarnessRepository`;
   - returns a validated harness workspace spec when `workspaceSpec` is non-null;
   - otherwise calls the existing Team-based resolver, preserving current `none` and `git` behavior.
6. The selected workspace is serialized into `harness_run.initial_payload_json` and later into `session.open`. The SDK local resolver uses the host-provided `workspaceRoot`; no engine filesystem path crosses the wire.
7. `SessionContextAssembler.completePayload(...)` passes the effective workspace to credential sealing. `sealCredentials(...)` resolves and seals `WORKSPACE_TOKEN` only when the effective workspace is `git` and its source declares `credentialRef`. A `local` or `none` override does not ship the Team git token.

### Seed reconciliation

Optional-data seed startup reconciles only the two assistants it owns. For each catalog entry with an already-published version, it loads the harness by `currentVersionId` and applies the catalog's `workspaceSpec` when the harness has no spec yet. It does not overwrite a user-managed non-null spec. If the harness row is missing, it creates one with `ownerType="assistant"` and then applies the catalog spec. This is a startup repair for the seed-owned entries only; it is not a general data migration for all assistants.

`Fullstack Developer` has no catalog spec and is not changed by reconciliation. `Software Expert` receives `{"kind":"local"}` on both fresh and already-seeded databases.

## Error handling

- Missing harness row during run creation remains `RESOURCE_NOT_FOUND`.
- Invalid harness workspace JSON is logged with the harness id and fails session-open assembly loudly; the error response follows the existing `INTERNAL_ERROR` format. It does not silently inherit Team configuration.
- Invalid seed JSON fails optional-data seeding with an `IllegalStateException` naming `assistants.json`.
- Missing or blank Team repo configuration continues to resolve to `none`.
- Failure resolving the Team workspace credential keeps the existing warning-and-null-token behavior for git workspaces.
- `local` and `none` workspaces never resolve or seal a workspace token.
- The SDK remains authoritative for the wire payload; a strict-schema rejection is treated as a protocol defect and fixed in the engine payload shape.

## Testing

Add focused Java tests:

1. `Harness` maps `workspace_spec_json` with `JsonMapConverter`; SQL null and blank/empty JSON both behave as no override.
2. `AssistantSeed` loads the `Software Expert` local workspace spec and leaves `Fullstack Developer` null.
3. `OptionalDataSeedService` creates a harness with the local spec before publish.
4. Reconciliation applies the local spec to an already-published `Software Expert` harness and leaves other harness specs untouched.
5. Normal assistant creation creates a draft harness and draft opening copies the previous harness workspace spec.
6. `SessionContextAssembler.buildInitialPayload(...)` emits `Workspace("local", ...)` for a local harness spec.
7. `null` harness spec falls back to Team `git`; explicit `{"kind":"none"}` overrides Team `git`.
8. A harness git spec maps `credentialRef` without persisting a raw token.
9. Java JSON serialization and SDK-strict payload shape are preserved: `local` has no `source`; `git` has no top-level `sourceBaseCommit`; null `Workspace` fields are omitted; and `git.source.credentialRef` is present as `null` when unused.
10. Credential sealing does not resolve or add a Team workspace token for `local` and `none`, and does add it for effective `git` when the Team credential exists.
11. Invalid kind, unknown key, raw `accessToken`, malformed SHA, and absolute/traversing `subPath` are rejected.

Run the full `engine-core` Maven test suite, `git diff --check`, and the Agent SDK workspace-protocol tests. The SDK needs no source change; its tests confirm the emitted payload remains compatible.

## Documentation

Update `docs/ERD.mmd` for the new `harness.workspace_spec_json` column and the V2 protocol workspace document for the harness-override precedence. Update `docs/DECISIONS.md` in `myrmec-ee` with the decision that workspace intent is harness-scoped and Team configuration is a fallback. Preserve unrelated pre-existing changes in `myrmec-ee`.

## Non-goals

- No REST/draft API exposure for `workspaceSpec` in v1.
- No UI changes.
- No Agent SDK source changes.
- No new workspace kind.
- No engine-supplied local filesystem path.
- No raw Git credentials in JSON, logs, or database columns.
- No workflow-task V2 harness conversion.
- No multi-root or multi-repository workspace support.
- No change to `Software Expert`'s model, profiles, sub-agents, or `git_push` behavior.
