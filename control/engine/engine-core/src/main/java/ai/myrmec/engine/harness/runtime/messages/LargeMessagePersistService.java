// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.messages;

import ai.myrmec.engine._system.exception.BadRequestException;
import ai.myrmec.engine.agent.AgentHostInstance;
import ai.myrmec.engine.agent.AgentHostInstanceRepository;
import ai.myrmec.engine.conversation.ConversationService;
import ai.myrmec.engine.harness.runtime.session.Session;
import ai.myrmec.engine.harness.runtime.session.SessionRepository;
import ai.myrmec.engine.security.scan.SecretLeakService;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LargeMessagePersistService {

    private final ConversationService conversations;
    private final SessionRepository sessions;
    private final AgentHostInstanceRepository instances;
    private final SecretLeakService secrets;
    private final long maxContentBytes;

    public LargeMessagePersistService(
            ConversationService conversations,
            SessionRepository sessions,
            AgentHostInstanceRepository instances,
            SecretLeakService secrets,
            @Value("${myrmec.message.max-content-bytes:10485760}") long maxContentBytes) {
        this.conversations = conversations;
        this.sessions = sessions;
        this.instances = instances;
        this.secrets = secrets;
        this.maxContentBytes = maxContentBytes;
    }

    @Transactional
    public UUID persist(UUID sessionId, UUID messageId, long turn, byte[] body) {
        if (body == null || body.length > maxContentBytes) {
            throw new BadRequestException("Invalid large message content");
        }
        Session session = sessions.findByIdAndStatus(sessionId, "ACTIVE")
                .orElseThrow(() -> new BadRequestException("Session is not active"));
        if (!"CONVERSATION".equals(session.getServiceType())) {
            throw new BadRequestException("Session is not a conversation session");
        }
        String content = new String(body, StandardCharsets.UTF_8);
        SecretLeakService.Result scan = secrets.inspectOutbound(
                content, session.getRefId(), messageId);
        if (scan.isBlocked() || scan.getText() == null) {
            throw new BadRequestException("Large message content blocked by policy");
        }
        UUID agentId = agentIdOfSession(session);
        ConversationMessage saved = conversations.appendPendingAssistantMessage(
                messageId, session.getRefId(), sessionId, agentId, scan.getText());
        return saved.getId();
    }

    private UUID agentIdOfSession(Session session) {
        if (session.getHostInstanceId() == null) {
            return null;
        }
        return instances.findById(session.getHostInstanceId())
                .map(AgentHostInstance::getAgentHostId)
                .orElse(null);
    }
}
