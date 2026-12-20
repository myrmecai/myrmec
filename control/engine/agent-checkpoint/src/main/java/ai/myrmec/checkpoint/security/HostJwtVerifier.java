// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.security; import io.jsonwebtoken.Claims; import io.jsonwebtoken.JwtException; import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys; import java.nio.charset.StandardCharsets; import java.util.UUID; import javax.crypto.SecretKey;
import org.springframework.core.env.Environment; public class HostJwtVerifier {
    public static final String DEFAULT_ISSUER = "https://myrmec.ai/engine";
    private final SecretKey secretKey;     private final String issuer;     public HostJwtVerifier(Environment environment) {
        String secret = environment.getProperty("jwt.secret");         if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("jwt.secret is required");         }         this.secretKey = Keys.hmacShaKeyFor(
                secret.getBytes(StandardCharsets.UTF_8));         this.issuer = environment.getProperty(
                "myrmec.auth.issuer", DEFAULT_ISSUER);     }     public UUID verify(String authorizationHeader) {
        if (authorizationHeader == null                 || !authorizationHeader.startsWith("Bearer ")) {
            throw new CheckpointAuthException("Missing Bearer HOST_JWT");         }
        String token = authorizationHeader.substring("Bearer ".length());         if (token.isBlank()) {
            throw new CheckpointAuthException("Missing Bearer HOST_JWT");         }         try {             Claims claims = Jwts.parser()
                    .verifyWith(secretKey)                     .requireIssuer(issuer)                     .build()
                    .parseSignedClaims(token)                     .getPayload();
            if (!"access".equals(claims.get("type", String.class))                     || !"AGENT_HOST".equals(
                            claims.get("principal", String.class))) {                 throw invalid();             }
            return UUID.fromString(claims.getSubject());         } catch (CheckpointAuthException exception) {             throw exception;
        } catch (JwtException | IllegalArgumentException ignored) {             throw new CheckpointAuthException("Invalid HOST_JWT");
        }     }     private CheckpointAuthException invalid() {         return new CheckpointAuthException("Invalid HOST_JWT");     } }
