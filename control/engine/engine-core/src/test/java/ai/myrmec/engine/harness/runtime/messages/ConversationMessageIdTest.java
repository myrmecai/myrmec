// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.messages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Persistable;

class ConversationMessageIdTest {

    @Test
    void supportsSdkSuppliedIdsAndGeneratesMissingIdsOnPrePersist() {
        UUID supplied = UUID.randomUUID();
        ConversationMessage suppliedMessage = new ConversationMessage();
        assertTrue(suppliedMessage instanceof Persistable);
        assertTrue(suppliedMessage.isNew());
        suppliedMessage.setId(supplied);
        suppliedMessage.setContent("large assistant text");
        suppliedMessage.setContentSizeBytes(20);
        suppliedMessage.setRole(ConversationMessage.Role.PENDING);
        suppliedMessage.onCreate();

        assertEquals(supplied, suppliedMessage.getId());
        assertEquals(20, suppliedMessage.getContentSizeBytes());
        assertEquals(ConversationMessage.Role.PENDING, suppliedMessage.getRole());

        ConversationMessage generated = new ConversationMessage();
        generated.onCreate();
        generated.markNotNew();

        assertNotNull(generated.getId());
        assertFalse(generated.isNew());
    }
}
