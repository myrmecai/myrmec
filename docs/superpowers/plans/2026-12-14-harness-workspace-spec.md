# Harness Workspace Spec Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Store a reusable `session.open` workspace spec on `Harness`, seed `Software Expert` with `{"kind":"local"}`, resolve it ahead of Team configuration, and seal workspace credentials only for effective `git` workspaces.

**Architecture:** A single nullable `harness.workspace_spec_json` TEXT column holds the full `none | git | local` discriminated spec. A focused validator converts that map into `SessionOpenPayload.Workspace`; the seed, normal assistant draft lifecycle, and reconciliation write the map; `SessionContextAssembler` uses it as an override and passes the effective workspace into credential sealing. No SDK or UI source changes are required.

**Tech Stack:** Java 21, Spring Boot 3.3.0, Spring Data JPA, Hibernate 6.5.3.Final, Jackson 2.17.3, Liquibase 4.27.0, PostgreSQL/H2, Maven, JUnit 5, Mockito, AssertJ, Vitest (SDK contract tests only).

## Global Constraints

- Work in place on the current `main` branch; do not create a worktree.
- Execute inline with no subagents; the user explicitly chose inline execution for this work.
- Do not read, copy, log, or commit the tagged `engine-core/.env`; use only the non-secret values already supplied in chat.
- Every new Java source file starts with `// SPDX-License-Identifier: Apache-2.0` and `// Copyright 2026 The Myrmec Authors`.
- Every new XML changelog starts with `<?xml version="1.0" encoding="UTF-8"?>`, then the two-line SPDX comment.
- Schema changes use XML Liquibase changesets with `preConditions`; new changelog filenames use `YYYYMMDD-NN-description.xml`.
- JSON entity columns use `TEXT` plus `JsonMapConverter` for PostgreSQL/H2 compatibility.
- All schema timestamps are `TIMESTAMP WITH TIME ZONE`; this plan adds only one nullable TEXT column.
- The SDK workspace schema is strict: `none` has only `kind`; `git` has `source` and optional `subPath`; `local` has optional `sourceBaseCommit`, `targetBranch`, and `subPath`; unknown keys are rejected.
- A local workspace spec never contains a filesystem path or token; the LOCAL host supplies `workspaceRoot`.
- `null`, blank, or empty `workspaceSpec` means inherit Team-derived workspace. A non-null non-empty spec is an explicit override.
- Git workspace specs store only a symbolic `credentialRef`; raw `accessToken`, API keys, and repo tokens are forbidden in JSON, logs, and source.
- `WORKSPACE_CREDENTIAL_REF` is the exact string `repo-token`; `PURPOSE_WORKSPACE` is the exact string `WORKSPACE_TOKEN`.
- Invalid stored specs fail loudly with `IllegalStateException`; the global exception handler maps them to `INTERNAL_ERROR`.
- Preserve unrelated pre-existing changes in `myrmec-ee`; stage only files named in each task.
- Run `git diff --check` before every commit.
- Use `mvn -pl engine-core clean test` from `C:\gitrepos\myrmecai\myrmec\control\engine` for final Java validation.
- Use `npm test -- src/protocol/sessionOpenV2.test.ts src/agent/workspace/resolveWorkspace.test.ts` from `C:\gitrepos\myrmecai\agent-sdk` for SDK contract validation.

---

## File Structure

**Create**

- `control/engine/engine-core/src/main/resources/db/changelog/changes/20261214-01-harness-workspace-spec.xml` — one `addColumn` changeset.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolver.java` — validation and conversion from `Map<String, Object>` to `SessionOpenPayload.Workspace`.
- `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/HarnessWorkspaceSpecMappingTest.java` — entity converter and column mapping checks.
- `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolverTest.java` — all branch, validation, and serialization contract tests.
- `control/engine/engine-core/src/test/java/ai/myrmec/engine/assistant/AssistantHarnessLifecycleTest.java` — normal assistant harness row creation and spec cloning.

**Modify**

- `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/Harness.java` — `workspaceSpec` map.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/HarnessService.java` — `createHarness(...)` and `cloneHarness(...)`.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/assistant/AssistantService.java` — create initial harness.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/assistant/AssistantVersionService.java` — clone harness on draft.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/AssistantSeed.java` — optional `workspaceSpec`.
- `control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json` — `Software Expert` local spec.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java` — seed and reconcile harness workspace spec.
- `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java` — seed catalog and reconciliation assertions.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java` — harness-aware workspace resolution and effective credential sealing.
- `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java` — fallback, override, and credential-sealing tests.
- `myrmec-ee/docs/ERD.mmd` — add a concise `HARNESS` entity block with the new column.
- `myrmec-ee/docs/decisions.md` — newest-first decision entry.
- `myrmec-ee/docs/remote_workspace_protocol_specification.md` — workspace intent precedence note.

---

### Task 1: Persist the harness workspace spec column

**Files:**
- Create: `control/engine/engine-core/src/main/resources/db/changelog/changes/20261214-01-harness-workspace-spec.xml`
- Create: `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/HarnessWorkspaceSpecMappingTest.java`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/Harness.java`

**Interfaces:**
- Consumes: existing `ai.myrmec.engine._system.common.JsonMapConverter`.
- Produces: `Harness.getWorkspaceSpec(): Map<String, Object>` and `Harness.setWorkspaceSpec(Map<String, Object>)`; database column `harness.workspace_spec_json TEXT NULL`.

- [ ] **Step 1: Write the failing mapping test**

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness;

import static org.assertj.core.api.Assertions.assertThat;

import ai.myrmec.engine._system.common.JsonMapConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import java.lang.reflect.Field;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HarnessWorkspaceSpecMappingTest {

    @Test
    void workspaceSpecIsStoredWithTheDatabaseAgnosticMapConverter() throws Exception {
        Field field = Harness.class.getDeclaredField("workspaceSpec");
        Column column = field.getAnnotation(Column.class);
        Convert convert = field.getAnnotation(Convert.class);

        assertThat(field.getType()).isEqualTo(Map.class);
        assertThat(column.name()).isEqualTo("workspace_spec_json");
        assertThat(column.columnDefinition()).isEqualTo("text");
        assertThat(convert.converter()).isEqualTo(JsonMapConverter.class);
    }

    @Test
    void converterRoundTripsLocalWorkspaceSpec() {
        JsonMapConverter converter = new JsonMapConverter();
        Map<String, Object> spec = Map.of("kind", "local");

        String dbValue = converter.convertToDatabaseColumn(spec);

        assertThat(dbValue).isEqualTo("{\"kind\":\"local\"}");
        assertThat(converter.convertToEntityAttribute(dbValue)).containsEntry("kind", "local");
    }
}
```

- [ ] **Step 2: Run the failing test**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core -Dtest=HarnessWorkspaceSpecMappingTest test
```

Expected: FAIL with `NoSuchFieldException: workspaceSpec`.

- [ ] **Step 3: Add the migration and entity field**

Create `control/engine/engine-core/src/main/resources/db/changelog/changes/20261214-01-harness-workspace-spec.xml` with exactly:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!-- SPDX-License-Identifier: Apache-2.0 -->
<!-- Copyright 2026 The Myrmec Authors -->
<databaseChangeLog
    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog https://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.20.xsd">
    <changeSet id="20261214-01-harness-workspace-spec" author="myrmec">
        <preConditions onFail="MARK_RAN">
            <not>
                <columnExists tableName="harness" columnName="workspace_spec_json"/>
            </not>
        </preConditions>
        <addColumn tableName="harness">
            <column name="workspace_spec_json" type="text" remarks="Full session.open workspace spec override; null inherits Team workspace"/>
        </addColumn>
    </changeSet>
</databaseChangeLog>
```

Modify `Harness.java` imports and fields:

```java
import ai.myrmec.engine._system.common.JsonMapConverter;
import jakarta.persistence.Convert;
import java.util.Map;
```

```java
    @Convert(converter = JsonMapConverter.class)
    @Column(name = "workspace_spec_json", columnDefinition = "text")
    private Map<String, Object> workspaceSpec;
```

- [ ] **Step 4: Run the test again**

```powershell
mvn -pl engine-core -Dtest=HarnessWorkspaceSpecMappingTest test
```

Expected: PASS, 2 tests.

- [ ] **Step 5: Commit**

```powershell
git diff --check
git add control/engine/engine-core/src/main/resources/db/changelog/changes/20261214-01-harness-workspace-spec.xml control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/Harness.java control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/HarnessWorkspaceSpecMappingTest.java
git commit -m "feat(engine): persist harness workspace spec"
```

---

### Task 2: Validate and convert the complete workspace spec

**Files:**
- Create: `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolver.java`
- Create: `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolverTest.java`

**Interfaces:**
- Consumes: `Map<String, Object>` from `Harness.getWorkspaceSpec()`; `SessionOpenPayload.Workspace`; `SessionOpenPayload.Workspace.GitSource`; `WORKSPACE_CREDENTIAL_REF = "repo-token"`.
- Produces: `HarnessWorkspaceSpecResolver.resolve(UUID harnessId, Map<String, Object> spec, BooleanSupplier workspaceTokenAvailable): SessionOpenPayload.Workspace`. The supplier is called only for a valid `git` spec, so `local` and `none` overrides never resolve the Team token.

- [ ] **Step 1: Write the failing resolver tests**

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class HarnessWorkspaceSpecResolverTest {

    private final HarnessWorkspaceSpecResolver resolver = new HarnessWorkspaceSpecResolver();
    private final UUID harnessId = UUID.randomUUID();
    private final BooleanSupplier tokenUnavailable = () -> false;
    private final BooleanSupplier tokenAvailable = () -> true;

    @Test
    void blankSpecMeansNoOverride() {
        assertThat(resolver.resolve(harnessId, null, tokenAvailable)).isNull();
        assertThat(resolver.resolve(harnessId, Map.of(), tokenAvailable)).isNull();
    }

    @Test
    void localSpecHasNoSourceAndDoesNotCheckToken() throws Exception {
        AtomicBoolean tokenChecked = new AtomicBoolean(false);
        SessionOpenPayload.Workspace workspace = resolver.resolve(
                harnessId, Map.of("kind", "local"), () -> {
                    tokenChecked.set(true);
                    return true;
                });

        assertThat(workspace.kind()).isEqualTo("local");
        assertThat(workspace.source()).isNull();
        assertThat(tokenChecked).isFalse();
        assertThat(new ObjectMapper().writeValueAsString(workspace)).isEqualTo("{\"kind\":\"local\"}");
    }

    @Test
    void fullLocalSpecIsAccepted() {
        Map<String, Object> spec = Map.of(
                "kind", "local",
                "sourceBaseCommit", "0123456789abcdef0123456789abcdef01234567",
                "targetBranch", "review/example",
                "subPath", "packages/example");

        SessionOpenPayload.Workspace workspace = resolver.resolve(harnessId, spec, tokenAvailable);

        assertThat(workspace.kind()).isEqualTo("local");
        assertThat(workspace.sourceBaseCommit()).isEqualTo("0123456789abcdef0123456789abcdef01234567");
        assertThat(workspace.targetBranch()).isEqualTo("review/example");
        assertThat(workspace.subPath()).isEqualTo("packages/example");
    }

    @Test
    void noneSpecOverridesTeamGit() {
        SessionOpenPayload.Workspace workspace =
                resolver.resolve(harnessId, Map.of("kind", "none"), tokenAvailable);

        assertThat(workspace.kind()).isEqualTo("none");
        assertThat(workspace.source()).isNull();
    }

    @Test
    void gitSpecWithAvailableTokenEmitsCredentialRef() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("repoUrl", "https://example.invalid/repo.git");
        source.put("sourceBranch", "main");
        source.put("sourceBaseCommit", null);
        source.put("targetBranch", null);
        source.put("credentialRef", null);
        Map<String, Object> spec = Map.of("kind", "git", "source", source);

        SessionOpenPayload.Workspace workspace = resolver.resolve(harnessId, spec, tokenAvailable);
        JsonNode json = new ObjectMapper().valueToTree(workspace);

        assertThat(workspace.kind()).isEqualTo("git");
        assertThat(json.path("source").path("credentialRef").asText()).isEqualTo("repo-token");
        assertThat(json.has("sourceBaseCommit")).isFalse();
        assertThat(json.path("source").path("sourceBaseCommit").isNull()).isTrue();
    }

    @Test
    void gitSpecWithoutAvailableTokenEmitsNullCredentialRef() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("repoUrl", "https://example.invalid/repo.git");
        source.put("sourceBranch", "main");
        source.put("sourceBaseCommit", null);
        source.put("targetBranch", null);
        source.put("credentialRef", null);

        SessionOpenPayload.Workspace workspace = resolver.resolve(
                harnessId, Map.of("kind", "git", "source", source), tokenUnavailable);
        JsonNode json = new ObjectMapper().valueToTree(workspace);

        assertThat(json.path("source").has("credentialRef")).isTrue();
        assertThat(json.path("source").path("credentialRef").isNull()).isTrue();
    }

    @Test
    void invalidSpecsAreRejected() {
        Map<String, Object> unknownKey = Map.of("kind", "local", "workspaceRoot", "/tmp/work");
        Map<String, Object> malformedSha = Map.of("kind", "local", "sourceBaseCommit", "main");
        Map<String, Object> traversal = Map.of("kind", "local", "subPath", "../secret");
        Map<String, Object> rawToken = Map.of(
                "kind", "git",
                "source", Map.of(
                        "repoUrl", "https://example.invalid/repo.git",
                        "sourceBranch", "main",
                        "accessToken", "secret"));

        assertThatThrownBy(() -> resolver.resolve(harnessId, unknownKey, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("workspaceSpec");
        assertThatThrownBy(() -> resolver.resolve(harnessId, malformedSha, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sourceBaseCommit");
        assertThatThrownBy(() -> resolver.resolve(harnessId, traversal, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("subPath");
        assertThatThrownBy(() -> resolver.resolve(harnessId, rawToken, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("accessToken");
    }
}
```

- [ ] **Step 2: Run the failing tests**

```powershell
mvn -pl engine-core -Dtest=HarnessWorkspaceSpecResolverTest test
```

Expected: FAIL to compile because `HarnessWorkspaceSpecResolver` does not exist.

- [ ] **Step 3: Implement `HarnessWorkspaceSpecResolver`**

Create `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolver.java` with exactly:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class HarnessWorkspaceSpecResolver {

    private static final String WORKSPACE_CREDENTIAL_REF = "repo-token";
    private static final Pattern SHA_40 = Pattern.compile("^[0-9a-f]{40}$");
    private static final Set<String> NONE_KEYS = Set.of("kind");
    private static final Set<String> LOCAL_KEYS =
            Set.of("kind", "sourceBaseCommit", "targetBranch", "subPath");
    private static final Set<String> GIT_KEYS = Set.of("kind", "source", "subPath");
    private static final Set<String> GIT_SOURCE_KEYS = Set.of(
            "repoUrl", "sourceBranch", "sourceBaseCommit", "targetBranch", "credentialRef");

    public SessionOpenPayload.Workspace resolve(UUID harnessId,
            Map<String, Object> spec, BooleanSupplier workspaceTokenAvailable) {
        if (spec == null || spec.isEmpty()) {
            return null;
        }
        String kind = string(spec, "kind", harnessId);
        return switch (kind) {
            case "none" -> resolveNone(harnessId, spec);
            case "local" -> resolveLocal(harnessId, spec);
            case "git" -> resolveGit(harnessId, spec, workspaceTokenAvailable);
            default -> throw invalid(harnessId, "unsupported kind '" + kind + "'");
        };
    }

    private SessionOpenPayload.Workspace resolveNone(UUID harnessId, Map<String, Object> spec) {
        requireKeys(harnessId, spec, NONE_KEYS);
        return new SessionOpenPayload.Workspace("none", null, null, null, null);
    }

    private SessionOpenPayload.Workspace resolveLocal(UUID harnessId, Map<String, Object> spec) {
        requireKeys(harnessId, spec, LOCAL_KEYS);
        String commit = optionalSha(spec, "sourceBaseCommit", harnessId);
        String branch = optionalNonBlank(spec, "targetBranch", harnessId);
        String subPath = optionalRelativePath(spec, harnessId);
        return new SessionOpenPayload.Workspace("local", null, commit, branch, subPath);
    }

    private SessionOpenPayload.Workspace resolveGit(UUID harnessId, Map<String, Object> spec,
            BooleanSupplier workspaceTokenAvailable) {
        requireKeys(harnessId, spec, GIT_KEYS);
        Map<String, Object> source = map(spec, "source", harnessId);
        requireKeys(harnessId, source, GIT_SOURCE_KEYS, "source");
        String repoUrl = requiredNonBlank(source, "repoUrl", harnessId, "source");
        String sourceBranch = requiredNonBlank(source, "sourceBranch", harnessId, "source");
        String commit = optionalSha(source, "sourceBaseCommit", harnessId);
        String targetBranch = optionalNonBlank(source, "targetBranch", harnessId);
        String configuredRef = optionalString(source, "credentialRef", harnessId);
        if (configuredRef != null && !WORKSPACE_CREDENTIAL_REF.equals(configuredRef)) {
            throw invalid(harnessId, "source.credentialRef must be null or 'repo-token'");
        }
        String credentialRef = workspaceTokenAvailable.getAsBoolean()
                ? WORKSPACE_CREDENTIAL_REF : null;
        SessionOpenPayload.Workspace.GitSource gitSource =
                new SessionOpenPayload.Workspace.GitSource(
                        repoUrl, sourceBranch, commit, targetBranch, credentialRef);
        return new SessionOpenPayload.Workspace(
                "git", gitSource, null, null, optionalRelativePath(spec, harnessId));
    }

    private void requireKeys(UUID harnessId, Map<String, Object> value, Set<String> allowed) {
        requireKeys(harnessId, value, allowed, "workspaceSpec");
    }

    private void requireKeys(UUID harnessId, Map<String, Object> value,
            Set<String> allowed, String label) {
        for (String key : value.keySet()) {
            if (!allowed.contains(key)) {
                throw invalid(harnessId, label + " contains unsupported key '" + key + "'");
            }
        }
    }

    private String string(Map<String, Object> value, String key, UUID harnessId) {
        Object raw = value.get(key);
        if (!(raw instanceof String text) || text.isBlank()) {
            throw invalid(harnessId, key + " is required");
        }
        return text;
    }

    private String optionalString(Map<String, Object> value, String key, UUID harnessId) {
        Object raw = value.get(key);
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text) || text.isBlank()) {
            throw invalid(harnessId, key + " must be a non-blank string or null");
        }
        return text;
    }

    private String requiredNonBlank(Map<String, Object> value, String key,
            UUID harnessId, String label) {
        String text = string(value, key, harnessId);
        if (text == null) {
            throw invalid(harnessId, label + "." + key + " is required");
        }
        return text;
    }

    private String optionalNonBlank(Map<String, Object> value, String key, UUID harnessId) {
        return optionalString(value, key, harnessId);
    }

    private String optionalSha(Map<String, Object> value, String key, UUID harnessId) {
        String text = optionalString(value, key, harnessId);
        if (text != null && !SHA_40.matcher(text).matches()) {
            throw invalid(harnessId, key + " must be a full 40-character lowercase SHA");
        }
        return text;
    }

    private String optionalRelativePath(Map<String, Object> value, UUID harnessId) {
        String path = optionalString(value, "subPath", harnessId);
        if (path == null) {
            return null;
        }
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("..")) {
            throw invalid(harnessId, "subPath must be a relative path without traversal");
        }
        return path;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Map<String, Object> value, String key, UUID harnessId) {
        Object raw = value.get(key);
        if (!(raw instanceof Map<?, ?> map)) {
            throw invalid(harnessId, key + " must be an object");
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String stringKey)) {
                throw invalid(harnessId, key + " keys must be strings");
            }
            copy.put(stringKey, entry.getValue());
        }
        return copy;
    }

    private IllegalStateException invalid(UUID harnessId, String reason) {
        return new IllegalStateException(
                "Invalid workspaceSpec for harness " + harnessId + ": " + reason);
    }
}
```

- [ ] **Step 4: Run the resolver tests**

```powershell
mvn -pl engine-core -Dtest=HarnessWorkspaceSpecResolverTest test
```

Expected: PASS, 7 tests. The `JsonNode` assertions verify that the nested `GitSource` always emits `credentialRef`, including `null`, while the outer `Workspace` omits top-level nulls. Do not change the SDK schema.

- [ ] **Step 5: Commit**

```powershell
git diff --check
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolver.java control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/HarnessWorkspaceSpecResolverTest.java
git commit -m "feat(engine): validate harness workspace specs"
```

---

### Task 3: Create and clone harness rows for normal assistants

**Files:**
- Create: `control/engine/engine-core/src/test/java/ai/myrmec/engine/assistant/AssistantHarnessLifecycleTest.java`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/HarnessService.java`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/assistant/AssistantService.java`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/assistant/AssistantVersionService.java`

**Interfaces:**
- Consumes: `HarnessRepository`, `Harness.setWorkspaceSpec(Map<String, Object>)`.
- Produces: `HarnessService.createHarness(UUID harnessId, String ownerType, Map<String, Object> workspaceSpec): Harness`; `HarnessService.cloneHarness(UUID sourceHarnessId, UUID targetHarnessId, String ownerType): Harness`.

- [ ] **Step 1: Write the failing lifecycle tests**

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.harness.HarnessService;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AssistantHarnessLifecycleTest {

    @Mock private HarnessRepository harnessRepository;
    @InjectMocks private HarnessService harnessService;

    @Test
    void createHarnessUsesVersionIdAsIdAndStoresWorkspaceSpec() {
        UUID harnessId = UUID.randomUUID();
        Map<String, Object> spec = Map.of("kind", "local");
        when(harnessRepository.save(any(Harness.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Harness harness = harnessService.createHarness(harnessId, "assistant", spec);

        assertThat(harness.getId()).isEqualTo(harnessId);
        assertThat(harness.getOwnerType()).isEqualTo("assistant");
        assertThat(harness.getWorkspaceSpec()).containsEntry("kind", "local");
    }

    @Test
    void cloneHarnessCopiesWorkspaceSpecToTargetVersionId() {
        UUID sourceId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Harness source = new Harness();
        source.setId(sourceId);
        source.setOwnerType("assistant");
        source.setWorkspaceSpec(Map.of("kind", "local"));
        when(harnessRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(harnessRepository.save(any(Harness.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Harness target = harnessService.cloneHarness(sourceId, targetId, "assistant");

        assertThat(target.getId()).isEqualTo(targetId);
        assertThat(target.getOwnerType()).isEqualTo("assistant");
        assertThat(target.getWorkspaceSpec()).containsEntry("kind", "local");
    }

    @Test
    void cloneHarnessCreatesTargetWhenSourceIsMissing() {
        UUID sourceId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        when(harnessRepository.findById(sourceId)).thenReturn(Optional.empty());
        when(harnessRepository.save(any(Harness.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Harness target = harnessService.cloneHarness(sourceId, targetId, "assistant");
        ArgumentCaptor<Harness> captor = ArgumentCaptor.forClass(Harness.class);

        verify(harnessRepository).save(captor.capture());
        assertThat(target.getId()).isEqualTo(targetId);
        assertThat(captor.getValue().getWorkspaceSpec()).isNull();
    }
}
```

- [ ] **Step 2: Run the failing tests**

```powershell
mvn -pl engine-core -Dtest=AssistantHarnessLifecycleTest test
```

Expected: FAIL to compile because `createHarness(...)` and `cloneHarness(...)` do not exist.

- [ ] **Step 3: Add harness service methods**

In `HarnessService.java`, add one import:

```java
import java.util.Map;
```

Add methods:

```java
    @Transactional
    public Harness createHarness(UUID harnessId, String ownerType,
            Map<String, Object> workspaceSpec) {
        Harness harness = harnessRepository.findById(harnessId).orElseGet(() -> {
            Harness created = new Harness();
            created.setId(harnessId);
            return created;
        });
        harness.setOwnerType(ownerType);
        harness.setWorkspaceSpec(workspaceSpec);
        Harness saved = harnessRepository.save(harness);
        log.info("Created harness {} for owner type {}", saved.getId(), ownerType);
        return saved;
    }

    @Transactional
    public Harness cloneHarness(UUID sourceHarnessId, UUID targetHarnessId, String ownerType) {
        Map<String, Object> workspaceSpec = harnessRepository.findById(sourceHarnessId)
                .map(Harness::getWorkspaceSpec)
                .orElse(null);
        return createHarness(targetHarnessId, ownerType, workspaceSpec);
    }
```

Keep `harnessRepository` and `agentBindingRepository` unchanged.

- [ ] **Step 4: Wire `createAssistant` to create the initial harness**

In `AssistantService.java`, add the `HarnessService` field:

```java
    private final HarnessService harnessService;
```

Replace the single line:

```java
        versionService.createInitialDraft(saved.getId(), createdBy);
```

with:

```java
        AssistantVersion draft = versionService.createInitialDraft(saved.getId(), createdBy);
        harnessService.createHarness(draft.getId(), "assistant", null);
```

- [ ] **Step 5: Wire `openDraft` to clone the harness**

In `AssistantVersionService.java`, replace:

```java
        draft = versionRepository.save(draft);
    //    cloneBindingsForDraft(currentVersionId, draft.getId());
        return draft;
```

with:

```java
        draft = versionRepository.save(draft);
        harnessService.cloneHarness(currentVersionId, draft.getId(), "assistant");
        return draft;
```

- [ ] **Step 6: Run the lifecycle tests**

```powershell
mvn -pl engine-core -Dtest=AssistantHarnessLifecycleTest test
```

Expected: PASS, 3 tests.

- [ ] **Step 7: Commit**

```powershell
git diff --check
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/HarnessService.java control/engine/engine-core/src/main/java/ai/myrmec/engine/assistant/AssistantService.java control/engine/engine-core/src/main/java/ai/myrmec/engine/assistant/AssistantVersionService.java control/engine/engine-core/src/test/java/ai/myrmec/engine/assistant/AssistantHarnessLifecycleTest.java
git commit -m "feat(engine): create harnesses for assistant versions"
```

---

### Task 4: Seed and reconcile `Software Expert` local workspace spec

**Files:**
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/AssistantSeed.java`
- Modify: `control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json`
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java`
- Modify: `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`

**Interfaces:**
- Consumes: `HarnessService.createHarness(...)`, `HarnessRepository`, `HarnessWorkspaceSpecResolver`, `AssistantSeed.workspaceSpec()`.
- Produces: `AssistantSeed.workspaceSpec(): Map<String, Object>`; `OptionalDataSeedService.reconcileAssistantWorkspaceSpecs(Map<String, UUID> teamIds): void`.

- [ ] **Step 1: Write the failing seed tests**

Add to `SoftwareExpertSeedTest.java` imports:

```java
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.harness.runtime.session.HarnessWorkspaceSpecResolver;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.mockito.Mock;
```

Add these tests:

```java
    @Test
    void softwareExpertCatalogContainsLocalWorkspaceSpec() throws Exception {
        List<AssistantSeed> assistants = readList(
                "seed-data/optional/assistants.json", AssistantSeed.class);
        AssistantSeed softwareExpert = assistants.stream()
                .filter(a -> "Software Expert".equals(a.assistant().name()))
                .findFirst()
                .orElseThrow();
        AssistantSeed fullstackDeveloper = assistants.stream()
                .filter(a -> "Fullstack Developer".equals(a.assistant().name()))
                .findFirst()
                .orElseThrow();

        assertThat(softwareExpert.workspaceSpec()).containsExactly(
                Map.entry("kind", "local"));
        assertThat(fullstackDeveloper.workspaceSpec()).isNull();
    }

    @Test
    void reconciliationAppliesCatalogSpecToPublishedSeededHarness() {
        Map<String, UUID> teamIds = Map.of("Fullstack Developer Team", UUID.randomUUID());
        UUID softwareExpertVersionId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(softwareExpertVersionId);
        harness.setOwnerType("assistant");
        harness.setWorkspaceSpec(null);
        setField(service, "harnessRepository", harnessRepository);
        setField(service, "objectMapper", objectMapper);
        setField(service, "assistantRepository", assistantRepository);
        setField(service, "harnessWorkspaceSpecResolver",
                new HarnessWorkspaceSpecResolver());
        when(assistantRepository.findByTeamIdAndNameIgnoreCaseAndArchivedAtIsNull(
                teamIds.get("Fullstack Developer Team"), "Software Expert"))
                .thenReturn(Optional.of(softwareExpertAssistant(softwareExpertVersionId)));
        when(harnessRepository.findById(softwareExpertVersionId)).thenReturn(Optional.of(harness));
        when(harnessRepository.save(any(Harness.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        invokeReconcile(service, teamIds);

        assertThat(harness.getWorkspaceSpec()).containsExactly(Map.entry("kind", "local"));
        verify(harnessRepository).save(harness);
    }
```

Add helper methods and mocks to the class:

```java
    @Mock private HarnessRepository harnessRepository;
    @Mock private ai.myrmec.engine.assistant.AssistantRepository assistantRepository;

    private ai.myrmec.engine.assistant.Assistant softwareExpertAssistant(UUID versionId) {
        ai.myrmec.engine.assistant.Assistant assistant =
                new ai.myrmec.engine.assistant.Assistant();
        assistant.setName("Software Expert");
        assistant.setCurrentVersionId(versionId);
        return assistant;
    }

    private void invokeReconcile(OptionalDataSeedService service, Map<String, UUID> teamIds) {
        try {
            Method method = OptionalDataSeedService.class.getDeclaredMethod(
                    "reconcileAssistantWorkspaceSpecs", Map.class);
            method.setAccessible(true);
            method.invoke(service, teamIds);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
```

- [ ] **Step 2: Run the failing tests**

```powershell
mvn -pl engine-core -Dtest=SoftwareExpertSeedTest test
```

Expected: FAIL to compile because `AssistantSeed.workspaceSpec()` and `reconcileAssistantWorkspaceSpecs(...)` do not exist.

- [ ] **Step 3: Add the seed DTO field**

Change `AssistantSeed.java` imports and record:

```java
import java.util.List;
import java.util.Map;
```

```java
public record AssistantSeed(
        AssistantIdentity assistant,
        List<AgentRole> agentRoles,
        Map<String, Object> workspaceSpec) {
```

- [ ] **Step 4: Add the local spec to `assistants.json`**

Replace the entire `Software Expert` object with this exact JSON object. Do not add `workspaceSpec` to `Fullstack Developer`.

```json
  {
    "assistant": {
      "name": "Software Expert",
      "description": "A software expert orchestrator with coder and reviewer sub-agents and git push capability.",
      "team": "Fullstack Developer Team"
    },
    "agentRoles": [
      { "roleType": "PRIMARY",   "agentAlias": "primary",  "profileAlias": "software-expert-primary", "promptAddendum": null },
      { "roleType": "SUB_AGENT", "agentAlias": "coder",    "profileAlias": "coder",    "promptAddendum": null },
      { "roleType": "SUB_AGENT", "agentAlias": "reviewer", "profileAlias": "reviewer", "promptAddendum": null }
    ],
    "workspaceSpec": {
      "kind": "local"
    }
  }
```

- [ ] **Step 5: Seed and reconcile harness specs**

In `OptionalDataSeedService.java`, add imports:

```java
import ai.myrmec.engine.harness.runtime.session.HarnessWorkspaceSpecResolver;
```

Add a field:

```java
    private final HarnessWorkspaceSpecResolver harnessWorkspaceSpecResolver;
```

Replace the `seedAssistant(profileIds, teamIds);` call in `seedTestData()` with:

```java
        seedAssistant(profileIds, teamIds);
        reconcileAssistantWorkspaceSpecs(teamIds);
```

In `seedAssistant(AssistantSeed seed, ...)`, replace the existing harness creation block:

```java
        Harness harness = harnessRepository.findById(draft.getId()).orElse(null);
        if (harness == null) {
            harness = new Harness();
            harness.setId(draft.getId());
            harness.setOwnerType("assistant");
            harnessRepository.save(harness);
            log.info("Seeded harness for assistant version {}", draft.getId());
        }
```

with:

```java
        Harness harness = harnessRepository.findById(draft.getId()).orElse(null);
        if (harness == null) {
            harness = new Harness();
            harness.setId(draft.getId());
            harness.setOwnerType("assistant");
        }
        if (seed.workspaceSpec() != null) {
            harnessWorkspaceSpecResolver.resolve(
                    harness.getId(), seed.workspaceSpec(), () -> false);
            harness.setWorkspaceSpec(seed.workspaceSpec());
        }
        harnessRepository.save(harness);
        log.info("Seeded harness for assistant version {}", harness.getId());
```

Leave the published-assistant early return unchanged; reconciliation deliberately runs separately after `seedAssistant(...)`.

Add the reconciliation method immediately before `loadAssistantSeeds()`:

```java
    private void reconcileAssistantWorkspaceSpecs(Map<String, UUID> teamIds) {
        for (AssistantSeed seed : loadAssistantSeeds()) {
            if (seed.workspaceSpec() == null) {
                continue;
            }
            UUID teamId = teamIds.get(seed.assistant().team());
            if (teamId == null) {
                throw new IllegalStateException(
                        "Assistant references unknown team '" + seed.assistant().team() + "'");
            }
            harnessWorkspaceSpecResolver.resolve(
                    teamId, seed.workspaceSpec(), () -> false);
            assistantRepository
                    .findByTeamIdAndNameIgnoreCaseAndArchivedAtIsNull(teamId, seed.assistant().name())
                    .map(Assistant::getCurrentVersionId)
                    .filter(java.util.Objects::nonNull)
                    .ifPresent(versionId -> {
                        Harness harness = harnessRepository.findById(versionId).orElseGet(() -> {
                            Harness created = new Harness();
                            created.setId(versionId);
                            created.setOwnerType("assistant");
                            return created;
                        });
                        if (harness.getWorkspaceSpec() == null
                                || harness.getWorkspaceSpec().isEmpty()) {
                            harness.setWorkspaceSpec(seed.workspaceSpec());
                            harnessRepository.save(harness);
                            log.info("Reconciled workspace spec for seeded assistant '{}' harness {}",
                                    seed.assistant().name(), versionId);
                        }
                    });
        }
    }
```

The resolver's first parameter is used only as a validation correlation id. Use `teamId` for both parameters before a seed-owned harness id is known; the validator includes that id in any error message. Do not call the resolver with `null`.

- [ ] **Step 6: Run the seed tests**

```powershell
mvn -pl engine-core -Dtest=SoftwareExpertSeedTest test
```

Expected: PASS, 6 tests. The reconciliation method skips catalog entries whose `workspaceSpec` is null, so it does not query `Fullstack Developer`.

- [ ] **Step 7: Commit**

```powershell
git diff --check
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/AssistantSeed.java control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java
git commit -m "feat(seed): set Software Expert local workspace"
```

---

### Task 5: Resolve harness workspace override in session assembly

**Files:**
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java`
- Modify: `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java` (Tasks 5 and 6)

**Interfaces:**
- Consumes: `HarnessRepository`, `HarnessWorkspaceSpecResolver`, `Harness.getWorkspaceSpec()`.
- Produces: private `resolveWorkspace(UUID harnessId, UUID teamId): SessionOpenPayload.Workspace`; private `resolveWorkspaceFromTeam(UUID teamId): SessionOpenPayload.Workspace`.

- [ ] **Step 1: Write the failing assembly tests**

Add imports to `SessionContextAssemblerWorkspaceTest.java`:

```java
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ai.myrmec.engine._protocol.SessionCredential;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.inference.security.CredentialEnvelopeService;
import ai.myrmec.engine.inference.security.SecureEnvelope;
import ai.myrmec.engine.secret.SecretPayload;
import ai.myrmec.engine.secret.SecretResolverService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.mockito.Mock;
import org.springframework.test.util.ReflectionTestUtils;
```

Add fields:

```java
    @Mock private HarnessRepository harnessRepository;
    @Mock private CredentialEnvelopeService credentialEnvelopeService;
    @Mock private SecretResolverService secretResolverService;
```

Keep `@InjectMocks private SessionContextAssembler assembler;` and replace the class's constructor-independent `@BeforeEach` with this complete setup over all tasks:

```java
    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(
                assembler, "harnessWorkspaceSpecResolver", new HarnessWorkspaceSpecResolver());
        ReflectionTestUtils.setField(assembler, "harnessRepository", harnessRepository);
        ReflectionTestUtils.setField(
                assembler, "credentialEnvelopeService", credentialEnvelopeService);
        ReflectionTestUtils.setField(
                assembler, "secretResolverService", secretResolverService);
    }
```

This avoids depending on the production constructor's argument count.

Add tests:

```java
    @Test
    void harnessLocalSpecOverridesTeamGitWithoutReadingTeam() {
        UUID harnessId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setWorkspaceSpec(Map.of("kind", "local"));
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", harnessId, teamId);

        assertThat(workspace.kind()).isEqualTo("local");
        verify(teamRepository, never()).findById(teamId);
    }

    @Test
    void nullHarnessSpecFallsBackToTeamGit() {
        UUID harnessId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setWorkspaceSpec(null);
        Team team = new Team();
        team.setWorkspaceRepoUrl("https://example.com/acme/repo.git");
        team.setWorkspaceRepoBranch("develop");
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));
        when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", harnessId, teamId);

        assertThat(workspace.kind()).isEqualTo("git");
        assertThat(workspace.source().sourceBranch()).isEqualTo("develop");
    }

    @Test
    void explicitNoneHarnessSpecOverridesTeamGit() {
        UUID harnessId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setWorkspaceSpec(Map.of("kind", "none"));
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", harnessId, teamId);

        assertThat(workspace.kind()).isEqualTo("none");
        verify(teamRepository, never()).findById(teamId);
    }
```

Change the two existing tests to call `resolveWorkspaceFromTeam(teamId)` instead of `resolveWorkspace(teamId)`.

- [ ] **Step 2: Run the failing tests**

```powershell
mvn -pl engine-core -Dtest=SessionContextAssemblerWorkspaceTest test
```

Expected: FAIL because `resolveWorkspace(UUID, UUID)` and `resolveWorkspaceFromTeam(UUID)` do not exist.

- [ ] **Step 3: Add assembler dependencies**

In `SessionContextAssembler.java`, add imports:

```java
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
```

Add final fields:

```java
    private final HarnessRepository harnessRepository;
    private final HarnessWorkspaceSpecResolver harnessWorkspaceSpecResolver;
```

- [ ] **Step 4: Use harness-aware workspace in `buildInitialPayload`**

Replace:

```java
                resolveWorkspace(teamId),
```

with:

```java
                resolveWorkspace(harnessId, teamId),
```

- [ ] **Step 5: Replace the workspace resolver**

Replace the entire existing `resolveWorkspace(UUID teamId)` method with:

```java
    /** V2 discriminated workspace union: harness override first, Team fallback second. */
    private SessionOpenPayload.Workspace resolveWorkspace(UUID harnessId, UUID teamId) {
        Harness harness = harnessRepository.findById(harnessId)
                .orElseThrow(() -> ResourceNotFoundException.of("Harness", harnessId));
        SessionOpenPayload.Workspace override = harnessWorkspaceSpecResolver.resolve(
                harnessId, harness.getWorkspaceSpec(),
                () -> resolveWorkspaceToken(teamId) != null);
        if (override != null) {
            return override;
        }
        return resolveWorkspaceFromTeam(teamId);
    }

    /** Current Team-derived V2 workspace: none | git. */
    private SessionOpenPayload.Workspace resolveWorkspaceFromTeam(UUID teamId) {
        Team team = teamRepository.findById(teamId).orElse(null);
        if (team == null || team.getWorkspaceRepoUrl() == null
                || team.getWorkspaceRepoUrl().isBlank()) {
            return new SessionOpenPayload.Workspace("none", null, null, null, null);
        }
        String branch = team.getWorkspaceRepoBranch() != null
                ? team.getWorkspaceRepoBranch() : "main";
        String repoToken = resolveWorkspaceToken(teamId);
        SessionOpenPayload.Workspace.GitSource source = new SessionOpenPayload.Workspace.GitSource(
                team.getWorkspaceRepoUrl(),
                branch,
                null,
                null,
                repoToken != null ? WORKSPACE_CREDENTIAL_REF : null);
        return new SessionOpenPayload.Workspace("git", source, null, null, null);
    }
```

Add the import:

```java
import ai.myrmec.engine._system.exception.ResourceNotFoundException;
```

- [ ] **Step 6: Run the assembly tests**

```powershell
mvn -pl engine-core -Dtest=SessionContextAssemblerWorkspaceTest test
```

Expected: PASS, 5 tests. `@InjectMocks` supplies a mock `SecretResolverService`; `resolveWorkspaceFromTeam` calls `resolveWorkspaceToken(teamId)`, which returns null when no secret is stubbed. Keep the existing assertions on the payload.

- [ ] **Step 7: Commit**

```powershell
git diff --check
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java
git commit -m "feat(engine): resolve harness workspace overrides"
```

---

### Task 6: Seal workspace credentials only for effective git workspaces

**Files:**
- Modify: `control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java`
- Modify: `control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java` (continued from Task 5)

**Interfaces:**
- Consumes: `SessionOpenPayload.Workspace`, `Snapshot.workspace()`, `SessionOpenPayload.Workspace.GitSource.credentialRef()`.
- Produces: private `sealCredentials(Session session, AgentHostInstance instance, Map<String, String> credentialRefToApiKey, SessionOpenPayload.Workspace workspace): List<SessionCredential>`.

- [ ] **Step 1: Write the failing credential tests**

Add this import, which is not already present after Task 5:

```java
import static org.mockito.Mockito.mock;
```

Task 5 already added `SessionCredential`, `AgentHostInstance`, `SecureEnvelope`, `SecretPayload`, `List`, `when`, `never`, `verify`, `Optional`, `Map`, `Mock`, `ReflectionTestUtils`, `CredentialEnvelopeService`, and `SecretResolverService`. The `@Mock` fields and `setUp()` wiring are already defined by Task 5:

```java
    @Mock private CredentialEnvelopeService credentialEnvelopeService;
    @Mock private SecretResolverService secretResolverService;
```

Add tests that invoke the private method through `ReflectionTestUtils` and stub only what is needed:

```java
    @Test
    void localWorkspaceDoesNotResolveOrSealTeamToken() {
        Session session = new Session();
        session.setId(UUID.randomUUID());
        session.setTeamId(UUID.randomUUID());
        AgentHostInstance instance = new AgentHostInstance();
        ReflectionTestUtils.setField(instance, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(instance, "agentHostId", UUID.randomUUID());
        SessionOpenPayload.Workspace local =
                new SessionOpenPayload.Workspace("local", null, null, null, null);

        List<SessionCredential> credentials = ReflectionTestUtils.invokeMethod(
                assembler, "sealCredentials", session, instance, Map.of(), local);

        assertThat(credentials).isEmpty();
        verify(teamRepository, never()).findById(session.getTeamId());
    }

    @Test
    void gitWorkspaceWithCredentialRefSealsTeamToken() {
        Session session = new Session();
        session.setId(UUID.randomUUID());
        session.setTeamId(UUID.randomUUID());
        AgentHostInstance instance = new AgentHostInstance();
        ReflectionTestUtils.setField(instance, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(instance, "agentHostId", UUID.randomUUID());
        SessionOpenPayload.Workspace.GitSource source =
                new SessionOpenPayload.Workspace.GitSource(
                        "https://example.invalid/repo.git", "main", null, null, "repo-token");
        SessionOpenPayload.Workspace git =
                new SessionOpenPayload.Workspace("git", source, null, null, null);
        Team team = new Team();
        team.setWorkspaceCredentialSecretId(UUID.randomUUID());
        SecretPayload payload = new SecretPayload.BearerToken("token-value");
        when(teamRepository.findById(session.getTeamId())).thenReturn(Optional.of(team));
        when(secretResolverService.resolve(team.getWorkspaceCredentialSecretId(), session.getTeamId()))
                .thenReturn(payload);
        when(credentialEnvelopeService.buildEnvelope(
                instance.getId(), instance.getAgentHostId(), session.getId(),
                "WORKSPACE_TOKEN", "token-value"))
                .thenReturn(mock(SecureEnvelope.class));

        List<SessionCredential> credentials = ReflectionTestUtils.invokeMethod(
                assembler, "sealCredentials", session, instance, Map.of(), git);

        assertThat(credentials).singleElement()
                .satisfies(credential -> {
                    assertThat(credential.credentialRef()).isEqualTo("repo-token");
                    assertThat(credential.purpose()).isEqualTo("WORKSPACE_TOKEN");
                });
    }
```

`SessionContextAssembler.extractToken(...)` accepts `SecretPayload.BearerToken`, so the test uses that concrete sealed subtype. `"token-value"` is a non-secret test literal. `AgentHostInstance` has no setters, so the test uses `ReflectionTestUtils.setField(...)` for `id` and `agentHostId`.

- [ ] **Step 2: Run the failing tests**

```powershell
mvn -pl engine-core -Dtest=SessionContextAssemblerWorkspaceTest test
```

Expected: FAIL because `sealCredentials(...)` has no `Workspace` parameter.

- [ ] **Step 3: Pass the effective workspace into sealing**

In `completePayload(...)`, replace:

```java
                sealCredentials(session, hostInstance, credentialRefsOf(snapshot)));
```

with:

```java
                sealCredentials(session, hostInstance, credentialRefsOf(snapshot), snapshot.workspace()));
```

Replace the `sealCredentials(...)` method signature and body with:

```java
    private List<SessionCredential> sealCredentials(Session session, AgentHostInstance instance,
            Map<String, String> credentialRefToApiKey, SessionOpenPayload.Workspace workspace) {
        requireDispatchableModelAccessMode(session);
        boolean workspaceCredentialRequired = "git".equals(workspace.kind())
                && workspace.source() != null
                && WORKSPACE_CREDENTIAL_REF.equals(workspace.source().credentialRef());
        String repoToken = workspaceCredentialRequired
                ? resolveWorkspaceToken(session.getTeamId()) : null;
        if (credentialRefToApiKey.isEmpty() && repoToken == null) {
            return List.of();
        }
        List<SessionCredential> credentials = new ArrayList<>();
        for (Map.Entry<String, String> e : credentialRefToApiKey.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            credentials.add(new SessionCredential(e.getKey(), PURPOSE_MODEL,
                    credentialEnvelopeService.buildEnvelope(instance.getId(),
                            instance.getAgentHostId(), session.getId(), PURPOSE_MODEL,
                            e.getValue())));
        }
        if (repoToken != null) {
            credentials.add(new SessionCredential(WORKSPACE_CREDENTIAL_REF, PURPOSE_WORKSPACE,
                    credentialEnvelopeService.buildEnvelope(instance.getId(),
                            instance.getAgentHostId(), session.getId(), PURPOSE_WORKSPACE,
                            repoToken)));
        }
        return credentials;
    }
```

- [ ] **Step 4: Run the workspace tests**

```powershell
mvn -pl engine-core -Dtest=SessionContextAssemblerWorkspaceTest test
```

Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```powershell
git diff --check
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssembler.java control/engine/engine-core/src/test/java/ai/myrmec/engine/harness/runtime/session/SessionContextAssemblerWorkspaceTest.java
git commit -m "fix(engine): seal workspace token only for git sessions"
```

---

### Task 7: Documentation and cross-repository verification

**Files:**
- Modify: `myrmec-ee/docs/ERD.mmd`
- Modify: `myrmec-ee/docs/decisions.md`
- Modify: `myrmec-ee/docs/remote_workspace_protocol_specification.md`

**Interfaces:**
- Consumes: the completed `harness.workspace_spec_json` column and `SessionContextAssembler.resolveWorkspace(UUID, UUID)` precedence.
- Produces: documentation only; no source behavior changes.

- [ ] **Step 1: Update the ERD**

`C:\gitrepos\myrmecai\myrmec-ee\docs\ERD.mmd` currently has no `harness` entity. Insert this block immediately before `MODEL_INFO`:

```text
    HARNESS {
        uuid id PK
        varchar owner_type
        text workspace_spec_json "Nullable full session.open workspace spec; null inherits Team"
    }
```

- [ ] **Step 2: Add the newest decision entry**

Insert immediately after the `---` following the header in `myrmec-ee/docs/decisions.md`:

```markdown
## 2026-12-14 — Workspace intent is harness-scoped

**Decision:** A complete `session.open` workspace spec is stored on the generic `harness` row as nullable TEXT (`workspace_spec_json`) with `JsonMapConverter`. A non-null spec overrides the Team-derived `none`/`git` workspace; null inherits Team behavior. `Software Expert` is seeded with `{"kind":"local"}`. Workflow tasks can reuse the same harness-level resolver when their V2 harness-run path is implemented.

**Rationale:** `harness.id` is the assistant version id today and is intended to be the workflow owner version id in the future. Agent bindings, context bindings, and command policy already use `harnessId`, so workspace intent belongs at that same version-scoped layer rather than on `AssistantVersion` or Team. The engine never sends a local filesystem path; the LOCAL host supplies its own workspace root. Workspace credentials are sealed only when the effective workspace is `git`.

---
```

- [ ] **Step 3: Add protocol precedence note**

In `myrmec-ee/docs/remote_workspace_protocol_specification.md`, add a blockquote immediately after the existing 2026-12-13 content-transfer note:

```markdown
> **Harness workspace override (2026-12-14):** `session.open.workspace` is resolved from `harness.workspace_spec_json` first. A null spec falls back to the Team workspace repo configuration. `local` and `none` overrides do not ship a Team Git token. See `myrmec/docs/superpowers/specs/2026-12-14-harness-workspace-spec-design.md`.
```

- [ ] **Step 4: Verify full Java suite**

Run from `C:\gitrepos\myrmecai\myrmec\control\engine`:

```powershell
mvn -pl engine-core clean test
```

Expected: `BUILD SUCCESS`, `Tests run: ... Failures: 0, Errors: 0`.

- [ ] **Step 5: Verify SDK workspace contract**

Run from `C:\gitrepos\myrmecai\agent-sdk`:

```powershell
npm test -- src/protocol/sessionOpenV2.test.ts src/agent/workspace/resolveWorkspace.test.ts
```

Expected: PASS; no SDK source changes.

- [ ] **Step 6: Verify JSON and whitespace**

```powershell
cd C:\gitrepos\myrmecai\myrmec
node -e "JSON.parse(require('fs').readFileSync('control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json','utf8')); console.log('assistants.json OK')"
git diff --check
cd C:\gitrepos\myrmecai\myrmec-ee
git diff --check
```

Expected: `assistants.json OK` and no whitespace output from either repository.

- [ ] **Step 7: Commit documentation from each repository**

From `C:\gitrepos\myrmecai\myrmec-ee`, stage only the three named docs:

```powershell
git add docs/ERD.mmd docs/decisions.md docs/remote_workspace_protocol_specification.md
git commit -m "docs: record harness workspace override"
```

Do not stage unrelated pre-existing changes.

The implementation plan was committed before execution, so no `myrmec` documentation commit is needed in this task. All implementation-task commits in `myrmec` are made by Tasks 1–6; this task only commits the three named `myrmec-ee` docs.

---

## Self-Review Notes

- Spec coverage: Task 1 adds storage; Task 2 validates all spec shapes and wire serialization; Task 3 creates/clones normal assistant harness rows; Task 4 seeds and reconciles `Software Expert`; Task 5 resolves overrides; Task 6 fixes credential sealing; Task 7 updates docs and runs full verification.
- Placeholder scan: all code blocks contain concrete code; no `TBD`, `TODO`, `implement later`, or undefined helper references remain.
- Type consistency: `Map<String, Object> workspaceSpec`, `SessionOpenPayload.Workspace`, `WORKSPACE_CREDENTIAL_REF = "repo-token"`, `PURPOSE_WORKSPACE = "WORKSPACE_TOKEN"`, and `resolveWorkspace(UUID, UUID)` are used consistently.
- Git safety: each task names exact files to stage; the `myrmec-ee` documentation commit explicitly excludes unrelated dirty files.
