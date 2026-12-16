package ai.myrmec.engine.harness;

import ai.myrmec.engine.agent.AgentProfileVersion;
import ai.myrmec.engine.agent.AgentProfileVersionService;
import ai.myrmec.engine._system.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lifecycle operations for a {@link Harness} and its agent bindings.
 *
 * <p>A harness is published exactly once. Publishing resolves each binding's
 * {@code agentProfileId} to its currently published {@link AgentProfileVersion}
 * and freezes it into {@code agentProfileVersionId}. Because there is no
 * re-publish, a binding that already has a pinned profile version indicates a
 * programming error and is rejected.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class HarnessService {

    private final HarnessRepository harnessRepository;
    private final HarnessAgentBindingRepository agentBindingRepository;
    private final AgentProfileVersionService agentProfileVersionService;

    /**
     * Freeze every agent binding of the harness to the currently published
     * version of its agent profile.
     *
     * @param harnessId the harness whose bindings are being published
     * @throws BadRequestException if any binding already has a pinned profile
     *                             version (re-publish is not supported)
     */
    @Transactional
    public Harness createHarness(UUID harnessId, String ownerType,
            Map<String, Object> workspaceSpec) {
        Harness harness = harnessRepository.findById(harnessId).orElseGet(() -> {
            Harness created = new Harness();
            created.setId(harnessId);
            return created;
        });
        harness.setOwnerType(ownerType);
        harness.setWorkspaceSpec(workspaceSpec);
        Harness saved = harnessRepository.save(harness);
        log.info("Created harness {} for owner type {}", saved.getId(), ownerType);
        return saved;
    }

    @Transactional
    public Harness cloneHarness(UUID sourceHarnessId, UUID targetHarnessId, String ownerType) {
        Harness source = harnessRepository.findById(sourceHarnessId).orElse(null);
        Harness target = createHarness(targetHarnessId, ownerType,
                source == null ? null : source.getWorkspaceSpec());
        if (source != null) {
            target.setPolicySpec(source.getPolicySpec());
            target = harnessRepository.save(target);
        }
        return target;
    }

    @Transactional
    public void stampAgentProfileVersions(UUID harnessId) {
        List<HarnessAgentBinding> bindings = agentBindingRepository.findByHarnessId(harnessId);
        for (HarnessAgentBinding binding : bindings) {
            if (binding.getAgentProfileVersionId() != null) {
                throw new BadRequestException(
                        "Harness agent binding " + binding.getId() + " already has a pinned profile version" +
                        " (agent alias '" + binding.getAgentAlias() + "'). Re-publishing a harness is not supported.");
            }
            AgentProfileVersion published =
                    agentProfileVersionService.requirePublished(binding.getAgentProfileId());
            binding.setAgentProfileVersionId(published.getId());
            agentBindingRepository.save(binding);
        }
        log.info("Stamped agent profile versions for harness {}", harnessId);
    }
}
