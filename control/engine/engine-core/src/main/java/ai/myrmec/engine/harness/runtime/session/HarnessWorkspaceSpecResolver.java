// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class HarnessWorkspaceSpecResolver {

    private static final String WORKSPACE_CREDENTIAL_REF = "repo-token";
    private static final Pattern SHA_40 = Pattern.compile("^[0-9a-f]{40}$");
    private static final Set<String> NONE_KEYS = Set.of("kind");
    private static final Set<String> LOCAL_KEYS =
            Set.of("kind", "sourceBaseCommit", "targetBranch", "subPath");
    private static final Set<String> GIT_KEYS = Set.of("kind", "source", "subPath");
    private static final Set<String> GIT_SOURCE_KEYS = Set.of(
            "repoUrl", "sourceBranch", "sourceBaseCommit", "targetBranch", "credentialRef");

    public SessionOpenPayload.Workspace resolve(UUID harnessId,
            Map<String, Object> spec, BooleanSupplier workspaceTokenAvailable) {
        if (spec == null || spec.isEmpty()) {
            return null;
        }
        String kind = string(spec, "kind", harnessId);
        return switch (kind) {
            case "none" -> resolveNone(harnessId, spec);
            case "local" -> resolveLocal(harnessId, spec);
            case "git" -> resolveGit(harnessId, spec, workspaceTokenAvailable);
            default -> throw invalid(harnessId, "unsupported kind '" + kind + "'");
        };
    }

    private SessionOpenPayload.Workspace resolveNone(UUID harnessId, Map<String, Object> spec) {
        requireKeys(harnessId, spec, NONE_KEYS);
        return new SessionOpenPayload.Workspace("none", null, null, null, null);
    }

    private SessionOpenPayload.Workspace resolveLocal(UUID harnessId, Map<String, Object> spec) {
        requireKeys(harnessId, spec, LOCAL_KEYS);
        String commit = optionalSha(spec, "sourceBaseCommit", harnessId);
        String branch = optionalNonBlank(spec, "targetBranch", harnessId);
        String subPath = optionalRelativePath(spec, harnessId);
        return new SessionOpenPayload.Workspace("local", null, commit, branch, subPath);
    }

    private SessionOpenPayload.Workspace resolveGit(UUID harnessId, Map<String, Object> spec,
            BooleanSupplier workspaceTokenAvailable) {
        requireKeys(harnessId, spec, GIT_KEYS);
        Map<String, Object> source = map(spec, "source", harnessId);
        requireKeys(harnessId, source, GIT_SOURCE_KEYS, "source");
        String repoUrl = requiredNonBlank(source, "repoUrl", harnessId, "source");
        String sourceBranch = requiredNonBlank(source, "sourceBranch", harnessId, "source");
        String commit = optionalSha(source, "sourceBaseCommit", harnessId);
        String targetBranch = optionalNonBlank(source, "targetBranch", harnessId);
        String configuredRef = optionalString(source, "credentialRef", harnessId);
        if (configuredRef != null && !WORKSPACE_CREDENTIAL_REF.equals(configuredRef)) {
            throw invalid(harnessId, "source.credentialRef must be null or 'repo-token'");
        }
        String credentialRef = workspaceTokenAvailable.getAsBoolean()
                ? WORKSPACE_CREDENTIAL_REF : null;
        SessionOpenPayload.Workspace.GitSource gitSource =
                new SessionOpenPayload.Workspace.GitSource(
                        repoUrl, sourceBranch, commit, targetBranch, credentialRef);
        return new SessionOpenPayload.Workspace(
                "git", gitSource, null, null, optionalRelativePath(spec, harnessId));
    }

    private void requireKeys(UUID harnessId, Map<String, Object> value, Set<String> allowed) {
        requireKeys(harnessId, value, allowed, "workspaceSpec");
    }

    private void requireKeys(UUID harnessId, Map<String, Object> value,
            Set<String> allowed, String label) {
        for (String key : value.keySet()) {
            if (!allowed.contains(key)) {
                throw invalid(harnessId, label + " contains unsupported key '" + key + "'");
            }
        }
    }

    private String string(Map<String, Object> value, String key, UUID harnessId) {
        Object raw = value.get(key);
        if (!(raw instanceof String text) || text.isBlank()) {
            throw invalid(harnessId, key + " is required");
        }
        return text;
    }

    private String optionalString(Map<String, Object> value, String key, UUID harnessId) {
        Object raw = value.get(key);
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text) || text.isBlank()) {
            throw invalid(harnessId, key + " must be a non-blank string or null");
        }
        return text;
    }

    private String requiredNonBlank(Map<String, Object> value, String key,
            UUID harnessId, String label) {
        String text = string(value, key, harnessId);
        if (text == null) {
            throw invalid(harnessId, label + "." + key + " is required");
        }
        return text;
    }

    private String optionalNonBlank(Map<String, Object> value, String key, UUID harnessId) {
        return optionalString(value, key, harnessId);
    }

    private String optionalSha(Map<String, Object> value, String key, UUID harnessId) {
        String text = optionalString(value, key, harnessId);
        if (text != null && !SHA_40.matcher(text).matches()) {
            throw invalid(harnessId, key + " must be a full 40-character lowercase SHA");
        }
        return text;
    }

    private String optionalRelativePath(Map<String, Object> value, UUID harnessId) {
        String path = optionalString(value, "subPath", harnessId);
        if (path == null) {
            return null;
        }
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("..")) {
            throw invalid(harnessId, "subPath must be a relative path without traversal");
        }
        return path;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Map<String, Object> value, String key, UUID harnessId) {
        Object raw = value.get(key);
        if (!(raw instanceof Map<?, ?> map)) {
            throw invalid(harnessId, key + " must be an object");
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String stringKey)) {
                throw invalid(harnessId, key + " keys must be strings");
            }
            copy.put(stringKey, entry.getValue());
        }
        return copy;
    }

    private IllegalStateException invalid(UUID harnessId, String reason) {
        return new IllegalStateException(
                "Invalid workspaceSpec for harness " + harnessId + ": " + reason);
    }
}
