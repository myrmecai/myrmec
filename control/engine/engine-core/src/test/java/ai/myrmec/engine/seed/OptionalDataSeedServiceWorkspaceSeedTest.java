// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.secret.CredentialType;
import ai.myrmec.engine.secret.Secret;
import ai.myrmec.engine.secret.SecretBackend;
import ai.myrmec.engine.secret.SecretPayload;
import ai.myrmec.engine.secret.SecretRepository;
import ai.myrmec.engine.secret.SecretService;
import ai.myrmec.engine.secret.dto.CreateSecretRequest;
import ai.myrmec.engine.secret.dto.SecretResponse;
import ai.myrmec.engine.secret.dto.UpdateSecretRequest;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;

@ExtendWith(MockitoExtension.class)
class OptionalDataSeedServiceWorkspaceSeedTest {

    @Mock private Environment environment;
    @Mock private SecretRepository secretRepository;
    @Mock private SecretService secretService;
    @InjectMocks private OptionalDataSeedService service;

    @Test
    void blankTokenReturnsNullAndDoesNotTouchSecrets() {
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("  ");

        UUID result = service.seedWorkspaceCredential();

        assertThat(result).isNull();
        verifyNoInteractions(secretRepository, secretService);
    }

    @Test
    void createsGlobalBearerSecretFromEnv() {
        UUID id = UUID.randomUUID();
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("test-token");
        when(secretRepository.findGlobalByName("workspace-repo-token")).thenReturn(Optional.empty());
        when(secretService.createGlobal(any(CreateSecretRequest.class), isNull()))
                .thenReturn(response(id));

        UUID result = service.seedWorkspaceCredential();

        assertThat(result).isEqualTo(id);
        ArgumentCaptor<CreateSecretRequest> captor = ArgumentCaptor.forClass(CreateSecretRequest.class);
        verify(secretService).createGlobal(captor.capture(), isNull());
        assertThat(captor.getValue().type()).isEqualTo(CredentialType.BEARER_TOKEN);
        assertThat(captor.getValue().payload()).isInstanceOf(SecretPayload.BearerToken.class);
    }

    @Test
    void updatesExistingBearerSecretFromEnv() {
        UUID id = UUID.randomUUID();
        Secret existing = new Secret();
        existing.setId(id);
        existing.setType(CredentialType.BEARER_TOKEN);
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("test-token");
        when(secretRepository.findGlobalByName("workspace-repo-token")).thenReturn(Optional.of(existing));
        when(secretService.update(eq(id), any(UpdateSecretRequest.class))).thenReturn(response(id));

        UUID result = service.seedWorkspaceCredential();

        assertThat(result).isEqualTo(id);
        ArgumentCaptor<UpdateSecretRequest> captor = ArgumentCaptor.forClass(UpdateSecretRequest.class);
        verify(secretService).update(eq(id), captor.capture());
        assertThat(captor.getValue().payload()).isEqualTo(new SecretPayload.BearerToken("test-token"));
    }

    @Test
    void wrongExistingSecretTypeFailsStartup() {
        Secret existing = new Secret();
        existing.setId(UUID.randomUUID());
        existing.setType(CredentialType.API_KEY);
        when(environment.getProperty("MYRMEC_TEST_WORKSPACE_TOKEN")).thenReturn("test-token");
        when(secretRepository.findGlobalByName("workspace-repo-token")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.seedWorkspaceCredential())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must be BEARER_TOKEN")
                .hasMessageNotContaining("test-token");
    }

    private SecretResponse response(UUID id) {
        Instant now = Instant.now();
        return new SecretResponse(
                id,
                "workspace-repo-token",
                CredentialType.BEARER_TOKEN,
                "GLOBAL",
                SecretBackend.LOCAL,
                null,
                null,
                null,
                null,
                now,
                now);
    }
}
