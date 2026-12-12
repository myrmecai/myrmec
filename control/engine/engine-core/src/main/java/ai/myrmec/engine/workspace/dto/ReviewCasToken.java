// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.workspace.dto;

public record ReviewCasToken(
        String path,
        String baseHash,
        String agentHash,
        String casToken) {}
