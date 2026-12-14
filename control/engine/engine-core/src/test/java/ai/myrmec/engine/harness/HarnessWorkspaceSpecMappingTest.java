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
