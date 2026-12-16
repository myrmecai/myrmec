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

class HarnessPolicySpecMappingTest {

    @Test
    void policySpecIsStoredWithTheDatabaseAgnosticMapConverter() throws Exception {
        Field field = Harness.class.getDeclaredField("policySpec");
        Column column = field.getAnnotation(Column.class);
        Convert convert = field.getAnnotation(Convert.class);

        assertThat(field.getType()).isEqualTo(Map.class);
        assertThat(column.name()).isEqualTo("policy_spec_json");
        assertThat(column.columnDefinition()).isEqualTo("text");
        assertThat(convert.converter()).isEqualTo(JsonMapConverter.class);
    }

    @Test
    void converterRoundTripsIterationBudget() {
        JsonMapConverter converter = new JsonMapConverter();
        Map<String, Object> spec = Map.of("budget", Map.of("maxIterations", 10000));

        String dbValue = converter.convertToDatabaseColumn(spec);

        assertThat(converter.convertToEntityAttribute(dbValue))
                .isEqualTo(Map.of("budget", Map.of("maxIterations", 10000)));
    }
}
