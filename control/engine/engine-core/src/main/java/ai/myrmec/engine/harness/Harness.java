package ai.myrmec.engine.harness;

import ai.myrmec.engine._system.common.JsonMapConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "harness")
@Getter
@Setter
@NoArgsConstructor
public class Harness {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_type", nullable = false, length = 20)
    private String ownerType;

    @Convert(converter = JsonMapConverter.class)
    @Column(name = "workspace_spec_json", columnDefinition = "text")
    private Map<String, Object> workspaceSpec;

    @Convert(converter = JsonMapConverter.class)
    @Column(name = "policy_spec_json", columnDefinition = "text")
    private Map<String, Object> policySpec;
}