// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HarnessPolicySpecResolverTest {

    private final UUID harnessId = UUID.randomUUID();

    @Test
    void blankSpecMeansNoOverride() throws Exception {
        Object resolver = newResolver();
        assertThat(invoke(resolver, null)).isNull();
        assertThat(invoke(resolver, Map.of())).isNull();
    }

    @Test
    void resolvesPositiveIntegerIterationBudget() throws Exception {
        Object resolver = newResolver();

        Object policy = invoke(resolver, Map.of("budget", Map.of("maxIterations", 10000)));

        assertThat(policy).isEqualTo(Map.of("budget", Map.of("maxIterations", 10000)));
    }

    @Test
    void rejectsUnsupportedOrInvalidBudgetValues() throws Exception {
        Object resolver = newResolver();
        assertThatThrownBy(() -> invoke(resolver, Map.of("budget", Map.of("maxIterations", 0))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxIterations");
        assertThatThrownBy(() -> invoke(resolver, Map.of("budget", Map.of("maxIterations", 1.5))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxIterations");
        assertThatThrownBy(() -> invoke(resolver, Map.of("budget", Map.of("maxTokens", 100))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unsupported key");
        assertThatThrownBy(() -> invoke(resolver, Map.of("other", Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unsupported key");
    }

    private Object newResolver() throws Exception {
        return Class.forName("ai.myrmec.engine.harness.runtime.session.HarnessPolicySpecResolver")
                .getDeclaredConstructor()
                .newInstance();
    }

    private Object invoke(Object resolver, Map<String, Object> spec) throws Exception {
        try {
            return resolver.getClass()
                    .getMethod("resolve", UUID.class, Map.class)
                    .invoke(resolver, harnessId, spec);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }
}
