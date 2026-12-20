// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ModuleSkeletonTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CheckpointAutoConfiguration.class);

    @Test
    void skeletonAutoConfigurationCreatesNoCheckpointBeansWithoutDataSource() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.containsBean("checkpointService")).isFalse();
            assertThat(context.containsBean("agentCheckpointController")).isFalse();
            assertThat(context.getBeanNamesForType(CheckpointAutoConfiguration.class)).hasSize(1);
        });
    }

    @Test
    void importsResourceNamesExactAutoConfiguration() throws IOException {
        String resource = "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";
        try (InputStream input = ModuleSkeletonTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(input).isNotNull();
            String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(text.trim()).isEqualTo(
                    "ai.myrmec.checkpoint.autoconfigure.CheckpointAutoConfiguration");
        }
    }

    @Test
    void plainJarHasNoApplicationProperties() {
        assertThat(ModuleSkeletonTest.class.getClassLoader().getResource("application.properties"))
                .isNull();
    }
}
