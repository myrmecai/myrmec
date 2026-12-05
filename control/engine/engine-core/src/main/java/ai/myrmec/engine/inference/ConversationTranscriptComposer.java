// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.inference;

import ai.myrmec.engine.harness.runtime.inference.InferenceMessage;
import ai.myrmec.engine.inference.InferenceRequestSpec.AttachmentDescriptor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Conversation transcript composer (Â§6.3).
 *
 * <p>Ports {@code assembleConversationMessages()} from
 * {@code agents/src/executor/ConversationDispatcher.ts} byte-for-byte:
 * <ul>
 *   <li>system message = profile.systemPrompt + pinnedFacts</li>
 *   <li>sliding-window history</li>
 *   <li>user message + attachment context</li>
 * </ul></p>
 */
@Slf4j
@Component
public class ConversationTranscriptComposer implements TranscriptComposer {

    @Override
    public List<InferenceMessage> compose(InferenceRequestSpec spec) {
        List<InferenceMessage> messages = new ArrayList<>();

        // System message: systemPrompt + pinnedFacts joined by \n\n, skip blanks
        String systemPrompt = spec.getConversationSystemPrompt();
        String pinnedFacts = spec.getPinnedFacts();
        StringBuilder system = new StringBuilder();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            system.append(systemPrompt);
        }
        if (pinnedFacts != null && !pinnedFacts.isBlank()) {
            if (system.length() > 0) system.append("\n\n");
            system.append(pinnedFacts);
        }
        if (system.length() > 0) {
            messages.add(new InferenceMessage("system", system.toString(), null, null));
        }

        // History entries
        if (spec.getHistory() != null) {
            for (InferenceRequestSpec.HistoryEntry entry : spec.getHistory()) {
                messages.add(new InferenceMessage(
                        normalizeRole(entry.role()),
                        entry.content(),
                        null,
                        null));
            }
        }

        // User message + attachment context
        String userMessage = spec.getUserMessage() != null ? spec.getUserMessage() : "";
        String attachmentContext = buildAttachmentContext(spec.getAttachments());
        String userContent = attachmentContext != null && !attachmentContext.isEmpty()
                ? userMessage + "\n\n" + attachmentContext
                : userMessage;
        if (!userContent.isEmpty()) {
            // V2 wire: images ride as base64 parts produced by the delivery
            // split on the 037 dispatch path. This legacy composer has no
            // bytes, so it emits no parts — the attachment context block
            // above already describes every file.
            messages.add(new InferenceMessage("user", userContent, null, null));
        }

        return messages;
    }

    /**
     * Render bound attachments into a text block appended to the user message.
     * Port of {@code buildAttachmentContext} from ConversationDispatcher.ts.
     */
    private String buildAttachmentContext(List<AttachmentDescriptor> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        List<String> blocks = new ArrayList<>();
        for (AttachmentDescriptor a : attachments) {
            if (a.inlineText() != null && !a.inlineText().isEmpty()) {
                blocks.add("--- Attached file: " + a.filename() + " (" + a.mediaType() + ") ---\n" + a.inlineText());
            } else if (a.image()) {
                blocks.add("--- Attached image: " + a.filename() + " (" + a.mediaType() + ", " + a.sizeBytes() + " bytes) ---");
            } else {
                blocks.add("--- Attached file: " + a.filename() + " (" + a.mediaType() + ", " + a.sizeBytes()
                        + " bytes; content not inlined, fetch by id " + a.id() + " if needed) ---");
            }
        }
        return String.join("\n\n", blocks);
    }

    private String normalizeRole(String role) {
        if ("user".equalsIgnoreCase(role) || "assistant".equalsIgnoreCase(role)
                || "system".equalsIgnoreCase(role) || "tool".equalsIgnoreCase(role)) {
            return role.toLowerCase();
        }
        return "user";
    }
}