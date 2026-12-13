// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceQueryService;
import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken;
import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewMutationRequest;
import ai.myrmec.engine.mywork.MyWorkService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class MyWorkReviewControllerTest {

    @Test
    void reviewEndpointsReturnAcceptedWithRequestId() {
        WorkspaceQueryService query = mock(WorkspaceQueryService.class);
        MyWorkController controller = new MyWorkController(
                mock(MyWorkService.class), query, mock(WorkspaceContentService.class));
        UUID conv = UUID.randomUUID();
        UUID listId = UUID.randomUUID();
        UUID applyId = UUID.randomUUID();
        when(query.requestReviewList(eq(conv))).thenReturn(listId);
        when(query.requestApply(eq(conv), eq(List.of(
                new ReviewCasToken("a.ts", "base", "agent", "a.ts:base:agent")))))
                .thenReturn(applyId);

        ResponseEntity<Map<String, Object>> list = controller.workspaceReviewList(conv);
        assertEquals(202, list.getStatusCode().value());
        assertEquals(listId.toString(), list.getBody().get("requestId"));

        ResponseEntity<Map<String, Object>> apply = controller.workspaceReviewApply(
                new ReviewMutationRequest(conv, List.of(
                        new ReviewCasToken("a.ts", "base", "agent", "a.ts:base:agent"))));
        assertEquals(202, apply.getStatusCode().value());
        assertEquals(applyId.toString(), apply.getBody().get("requestId"));
    }
}
