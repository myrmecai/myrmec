// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.harness.runtime.session.HarnessWorkspaceSpecResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
    @Mock private HarnessRepository harnessRepository;
    @Mock private ai.myrmec.engine.assistant.AssistantRepository assistantRepository;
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

    @Test
    void modelEnvPrefixesIncludePrimaryModel2() {
        assertThat(OptionalDataSeedService.MODEL_ENV_PREFIXES)
                .contains("MYRMEC_TEST_PRIMARY_MODEL2");
    }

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

    @Test
    void assistantSeedLoaderReadsBothAssistants() {
        setEnvironment(service, new MockEnvironment());
        setObjectMapper(service, objectMapper);

        List<AssistantSeed> seeds = invokeLoadAssistantSeeds(service);

        assertThat(seeds).hasSize(2);
        assertThat(seeds).extracting(a -> a.assistant().name())
                .containsExactly("Fullstack Developer", "Software Expert");
    }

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
        setField(service, "harnessPolicySpecResolver",
                new ai.myrmec.engine.harness.runtime.session.HarnessPolicySpecResolver());
        when(assistantRepository.findByTeamIdAndNameIgnoreCaseAndArchivedAtIsNull(
                teamIds.get("Fullstack Developer Team"), "Software Expert"))
                .thenReturn(Optional.of(softwareExpertAssistant(softwareExpertVersionId)));
        when(assistantRepository.findByTeamIdAndNameIgnoreCaseAndArchivedAtIsNull(
                teamIds.get("Fullstack Developer Team"), "Fullstack Developer"))
                .thenReturn(Optional.empty());
        when(harnessRepository.findById(softwareExpertVersionId)).thenReturn(Optional.of(harness));
        when(harnessRepository.save(any(Harness.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        invokeReconcile(service, teamIds);

        assertThat(harness.getWorkspaceSpec()).containsExactly(Map.entry("kind", "local"));
        assertThat(harness.getPolicySpec()).isEqualTo(
                Map.of("budget", Map.of("maxIterations", 10000)));
        verify(harnessRepository).save(harness);
    }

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
                    "reconcileAssistantHarnessSpecs", Map.class);
            method.setAccessible(true);
            method.invoke(service, teamIds);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> List<T> readList(String path, Class<T> type) throws Exception {
        ClassPathResource resource = new ClassPathResource(path);
        try (InputStream in = resource.getInputStream()) {
            CollectionType listType = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, type);
            return objectMapper.readValue(in, listType);
        }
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
}
