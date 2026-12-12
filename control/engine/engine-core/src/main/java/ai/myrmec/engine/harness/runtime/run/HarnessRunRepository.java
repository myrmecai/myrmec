// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface HarnessRunRepository extends JpaRepository<HarnessRun, UUID> {

    /** Lock the run while host-init retry state is advanced. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT h FROM HarnessRun h WHERE h.id = :id")
    Optional<HarnessRun> findWithLockById(@Param("id") UUID id);

    /** The run-scoped turn counter (the last issued turn number). */
    @Query("SELECT h.messageSequenceNo FROM HarnessRun h WHERE h.id = :id")
    Optional<Long> findMessageSequenceNoById(@Param("id") UUID id);

    /**
     * Atomically mint the next run-scoped turn number. A single bulk
     * UPDATE increments the counter and returns the NEW value — two
     * concurrent dispatches can never observe the same turn (the old
     * read-modify-write default method was not atomic: @Lock on a
     * default method is silently ignored by Spring Data).
     *
     * <p>Must run inside a transaction; callers read the new value via
     * {@link #findMessageSequenceNoById} or the returned row state.</p>
     */
    @Modifying
    @Transactional
    @Query("UPDATE HarnessRun h SET h.messageSequenceNo = h.messageSequenceNo + 1 WHERE h.id = :id")
    int incrementMessageSequenceNo(@Param("id") UUID id);
}