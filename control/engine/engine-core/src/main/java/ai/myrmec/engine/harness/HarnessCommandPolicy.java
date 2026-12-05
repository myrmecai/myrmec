// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.Entity;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.type.SqlTypes;
import org.hibernate.annotations.JdbcTypeCode;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The LLM-generated command policy for a harness — one denormalized row
 * holding the union of every bound agent profile's translated
 * {@code CommandPolicy}. The engine stores and forwards it; the Agent SDK
 * enforces it per-session.
 *
 * <p>{@code policy} is a JSON object keyed by the camelCase wire names
 * ({@code allowedPathsGlob}, {@code deniedPathsGlob},
 * {@code autoApproveCommandRegex}, {@code alwaysBlockCommandRegex}), each an
 * array of strings.</p>
 */
@Entity
@Table(name = "harness_command_policy")
@Getter
@Setter
@NoArgsConstructor
public class HarnessCommandPolicy {

    @Id
    @Column(name = "harness_id", nullable = false, updatable = false)
    private UUID harnessId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "policy", columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> policy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
