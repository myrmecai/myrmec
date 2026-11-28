package ai.myrmec.engine.harness.runtime.run;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface HarnessRunRepository extends JpaRepository<HarnessRun, UUID> {

}
