// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class WorkspaceSeedConfigTest {

    @Test
    void noRepoUrlProducesNoWorkspaceConfig() {
        WorkspaceSeedConfig config = WorkspaceSeedConfig.from(new MockEnvironment(), UUID.randomUUID());

        assertThat(config.configured()).isFalse();
        assertThat(config.repoUrl()).isNull();
        assertThat(config.sourceBranch()).isEqualTo("main");
        assertThat(config.credentialSecretId()).isNull();
    }

    @Test
    void repoUrlUsesConfiguredBranchAndCredential() {
        UUID secretId = UUID.randomUUID();
        MockEnvironment environment = new MockEnvironment()
                .withProperty("MYRMEC_TEST_WORKSPACE_REPO_URL", "https://example.com/acme/repo.git")
                .withProperty("MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH", "develop");

        WorkspaceSeedConfig config = WorkspaceSeedConfig.from(environment, secretId);

        assertThat(config.configured()).isTrue();
        assertThat(config.repoUrl()).isEqualTo("https://example.com/acme/repo.git");
        assertThat(config.sourceBranch()).isEqualTo("develop");
        assertThat(config.credentialSecretId()).isEqualTo(secretId);
    }

    @Test
    void blankSourceBranchFallsBackToMain() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("MYRMEC_TEST_WORKSPACE_REPO_URL", "https://example.com/acme/repo.git")
                .withProperty("MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH", "  ");

        WorkspaceSeedConfig config = WorkspaceSeedConfig.from(environment, null);

        assertThat(config.configured()).isTrue();
        assertThat(config.sourceBranch()).isEqualTo("main");
        assertThat(config.credentialSecretId()).isNull();
    }
}
