package ai.myrmec.engine.harness.runtime.run;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "harness_run")
@Getter
@Setter
@NoArgsConstructor
public class HarnessRun {
	@Id
	private UUID id;
	@Column(name = "harness_id", nullable = false)
	private UUID harnessId;
	@Column(name = "service_type", nullable = false, length = 20)
	private String serviceType;
	@Column(name = "team_id", nullable = false)
	private UUID teamId;
	@Column(name = "current_session_id")
	private UUID currentSessionId;

	/**
	 * Serialized {@link ai.myrmec.engine._protocol.payload.SessionOpenPayload}
	 * snapshot built at run-creation time (host-independent context: profile,
	 * workspace, policy, task). The per-instance pieces (channel offer,
	 * sealed credentials, sessionId) are attached later on {@code session.accept}.
	 */
	@Column(name = "initial_payload_json", columnDefinition = "text")
	private String initialPayloadJson;
	
	@Column(name = "message_sequence_no")
	private long messageSequenceNo;

}