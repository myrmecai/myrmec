// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import java.util.UUID;
import org.springframework.core.env.Environment;

/** Env-derived optional workspace seed values for the seeded assistant Team. */
public record WorkspaceSeedConfig(
        String repoUrl,
        String sourceBranch,
        UUID credentialSecretId,
        boolean configured) {

    private static final String REPO_URL_ENV = "MYRMEC_TEST_WORKSPACE_REPO_URL";
    private static final String SOURCE_BRANCH_ENV = "MYRMEC_TEST_WORKSPACE_SOURCE_BRANCH";
    private static final String DEFAULT_BRANCH = "main";

    public static WorkspaceSeedConfig from(Environment environment, UUID credentialSecretId) {
        String repoUrl = trimToNull(environment.getProperty(REPO_URL_ENV));
        if (repoUrl == null) {
            return new WorkspaceSeedConfig(null, DEFAULT_BRANCH, null, false);
        }
        String branch = trimToNull(environment.getProperty(SOURCE_BRANCH_ENV));
        return new WorkspaceSeedConfig(
                repoUrl,
                branch == null ? DEFAULT_BRANCH : branch,
                credentialSecretId,
                true);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
