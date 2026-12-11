<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->

# Java Optional Workspace Seed Design (Superseded)

> **Status:** SUPERSEDED — see [2026-12-11-java-optional-workspace-seed-design-v2.md](./2026-12-11-java-optional-workspace-seed-design-v2.md).
> **Reason:** This document incorrectly treated `sourceBaseCommit` and `targetBranch` as Team definition fields and proposed new Team columns. Those are runtime fields; no Team schema change is allowed. Do not implement from this document.
> **Date:** 2026-12-11
> **Scope:** Java engine optional test-data seed + tightly coupled SDK checkout token injection
> **Related:** [remote_workspace_protocol_specification.md](../../../myrmec-ee/docs/remote_workspace_protocol_specification.md), [2026-12-09-workspace-resolution-tree-view.md](../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md), [docs/notes/agent-harness.md](../../../docs/notes/agent-harness.md)

---

## 1. Goal & product context

The Phase 3 MyWork UI can browse a workspace tree and reveal files, but manual testing against the real Java/Spring Boot engine currently lacks valid optional seed data. [OptionalDataSeedService.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java) seeds providers, models, tools, profiles, Teams, a MANAGED agent host, and an assistant when `MYRMEC_LOAD_TEST_DATA=true`. [teams.json](../../control/engine/engine-core/src/main/resources/seed-data/optional/teams.json) currently sets `workspaceRepoUrl` to `null`, and [SessionContextAssembler.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java) builds a `git` workspace with `sourceBaseCommit = null` when a Team has a repo URL. The SDK's V2 schema requires a full 40-character SHA for `kind: "git"`, so this path cannot produce a valid checkout.

This design extends only the Java engine's optional test-data seed so a real engine can produce a valid `git` workspace for manual tree/reveal testing:

```text
MYRMEC_LOAD_TEST_DATA=true
  → optional seed creates/reconciles workspace-capable Team
  → conversation start produces valid git session.open
  → MANAGED host checks out remote repo
  → MyWork UI GET /my-work/workspace renders tree / reveal
```

### Decisions locked by the human partner

1. Extend the **Java engine optional test-data seed**, not the `agent-sdk` mock scenarios.
2. Use an **env-configured remote repository**, not a deterministic local Git fixture.
3. Success scope is **tree/reveal only**; search, change-sets, diff, and apply are out of scope.
4. Use an **explicit env-provided 40-character SHA** for `sourceBaseCommit`, not `git ls-remote`.
5. Use **Approach 1: first-class Team workspace fields**, not a test-only env bridge or a generic workspace-profile table.
6. Create/update one **global `BEARER_TOKEN` secret** from `MYRMEC_TEST_WORKSPACE_TOKEN`; leave `workspaceCredentialSecretId` null when the token is absent.
7. Do **not** update the obsolete `ERD.mmd`; it requires a complete overhaul.
8. Record a future TODO: move the workspace spec to the **harness level** so it can be specific to an assistant and a workflow task level. That work is out of scope now.

### Non-goals

- No assistant-level or workflow-task-level workspace spec implementation now.
- No multi-repo support.
- No `workspace.search` producer.
- No change-set, diff/content, apply/undo, secret scanning, or release lifecycle.
- No UI changes beyond manual verification.
- No mock-engine scenario changes.
- No `ERD.mmd` update.
- No raw token in JSON, logs, URLs, command args, or SSE.

---

## 2. Architecture & components

### 2.1 First-class Team workspace fields

Extend the Team domain with two nullable fields:

| Field | Column | Purpose |
|---|---|---|
| `workspaceBaseCommit` | `workspace_base_commit` | Immutable 40-char Git SHA used by `session.open` |
| `workspaceTargetBranch` | `workspace_target_branch` | Branch the agent checks out; defaults to source branch when null |

Existing Team fields remain: `workspaceRepoUrl`, `workspaceRepoBranch` (source branch), and `workspaceCredentialSecretId`.

Files to update:

- Create `control/engine/engine-core/src/main/resources/db/changelog/changes/041-team-workspace-fields.xml`.
- Modify [Team.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/Team.java).
- Modify [CreateTeamRequest.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/dto/CreateTeamRequest.java).
- Modify [UpdateTeamRequest.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/dto/UpdateTeamRequest.java).
- Modify [TeamResponse.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/dto/TeamResponse.java).
- Modify [TeamService.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/TeamService.java).
- Modify [TeamSeed.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/TeamSeed.java).
- Modify [teams.json](../../control/engine/engine-core/src/main/resources/seed-data/optional/teams.json).

`041-team-workspace-fields.xml` must use XML format, start with the Apache-2.0 SPDX header after the XML declaration, include `preConditions` guarding both columns, and add:

- `workspace_base_commit` as nullable `varchar(40)`.
- `workspace_target_branch` as nullable `varchar(100)`.

Validation: `workspaceBaseCommit` must match `[0-9a-f]{40}` after lowercasing. The SDK's `gitSourceSchema` requires lowercase full SHA. A branch name or short SHA must fail fast.

`TeamService.create(...)` and `TeamService.update(...)` must handle the new fields and include them in the existing `configSnapshot(...)` field-level audit map. `UpdateTeamRequest` must allow an empty string to clear `workspaceRepoUrl`, `workspaceBaseCommit`, `workspaceTargetBranch`, and `workspaceCredentialSecretId`, so repeated optional-seed boots are deterministic.

### 2.2 Env contract

The optional seed reads these variables only when `MYRMEC_LOAD_TEST_DATA=true`:

| Variable | Required | Default / behavior |
|---|---|---|
| `MYRMEC_TEST_WORKSPACE_REPO_URL` | No | When absent, workspace fields are cleared and `session.open` is `none` |
| `MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH` | No | `main` |
| `MYRMEC_TEST_WORKSPACE_BASE_COMMIT` | Yes if repo URL is set | Must be a full 40-char SHA |
| `MYRMEC_TEST_WORKSPACE_TARGET_BRANCH` | No | Source branch |
| `MYRMEC_TEST_WORKSPACE_TOKEN` | No | Public remote path when absent |

No raw token is stored in `teams.json`, logs, or source. `teams.json` may carry null placeholders for the new fields; env values override the seeded Team on every optional-seed boot.

### 2.3 Optional seed flow

[OptionalDataSeedService.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java) remains idempotent by Team name. Startup order becomes:

```text
SystemBootstrap
  → TestDataSeedService (only when MYRMEC_LOAD_TEST_DATA=true)
    → OptionalDataSeedService.seedTestData()
      → seedModelProviders()
      → seedSecretsAndConnectionConfigs(...)
      → seedModels()
      → seedTools()
      → seedAgentProfiles()
      → seedWorkspaceCredential(env)
      → seedTeams(env workspace overlay)
      → seedAgentHost()
      → seedAssistant(...)
```

`seedWorkspaceCredential(env)` runs before `seedTeams()` so the Team can store the resolved `workspaceCredentialSecretId`. It uses existing secret APIs, not repository writes:

1. If `MYRMEC_TEST_WORKSPACE_TOKEN` is absent, return `null` and clear the Team's workspace secret id.
2. If present, find or create one global secret named `workspace-repo-token`.
3. New secret: `SecretService.createGlobal(...)` with `CredentialType.BEARER_TOKEN`, `SecretBackend.LOCAL`, and `SecretPayload.BearerToken`.
4. Existing secret of type `BEARER_TOKEN`: `SecretService.update(id, UpdateSecretRequest(new SecretPayload.BearerToken(token)))`.
5. Existing secret of another type: fail startup with an actionable message; do not silently overwrite.
6. No token is logged.

`seedTeams()` resolves env-derived workspace config and reconciles the optional Team. If no repo URL is set, it clears the Team workspace fields. If a repo URL is set, it validates/lowercases the base SHA, applies source/target branches, and sets/clears the workspace credential secret id. The env workspace is applied to the Team named by [assistant.json](../../control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json), so the seeded assistant remains the single workspace-enabled demo target. Existing Teams are updated through `TeamService.update(...)`; new Teams are created through `TeamService.create(...)`.

### 2.4 Session assembly

[SessionContextAssembler.java](../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java) changes `resolveWorkspace(teamId)` from today's invalid `sourceBaseCommit = null` to:

```text
repoUrl        = team.workspaceRepoUrl
sourceBranch   = team.workspaceRepoBranch or "main"
baseCommit     = team.workspaceBaseCommit (validated 40-char SHA)
targetBranch   = team.workspaceTargetBranch or sourceBranch
credentialRef  = "repo-token" when workspace token resolves, else null
Workspace.kind = "git"
```

`sealCredentials(...)` already resolves the Team's workspace secret and emits a sealed `WORKSPACE_TOKEN` credential. The design keeps its `repo-token` ref aligned with `GitSource.credentialRef`.

If the Team has no repo URL, `resolveWorkspace(...)` returns `Workspace.kind = "none"`. If the Team has a repo URL but no valid 40-character SHA, `resolveWorkspace(...)` fails fast with an actionable error; it must never emit a `git` workspace with a null base commit.

### 2.5 Tightly coupled SDK checkout token injection

For a private remote, [WorkspaceChecker.ts](../../../agent-sdk/src/agent/workspace/WorkspaceChecker.ts) currently receives the resolved token but its `urlFor(...)` ignores it. A valid optional seed would still fail checkout. Include a small, security-preserving fix:

- Inject the token through Git environment config only: `GIT_CONFIG_COUNT`, `GIT_CONFIG_KEY_0=http.extraHeader`, `GIT_CONFIG_VALUE_0=Authorization: Bearer <token>`, plus `GIT_TERMINAL_PROMPT=0`.
- Keep `urlFor(repoUrl, token)` returning the plain repo URL.
- Do not put the token in the URL, command args, logs, or thrown error messages.
- Public remotes remain token-free.

This is checkout/tree-only. It does not add `workspace.search`, diff, or apply.

### 2.6 Tree/reveal protocol

This design does not change the existing Phase 1 tree protocol:

```text
MyWork UI GET /my-work/workspace
  → WorkspaceQueryService
  → interaction.request action:"workspace.tree"
  → SDK WorktreeTreeReader
  → interaction.response
  → SSE worktree.tree
  → useWorkspacePane / WorkspaceExplorer
  → revealPath opens editor tab
```

The Java optional seed only ensures the seeded Team produces a valid `git` `session.open`, so the MANAGED host has an actual repository to read.

---

## 3. Error handling

- Missing/malformed `MYRMEC_TEST_WORKSPACE_BASE_COMMIT` when a repo URL is configured fails startup with a clear message naming the variable and the `[0-9a-f]{40}` requirement.
- A configured workspace token whose existing global secret has the wrong `CredentialType` fails startup with a clear message.
- A public remote with no token remains valid: `Workspace.GitSource.credentialRef` is null, and no `WORKSPACE_TOKEN` sealed credential is emitted.
- If no repo URL is configured, optional seed startup succeeds but the Team resolves to `Workspace.kind = "none"`; MyWork keeps its absent-workspace behavior.
- If the remote checkout fails, the MANAGED agent fails session open before `session.opened`, as designed; no half-open workspace.
- Invalid workspace base SHA is caught at seed startup and Team-service validation; `SessionContextAssembler` also fails fast if Team data is inconsistent.
- Raw tokens never appear in JSON, logs, URLs, command args, SSE frames, or error strings.

---

## 4. Testing & manual validation

Keep tests focused and small, per the human partner's preference for manual testing.

### Automated tests

1. Engine Team tests:
   - `TeamService.create(...)` / `update(...)` stores `workspaceBaseCommit` and `workspaceTargetBranch`.
   - Invalid SHA fails validation.
   - `TeamResponse.from(...)` includes the new fields.
2. Focused `OptionalDataSeedService` or helper test:
   - no repo URL → clear/no-workspace config;
   - repo URL + valid SHA → git config;
   - repo URL + missing/invalid SHA → startup error;
   - token env → global secret create/update call path.
3. Focused `SessionContextAssembler` test or existing test extension:
   - assembled `SessionOpenPayload.Workspace` has the full 40-char base SHA;
   - `repo-token` credential ref is set when a workspace token secret is present.
4. SDK `WorkspaceChecker` unit test:
   - token env injection adds the Git bearer header config;
   - token never appears in the URL or command args.

### Commands

Run the smallest changed selectors first:

- `mvn -pl engine-core -am test -Dtest=<new/changed engine tests>` from the Java engine module.
- SDK `npm test -- <WorkspaceChecker selector>` or package-equivalent focused test.
- SDK `npm run typecheck` / `npm run build` if available.
- Escalate to `mvn -pl engine-core -am test` if targeted runs pass.

`packages/mywork` typecheck/build is not part of this seed change unless a shared protocol type changes.

### Manual validation (success gate)

Start Java engine with `MYRMEC_LOAD_TEST_DATA=true`, remote env values, and a MANAGED agent host. Then:

1. Log in / open the seeded Fullstack Developer assistant.
2. Verify `session.open` checkout succeeds.
3. Verify MyWork workspace tree renders top-level files/folders.
4. Expand/reveal a nested file and open its editor tab.
5. Verify chat remains mounted and usable.
6. Verify no raw token appears in logs or SSE frames.

---

## 5. Documentation

Update directly related docs:

- [remote_workspace_protocol_specification.md](../../../myrmec-ee/docs/remote_workspace_protocol_specification.md): add status note for Java optional workspace seed prerequisites and the explicit future TODO for harness-level workspace spec.
- [2026-12-09-workspace-resolution-tree-view.md](../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md): note that private remote checkout uses Git env header injection and depends on a valid Team-level base SHA for optional seed data.
- This spec records the harness-level TODO; no extra planning docs are created.

Do **not** update `ERD.mmd`; it is obsolete and requires a complete overhaul.

---

## 6. Future work — harness-level workspace spec (TODO)

Move workspace specification from Team-level config to the harness level so an assistant can have its own workspace spec and a workflow task can override or bind its own workspace spec. This requires harness/assistant/workflow schema work, multi-repo resolution, and policy/credential scoping. It must be designed separately and is out of scope for this Java optional seed extension.

---

## 7. Self-review checklist

- Placeholder scan: no TBD/TODO as implementation placeholders; the only TODO is the explicitly deferred future work section.
- Internal consistency: all sections use Team-level fields, env remote source, explicit full SHA, token secret from env, and tree/reveal-only scope.
- Scope check: one implementation plan can cover the Team fields, optional seed, session assembly, SDK token env injection, focused tests, and docs.
- Ambiguity check: env variable names, defaults, invalid-value behavior, seed order, checkout token injection, and non-goals are explicit.
- `ERD.mmd` is explicitly excluded.
