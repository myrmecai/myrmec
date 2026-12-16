// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Resolves the per-harness session policy override carried by seed data. */
@Component
public class HarnessPolicySpecResolver {

    private static final Set<String> POLICY_KEYS = Set.of("budget");
    private static final Set<String> BUDGET_KEYS = Set.of("maxIterations");

    public Map<String, Object> resolve(UUID harnessId, Map<String, Object> spec) {
        if (spec == null || spec.isEmpty()) {
            return null;
        }
        requireKeys(harnessId, spec, POLICY_KEYS, "policySpec");
        Object rawBudget = spec.get("budget");
        if (!(rawBudget instanceof Map<?, ?> raw)) {
            throw invalid(harnessId, "budget must be an object");
        }
        Map<String, Object> budget = stringMap(harnessId, raw, "budget");
        requireKeys(harnessId, budget, BUDGET_KEYS, "policySpec.budget");
        Object rawMaxIterations = budget.get("maxIterations");
        if (!(rawMaxIterations instanceof Number number)
                || number.longValue() < 1
                || number.longValue() > Integer.MAX_VALUE
                || number.doubleValue() != Math.rint(number.doubleValue())) {
            throw invalid(harnessId, "budget.maxIterations must be a positive integer");
        }
        return Map.of("budget", Map.of("maxIterations", number.intValue()));
    }

    private void requireKeys(UUID harnessId, Map<String, Object> value,
            Set<String> allowed, String label) {
        for (String key : value.keySet()) {
            if (!allowed.contains(key)) {
                throw invalid(harnessId, label + " contains unsupported key '" + key + "'");
            }
        }
    }

    private Map<String, Object> stringMap(UUID harnessId, Map<?, ?> raw, String label) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw invalid(harnessId, label + " keys must be strings");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private IllegalStateException invalid(UUID harnessId, String reason) {
        return new IllegalStateException(
                "Invalid policySpec for harness " + harnessId + ": " + reason);
    }
}
