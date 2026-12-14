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
