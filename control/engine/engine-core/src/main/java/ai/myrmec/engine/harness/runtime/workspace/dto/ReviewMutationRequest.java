// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.workspace.dto;

import java.util.List;
import java.util.UUID;

public record ReviewMutationRequest(
        UUID conversationId,
        List<ReviewCasToken> tokens) {}
