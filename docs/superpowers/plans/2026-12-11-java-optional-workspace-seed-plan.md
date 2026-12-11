<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->

# Java Optional Workspace Seed Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the Java engine optional seed produce a branch-checkout workspace so the MANAGED agent host can show the workspace tree.

**Architecture:** Keep workspace definition data in the existing Team columns (`workspace_repo_url`, `workspace_repo_branch`, `workspace_credential_secret_id`). Treat `sourceBaseCommit` and `targetBranch` as optional runtime fields: Java sends nulls, the SDK schema accepts nulls, and `WorkspaceChecker` checks out `sourceBranch` in this iteration. Reconcile a global bearer-token secret from env for private remotes and inject it into Git through env config only.

**Tech Stack:** Java 21, Spring Boot 3.x, Maven, Liquibase, JUnit 5, Mockito, AssertJ, TypeScript, Zod, Vitest, Node.js.

## Global Constraints

- Java engine paths are relative to `C:/gitrepos/myrmecai/myrmec`.
- Agent SDK paths are relative to `C:/gitrepos/myrmecai/agent-sdk`.
- Myrmec EE docs paths are relative to `C:/gitrepos/myrmecai/myrmec-ee`.
- `sourceBaseCommit` and `targetBranch` are **runtime fields**, not definition-time Team fields.
- Both fields are **optional for the Agent SDK**.
- If `sourceBaseCommit` is absent/null, the SDK checks out the branch.
- If `targetBranch` is absent/null, no user prompt is implemented in this iteration; the SDK uses `sourceBranch` for the local checkout branch.
- **Do not add new columns to Teams.**
- [003-teams.xml](../../control/engine/engine-core/src/main/resources/db/changelog/changes/003-teams.xml) remains unchanged.
- Do **not** update `ERD.mmd`; it is obsolete and requires a complete overhaul.
- No raw token is stored in JSON, logs, source, URLs, command args, or SSE.
- Current scope is **remote checkout and showing the workspace tree only**.
- No `workspace.search`, change-sets, diff/content endpoints, apply/undo, secret scanning, multi-repo, UI code, or mock-engine scenario changes.
- All new source files start with the two-line Apache-2.0 SPDX header.
- All commits include `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>` unless the user explicitly asks otherwise.

---

## File Structure

- `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/WorkspaceSeedConfig.java` — new pure config resolver for env-derived optional workspace seed values.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java` — seed order, global workspace secret reconciliation, and Team workspace-field reconciliation.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java` — send `sourceBaseCommit = null` and `targetBranch = null` for Team-based git workspaces.
- `src/protocol/sessionOpenV2.ts` — make `gitSourceSchema` accept optional/nullable runtime fields.
- `src/agent/workspace/WorkspaceChecker.ts` — support branch checkout and safe bearer-token injection.
- `src/protocol/sessionOpenV2.test.ts` — new Zod schema tests.
- `src/agent/workspace/WorkspaceChecker.test.ts` — extend checkout tests.
- `myrmec-ee/docs/remote_workspace_protocol_specification.md` and `agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md` — status/design notes.
- Test-only Java files under `control/engine/engine-core/src/test/java/ai/myrmec/engine/...`.

---

### Task 1: Add WorkspaceSeedConfig

**Files:**
- Create: `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/WorkspaceSeedConfig.java`
- Test: `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/WorkspaceSeedConfigTest.java`

**Interfaces:**
- Consumes: Spring `Environment`.
- Produces: `WorkspaceSeedConfig.from(Environment, UUID)` with `repoUrl()`, `sourceBranch()`, `credentialSecretId()`, and `configured()`.

- [ ] **Step 1: Write the failing test**

Create `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/WorkspaceSeedConfigTest.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class WorkspaceSeedConfigTest {

    @Test
    void noRepoUrlProducesNoWorkspaceConfig() {
        WorkspaceSeedConfig config = WorkspaceSeedConfig.from(new MockEnvironment(), UUID.randomUUID());

        assertThat(config.configured()).isFalse();
        assertThat(config.repoUrl()).isNull();
        assertThat(config.sourceBranch()).isEqualTo("main");
        assertThat(config.credentialSecretId()).isNull();
    }

    @Test
    void repoUrlUsesConfiguredBranchAndCredential() {
        UUID secretId = UUID.randomUUID();
        MockEnvironment environment = new MockEnvironment()
                .withProperty("MYRMEC_TEST_WORKSPACE_REPO_URL", "https://example.com/acme/repo.git")
                .withProperty("MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH", "develop");

        WorkspaceSeedConfig config = WorkspaceSeedConfig.from(environment, secretId);

        assertThat(config.configured()).isTrue();
        assertThat(config.repoUrl()).isEqualTo("https://example.com/acme/repo.git");
        assertThat(config.sourceBranch()).isEqualTo("develop");
        assertThat(config.credentialSecretId()).isEqualTo(secretId);
    }

    @Test
    void blankSourceBranchFallsBackToMain() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("MYRMEC_TEST_WORKSPACE_REPO_URL", "https://example.com/acme/repo.git")
                .withProperty("MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH", "  ");

        WorkspaceSeedConfig config = WorkspaceSeedConfig.from(environment, null);

        assertThat(config.configured()).isTrue();
        assertThat(config.sourceBranch()).isEqualTo("main");
        assertThat(config.credentialSecretId()).isNull();
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=WorkspaceSeedConfigTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL with `cannot find symbol WorkspaceSeedConfig`.

- [ ] **Step 3: Write minimal implementation**

Create `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/WorkspaceSeedConfig.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import java.util.UUID;
import org.springframework.core.env.Environment;

/** Env-derived optional workspace seed values for the seeded assistant Team. */
public record WorkspaceSeedConfig(
        String repoUrl,
        String sourceBranch,
        UUID credentialSecretId,
        boolean configured) {

    private static final String REPO_URL_ENV = "MYRMEC_TEST_WORKSPACE_REPO_URL";
    private static final String SOURCE_BRANCH_ENV = "MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH";
    private static final String DEFAULT_BRANCH = "main";

    public static WorkspaceSeedConfig from(Environment environment, UUID credentialSecretId) {
        String repoUrl = trimToNull(environment.getProperty(REPO_URL_ENV));
        if (repoUrl == null) {
            return new WorkspaceSeedConfig(null, DEFAULT_BRANCH, null, false);
        }
        String branch = trimToNull(environment.getProperty(SOURCE_BRANCH_ENV));
        return new WorkspaceSeedConfig(
                repoUrl,
                branch == null ? DEFAULT_BRANCH : branch,
                credentialSecretId,
                true);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=WorkspaceSeedConfigTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS, `Tests run: 3, Failures: 0, Errors: 0`.

- [ ] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\myrmec add control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/WorkspaceSeedConfig.java control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/WorkspaceSeedConfigTest.java
git -C C:\gitrepos\myrmecai\myrmec commit -m "feat(seed): add workspace seed config" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 2: Reconcile optional seed workspace secret and Team fields

**Files:**
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java:132-143`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java:336-362`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java:678-680`
- Test: `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/OptionalDataSeedServiceWorkspaceSeedTest.java`

**Interfaces:**
- Consumes: `WorkspaceSeedConfig.from(Environment, UUID)`, `SecretService.createGlobal(...)`, `SecretService.update(...)`, `TeamService.create(...)`, `TeamService.update(...)`.
- Produces: `OptionalDataSeedService.seedWorkspaceCredential()` and `OptionalDataSeedService.seedTeams(UUID)`.

- [ ] **Step 1: Write the failing test**

Create `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/OptionalDataSeedServiceWorkspaceSeedTest.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.secret.CredentialType;
import ai.myrmec.engine.secret.Secret;
import ai.myrmec.engine.secret.SecretBackend;
import ai.myrmec.engine.secret.SecretPayload;
import ai.myrmec.engine.secret.SecretRepository;
import ai.myrmec.engine.secret.SecretService;
import ai.myrmec.engine.secret.dto.CreateSecretRequest;
import ai.myrmec.engine.secret.dto.SecretResponse;
import ai.myrmec.engine.secret.dto.UpdateSecretRequest;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;

@ExtendWith(MockitoExtension.class)
class OptionalDataSeedServiceWorkspaceSeedTest {

    @Mock private Environment environment;
    @Mock private SecretRepository secretRepository;
    @Mock private SecretService secretService;
    @InjectMocks private OptionalDataSeedService service;

    @Test
    void blankTokenReturnsNullAndDoesNotTouchSecrets() {
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("  ");

        UUID result = service.seedWorkspaceCredential();

        assertThat(result).isNull();
        verifyNoInteractions(secretRepository, secretService);
    }

    @Test
    void createsGlobalBearerSecretFromEnv() {
        UUID id = UUID.randomUUID();
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("test-token");
        when(secretRepository.findGlobalByName("workspace-repo-token")).thenReturn(Optional.empty());
        when(secretService.createGlobal(any(CreateSecretRequest.class), isNull()))
                .thenReturn(response(id));

        UUID result = service.seedWorkspaceCredential();

        assertThat(result).isEqualTo(id);
        ArgumentCaptor<CreateSecretRequest> captor = ArgumentCaptor.forClass(CreateSecretRequest.class);
        verify(secretService).createGlobal(captor.capture(), isNull());
        assertThat(captor.getValue().type()).isEqualTo(CredentialType.BEARER_TOKEN);
        assertThat(captor.getValue().payload()).isInstanceOf(SecretPayload.BearerToken.class);
    }

    @Test
    void updatesExistingBearerSecretFromEnv() {
        UUID id = UUID.randomUUID();
        Secret existing = new Secret();
        existing.setId(id);
        existing.setType(CredentialType.BEARER_TOKEN);
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("test-token");
        when(secretRepository.findGlobalByName("workspace-repo-token")).thenReturn(Optional.of(existing));
        when(secretService.update(eq(id), any(UpdateSecretRequest.class))).thenReturn(response(id));

        UUID result = service.seedWorkspaceCredential();

        assertThat(result).isEqualTo(id);
        ArgumentCaptor<UpdateSecretRequest> captor = ArgumentCaptor.forClass(UpdateSecretRequest.class);
        verify(secretService).update(eq(id), captor.capture());
        assertThat(captor.getValue().payload()).isEqualTo(new SecretPayload.BearerToken("test-token"));
    }

    @Test
    void wrongExistingSecretTypeFailsStartup() {
        Secret existing = new Secret();
        existing.setId(UUID.randomUUID());
        existing.setType(CredentialType.API_KEY);
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("test-token");
        when(secretRepository.findGlobalByName("workspace-repo-token")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.seedWorkspaceCredential())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must be BEARER_TOKEN")
                .hasMessageNotContaining("test-token");
    }

    private SecretResponse response(UUID id) {
        Instant now = Instant.now();
        return new SecretResponse(
                id,
                "workspace-repo-token",
                CredentialType.BEARER_TOKEN,
                "GLOBAL",
                SecretBackend.LOCAL,
                null,
                null,
                null,
                null,
                now,
                now);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=OptionalDataSeedServiceWorkspaceSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL with `cannot find symbol method seedWorkspaceCredential()`.

- [ ] **Step 3: Write minimal implementation**

In `OptionalDataSeedService.java`, add imports:

```java
import ai.myrmec.engine.secret.Secret;
import ai.myrmec.engine.secret.dto.UpdateSecretRequest;
import ai.myrmec.engine.team.dto.UpdateTeamRequest;
```

Add constants beside the other JSON constants:

```java
    private static final String WORKSPACE_SECRET_NAME = "workspace-repo-token";
    private static final String WORKSPACE_TOKEN_ENV = "MYRMEC_TEST_WORKSPACE_TOKEN";
```

Replace `seedTestData()` body lines 132-143 with:

```java
    @Transactional
    public void seedTestData() {
        List<String> providerCodes = seedModelProviders();
        seedSecretsAndConnectionConfigs(providerCodes);
        seedModels();
        seedTools();
        Map<String, UUID> profileIds = seedAgentProfiles();
        UUID workspaceCredentialSecretId = seedWorkspaceCredential();
        Map<String, UUID> teamIds = seedTeams(workspaceCredentialSecretId);
        seedAgentHost();
        seedAssistant(profileIds, teamIds);
        log.info("Optional test data seeded ({} provider(s))", providerCodes.size());
    }
```

Replace `seedTeams()` lines 336-362 with:

```java
    @Transactional
    public Map<String, UUID> seedTeams(UUID workspaceCredentialSecretId) {
        WorkspaceSeedConfig workspace = WorkspaceSeedConfig.from(environment, workspaceCredentialSecretId);
        String workspaceTeamName = loadAssistantSeed().assistant().team();
        List<TeamSeed> teams = loadTeamCatalog();
        Map<String, UUID> idsByName = new LinkedHashMap<>();

        for (TeamSeed seed : teams) {
            Team team = teamRepository.findByName(seed.name()).orElse(null);
            boolean targetTeam = seed.name().equals(workspaceTeamName);

            if (team == null) {
                CreateTeamRequest request = new CreateTeamRequest();
                request.setName(seed.name());
                request.setDescription(seed.description());
                request.setAllowedServiceTypes(seed.allowedServiceTypes());
                request.setGroupId(seed.groupId());
                request.setWorkspaceRepoUrl(targetTeam && workspace.configured()
                        ? workspace.repoUrl() : seed.workspaceRepoUrl());
                request.setWorkspaceRepoBranch(targetTeam && workspace.configured()
                        ? workspace.sourceBranch() : seed.workspaceRepoBranch());
                request.setWorkspaceCredentialSecretId(targetTeam && workspace.configured()
                        ? workspace.credentialSecretId() : null);
                request.setAutoHitlOnDestructive(seed.autoHitlOnDestructive());
                request.setAttachmentsEnabled(seed.attachmentsEnabled());
                request.setAttachmentRetentionTtlDays(seed.attachmentRetentionTtlDays());
                request.setAttachmentMaxFileSizeBytes(seed.attachmentMaxFileSizeBytes());
                request.setAttachmentTypeAllowlist(seed.attachmentTypeAllowlist());
                team = teamService.create(request);
                log.info("Seeded team: {} ({})", team.getName(), team.getId());
            } else if (targetTeam) {
                UpdateTeamRequest request = new UpdateTeamRequest();
                if (workspace.configured()) {
                    request.setWorkspaceRepoUrl(workspace.repoUrl());
                    request.setWorkspaceRepoBranch(workspace.sourceBranch());
                    request.setWorkspaceCredentialSecretId(workspace.credentialSecretId() == null
                            ? "" : workspace.credentialSecretId().toString());
                } else {
                    request.setWorkspaceRepoUrl("");
                    request.setWorkspaceRepoBranch("main");
                    request.setWorkspaceCredentialSecretId("");
                }
                team = teamService.update(team.getId(), request);
                log.info("Reconciled workspace seed for team: {} ({})", team.getName(), team.getId());
            }
            idsByName.put(team.getName(), team.getId());
        }

        return idsByName;
    }
```

Add `seedWorkspaceCredential()` before `private String env(String name)`:

```java
    @Transactional
    public UUID seedWorkspaceCredential() {
        String raw = env(WORKSPACE_TOKEN_ENV);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String token = raw.trim();
        Secret existing = secretRepository.findGlobalByName(WORKSPACE_SECRET_NAME).orElse(null);
        if (existing == null) {
            CreateSecretRequest request = new CreateSecretRequest(
                    WORKSPACE_SECRET_NAME,
                    CredentialType.BEARER_TOKEN,
                    SecretBackend.LOCAL,
                    new SecretPayload.BearerToken(token));
            return secretService.createGlobal(request, null).id();
        }
        if (existing.getType() != CredentialType.BEARER_TOKEN) {
            throw new IllegalStateException(
                    "Global secret 'workspace-repo-token' must be BEARER_TOKEN but was "
                            + existing.getType());
        }
        return secretService.update(existing.getId(),
                new UpdateSecretRequest(new SecretPayload.BearerToken(token))).id();
    }
```

- [ ] **Step 4: Run test to verify it passes**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=WorkspaceSeedConfigTest,OptionalDataSeedServiceWorkspaceSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS, `Tests run: 7, Failures: 0, Errors: 0`.

- [ ] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\myrmec add control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/OptionalDataSeedServiceWorkspaceSeedTest.java
git -C C:\gitrepos\myrmecai\myrmec commit -m "feat(seed): reconcile optional workspace secret and team" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 3: Send null runtime fields in SessionContextAssembler

**Files:**
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java:596-613`
- Test: `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java`

**Interfaces:**
- Consumes: `TeamRepository.findById(UUID)`, `Team.getWorkspaceRepoUrl()`, `Team.getWorkspaceRepoBranch()`, `Team.getWorkspaceCredentialSecretId()`.
- Produces: `SessionOpenPayload.Workspace` with `sourceBaseCommit = null` and `targetBranch = null`.

- [ ] **Step 1: Write the failing test**

Create `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine.team.Team;
import ai.myrmec.engine.team.TeamRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class SessionContextAssemblerWorkspaceTest {

    @Mock private TeamRepository teamRepository;
    @InjectMocks private SessionContextAssembler assembler;

    @Test
    void teamGitWorkspaceUsesNullRuntimeCommitAndTargetBranch() {
        UUID teamId = UUID.randomUUID();
        Team team = new Team();
        team.setWorkspaceRepoUrl("https://example.com/acme/repo.git");
        team.setWorkspaceRepoBranch("develop");
        team.setWorkspaceCredentialSecretId(null);
        when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", teamId);

        assertThat(workspace.kind()).isEqualTo("git");
        assertThat(workspace.source().repoUrl()).isEqualTo("https://example.com/acme/repo.git");
        assertThat(workspace.source().sourceBranch()).isEqualTo("develop");
        assertThat(workspace.source().sourceBaseCommit()).isNull();
        assertThat(workspace.source().targetBranch()).isNull();
        assertThat(workspace.source().credentialRef()).isNull();
    }

    @Test
    void missingRepoUrlProducesNoneWorkspace() {
        UUID teamId = UUID.randomUUID();
        Team team = new Team();
        team.setWorkspaceRepoUrl(null);
        when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", teamId);

        assertThat(workspace.kind()).isEqualTo("none");
        assertThat(workspace.source()).isNull();
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=SessionContextAssemblerWorkspaceTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL with `expected: null but was: develop` for `targetBranch`.

- [ ] **Step 3: Write minimal implementation**

In `SessionContextAssembler.resolveWorkspace(UUID teamId)`, replace the `GitSource` construction:

```java
        SessionOpenPayload.Workspace.GitSource source = new SessionOpenPayload.Workspace.GitSource(
                team.getWorkspaceRepoUrl(),
                branch,
                null,
                branch,
                repoToken != null ? WORKSPACE_CREDENTIAL_REF : null);
```

with:

```java
        SessionOpenPayload.Workspace.GitSource source = new SessionOpenPayload.Workspace.GitSource(
                team.getWorkspaceRepoUrl(),
                branch,
                null,
                null,
                repoToken != null ? WORKSPACE_CREDENTIAL_REF : null);
```

- [ ] **Step 4: Run test to verify it passes**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=SessionContextAssemblerWorkspaceTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS, `Tests run: 2, Failures: 0, Errors: 0`.

- [ ] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\myrmec add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java
git -C C:\gitrepos\myrmecai\myrmec commit -m "fix(session): send null workspace runtime fields" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 4: Make SDK git source runtime fields optional

**Files:**
- Modify: `src/protocol/sessionOpenV2.ts:217-230`
- Test: `src/protocol/sessionOpenV2.test.ts`

**Interfaces:**
- Consumes: `z`, `gitSourceSchema`, `workspaceRequestSchema`.
- Produces: `GitSource` with optional/nullable `sourceBaseCommit` and `targetBranch`.

- [ ] **Step 1: Write the failing test**

Create `src/protocol/sessionOpenV2.test.ts`:

```ts
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors

import { describe, expect, it } from "vitest";
import { workspaceRequestSchema } from "./sessionOpenV2.js";

describe("workspaceRequestSchema git source", () => {
  const source = {
    repoUrl: "https://example.com/acme/repo.git",
    sourceBranch: "main",
    credentialRef: null as string | null,
  };

  it("accepts a git workspace without runtime commit or target branch", () => {
    const parsed = workspaceRequestSchema.safeParse({ kind: "git", source });
    expect(parsed.success).toBe(true);
  });

  it("accepts explicit null runtime commit and target branch", () => {
    const parsed = workspaceRequestSchema.safeParse({
      kind: "git",
      source: { ...source, sourceBaseCommit: null, targetBranch: null },
    });
    expect(parsed.success).toBe(true);
  });

  it("accepts a full 40-char sourceBaseCommit and targetBranch", () => {
    const parsed = workspaceRequestSchema.safeParse({
      kind: "git",
      source: {
        ...source,
        sourceBaseCommit: "a".repeat(40),
        targetBranch: "review/x",
      },
    });
    expect(parsed.success).toBe(true);
  });

  it("rejects a malformed sourceBaseCommit", () => {
    const parsed = workspaceRequestSchema.safeParse({
      kind: "git",
      source: { ...source, sourceBaseCommit: "main" },
    });
    expect(parsed.success).toBe(false);
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test -- src/protocol/sessionOpenV2.test.ts
```

Expected: FAIL with `sourceBaseCommit Invalid input` or `targetBranch Invalid input`.

- [ ] **Step 3: Write minimal implementation**

In `src/protocol/sessionOpenV2.ts`, replace `gitSourceSchema` with:

```ts
export const gitSourceSchema = z
  .strictObject({
    repoUrl: z.string().min(1),
    sourceBranch: z.string().min(1),
    sourceBaseCommit: z
      .string()
      .regex(/^[0-9a-f]{40}$/, "must be a full 40-char commit SHA")
      .nullish(),
    targetBranch: z.string().min(1).nullish(),
    credentialRef: z.string().min(1).nullable(),
  })
  .refine((s) => !("accessToken" in (s as object)), {
    message: "raw accessToken is forbidden",
  });
```

- [ ] **Step 4: Run test to verify it passes**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test -- src/protocol/sessionOpenV2.test.ts
```

Expected: PASS, `4 passed`.

- [ ] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk add src/protocol/sessionOpenV2.ts src/protocol/sessionOpenV2.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "fix(sdk): allow optional workspace runtime fields" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 5: Implement branch checkout and safe bearer-token injection

**Files:**
- Modify: `src/agent/workspace/WorkspaceChecker.ts:30-82`
- Test: `src/agent/workspace/WorkspaceChecker.test.ts`

**Interfaces:**
- Consumes: `GitSource`, `GitExec`, `WorkspaceChecker.ensure(...)`.
- Produces: branch checkout commands and token-bearing Git env config.

- [ ] **Step 1: Write the failing tests**

Append to `src/agent/workspace/WorkspaceChecker.test.ts` after the existing tests:

```ts
const branchSource: GitSource = {
  repoUrl: "https://github.com/acme/myrmecai.git",
  sourceBranch: "main",
  credentialRef: null,
};

const targetBranchSource: GitSource = {
  repoUrl: "https://github.com/acme/myrmecai.git",
  sourceBranch: "main",
  targetBranch: "review/x",
  credentialRef: null,
};

describe("WorkspaceChecker.branchCheckout", () => {
  it("fetches and checks out sourceBranch when sourceBaseCommit is absent", async () => {
    const cmds: string[][] = [];
    const checker = new WorkspaceChecker(
      async (args) => {
        cmds.push(args);
        return "";
      },
      () => undefined,
    );

    await checker.ensure(branchSource, "/safe/repo");

    const fetch = cmds.find((c) => c[0] === "fetch")!;
    const checkout = cmds.find((c) => c[0] === "checkout")!;
    expect(fetch).toContain("main");
    expect(checkout).toEqual(["checkout", "-B", "main", "FETCH_HEAD"]);
  });

  it("uses targetBranch as the local branch when provided", async () => {
    const cmds: string[][] = [];
    const checker = new WorkspaceChecker(
      async (args) => {
        cmds.push(args);
        return "";
      },
      () => undefined,
    );

    await checker.ensure(targetBranchSource, "/safe/repo");

    const checkout = cmds.find((c) => c[0] === "checkout")!;
    expect(checkout).toEqual(["checkout", "-B", "review/x", "FETCH_HEAD"]);
  });

  it("injects bearer token through git env config and never into command args", async () => {
    const cmds: string[][] = [];
    const envs: Array<NodeJS.ProcessEnv | undefined> = [];
    const checker = new WorkspaceChecker(
      async (args, cwd, env) => {
        void cwd;
        cmds.push(args);
        envs.push(env);
        return "";
      },
      () => "test-token",
    );

    await checker.ensure(branchSource, "/safe/repo");

    expect(envs[0]?.GIT_TERMINAL_PROMPT).toBe("0");
    expect(envs[0]?.GIT_CONFIG_COUNT).toBe("1");
    expect(envs[0]?.GIT_CONFIG_KEY_0).toBe("http.extraHeader");
    expect(envs[0]?.GIT_CONFIG_VALUE_0).toBe("Authorization: Bearer test-token");
    expect(cmds.flat().join(" ")).not.toContain("test-token");
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test -- src/agent/workspace/WorkspaceChecker.test.ts
```

Expected: FAIL with `expected fetch to contain "main"` or `expected checkout to equal [...]`.

- [ ] **Step 3: Write minimal implementation**

Replace the body of `WorkspaceChecker` from `async ensure(...)` through `urlFor(...)` with:

```ts
  /**
   * Ensure `repoPath` is a git working tree checked out at either the
   * immutable `source.sourceBaseCommit` or, when that runtime field is
   * absent, `source.sourceBranch`.
   */
  async ensure(source: GitSource, repoPath: string): Promise<void> {
    const token = this.resolveToken(source.credentialRef);
    const env = this.envFor(token);
    const base = source.sourceBaseCommit;
    const localBranch = source.targetBranch ?? source.sourceBranch;

    if (base !== undefined && base !== null) {
      let present = false;
      try {
        const out = await this.git(["cat-file", "-t", base], repoPath, env);
        present = out.trim() === "commit";
      } catch {
        present = false;
      }
      if (present) return;

      await this.git(["init"], repoPath, env);
      await this.git(
        ["fetch", "--depth=1", this.urlFor(source.repoUrl), base],
        repoPath,
        env,
      );
      await this.git(["checkout", "-B", localBranch, base], repoPath, env);
      return;
    }

    await this.git(["init"], repoPath, env);
    await this.git(
      ["fetch", "--depth=1", this.urlFor(source.repoUrl), source.sourceBranch],
      repoPath,
      env,
    );
    await this.git(
      ["checkout", "-B", localBranch, "FETCH_HEAD"],
      repoPath,
      env,
    );
  }

  /** Credential injection is done via Git env config, never in a logged URL or command arg. */
  private envFor(token?: string): NodeJS.ProcessEnv | undefined {
    if (token === undefined || token === "") return undefined;
    return {
      GIT_TERMINAL_PROMPT: "0",
      GIT_CONFIG_COUNT: "1",
      GIT_CONFIG_KEY_0: "http.extraHeader",
      GIT_CONFIG_VALUE_0: `Authorization: Bearer ${token}`,
    };
  }

  private urlFor(repoUrl: string): string {
    return repoUrl;
  }
```

- [ ] **Step 4: Run test to verify it passes**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test -- src/agent/workspace/WorkspaceChecker.test.ts src/protocol/sessionOpenV2.test.ts
```

Expected: PASS, all selected tests pass.

- [ ] **Step 5: Commit**

```powershell
git -C C:\gitrepos\myrmecai\agent-sdk add src/agent/workspace/WorkspaceChecker.ts src/agent/workspace/WorkspaceChecker.test.ts
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "feat(sdk): checkout branch and inject workspace token safely" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 6: Update directly related documentation

**Files:**
- Modify: `docs/remote_workspace_protocol_specification.md` in `C:/gitrepos/myrmecai/myrmec-ee`
- Modify: `docs/design/2026-12-09-workspace-resolution-tree-view.md` in `C:/gitrepos/myrmecai/agent-sdk`

**Interfaces:**
- Consumes: corrected v2 spec decisions.
- Produces: status/design notes that document optional runtime fields, Team-level seed data, branch checkout, and deferred prompt work.

- [ ] **Step 1: Add remote workspace spec status note**

In `C:/gitrepos/myrmecai/myrmec-ee/docs/remote_workspace_protocol_specification.md`, insert this paragraph immediately after the `**Implemented (Phase 3 UI, ...)**` paragraph in section 10:

```md
**Java optional workspace seed (checkout/tree validation):** `sourceBaseCommit` and `targetBranch` are optional runtime fields in `session.open`; they are not Team definition fields and no Team schema columns were added. The Java optional seed uses the existing Team workspace columns (`workspace_repo_url`, `workspace_repo_branch`, `workspace_credential_secret_id`) plus env values to configure a remote. When `sourceBaseCommit` is absent, the SDK checks out `sourceBranch`. When `targetBranch` is absent, this iteration uses `sourceBranch` as the local checkout branch; the user-facing branch prompt is deferred to the future git commit/apply stage. Private remotes receive the bearer token through Git env config only. No raw token is stored in JSON, logs, URLs, command args, or SSE.
```

- [ ] **Step 2: Add SDK design note**

In `C:/gitrepos/myrmecai/agent-sdk/docs/design/2026-12-09-workspace-resolution-tree-view.md`, insert this note immediately after the status header block:

```md
> **Runtime fields note (2026-12-11):** `sourceBaseCommit` and `targetBranch` are optional runtime fields for a `git` workspace. A missing `sourceBaseCommit` means branch checkout: `WorkspaceChecker` fetches `sourceBranch` and checks out `FETCH_HEAD`. A missing `targetBranch` means the local checkout branch is `sourceBranch`; no user prompt is implemented in the checkout/tree phase. Private remote authentication uses Git `http.extraHeader` env config and never places the token in URLs, command args, logs, or errors.
```

- [ ] **Step 3: Verify no ERD or schema notes were added**

```powershell
git -C C:\gitrepos\myrmecai\myrmec --no-pager diff --name-only | Select-String -Pattern "ERD|003-teams.xml|041-team-workspace"
```

Expected: no output.

- [ ] **Step 4: Commit documentation**

```powershell
git -C C:\gitrepos\myrmecai\myrmec-ee add docs/remote_workspace_protocol_specification.md
git -C C:\gitrepos\myrmecai\myrmec-ee commit -m "docs: clarify optional workspace seed runtime fields" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
git -C C:\gitrepos\myrmecai\agent-sdk add docs/design/2026-12-09-workspace-resolution-tree-view.md
git -C C:\gitrepos\myrmecai\agent-sdk commit -m "docs: note branch checkout and token injection" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 7: Final verification

**Files:**
- No source changes.

**Interfaces:**
- Consumes: all previous tasks.
- Produces: fresh command evidence for Java tests, SDK tests, typechecks, builds, and manual-validation readiness.

- [ ] **Step 1: Run focused Java tests**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test '-Dtest=WorkspaceSeedConfigTest,OptionalDataSeedServiceWorkspaceSeedTest,SessionContextAssemblerWorkspaceTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: `BUILD SUCCESS`, `Failures: 0, Errors: 0`.

- [ ] **Step 2: Run full Java engine module tests**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -am test
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 3: Run focused SDK tests**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test -- src/protocol/sessionOpenV2.test.ts src/agent/workspace/WorkspaceChecker.test.ts
```

Expected: all selected tests pass.

- [ ] **Step 4: Run SDK full test, typecheck, and build**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test
npm run typecheck
npm run build
```

Expected: all three commands exit 0.

- [ ] **Step 5: Manual validation readiness**

Set these variables in the Java engine environment and start the engine plus MANAGED agent host:

```text
MYRMEC_LOAD_TEST_DATA=true
MYRMEC_TEST_WORKSPACE_REPO_URL=<remote HTTPS git URL>
MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH=main
MYRMEC_TEST_WORKSPACE_TOKEN=<bearer token for private remotes; omit for public remotes>
MYRMEC_TEST_REGISTRATION_KEY=myr_agent_test
```

Manual checks:

1. Log in and open the seeded Fullstack Developer assistant.
2. Verify `session.open` carries `workspace.kind = "git"`, `sourceBaseCommit = null`, `targetBranch = null`, and `credentialRef = "repo-token"` only when the token secret is configured.
3. Verify MANAGED host checkout succeeds.
4. Verify MyWork workspace tree renders top-level files/folders.
5. Expand/reveal a nested file and open its editor tab.
6. Verify chat remains mounted and usable.
7. Verify no raw token appears in logs, URLs, command args, or SSE frames.

---

## Self-Review

1. **Spec coverage:** Task 1 and Task 2 cover the Java optional seed env contract, global bearer-token secret reconciliation, and Team-field reconciliation. Task 3 covers Java `session.open` runtime null fields. Task 4 covers optional SDK protocol fields. Task 5 covers branch checkout and safe token injection. Task 6 covers directly related docs. Task 7 covers verification and manual checkout/tree validation.
2. **Placeholder scan:** No disallowed placeholder phrases are present. Every code step contains exact code. Every verification step contains an exact command and expected result.
3. **Type consistency:** `WorkspaceSeedConfig.repoUrl()`, `sourceBranch()`, `credentialSecretId()`, and `configured()` are used consistently in Task 2. `GitSource.sourceBaseCommit`, `GitSource.targetBranch`, `sourceBranch`, and `credentialRef` are used consistently in Tasks 4 and 5. `SessionOpenPayload.Workspace.GitSource` field order is preserved in Task 3.
4. **Scope check:** No Team schema change, no `ERD.mmd` update, no target-branch prompt, no `workspace.search`, no change-set/diff/apply implementation, and no UI or mock-scenario changes are included.
