// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CheckpointMetricsTest {

	@BeforeEach
	void reset() {
		CheckpointMetrics.reset();
	}

	@Test
	void recordsBoundedLowCardinalityOperationDimensions() {
		CheckpointMetrics.record(CheckpointMetrics.Operation.PUT,
				CheckpointMetrics.StatusClass.SUCCESS, 2048, 12);
		CheckpointMetrics.record(CheckpointMetrics.Operation.GET_TUPLE,
				CheckpointMetrics.StatusClass.CLIENT_ERROR, 0, 150);

		CheckpointMetrics.Snapshot snapshot = CheckpointMetrics.snapshot();
		assertThat(snapshot.count("put", "2xx", "1-64KiB", "10-100ms")).isEqualTo(1);
		assertThat(snapshot.count("getTuple", "4xx", "0-1KiB", "100ms-1s"))
				.isEqualTo(1);
		assertThat(snapshot.totalOperations()).isEqualTo(2);
		assertThat(snapshot.totalBytes()).isEqualTo(2048);
		assertThat(snapshot.totalDurationMs()).isEqualTo(162);
	}

	@Test
	void rejectsHighCardinalityOrInvalidInputs() {
		assertThatThrownBy(() -> CheckpointMetrics.record(
				CheckpointMetrics.Operation.PUT,
				CheckpointMetrics.StatusClass.SUCCESS, -1, 1))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> CheckpointMetrics.record(
				CheckpointMetrics.Operation.PUT,
				CheckpointMetrics.StatusClass.SUCCESS, 1, -1))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(CheckpointMetrics.snapshot().totalOperations()).isZero();
	}

	@Test
	void resetClearsAggregates() {
		CheckpointMetrics.record(CheckpointMetrics.Operation.DELETE_THREAD,
				CheckpointMetrics.StatusClass.SUCCESS, 10, 1);
		CheckpointMetrics.reset();
		assertThat(CheckpointMetrics.snapshot().totalOperations()).isZero();
	}
}
