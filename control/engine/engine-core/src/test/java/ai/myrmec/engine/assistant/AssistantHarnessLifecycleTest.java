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
    void cloneHarnessCopiesWorkspaceAndPolicySpecsToTargetVersionId() {
        UUID sourceId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Harness source = new Harness();
        source.setId(sourceId);
        source.setOwnerType("assistant");
        source.setWorkspaceSpec(Map.of("kind", "local"));
        source.setPolicySpec(Map.of("budget", Map.of("maxIterations", 10000)));
        when(harnessRepository.findById(sourceId)).thenReturn(Optional.of(source));
        when(harnessRepository.save(any(Harness.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Harness target = harnessService.cloneHarness(sourceId, targetId, "assistant");

        assertThat(target.getId()).isEqualTo(targetId);
        assertThat(target.getOwnerType()).isEqualTo("assistant");
        assertThat(target.getWorkspaceSpec()).containsEntry("kind", "local");
        assertThat(target.getPolicySpec()).isEqualTo(
                Map.of("budget", Map.of("maxIterations", 10000)));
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
