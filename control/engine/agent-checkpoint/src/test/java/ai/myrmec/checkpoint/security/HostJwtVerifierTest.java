// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.security; import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy; import io.jsonwebtoken.Jwts; import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets; import java.time.Instant; import java.util.Date; import java.util.UUID;
import javax.crypto.SecretKey; import org.junit.jupiter.api.Test; import org.springframework.mock.env.MockEnvironment;
class HostJwtVerifierTest {     private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final UUID HOST_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static HostJwtVerifier verifier() {         MockEnvironment environment = new MockEnvironment();
        environment.setProperty("jwt.secret", SECRET);
        environment.setProperty("myrmec.auth.issuer", "https://myrmec.ai/engine");
        return new HostJwtVerifier(environment);     }
    private static String token(String type, String principal, UUID subject, String issuer) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));         return Jwts.builder()
                .issuer(issuer)                 .subject(subject.toString())                 .claim("type", type)
                .claim("principal", principal)                 .issuedAt(Date.from(Instant.now().minusSeconds(10)))
                .expiration(Date.from(Instant.now().plusSeconds(60)))                 .signWith(key)                 .compact();     }
    @Test     void verifiesHostAccessTokenAndReturnsSubject() {
        String jwt = token("access", "AGENT_HOST", HOST_ID, "https://myrmec.ai/engine");
        assertThat(verifier().verify("Bearer " + jwt)).isEqualTo(HOST_ID);     }     @Test
    void rejectsMalformedRefreshUserWrongIssuerAndWrongSignatureWithoutSecrets() {         HostJwtVerifier verifier = verifier();
        String refresh = token("refresh", "AGENT_HOST", HOST_ID, "https://myrmec.ai/engine");
        String user = token("access", "USER", HOST_ID, "https://myrmec.ai/engine");
        String wrongIssuer = token("access", "AGENT_HOST", HOST_ID, "https://other.example");
        String badSignature = Jwts.builder()
                .issuer("https://myrmec.ai/engine")
                .subject(HOST_ID.toString())                 .claim("type", "access")                 .claim("principal", "AGENT_HOST")
                .signWith(Keys.hmacShaKeyFor(                         "abcdef0123456789abcdef0123456789".getBytes(StandardCharsets.UTF_8)))
                .compact();         assertThatThrownBy(() -> verifier.verify(null))
                .isInstanceOf(CheckpointAuthException.class)                 .hasMessage("Missing Bearer HOST_JWT");
        assertThatThrownBy(() -> verifier.verify("Basic abc"))                 .isInstanceOf(CheckpointAuthException.class)
                .hasMessage("Missing Bearer HOST_JWT");         assertThatThrownBy(() -> verifier.verify("Bearer " + refresh))
                .isInstanceOf(CheckpointAuthException.class)                 .hasMessage("Invalid HOST_JWT");
        assertThatThrownBy(() -> verifier.verify("Bearer " + user))                 .isInstanceOf(CheckpointAuthException.class)
                .hasMessage("Invalid HOST_JWT");         assertThatThrownBy(() -> verifier.verify("Bearer " + wrongIssuer))
                .isInstanceOf(CheckpointAuthException.class)                 .hasMessage("Invalid HOST_JWT");
        assertThatThrownBy(() -> verifier.verify("Bearer " + badSignature))                 .isInstanceOf(CheckpointAuthException.class)
                .hasMessage("Invalid HOST_JWT")                 .hasMessageNotContaining(SECRET)
                .hasMessageNotContaining(badSignature);     } }
