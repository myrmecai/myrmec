// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.SessionCredential;
import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.inference.security.CredentialEnvelopeService;
import ai.myrmec.engine.inference.security.SecureEnvelope;
import ai.myrmec.engine.secret.SecretPayload;
import ai.myrmec.engine.secret.SecretResolverService;
import ai.myrmec.engine.team.Team;
import ai.myrmec.engine.team.TeamRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class SessionContextAssemblerWorkspaceTest {

    @Mock private TeamRepository teamRepository;
    @Mock private HarnessRepository harnessRepository;
    @Mock private CredentialEnvelopeService credentialEnvelopeService;
    @Mock private SecretResolverService secretResolverService;
    @InjectMocks private SessionContextAssembler assembler;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(
                assembler, "harnessWorkspaceSpecResolver", new HarnessWorkspaceSpecResolver());
        ReflectionTestUtils.setField(assembler, "harnessRepository", harnessRepository);
        ReflectionTestUtils.setField(
                assembler, "credentialEnvelopeService", credentialEnvelopeService);
        ReflectionTestUtils.setField(
                assembler, "secretResolverService", secretResolverService);
    }

    @Test
    void teamGitWorkspaceUsesNullRuntimeCommitAndTargetBranch() {
        UUID teamId = UUID.randomUUID();
        Team team = new Team();
        team.setWorkspaceRepoUrl("https://example.com/acme/repo.git");
        team.setWorkspaceRepoBranch("develop");
        team.setWorkspaceCredentialSecretId(null);
        when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspaceFromTeam", teamId);

        assertThat(workspace.kind()).isEqualTo("git");
        assertThat(workspace.source().repoUrl()).isEqualTo("https://example.com/acme/repo.git");
        assertThat(workspace.source().sourceBranch()).isEqualTo("develop");
        assertThat(workspace.source().sourceBaseCommit()).isNull();
        assertThat(workspace.source().targetBranch()).isNull();
        assertThat(workspace.source().credentialRef()).isNull();
    }

    @Test
    void missingRepoUrlProducesNoneWorkspace() {
        UUID teamId = UUID.randomUUID();
        Team team = new Team();
        team.setWorkspaceRepoUrl(null);
        when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspaceFromTeam", teamId);

        assertThat(workspace.kind()).isEqualTo("none");
        assertThat(workspace.source()).isNull();
    }

    @Test
    void harnessLocalSpecOverridesTeamGitWithoutReadingTeam() {
        UUID harnessId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setWorkspaceSpec(Map.of("kind", "local"));
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", harnessId, teamId);

        assertThat(workspace.kind()).isEqualTo("local");
        verify(teamRepository, never()).findById(teamId);
    }

    @Test
    void nullHarnessSpecFallsBackToTeamGit() {
        UUID harnessId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setWorkspaceSpec(null);
        Team team = new Team();
        team.setWorkspaceRepoUrl("https://example.com/acme/repo.git");
        team.setWorkspaceRepoBranch("develop");
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));
        when(teamRepository.findById(teamId)).thenReturn(Optional.of(team));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", harnessId, teamId);

        assertThat(workspace.kind()).isEqualTo("git");
        assertThat(workspace.source().sourceBranch()).isEqualTo("develop");
    }

    @Test
    void explicitNoneHarnessSpecOverridesTeamGit() {
        UUID harnessId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        Harness harness = new Harness();
        harness.setId(harnessId);
        harness.setWorkspaceSpec(Map.of("kind", "none"));
        when(harnessRepository.findById(harnessId)).thenReturn(Optional.of(harness));

        SessionOpenPayload.Workspace workspace =
                ReflectionTestUtils.invokeMethod(assembler, "resolveWorkspace", harnessId, teamId);

        assertThat(workspace.kind()).isEqualTo("none");
        verify(teamRepository, never()).findById(teamId);
    }

    @Test
    void localWorkspaceDoesNotResolveOrSealTeamToken() {
        Session session = new Session();
        session.setId(UUID.randomUUID());
        session.setTeamId(UUID.randomUUID());
        AgentHostInstance instance = new AgentHostInstance();
        ReflectionTestUtils.setField(instance, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(instance, "agentHostId", UUID.randomUUID());
        SessionOpenPayload.Workspace local =
                new SessionOpenPayload.Workspace("local", null, null, null, null);

        List<SessionCredential> credentials = ReflectionTestUtils.invokeMethod(
                assembler, "sealCredentials", session, instance, Map.of(), local);

        assertThat(credentials).isEmpty();
        verify(teamRepository, never()).findById(session.getTeamId());
    }

    @Test
    void gitWorkspaceWithCredentialRefSealsTeamToken() {
        Session session = new Session();
        session.setId(UUID.randomUUID());
        session.setTeamId(UUID.randomUUID());
        AgentHostInstance instance = new AgentHostInstance();
        ReflectionTestUtils.setField(instance, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(instance, "agentHostId", UUID.randomUUID());
        SessionOpenPayload.Workspace.GitSource source =
                new SessionOpenPayload.Workspace.GitSource(
                        "https://example.invalid/repo.git", "main", null, null, "repo-token");
        SessionOpenPayload.Workspace git =
                new SessionOpenPayload.Workspace("git", source, null, null, null);
        Team team = new Team();
        team.setWorkspaceCredentialSecretId(UUID.randomUUID());
        SecretPayload payload = new SecretPayload.BearerToken("token-value");
        when(teamRepository.findById(session.getTeamId())).thenReturn(Optional.of(team));
        when(secretResolverService.resolve(team.getWorkspaceCredentialSecretId(), session.getTeamId()))
                .thenReturn(payload);
        when(credentialEnvelopeService.buildEnvelope(
                instance.getId(), instance.getAgentHostId(), session.getId(),
                "WORKSPACE_TOKEN", "token-value"))
                .thenReturn(mock(SecureEnvelope.class));

        List<SessionCredential> credentials = ReflectionTestUtils.invokeMethod(
                assembler, "sealCredentials", session, instance, Map.of(), git);

        assertThat(credentials).singleElement()
                .satisfies(credential -> {
                    assertThat(credential.credentialRef()).isEqualTo("repo-token");
                    assertThat(credential.purpose()).isEqualTo("WORKSPACE_TOKEN");
                });
    }
}
