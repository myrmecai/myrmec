// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.agent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CapabilityGroupRepository extends JpaRepository<CapabilityGroup, String> {

    /** Direct child nodes of a parent group (null parentId = domain roots). */
    List<CapabilityGroup> findByParentId(String parentId);
}
