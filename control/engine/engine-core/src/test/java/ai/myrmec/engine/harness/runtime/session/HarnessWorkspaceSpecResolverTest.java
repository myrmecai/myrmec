// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class HarnessWorkspaceSpecResolverTest {

    private final HarnessWorkspaceSpecResolver resolver = new HarnessWorkspaceSpecResolver();
    private final UUID harnessId = UUID.randomUUID();
    private final BooleanSupplier tokenUnavailable = () -> false;
    private final BooleanSupplier tokenAvailable = () -> true;

    @Test
    void blankSpecMeansNoOverride() {
        assertThat(resolver.resolve(harnessId, null, tokenAvailable)).isNull();
        assertThat(resolver.resolve(harnessId, Map.of(), tokenAvailable)).isNull();
    }

    @Test
    void localSpecHasNoSourceAndDoesNotCheckToken() throws Exception {
        AtomicBoolean tokenChecked = new AtomicBoolean(false);
        SessionOpenPayload.Workspace workspace = resolver.resolve(
                harnessId, Map.of("kind", "local"), () -> {
                    tokenChecked.set(true);
                    return true;
                });

        assertThat(workspace.kind()).isEqualTo("local");
        assertThat(workspace.source()).isNull();
        assertThat(tokenChecked).isFalse();
        assertThat(new ObjectMapper().writeValueAsString(workspace)).isEqualTo("{\"kind\":\"local\"}");
    }

    @Test
    void fullLocalSpecIsAccepted() {
        Map<String, Object> spec = Map.of(
                "kind", "local",
                "sourceBaseCommit", "0123456789abcdef0123456789abcdef01234567",
                "targetBranch", "review/example",
                "subPath", "packages/example");

        SessionOpenPayload.Workspace workspace = resolver.resolve(harnessId, spec, tokenAvailable);

        assertThat(workspace.kind()).isEqualTo("local");
        assertThat(workspace.sourceBaseCommit()).isEqualTo("0123456789abcdef0123456789abcdef01234567");
        assertThat(workspace.targetBranch()).isEqualTo("review/example");
        assertThat(workspace.subPath()).isEqualTo("packages/example");
    }

    @Test
    void noneSpecOverridesTeamGit() {
        SessionOpenPayload.Workspace workspace =
                resolver.resolve(harnessId, Map.of("kind", "none"), tokenAvailable);

        assertThat(workspace.kind()).isEqualTo("none");
        assertThat(workspace.source()).isNull();
    }

    @Test
    void gitSpecWithAvailableTokenEmitsCredentialRef() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("repoUrl", "https://example.invalid/repo.git");
        source.put("sourceBranch", "main");
        source.put("sourceBaseCommit", null);
        source.put("targetBranch", null);
        source.put("credentialRef", null);
        Map<String, Object> spec = Map.of("kind", "git", "source", source);

        SessionOpenPayload.Workspace workspace = resolver.resolve(harnessId, spec, tokenAvailable);
        JsonNode json = new ObjectMapper().valueToTree(workspace);

        assertThat(workspace.kind()).isEqualTo("git");
        assertThat(json.path("source").path("credentialRef").asText()).isEqualTo("repo-token");
        assertThat(json.has("sourceBaseCommit")).isFalse();
        assertThat(json.path("source").path("sourceBaseCommit").isNull()).isTrue();
    }

    @Test
    void gitSpecWithoutAvailableTokenEmitsNullCredentialRef() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("repoUrl", "https://example.invalid/repo.git");
        source.put("sourceBranch", "main");
        source.put("sourceBaseCommit", null);
        source.put("targetBranch", null);
        source.put("credentialRef", null);

        SessionOpenPayload.Workspace workspace = resolver.resolve(
                harnessId, Map.of("kind", "git", "source", source), tokenUnavailable);
        JsonNode json = new ObjectMapper().valueToTree(workspace);

        assertThat(json.path("source").has("credentialRef")).isTrue();
        assertThat(json.path("source").path("credentialRef").isNull()).isTrue();
    }

    @Test
    void invalidSpecsAreRejected() {
        Map<String, Object> unknownKey = Map.of("kind", "local", "workspaceRoot", "/tmp/work");
        Map<String, Object> malformedSha = Map.of("kind", "local", "sourceBaseCommit", "main");
        Map<String, Object> traversal = Map.of("kind", "local", "subPath", "../secret");
        Map<String, Object> rawToken = Map.of(
                "kind", "git",
                "source", Map.of(
                        "repoUrl", "https://example.invalid/repo.git",
                        "sourceBranch", "main",
                        "accessToken", "secret"));

        assertThatThrownBy(() -> resolver.resolve(harnessId, unknownKey, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("workspaceSpec");
        assertThatThrownBy(() -> resolver.resolve(harnessId, malformedSha, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sourceBaseCommit");
        assertThatThrownBy(() -> resolver.resolve(harnessId, traversal, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("subPath");
        assertThatThrownBy(() -> resolver.resolve(harnessId, rawToken, tokenAvailable))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("accessToken");
    }
}
