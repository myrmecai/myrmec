// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.myrmec.engine._protocol.payload.SessionOpenPayload;
import ai.myrmec.engine.harness.Harness;
import ai.myrmec.engine.harness.HarnessRepository;
import ai.myrmec.engine.team.Team;
import ai.myrmec.engine.team.TeamRepository;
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
    @InjectMocks private SessionContextAssembler assembler;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(
                assembler, "harnessWorkspaceSpecResolver", new HarnessWorkspaceSpecResolver());
        ReflectionTestUtils.setField(assembler, "harnessRepository", harnessRepository);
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
}
