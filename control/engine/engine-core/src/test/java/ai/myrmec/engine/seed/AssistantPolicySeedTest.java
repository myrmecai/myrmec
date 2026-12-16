// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class AssistantPolicySeedTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void codingAssistantsSeedHighIterationBudget() throws Exception {
        List<AssistantSeed> seeds = readAssistantSeeds();

        assertThat(seeds).hasSize(2);
        for (AssistantSeed seed : seeds) {
            assertThat(seed.policySpec()).isNotNull();
            assertThat(seed.policySpec().get("budget")).isEqualTo(Map.of("maxIterations", 10000));
        }
    }

    private List<AssistantSeed> readAssistantSeeds() throws Exception {
        ClassPathResource resource = new ClassPathResource("seed-data/optional/assistants.json");
        try (InputStream in = resource.getInputStream()) {
            CollectionType listType = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, AssistantSeed.class);
            return objectMapper.readValue(in, listType);
        }
    }
}
