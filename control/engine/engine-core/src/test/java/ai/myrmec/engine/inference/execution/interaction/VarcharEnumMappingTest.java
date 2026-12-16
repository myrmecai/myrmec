// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.inference.execution.interaction;

import static org.assertj.core.api.Assertions.assertThat;

import ai.myrmec.engine.harness.runtime.execution.SessionExecution;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

class VarcharEnumMappingTest {

    @Test
    void varcharEnumStatusColumnsAreMappedAsStrings() throws Exception {
        assertStringEnum(ExecutionControlRequest.class, "status");
        assertStringEnum(ExecutionInteraction.class, "status");
        assertStringEnum(ExecutionCommandOutbox.class, "status");
        assertStringEnum(SessionExecution.class, "state");
    }

    private void assertStringEnum(Class<?> entity, String fieldName) throws Exception {
        Field field = entity.getDeclaredField(fieldName);
        assertThat(field.getType().isEnum()).isTrue();

        Enumerated enumerated = field.getAnnotation(Enumerated.class);
        assertThat(enumerated)
                .as("%s.%s must bind enum values as strings for varchar columns",
                        entity.getSimpleName(), fieldName)
                .isNotNull();
        assertThat(enumerated.value()).isEqualTo(EnumType.STRING);
    }
}
