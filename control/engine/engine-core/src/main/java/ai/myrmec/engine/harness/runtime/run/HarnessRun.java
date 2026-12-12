// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import ai.myrmec.engine._system.common.JsonListConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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

	/** Host-init attempts in the current explicit start cycle. */
	@Column(name = "init_attempt_count", nullable = false)
	private int initAttemptCount;

	/** AgentHost ids already tried in the current start cycle. */
	@Convert(converter = JsonListConverter.class)
	@Column(name = "init_tried_host_ids", columnDefinition = "text")
	private List<String> initTriedHostIds;

	/** Operational freshness marker for host-init retry state. */
	@Column(name = "init_attempt_updated_at")
	private Instant initAttemptUpdatedAt;

}