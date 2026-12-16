// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class SessionContextAssemblerPolicyTest {

    @Mock private HarnessRepository harnessRepository;
    @Mock private ai.myrmec.engine.harness.HarnessCommandPolicyService harnessCommandPolicyService;
    @InjectMocks private SessionContextAssembler assembler;

    @BeforeEach
    void setUp() throws Exception {
        ReflectionTestUtils.setField(assembler, "harnessRepository", harnessRepository);
        ReflectionTestUtils.setField(assembler, "harnessCommandPolicyService", harnessCommandPolicyService);
        when(harnessCommandPolicyService.load(org.mockito.ArgumentMatchers.any(UUID.class)))
                .thenReturn(Map.of());
        Object resolver = Class.forName(
                        "ai.myrmec.engine.harness.runtime.session.HarnessPolicySpecResolver")
                .getDeclaredConstructor()
                .newInstance();
        ReflectionTestUtils.setField(assembler, "harnessPolicySpecResolver", resolver);
        ReflectionTestUtils.setField(assembler, "policyMaxIterations", 0);
        ReflectionTestUtils.setField(assembler, "policyExecutionTimeoutSeconds", 0);
        ReflectionTestUtils.setField(assembler, "captureLevel", "METADATA");
        ReflectionTestUtils.setField(assembler, "captureMaxBytes", 262144);
    }

    @Test
    void harnessPolicySpecOverridesGlobalIterationBudget() throws Exception {
        UUID harnessId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setPolicySpec(Map.of("budget", Map.of("maxIterations", 10000)));
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));

        SessionOpenPayload.Policy policy = invokeResolvePolicy(harnessId);

        assertThat(policy.budget().maxIterations()).isEqualTo(10000);
    }

    @Test
    void missingHarnessPolicySpecUsesGlobalIterationBudget() throws Exception {
        UUID harnessId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));
        ReflectionTestUtils.setField(assembler, "policyMaxIterations", 300);

        SessionOpenPayload.Policy policy = invokeResolvePolicy(harnessId);

        assertThat(policy.budget().maxIterations()).isEqualTo(300);
    }

    private SessionOpenPayload.Policy invokeResolvePolicy(UUID harnessId) throws Exception {
        Method method = SessionContextAssembler.class.getDeclaredMethod(
                "resolvePolicy", String.class, Class.forName(
                        "ai.myrmec.engine.harness.runtime.session.SessionContextAssembler$Ensemble"),
                UUID.class);
        method.setAccessible(true);
        Object ensemble = newEnsemble();
        return (SessionOpenPayload.Policy) method.invoke(assembler, "CONVERSATION", ensemble, harnessId);
    }

    private Object newEnsemble() throws Exception {
        Class<?> type = Class.forName(
                "ai.myrmec.engine.harness.runtime.session.SessionContextAssembler$Ensemble");
        var constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return constructor.newInstance(null, Map.of(), Map.of(), null, Map.of());
    }
}
