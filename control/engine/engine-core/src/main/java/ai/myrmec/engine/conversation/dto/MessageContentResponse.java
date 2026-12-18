// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.conversation.dto;

import java.util.UUID;

/** Full content for a large message descriptor. */
public record MessageContentResponse(UUID messageId, String content) {}
