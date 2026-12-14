# Software Expert Assistant Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a second Java optional-data assistant named `Software Expert` that uses the `MYRMEC_TEST_PRIMARY_MODEL2_*` model family, reuses the existing coder/reviewer sub-agents, and has `git_push` available with normal approval.

**Architecture:** Generalize `OptionalDataSeedService` from one assistant definition to a list of assistant definitions while preserving the existing profile/model/tool seeding pipeline. Add one static model catalog entry, one primary agent profile, and one assistant definition. Add a narrow compatibility mapper so the compact `MYRMEC_TEST_PRIMARY_MODEL2_PROVIDER`, `_ID`, `_ENDPOINT`, and `_API_KEY` variables feed the existing `*_MODEL_*` lookup logic.

**Tech Stack:** Java 21, Spring Boot 3, Maven/JUnit/Mockito, Jackson `ObjectMapper`, Liquibase-free static JSON seed resources.

## Global Constraints

- Approved spec: `myrmec/docs/superpowers/specs/2026-12-14-software-expert-assistant-design.md`, commits `c0518a3` and `d45f5f0`.
- Creation path is the Java optional-data seed, not a setup script or direct API call.
- Static model catalog only; no dynamic env-created model.
- Exact non-secret model values are `MYRMEC_TEST_PRIMARY_MODEL2_PROVIDER=ollama`, `MYRMEC_TEST_PRIMARY_MODEL2_ID=hy4:cloud`, and `MYRMEC_TEST_PRIMARY_MODEL2_ENDPOINT=http://localhost:11434/v1`; `MYRMEC_TEST_PRIMARY_MODEL2_API_KEY` is blank and remains env-only.
- `MYRMEC_TEST_PRIMARY_MODEL2` uses compact env keys: `_PROVIDER`, `_ID`, `_ENDPOINT`, `_API_KEY`.
- `Software Expert` uses the same `coder` and `reviewer` profiles as `Fullstack Developer`.
- `git_push` is included in `software-expert-primary.toolCodes`.
- `git_push` remains `IRREVERSIBLE` with normal user approval; it is not auto-approved.
- Secrets/API keys come only from `Environment`; they are never serialized into seed JSON or logs.
- No direct read/use of the tagged `control/engine/engine-core/.env` file during implementation.
- Existing published assistants are left frozen; only missing assistants/drafts are seeded.
- Every new source file starts with the two-line Apache-2.0 SPDX header and current year `2026`.
- Use Windows-style paths in commands.
- Use `mvn -pl engine-core clean test ...` from `C:/gitrepos/myrmecai/myrmec/control/engine`.
- Preserve pre-existing uncommitted changes; stage only paths named in each task.
- No subagents during execution per user preference; inline execution only if chosen.

## File Structure

- `control/engine/engine-core/src/main/resources/seed-data/optional/models.json`: static model catalog; add `software-expert-primary`.
- `control/engine/engine-core/src/main/resources/seed-data/optional/agent-profiles.json`: static profile catalog; add `software-expert-primary`.
- `control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json`: new list-shaped catalog for both assistants.
- `control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json`: delete after migration; single-assistant shape is replaced.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/AssistantSeed.java`: keep as one assistant definition DTO.
- `control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java`: model env prefix/mapper, assistant list loader, team-name resolution, multi-assistant seed loop.
- `control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`: focused unit tests for env prefix/mapper, assistant catalog, profile tool codes, and normal approval.

---

### Task 1: Add static model, profile, and assistant catalog data

**Files:**
- Modify: `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/models.json`
- Modify: `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/agent-profiles.json`
- Create: `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json`
- Delete: `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json`
- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`

**Interfaces:**
- Consumes: existing `ModelSeed`, `AgentProfileSeed`, and `AssistantSeed` record shapes.
- Produces: `seed-data/optional/assistants.json` as `List<AssistantSeed>` consumed by `OptionalDataSeedService.loadAssistantSeeds()`.

- [ ] **Step 1: Write the failing catalog test**

Create `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`:

```java
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

@ExtendWith(MockitoExtension.class)
class SoftwareExpertSeedTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    @Mock private Environment environment;
    @InjectMocks private OptionalDataSeedService service;

    @Test
    void staticCatalogContainsSoftwareExpertModelProfileAndAssistant() throws Exception {
        List<ModelSeed> models = readList("seed-data/optional/models.json", ModelSeed.class);
        ModelSeed model = models.stream()
                .filter(m -> "software-expert-primary".equals(m.code()))
                .findFirst()
                .orElseThrow();
        assertThat(model.modelId()).isEqualTo("hy4:cloud");
        assertThat(model.provider()).isEqualTo("ollama");
        assertThat(model.apiEndpoint()).isEqualTo("http://localhost:11434/v1");

        List<AgentProfileSeed> profiles = readList(
                "seed-data/optional/agent-profiles.json", AgentProfileSeed.class);
        AgentProfileSeed profile = profiles.stream()
                .filter(p -> "software-expert-primary".equals(p.alias()))
                .findFirst()
                .orElseThrow();
        assertThat(profile.defaultModel()).isEqualTo("software-expert-primary");
        assertThat(profile.toolCodes()).contains("git_push");
        assertThat(profile.approvalPolicy()).isNull();

        List<AssistantSeed> assistants = readList(
                "seed-data/optional/assistants.json", AssistantSeed.class);
        assertThat(assistants).extracting(a -> a.assistant().name())
                .containsExactly("Fullstack Developer", "Software Expert");
        AssistantSeed softwareExpert = assistants.stream()
                .filter(a -> "Software Expert".equals(a.assistant().name()))
                .findFirst()
                .orElseThrow();
        assertThat(softwareExpert.assistant().team()).isEqualTo("Fullstack Developer Team");
        assertThat(softwareExpert.agentRoles()).extracting(AssistantSeed.AgentRole::agentAlias)
                .containsExactly("primary", "coder", "reviewer");
        assertThat(softwareExpert.agentRoles()).extracting(AssistantSeed.AgentRole::profileAlias)
                .containsExactly("software-expert-primary", "coder", "reviewer");
    }

    private <T> List<T> readList(String path, Class<T> type) throws Exception {
        ClassPathResource resource = new ClassPathResource(path);
        try (InputStream in = resource.getInputStream()) {
            CollectionType listType = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, type);
            return objectMapper.readValue(in, listType);
        }
    }
}
```

- [ ] **Step 2: Run focused test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test '-Dtest=SoftwareExpertSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL because `seed-data/optional/assistants.json` is absent and the static model/profile entries are absent.

- [ ] **Step 3: Add `software-expert-primary` to `models.json`**

Append this object before the closing `]` of `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/models.json`:

```json
  {
    "code": "software-expert-primary",
    "name": "Software Expert Primary",
    "provider": "ollama",
    "modelId": "hy4:cloud",
    "apiEndpoint": "http://localhost:11434/v1",
    "infraConfig": null,
    "defaultParams": { "temperature": 0.2 },
    "inputPrice": 0.200000,
    "outputPrice": 0.400000,
    "currency": "USD",
    "contextWindowTokens": 262144,
    "maxOutputTokens": 16384,
    "trainingCutoffDate": null,
    "releaseDate": null,
    "capabilities": [
      { "code": "INPUT_TEXT" },
      { "code": "OUTPUT_TEXT" },
      { "code": "STREAMING" },
      { "code": "TOOL_USE" },
      { "code": "LONG_CONTEXT" },
      { "code": "THINKING" }
    ]
  }
```

- [ ] **Step 4: Add `software-expert-primary` to `agent-profiles.json`**

Append this object before the closing `]` of `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/agent-profiles.json`:

```json
  {
    "alias": "software-expert-primary",
    "name": "Software Expert — Orchestrator",
    "description": "Primary orchestrator for Software Expert: plans the work, delegates code changes to the coder, and asks the reviewer to critique before declaring done.",
    "addendumAllowed": true,
    "systemPrompt": "You are Myrmec Software Expert, a senior software engineer. Plan before acting: break the request into steps, delegate code changes to the coder sub-agent, and ask the reviewer to critique important work before declaring it done. Read the relevant files first, run tests when useful, and manage git (create branches and commit freely; pushing requires the user's approval). Be concise and always summarize what changed and which files were touched.",
    "defaultModel": "software-expert-primary",
    "interactionMode": "CONVERSATIONAL",
    "capabilities": ["orch.subagent.delegate", "fs.workspace.read", "fs.workspace.write", "vcs.diff.read"],
    "capabilityGroups": ["code.engineering.orch", "code.engineering.runtime", "code.engineering.dependencies", "code.engineering.test"],
    "toolCodes": ["task", "write_todos", "ls", "glob", "grep", "read_file", "write_file", "edit_file", "delete", "ask_user", "compact_conversation", "internet_search", "execute_command", "list_attachments", "read_attachment", "git_create_branch", "git_commit", "git_push"],
    "commandTemplates": {
      "mvn": {
        "executable": "mvn",
        "args": []
      }
    },
    "approvalPolicy": null,
    "approvalRequestTtlSeconds": null
  }
```

- [ ] **Step 5: Create list-shaped `assistants.json`**

Create `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json`:

```json
[
  {
    "assistant": {
      "name": "Fullstack Developer",
      "description": "A primary orchestrator plus coder and reviewer sub-agents.",
      "team": "Fullstack Developer Team"
    },
    "agentRoles": [
      { "roleType": "PRIMARY",   "agentAlias": "primary",  "profileAlias": "primary",  "promptAddendum": null },
      { "roleType": "SUB_AGENT", "agentAlias": "coder",    "profileAlias": "coder",    "promptAddendum": null },
      { "roleType": "SUB_AGENT", "agentAlias": "reviewer", "profileAlias": "reviewer", "promptAddendum": null }
    ]
  },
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
    ]
  }
]
```

- [ ] **Step 6: Delete the old single-assistant catalog**

Delete `myrmec/control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json`.

- [ ] **Step 7: Run focused test to verify it passes**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test '-Dtest=SoftwareExpertSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS.

- [ ] **Step 8: Commit**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git add control/engine/engine-core/src/main/resources/seed-data/optional/models.json control/engine/engine-core/src/main/resources/seed-data/optional/agent-profiles.json control/engine/engine-core/src/main/resources/seed-data/optional/assistants.json control/engine/engine-core/src/main/resources/seed-data/optional/assistant.json control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java
git commit -m "feat(seed): add Software Expert catalog data" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 2: Extend model env prefix handling for compact `MODEL2` keys

**Files:**
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java`
- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`

**Interfaces:**
- Consumes: `OptionalDataSeedService.MODEL_ENV_PREFIXES`, `OptionalDataSeedService.env(String)`.
- Produces: `MODEL_ENV_PREFIXES` contains `MYRMEC_TEST_PRIMARY_MODEL2`; `env(...)` maps compact keys to the existing lookup names without changing existing prefixes.

- [ ] **Step 1: Extend the failing test**

Add to `SoftwareExpertSeedTest.java`:

```java
    @Test
    void modelEnvPrefixesIncludePrimaryModel2() {
        assertThat(OptionalDataSeedService.MODEL_ENV_PREFIXES)
                .contains("MYRMEC_TEST_PRIMARY_MODEL2");
    }
```

- [ ] **Step 2: Run focused test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test '-Dtest=SoftwareExpertSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL because `MODEL_ENV_PREFIXES` lacks `MYRMEC_TEST_PRIMARY_MODEL2`.

- [ ] **Step 3: Add the prefix and compact-key mapper**

In `OptionalDataSeedService.java`, replace:

```java
    public static final List<String> MODEL_ENV_PREFIXES =
            List.of("MYRMEC_TEST_PRIMARY", "MYRMEC_TEST_SUBAGENT1", "MYRMEC_TEST_SUBAGENT2");
```

with:

```java
    public static final List<String> MODEL_ENV_PREFIXES =
            List.of("MYRMEC_TEST_PRIMARY", "MYRMEC_TEST_PRIMARY_MODEL2",
                    "MYRMEC_TEST_SUBAGENT1", "MYRMEC_TEST_SUBAGENT2");

    private static final String PRIMARY_MODEL2_PREFIX = "MYRMEC_TEST_PRIMARY_MODEL2";
```

Replace the `env(String)` method with:

```java
    private String env(String name) {
        return environment.getProperty(compactModel2EnvKey(name));
    }

    private String compactModel2EnvKey(String name) {
        if (!name.startsWith(PRIMARY_MODEL2_PREFIX + "_MODEL_")) {
            return name;
        }
        String suffix = name.substring((PRIMARY_MODEL2_PREFIX + "_MODEL_").length());
        return PRIMARY_MODEL2_PREFIX + "_" + suffix;
    }
```

- [ ] **Step 4: Add mapper behavior test**

Add to `SoftwareExpertSeedTest.java`:

```java
    @Test
    void compactModel2EnvKeysAreResolved() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("MYRMEC_TEST_PRIMARY_MODEL2_PROVIDER", "ollama")
                .withProperty("MYRMEC_TEST_PRIMARY_MODEL2_ID", "hy4:cloud")
                .withProperty("MYRMEC_TEST_PRIMARY_MODEL2_ENDPOINT", "http://localhost:11434/v1")
                .withProperty("MYRMEC_TEST_PRIMARY_MODEL2_API_KEY", "");
        setEnvironment(service, environment);
        setObjectMapper(service, objectMapper);

        java.lang.reflect.Method envMethod;
        try {
            envMethod = OptionalDataSeedService.class.getDeclaredMethod("env", String.class);
            envMethod.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }

        assertThat(invoke(envMethod, service, "MYRMEC_TEST_PRIMARY_MODEL2_MODEL_PROVIDER"))
                .isEqualTo("ollama");
        assertThat(invoke(envMethod, service, "MYRMEC_TEST_PRIMARY_MODEL2_MODEL_ID"))
                .isEqualTo("hy4:cloud");
        assertThat(invoke(envMethod, service, "MYRMEC_TEST_PRIMARY_MODEL2_MODEL_ENDPOINT"))
                .isEqualTo("http://localhost:11434/v1");
        assertThat(invoke(envMethod, service, "MYRMEC_TEST_PRIMARY_MODEL2_MODEL_API_KEY"))
                .isEqualTo("");
    }

    private Object invoke(java.lang.reflect.Method method, Object target, String arg) {
        try {
            return method.invoke(target, arg);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void setEnvironment(OptionalDataSeedService service, Environment environment) {
        setField(service, "environment", environment);
    }

    private void setObjectMapper(OptionalDataSeedService service, ObjectMapper objectMapper) {
        setField(service, "objectMapper", objectMapper);
    }

    private void setField(OptionalDataSeedService service, String name, Object value) {
        try {
            Field field = OptionalDataSeedService.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(service, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
```

- [ ] **Step 5: Run focused test to verify it passes**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test '-Dtest=SoftwareExpertSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS.

- [ ] **Step 6: Commit**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java
git commit -m "feat(seed): support primary model2 env keys" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 3: Generalize assistant seeding to a list

**Files:**
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java`
- Modify: `myrmec/control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/AssistantSeed.java`
- Modify: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`

**Interfaces:**
- Consumes: `List<AssistantSeed>` from `seed-data/optional/assistants.json`.
- Produces: `loadAssistantSeeds(): List<AssistantSeed>` and `seedAssistant(Map<String, UUID>, Map<String, UUID>)` iterating every catalog entry.

- [ ] **Step 1: Add a failing multi-assistant seed test**

Add to `SoftwareExpertSeedTest.java`:

```java
    @Test
    void assistantSeedLoaderReadsBothAssistants() {
        setEnvironment(service, new MockEnvironment());
        setObjectMapper(service, objectMapper);

        List<AssistantSeed> seeds = invokeLoadAssistantSeeds(service);

        assertThat(seeds).hasSize(2);
        assertThat(seeds).extracting(a -> a.assistant().name())
                .containsExactly("Fullstack Developer", "Software Expert");
    }

    private List<AssistantSeed> invokeLoadAssistantSeeds(OptionalDataSeedService service) {
        try {
            java.lang.reflect.Method method = OptionalDataSeedService.class
                    .getDeclaredMethod("loadAssistantSeeds");
            method.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<AssistantSeed> seeds = (List<AssistantSeed>) method.invoke(service);
            return seeds;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
```

- [ ] **Step 2: Run focused test to verify it fails**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test '-Dtest=SoftwareExpertSeedTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: FAIL because `loadAssistantSeeds()` does not exist.

- [ ] **Step 3: Change assistant resource constant**

In `OptionalDataSeedService.java`, replace:

```java
    private static final String ASSISTANT_JSON = "seed-data/optional/assistant.json";
```

with:

```java
    private static final String ASSISTANTS_JSON = "seed-data/optional/assistants.json";
```

- [ ] **Step 4: Replace single-assistant loader**

Replace `loadAssistantSeed()` with:

```java
    /** Load the list-shaped assistant catalog. */
    private List<AssistantSeed> loadAssistantSeeds() {
        ClassPathResource resource = new ClassPathResource(ASSISTANTS_JSON);
        try (InputStream in = resource.getInputStream()) {
            JavaType listType = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, AssistantSeed.class);
            return objectMapper.readValue(in, listType);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read assistants seed: " + ASSISTANTS_JSON, e);
        }
    }
```

- [ ] **Step 5: Generalize `seedAssistant(...)`**

Replace the body of `seedAssistant(Map<String, UUID> profileIds, Map<String, UUID> teamIds)` with:

```java
    @Transactional
    public void seedAssistant(Map<String, UUID> profileIds, Map<String, UUID> teamIds) {
        for (AssistantSeed seed : loadAssistantSeeds()) {
            seedAssistant(seed, profileIds, teamIds);
        }
    }

    private void seedAssistant(
            AssistantSeed seed,
            Map<String, UUID> profileIds,
            Map<String, UUID> teamIds) {
        UUID teamId = teamIds.get(seed.assistant().team());
        if (teamId == null) {
            throw new IllegalStateException(
                    "Assistant references unknown team '" + seed.assistant().team() + "'");
        }

        Assistant assistant = assistantRepository
                .findByTeamIdAndNameIgnoreCaseAndArchivedAtIsNull(teamId, seed.assistant().name())
                .orElse(null);
        if (assistant == null) {
            assistant = assistantService.createAssistant(
                    teamId,
                    seed.assistant().name(),
                    seed.assistant().description(),
                    null);
            log.info("Seeded assistant: {} ({})", assistant.getName(), assistant.getId());
        }
        if (assistant.getCurrentVersionId() != null) {
            log.info("Assistant {} already published; harness frozen at version {}",
                    assistant.getId(), assistant.getCurrentVersionId());
            return;
        }

        AssistantVersion draft = assistantVersionService.getOpenDraft(assistant.getId());
        Harness harness = harnessRepository.findById(draft.getId()).orElse(null);
        if (harness == null) {
            harness = new Harness();
            harness.setId(draft.getId());
            harness.setOwnerType("assistant");
            harnessRepository.save(harness);
            log.info("Seeded harness for assistant version {}", draft.getId());
        }

        for (AssistantSeed.AgentRole role : seed.agentRoles()) {
            if (harnessAgentBindingRepository
                    .existsByHarnessIdAndAgentAlias(harness.getId(), role.agentAlias())) {
                continue;
            }
            UUID profileId = profileIds.get(role.profileAlias());
            if (profileId == null) {
                throw new IllegalStateException(
                        "Agent role '" + role.agentAlias() + "' references unknown profile alias '"
                                + role.profileAlias() + "'");
            }
            HarnessAgentBinding binding = new HarnessAgentBinding();
            binding.setHarnessId(harness.getId());
            binding.setAgentProfileId(profileId);
            binding.setRoleType(AgentRoleType.valueOf(role.roleType()));
            binding.setAgentAlias(role.agentAlias());
            binding.setPromptAddendum(role.promptAddendum());
            harnessAgentBindingRepository.save(binding);
            log.info("Bound role {} (alias {}) to harness {}", role.roleType(),
                    role.agentAlias(), harness.getId());
        }

        assistantVersionService.publish(assistant.getId(), null);
        log.info("Published seeded assistant {} with frozen harness bindings", assistant.getId());

        try {
            Map<String, Object> policy = harnessCommandPolicyService.generate(harness.getId());
            harnessCommandPolicyService.persist(harness.getId(), policy);
            log.info("Generated command policy for seeded harness {}", harness.getId());
        } catch (Exception e) {
            log.warn("Command-policy generation deferred for seeded harness {}: {}",
                    harness.getId(), e.getMessage());
        }
    }
```

- [ ] **Step 6: Update team workspace resolution**

In `seedTeams(UUID workspaceCredentialSecretId)`, replace:

```java
        String workspaceTeamName = loadAssistantSeed().assistant().team();
```

with:

```java
        String workspaceTeamName = loadAssistantSeeds().get(0).assistant().team();
```

- [ ] **Step 7: Update DTO comment only**

In `AssistantSeed.java`, replace:

```java
 * Seed DTO for an assistant, read from {@code seed-data/optional/assistant.json}.
```

with:

```java
 * Seed DTO for one assistant, read from {@code seed-data/optional/assistants.json}.
```

- [ ] **Step 8: Run focused tests to verify they pass**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test '-Dtest=SoftwareExpertSeedTest,OptionalDataSeedServiceWorkspaceSeedTest,WorkspaceSeedConfigTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

Expected: PASS.

- [ ] **Step 9: Commit**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git add control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/OptionalDataSeedService.java control/engine/engine-core/src/main/java/ai/myrmec/engine/seed/AssistantSeed.java control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java
git commit -m "feat(seed): publish multiple optional assistants" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 4: Verify full engine seed behavior

**Files:**
- Modify: `myrmec/docs/superpowers/plans/2026-12-14-software-expert-assistant.md` only to check boxes after execution.
- Test: `myrmec/control/engine/engine-core/src/test/java/ai/myrmec/engine/seed/SoftwareExpertSeedTest.java`

**Interfaces:**
- Consumes: all previous tasks.
- Produces: full `engine-core` test suite passing; clean whitespace/status.

- [ ] **Step 1: Run full Java tests**

Run from `C:/gitrepos/myrmecai/myrmec/control/engine`:

```powershell
mvn -pl engine-core clean test
```

Expected: `BUILD SUCCESS`, no failures.

- [ ] **Step 2: Run whitespace and status checks**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git --no-pager diff --check
git --no-pager status --short
```

Expected: no whitespace errors; only intentionally changed paths from this plan remain.

- [ ] **Step 3: Verify no secret leaked into tracked files**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git grep -n "MYRMEC_TEST_PRIMARY_MODEL2_API_KEY" -- control/engine/engine-core/src/main/resources docs/superpowers/specs/2026-12-14-software-expert-assistant-design.md docs/superpowers/plans/2026-12-14-software-expert-assistant.md
```

Expected: only blank-value documentation/plan references if any; no populated API key.

- [ ] **Step 4: Commit plan progress**

Run from `C:/gitrepos/myrmecai/myrmec`:

```powershell
git add docs/superpowers/plans/2026-12-14-software-expert-assistant.md
git commit -m "docs: track Software Expert seed plan completion" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Manual validation

1. Start the engine with `MYRMEC_LOAD_TEST_DATA` enabled and the user-provided `MYRMEC_TEST_PRIMARY_MODEL2_*` values.
2. Confirm startup logs contain no seed failure.
3. Confirm `Software Expert` appears alongside `Fullstack Developer`.
4. Confirm `Software Expert` has `PRIMARY`, `coder`, and `reviewer` bindings.
5. Confirm `software-expert-primary` resolves to model code `software-expert-primary` / model ID `hy4:cloud`.
6. Confirm `git_push` is available to `Software Expert` and remains subject to normal user approval.
7. Confirm re-running startup does not duplicate assistants or profiles.

---

## Self-Review Notes

Spec coverage: The static model values are in Task 1; compact env-key compatibility is in Task 2; multiple assistants and sub-agent reuse are in Tasks 1 and 3; `git_push` with normal approval is in Task 1; secret-safety is in Global Constraints and Task 4; full verification is Task 4.

Placeholder scan: no `TBD`, `TODO`, vague validation, or unspecified error handling remains.

Type consistency: `AssistantSeed` remains one assistant definition; `assistants.json` is `List<AssistantSeed>`; `loadAssistantSeeds()` returns `List<AssistantSeed>`; `seedAssistant(...)` iterates that list; `software-expert-primary` is used consistently as model code, profile alias, and default model value.
