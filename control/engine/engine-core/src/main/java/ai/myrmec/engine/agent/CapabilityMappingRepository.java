// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.agent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CapabilityMappingRepository
        extends JpaRepository<CapabilityMapping, CapabilityMappingId> {

    /** The capability keys directly mapped to a single group node. */
    @Query("SELECT m.id.capabilityKey FROM CapabilityMapping m WHERE m.id.capabilityGroupId = :groupId")
    List<String> findCapabilityKeysByGroupId(@Param("groupId") String groupId);
}
