// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.observability;

import ai.myrmec.checkpoint.security.CheckpointAuthException;
import ai.myrmec.checkpoint.security.CheckpointNotFoundException;
import ai.myrmec.checkpoint.validation.CheckpointValidationException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;

/** Process-local, low-cardinality checkpoint operation metrics. */
public final class CheckpointMetrics {

	private static final String BYTE_0_1K = "0-1KiB";
	private static final String BYTE_1_64K = "1-64KiB";
	private static final String BYTE_64K_1M = "64KiB-1MiB";
	private static final String BYTE_1M_PLUS = "1MiB+";
	private static final String DURATION_0_10 = "0-10ms";
	private static final String DURATION_10_100 = "10-100ms";
	private static final String DURATION_100_1S = "100ms-1s";
	private static final String DURATION_1S_PLUS = "1s+";

	private static final Map<Key, LongAdder> COUNTS = new ConcurrentHashMap<>();
	private static final LongAdder TOTAL_OPERATIONS = new LongAdder();
	private static final LongAdder TOTAL_BYTES = new LongAdder();
	private static final LongAdder TOTAL_DURATION_MS = new LongAdder();

	private CheckpointMetrics() {
	}

	public enum Operation {
		GET_TUPLE("getTuple"),
		LIST("list"),
		PUT("put"),
		PUT_WRITES("putWrites"),
		DELETE_THREAD("deleteThread");

		private final String label;

		Operation(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public enum StatusClass {
		SUCCESS("2xx"),
		CLIENT_ERROR("4xx"),
		SERVER_ERROR("5xx");

		private final String label;

		StatusClass(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public static <T> T observe(Operation operation, long bytes, Supplier<T> action) {
		long started = System.nanoTime();
		StatusClass status = StatusClass.SERVER_ERROR;
		try {
			T result = action.get();
			status = StatusClass.SUCCESS;
			return result;
		} catch (RuntimeException exception) {
			status = statusOf(exception);
			throw exception;
		} finally {
			long durationMs = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
			record(operation, status, bytes, durationMs);
		}
	}

	public static void record(Operation operation, StatusClass status, long bytes,
			long durationMs) {
		if (operation == null || status == null) {
			throw new IllegalArgumentException("Checkpoint metric dimensions are required");
		}
		if (bytes < 0 || durationMs < 0) {
			throw new IllegalArgumentException("Checkpoint metric measurements must be non-negative");
		}
		COUNTS.computeIfAbsent(
				new Key(operation.label(), status.label(), byteBucket(bytes),
						durationBucket(durationMs)),
				ignored -> new LongAdder()).increment();
		TOTAL_OPERATIONS.increment();
		TOTAL_BYTES.add(bytes);
		TOTAL_DURATION_MS.add(durationMs);
	}

	public static Snapshot snapshot() {
		Map<Key, Long> copy = new ConcurrentHashMap<>();
		COUNTS.forEach((key, value) -> copy.put(key, value.sum()));
		return new Snapshot(Map.copyOf(copy), TOTAL_OPERATIONS.sum(),
				TOTAL_BYTES.sum(), TOTAL_DURATION_MS.sum());
	}

	public static void reset() {
		COUNTS.clear();
		TOTAL_OPERATIONS.reset();
		TOTAL_BYTES.reset();
		TOTAL_DURATION_MS.reset();
	}

	private static StatusClass statusOf(RuntimeException exception) {
		if (exception instanceof CheckpointValidationException
				|| exception instanceof CheckpointAuthException
				|| exception instanceof CheckpointNotFoundException
				|| exception instanceof AccessDeniedException
				|| exception instanceof IllegalArgumentException) {
			return StatusClass.CLIENT_ERROR;
		}
		return StatusClass.SERVER_ERROR;
	}

	private static String byteBucket(long bytes) {
		if (bytes <= 1024L) return BYTE_0_1K;
		if (bytes <= 65_536L) return BYTE_1_64K;
		if (bytes <= 1_048_576L) return BYTE_64K_1M;
		return BYTE_1M_PLUS;
	}

	private static String durationBucket(long durationMs) {
		if (durationMs < 10L) return DURATION_0_10;
		if (durationMs < 100L) return DURATION_10_100;
		if (durationMs < 1_000L) return DURATION_100_1S;
		return DURATION_1S_PLUS;
	}

	private record Key(String operation, String status, String bytes, String duration) {
	}

	public static final class Snapshot {
		private final Map<Key, Long> counts;
		private final long totalOperations;
		private final long totalBytes;
		private final long totalDurationMs;

		private Snapshot(Map<Key, Long> counts, long totalOperations, long totalBytes,
				long totalDurationMs) {
			this.counts = counts;
			this.totalOperations = totalOperations;
			this.totalBytes = totalBytes;
			this.totalDurationMs = totalDurationMs;
		}

		public long count(String operation, String status) {
			long total = 0L;
			for (Map.Entry<Key, Long> entry : counts.entrySet()) {
				if (entry.getKey().operation().equals(operation)
						&& entry.getKey().status().equals(status)) {
					total += entry.getValue();
				}
			}
			return total;
		}

		public long count(String operation, String status, String bytes, String duration) {
			return counts.getOrDefault(new Key(operation, status, bytes, duration), 0L);
		}

		public long totalOperations() {
			return totalOperations;
		}

		public long totalBytes() {
			return totalBytes;
		}

		public long totalDurationMs() {
			return totalDurationMs;
		}
	}
}
