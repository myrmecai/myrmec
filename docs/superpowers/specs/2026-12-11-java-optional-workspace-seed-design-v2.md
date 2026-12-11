<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->

# Java Optional Workspace Seed Design — Runtime Fields Revision

> **Status:** Approved corrected design — implementation plan pending
> **Date:** 2026-12-11
> **Supersedes:** [2026-12-11-java-optional-workspace-seed-design.md](./2026-12-11-java-optional-workspace-seed-design.md)
> **Scope:** Java engine optional test-data seed + tightly coupled SDK protocol/checkout behavior
> **Current scope:** remote checkout and showing the workspace tree only

---

## 1. Goal & product context

The Phase 3 MyWork UI can browse a workspace tree and reveal files, but manual testing against the real Java/Spring Boot engine lacks valid optional seed data. [OptionalDataSeedService.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java) seeds providers, models, tools, profiles, Teams, a MANAGED agent host, and an assistant when `MYRMEC_LOAD_TEST_DATA=true`. [teams.json](../../../control/engine/engine-core/src/main/resources/seed-data/optional/teams.json) currently has `workspaceRepoUrl: null`, so the seeded Team does not identify any repository.

This design extends the Java engine optional seed and the tightly coupled SDK protocol/checkout behavior so a real engine can manually validate:

```text
MYRMEC_LOAD_TEST_DATA=true
  → optional seed creates/reconciles workspace-capable Team
  → conversation start produces branch-checkout git session.open
  → MANAGED host checks out remote repo
  → MyWork UI GET /my-work/workspace renders tree / reveal
```

### Corrected decisions

1. Extend the **Java engine optional test-data seed**, not `agent-sdk` mock scenarios.
2. Use an **env-configured remote repository**.
3. Success scope is **checkout and showing the workspace tree only**.
4. `sourceBaseCommit` and `targetBranch` are **runtime fields**, not definition-time Team fields.
5. Both fields are **optional for the Agent SDK**.
6. If `sourceBaseCommit` is absent/null, the SDK checks out the branch.
7. If `targetBranch` is absent/null, no user prompt is implemented in this iteration; the SDK uses `sourceBranch` for the local checkout branch. The user-facing branch prompt is deferred until the later git commit/apply stage.
8. **Do not add new columns to Teams.** [003-teams.xml](../../../control/engine/engine-core/src/main/resources/db/changelog/changes/003-teams.xml) remains unchanged.
9. Create/update one global `BEARER_TOKEN` secret from `MYRMEC_TEST_WORKSPACE_TOKEN`; leave `workspaceCredentialSecretId` null when the token is absent.
10. Do **not** update [ERD.mmd](../../../../docs/ERD.mmd); it is obsolete and requires a complete overhaul.
11. Record future work: move the workspace spec to the harness level so it can be specific to an assistant and a workflow task level. This is out of scope now.
12. Do **not** implement `workspace.search`, change-sets, diff/content endpoints, apply/undo, secret scanning, multi-repo, UI code, or mock-engine scenario changes.

---

## 2. Current-state findings

### 2.1 Team schema is definition-level only

[003-teams.xml](../../../control/engine/engine-core/src/main/resources/db/changelog/changes/003-teams.xml) already defines:

- `workspace_repo_url`
- `workspace_repo_branch`
- `workspace_credential_secret_id`

These are stable Team definition fields. They are sufficient for the Java optional seed.

No Liquibase migration is allowed. No `workspace_base_commit` or `workspace_target_branch` columns are allowed. No [Team.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/Team.java), [CreateTeamRequest.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/dto/CreateTeamRequest.java), [UpdateTeamRequest.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/dto/UpdateTeamRequest.java), [TeamResponse.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/team/dto/TeamResponse.java), or [TeamSeed.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/TeamSeed.java) changes are required for runtime SHA/branch fields.

### 2.2 Protocol is too strict in the SDK

[gitSourceSchema](../../../../agent-sdk/src/protocol/sessionOpenV2.ts) currently requires `sourceBaseCommit` and `targetBranch` for `kind: "git"`. The Java [SessionOpenPayload.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/_protocol/payload/SessionOpenPayload.java) can serialize those fields as null, but the SDK rejects that shape.

The SDK schema must change conceptually:

- `sourceBaseCommit`: optional/nullable; when present, full lowercase 40-char SHA.
- `targetBranch`: optional/nullable.
- If `sourceBaseCommit` is absent/null: checkout `sourceBranch`.
- If `targetBranch` is absent/null: use `sourceBranch` for local checkout branch; no prompt in this iteration.

### 2.3 Java session assembly already emits null runtime fields

[SessionContextAssembler.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java) `resolveWorkspace(teamId)` currently builds:

```text
kind = "git"
repoUrl = team.workspaceRepoUrl
sourceBranch = team.workspaceRepoBranch or "main"
sourceBaseCommit = null
targetBranch = sourceBranch
credentialRef = repo-token or null
```

This is close. With the corrected model:

```text
kind = "git"
repoUrl = team.workspaceRepoUrl
sourceBranch = team.workspaceRepoBranch or "main"
sourceBaseCommit = null
targetBranch = null
credentialRef = repo-token or null
```

If no repo URL is configured, return `kind: "none"`. Do not default `targetBranch` to `sourceBranch` in `session.open`.

### 2.4 Checkout currently assumes an immutable SHA

[WorkspaceChecker.ts](../../../../agent-sdk/src/agent/workspace/WorkspaceChecker.ts) currently assumes `sourceBaseCommit` is always present:

```text
git cat-file -t <sourceBaseCommit>
git fetch --depth=1 <repoUrl> <sourceBaseCommit>
git checkout -B <targetBranch> <sourceBaseCommit>
```

For current scope it needs two modes:

- `sourceBaseCommit` present: immutable SHA checkout.
- `sourceBaseCommit` absent/null: shallow fetch/checkout `sourceBranch`; local branch is `targetBranch` when present, otherwise `sourceBranch`.

### 2.5 Private remote checkout needs safe token injection

Java can resolve `team.workspaceCredentialSecretId` and seal a token as `repo-token`. [WorkspaceChecker.ts](../../../../agent-sdk/src/agent/workspace/WorkspaceChecker.ts) currently resolves the token but does not use it in Git commands. Private HTTPS remotes need Git env config injection:

- `GIT_CONFIG_COUNT`
- `GIT_CONFIG_KEY_0=http.extraHeader`
- `GIT_CONFIG_VALUE_0=Authorization: Bearer <token>`
- `GIT_TERMINAL_PROMPT=0`

No token in URL, command args, logs, or error strings.

### 2.6 Target-branch user prompt is deferred

The SDK’s [askUser.ts](../../../../agent-sdk/src/agent/tools/askUser.ts) is a LangGraph execution tool and only works after an execution turn starts. [Agent.init](../../../../agent-sdk/src/agent/agent.ts) currently checks out before `channel.connect`, `session.opened`, and any `execution.start`. Using `ask_user` for target branch would require moving checkout into a turn and changing session readiness.

That is explicitly deferred. Current scope: checkout branch and show workspace tree. Later git commit/apply work will decide target-branch naming and prompting.

---

## 3. Architecture & components

### 3.1 Definition-level seed data

The Java optional seed uses existing Team columns only:

| Existing Team field | Java source |
|---|---|
| `workspaceRepoUrl` | `teams.workspace_repo_url` |
| `workspaceRepoBranch` | `teams.workspace_repo_branch` |
| `workspaceCredentialSecretId` | `teams.workspace_credential_secret_id` |

No database schema change. No new DTO fields. No new seed DTO fields. [teams.json](../../../control/engine/engine-core/src/main/resources/seed-data/optional/teams.json) can keep `workspaceRepoUrl: null`; the env overlay updates the seeded Team.

### 3.2 Env contract

The optional seed reads these variables only when `MYRMEC_LOAD_TEST_DATA=true`:

| Variable | Required | Default / behavior |
|---|---|---|
| `MYRMEC_TEST_WORKSPACE_REPO_URL` | No | When absent, clear the Team workspace fields and `session.open` becomes `none` |
| `MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH` | No | `main` |
| `MYRMEC_TEST_WORKSPACE_TOKEN` | No | Public remote path when absent |

There is no `MYRMEC_TEST_WORKSPACE_BASE_COMMIT`.
There is no `MYRMEC_TEST_WORKSPACE_TARGET_BRANCH`.

No raw token is stored in JSON, logs, source, URLs, command args, or SSE.

### 3.3 Optional seed flow

[OptionalDataSeedService.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java) remains idempotent by Team name. Startup order becomes:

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

`seedWorkspaceCredential(env)` runs before `seedTeams()` so the Team can store the resolved `workspaceCredentialSecretId`.

Secret behavior:

1. If `MYRMEC_TEST_WORKSPACE_TOKEN` is absent, return `null` and clear the Team workspace secret id.
2. If present, find or create one global secret named `workspace-repo-token`.
3. New secret: `SecretService.createGlobal(...)` with `CredentialType.BEARER_TOKEN`, `SecretBackend.LOCAL`, and `SecretPayload.BearerToken`.
4. Existing secret of type `BEARER_TOKEN`: `SecretService.update(id, UpdateSecretRequest(new SecretPayload.BearerToken(token)))`.
5. Existing secret of another type: fail startup with an actionable message; do not overwrite.
6. Never log the token.

`seedTeams()` resolves env-derived workspace config and reconciles the optional Team. If no repo URL is set, it clears the Team workspace fields. If a repo URL is set, it sets `workspaceRepoUrl`, `workspaceRepoBranch`, and `workspaceCredentialSecretId`. The env workspace is applied to the Team named by [assistant.json](../../../control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json), so the seeded assistant remains the single workspace-enabled demo target. Existing Teams are updated through `TeamService.update(...)`; new Teams are created through `TeamService.create(...)`.

### 3.4 Session assembly

[SessionContextAssembler.java](../../../control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java) `resolveWorkspace(teamId)` becomes:

```text
repoUrl        = team.workspaceRepoUrl
sourceBranch   = team.workspaceRepoBranch or "main"
sourceBaseCommit = null
targetBranch   = null
credentialRef  = "repo-token" when workspace token resolves, else null
Workspace.kind = "git" when repoUrl is present, else "none"
```

`sealCredentials(...)` remains unchanged in principle: resolve Team workspace secret, seal `repo-token` with `WORKSPACE_TOKEN` purpose when present. The SDK schema must accept null `sourceBaseCommit` and null `targetBranch` for `git`.

### 3.5 SDK protocol and checkout

[gitSourceSchema](../../../../agent-sdk/src/protocol/sessionOpenV2.ts) changes:

- `sourceBaseCommit` becomes optional/nullable but validated as `[0-9a-f]{40}` when present.
- `targetBranch` becomes optional/nullable.
- `repoUrl`, `sourceBranch`, and `credentialRef` remain required fields; `credentialRef` remains nullable.
- `WORKFLOW session.open requires a 'git' or 'local' workspace` remains valid; `kind: "git"` is still a workspace.

[WorkspaceChecker.ts](../../../../agent-sdk/src/agent/workspace/WorkspaceChecker.ts) `ensure(...)` behavior:

- If `sourceBaseCommit` is present, keep exact-SHA behavior.
- If `sourceBaseCommit` is absent/null, fetch and checkout `sourceBranch`.
- If `targetBranch` is present, use it as the local branch.
- If `targetBranch` is absent/null, use `sourceBranch` as the local branch.
- No prompt, no `ask_user`, no LangGraph turn.
- Token injection via Git env config only.

[Agent.init](../../../../agent-sdk/src/agent/agent.ts) remains checkout-before-channel-connect. No session lifecycle change.

### 3.6 Tree/reveal protocol

No protocol change for tree/reveal:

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

The seed extension only ensures the MANAGED host has an actual repository to read.

---

## 4. Error handling

- No workspace repo URL configured: optional seed startup succeeds; Team resolves to `Workspace.kind = "none"`.
- Workspace repo URL configured: `MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH` defaults to `main`; no base SHA validation because runtime SHA is optional.
- Configured workspace token whose existing global secret has the wrong `CredentialType`: fail startup with an actionable message.
- Public remote with no token: `credentialRef = null`; no sealed `WORKSPACE_TOKEN`.
- Remote checkout failure: MANAGED agent fails session open before `session.opened`, as designed.
- `sourceBaseCommit` present but malformed: SDK Zod schema rejects `session.open`.
- `targetBranch` absent/null: no prompt in this iteration; checkout uses `sourceBranch`.
- Raw tokens never appear in JSON, logs, URLs, command args, SSE frames, or error strings.

---

## 5. Testing & manual validation

Keep tests focused and small.

### Automated tests

1. SDK schema tests:
   - `git` source with `repoUrl`, `sourceBranch`, `credentialRef: null`, and absent/null `sourceBaseCommit`/`targetBranch` parses.
   - malformed `sourceBaseCommit` fails.
2. SDK `WorkspaceChecker` tests:
   - absent `sourceBaseCommit` fetches/checks out `sourceBranch`.
   - absent `targetBranch` uses `sourceBranch` as local branch.
   - present `targetBranch` uses that branch.
   - token env injection adds Git bearer header config and never places token in URL or args.
3. Java optional seed tests:
   - no repo URL clears Team workspace fields.
   - repo URL sets Team workspace URL and source branch.
   - token env create/update global secret path is invoked.
4. Java `SessionContextAssembler` test:
   - Team workspace config produces `git` with null `sourceBaseCommit` and null `targetBranch`.
   - no repo URL produces `none`.

### Commands

Run the smallest changed selectors first:

- `mvn -pl engine-core -am test -Dtest=<new/changed engine tests>` from the Java engine module.
- SDK `npm test -- <WorkspaceChecker selector> <sessionOpenV2 selector>`.
- SDK `npm run typecheck` and `npm run build`.
- `mvn -pl engine-core -am test` if targeted runs pass.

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

## 6. Documentation

Update directly related docs:

- [remote_workspace_protocol_specification.md](../../../../myrmec-ee/docs/remote_workspace_protocol_specification.md): status note for Java optional workspace seed prerequisites, optional runtime SHA/branch, and deferred targetBranch prompt.
- [2026-12-09-workspace-resolution-tree-view.md](../../../../agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md): note that branch checkout is supported when `sourceBaseCommit` is absent, and private remote checkout uses Git env header injection.
- This corrected spec records the harness-level and targetBranch-prompt future work.

Do **not** update [ERD.mmd](../../../../docs/ERD.mmd); it is obsolete and requires a complete overhaul.

---

## 7. Future work — explicitly out of scope

1. **Harness-level workspace spec.** Move workspace specification from Team-level config to harness level so it can be specific to an assistant and a workflow task level. This requires harness/assistant/workflow schema work, multi-repo resolution, and policy/credential scoping.
2. **Target-branch prompt.** When changes need to be committed, decide how the SDK asks the user for a target branch. This is not needed for checkout/tree. The current LangGraph `ask_user` tool cannot be used in `Agent.init()` before any execution turn without a session lifecycle redesign.

---

## 8. Self-review notes

- Placeholder scan: no TBD, no implementation placeholder, no "fill in", no "add appropriate" text.
- Internal consistency: all sections use existing Team columns only, optional runtime SHA/branch, branch checkout, deferred targetBranch prompt, and tree/reveal-only scope.
- Scope check: one implementation plan can cover Java optional seed, SDK protocol, SDK checkout, focused tests, docs, and manual validation.
- Ambiguity check: env variable names, defaults, null behavior, seed order, token injection, and non-goals are explicit.
- [003-teams.xml](../../../control/engine/engine-core/src/main/resources/db/changelog/changes/003-teams.xml) is explicitly unchanged.
- [ERD.mmd](../../../../docs/ERD.mmd) is explicitly excluded.
