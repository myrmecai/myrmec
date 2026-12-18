// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers.runtime;

import ai.myrmec.engine.harness.runtime.messages.LargeMessagePersistService;
import ai.myrmec.engine.harness.runtime.messages.dto.LargeMessageResponse;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/agent/sessions/{sessionId}/messages")
@RequiredArgsConstructor
public class AgentLargeMessageController {

    private final LargeMessagePersistService service;

    @PostMapping(
            path = "/{messageId}/large",
            consumes = MediaType.TEXT_PLAIN_VALUE)
    @PreAuthorize("@sessionAccess.canServe(#sessionId, authentication)")
    public LargeMessageResponse upload(
            @PathVariable UUID sessionId,
            @PathVariable UUID messageId,
            @RequestHeader("X-Myrmec-Turn") long turn,
            @RequestBody byte[] body) {
        return new LargeMessageResponse(service.persist(sessionId, messageId, turn, body));
    }
}
