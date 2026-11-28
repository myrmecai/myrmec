package ai.myrmec.engine.harness.runtime.context;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ai.myrmec.engine.agent.AgentProfileVersionRepository;
import ai.myrmec.engine.conversation.Conversation;
import ai.myrmec.engine.harness.AgentRoleType;
import ai.myrmec.engine.harness.HarnessAgentBinding;
import ai.myrmec.engine.harness.HarnessAgentBindingRepository;
import ai.myrmec.engine.model.ModelService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
@RequiredArgsConstructor
public class HarnessRunContextService {
    private final HarnessAgentBindingRepository harnessAgentBindingRepository;
	private final AgentProfileVersionRepository agentProfileVersionRepository;
	private final ModelService modelService;

	/**
     * Per-turn context-window read-model (UC-013 header "context bagel").
     *
     * <p>{@code contextTokens} is the token count of the conversation's latest
     * ASSISTANT turn — an approximation of the current context size, since the
     * engine does not yet persist per-turn prompt-token usage separately.
     * {@code maxContextTokens} is the serving model's declared context-window
     * ceiling.</p>
     */
    @Transactional(readOnly = true)
    public HarnessRunContextResponse context(UUID harnessRunId) {
    	return new HarnessRunContextResponse(0, 0);
    	//TODO: FixIt
    	/*
        Conversation conversation = findById(conversationId);

        // Primary source: the live context size tracked from MODEL_USAGE
        // events. Fall back to the latest ASSISTANT turn's token count when
        // the conversation predates context-token tracking.
        Integer contextTokens = conversation.getContextTokens();
        if (contextTokens == null) {
            List<ConversationMessage> all = messageRepository
                    .findByConversationIdOrderBySequenceNoAsc(conversationId);
            for (int i = all.size() - 1; i >= 0; i--) {
                ConversationMessage m = all.get(i);
                if (m.getRole() == ConversationMessage.Role.ASSISTANT && m.getTokenCount() != null) {
                    contextTokens = m.getTokenCount();
                    break;
                }
            }
        }

        Integer maxContextTokens = resolveContextWindow(conversation);

        return ai.myrmec.engine.conversation.dto.HarnessRunContextResponse
                .of(contextTokens, maxContextTokens);
                */
    }

    /**
     * The serving model's context-window ceiling, or null when the assistant's
     * PRIMARY binding has no published profile version / model, or the model
     * declares no window. Never throws — a lookup failure must not block the
     * context read.
     */
    private Integer resolveContextWindow(Conversation conversation) {
        try {
            UUID assistantVersionId = conversation.getAssistantVersionId();
            if (assistantVersionId == null) {
                return null;
            }
            return harnessAgentBindingRepository
                    .findByHarnessIdAndRoleType(assistantVersionId,
                            AgentRoleType.PRIMARY)
                    .stream().findFirst()
                    .map(HarnessAgentBinding::getAgentProfileVersionId)
                    .flatMap(agentProfileVersionRepository::findById)
                    .map(ai.myrmec.engine.agent.AgentProfileVersion::getDefaultModel)
                    .map(modelService::findByCode)
                    .map(ai.myrmec.engine.model.Model::getContextWindowTokens)
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }
}
