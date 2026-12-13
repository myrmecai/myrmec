package ai.myrmec.engine._controllers;

import ai.myrmec.engine._system.security.CurrentUser;
import ai.myrmec.engine.mywork.dto.MyApprovalRow;
import ai.myrmec.engine.mywork.dto.MyArchivedRow;
import ai.myrmec.engine.mywork.dto.MyAssistantRow;
import ai.myrmec.engine.mywork.MyWorkService;
import ai.myrmec.engine.mywork.dto.AssistantTreeNode;
import ai.myrmec.engine.mywork.dto.MyContinueRow;
import ai.myrmec.engine.mywork.dto.MyWorkSummaryResponse;
import ai.myrmec.engine.mywork.dto.MyWorkflowRow;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentDownload;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceContentService;
import ai.myrmec.engine.harness.runtime.workspace.WorkspaceQueryService;
import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewCasToken;
import ai.myrmec.engine.harness.runtime.workspace.dto.ReviewMutationRequest;
import ai.myrmec.engine.workflow.WorkflowStatus;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only REST surface behind the unified "My Work" landing page (UC-013).
 *
 * <p>Every endpoint is a personal cross-Team roll-up scoped to the caller's
 * VIEW-able projects (resolved inside {@link MyWorkService}), optionally
 * narrowed by the {@code teamIds} chip filter. There are no mutations here:
 * the Approvals and Archived tabs drive their actions through the existing
 * per-resource write endpoints, so authorization lives in exactly one place per
 * mutation. The {@code /api/v1/**} security rule already requires an
 * authenticated principal; an AGENT principal simply resolves to an empty scope.</p>
 */
@RestController
@RequestMapping("/api/v1/my-work")
@RequiredArgsConstructor
@Tag(name = "My Work", description = "Personal cross-Team landing surface (UC-013)")
public class MyWorkController {

    private final MyWorkService myWorkService;
    private final WorkspaceQueryService workspaceQueryService;
    private final WorkspaceContentService workspaceContentService;

    @GetMapping("/summary")
    @Operation(summary = "Counters + first-run hints for every My Work tab")
    public MyWorkSummaryResponse summary(
            Authentication authentication,
            @RequestParam(required = false) List<UUID> teamIds) {
        return myWorkService.summary(authentication, teamIds);
    }

    @GetMapping("/workflows")
    @Operation(summary = "My Work Workflows tab — non-archived workflow definitions with live execution rollup")
    public List<MyWorkflowRow> workflows(
            Authentication authentication,
            @RequestParam(required = false) List<UUID> teamIds,
            @RequestParam(required = false) WorkflowStatus status,
            @RequestParam(required = false) String q) {
        return myWorkService.workflows(authentication, teamIds, status, q);
    }

    @GetMapping("/conversations")
    @Operation(summary = "My Work Conversations tab — active assistants with live session rollup")
    public List<MyAssistantRow> conversations(
            Authentication authentication,
            @RequestParam(required = false) List<UUID> teamIds,
            @RequestParam(required = false) String q) {
        return myWorkService.conversations(authentication, teamIds, q);
    }

    @GetMapping("/conversations/tree")
    @Operation(summary = "My Work Assistants-section tree — assistants with the caller's own conversations nested")
    public List<AssistantTreeNode> conversationTree(
            Authentication authentication,
            @RequestParam(required = false) List<UUID> teamIds) {
        return myWorkService.conversationTree(authentication, teamIds);
    }

    @GetMapping("/conversations/continue")
    @Operation(summary = "My Work Continue rail — the caller's own recently-active sessions")
    public List<MyContinueRow> continueRail(
            Authentication authentication,
            @CurrentUser UUID userId,
            @RequestParam(required = false) List<UUID> teamIds,
            @RequestParam(defaultValue = "5") int limit) {
        return myWorkService.continueRail(authentication, userId, teamIds, limit);
    }

    @GetMapping("/approvals")
    @Operation(summary = "My Work Approvals tab — pending human decisions across the caller's scope")
    public List<MyApprovalRow> approvals(
            Authentication authentication,
            @RequestParam(required = false) List<UUID> teamIds,
            @RequestParam(required = false) String q) {
        return myWorkService.approvals(authentication, teamIds, q);
    }

    @GetMapping("/archived")
    @Operation(summary = "My Work Archived tab — archived service definitions across the caller's scope")
    public List<MyArchivedRow> archived(
            Authentication authentication,
            @RequestParam(required = false) List<UUID> teamIds,
            @RequestParam(required = false) MyArchivedRow.Type type,
            @RequestParam(required = false) String q) {
        return myWorkService.archived(authentication, teamIds, type, q);
    }

    /**
     * Pull a shallow workspace tree. Returns 202 immediately; the SDK's
     * interaction.response is broadcast to SSE as worktree.tree / worktree.error,
     * correlated by the returned requestId.
     */
    @GetMapping("/workspace")
    @Operation(summary = "Request a workspace tree page (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceTree(
            @RequestParam UUID conversationId,
            @RequestParam(defaultValue = "") String parent,
            @RequestParam(defaultValue = "1") int depth,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        UUID requestId = workspaceQueryService.requestTree(conversationId, parent, depth, limit, cursor);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    /** Pull a workspace text-search result set (result arrives over SSE). */
    @GetMapping("/workspace/search")
    @Operation(summary = "Request a workspace search (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceSearch(
            @RequestParam UUID conversationId,
            @RequestParam String q,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        UUID requestId = workspaceQueryService.requestSearch(conversationId, q, limit, cursor);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    /** Pull a bounded workspace file-content snapshot (result arrives over SSE). */
    @GetMapping("/workspace/file")
    @Operation(summary = "Request workspace file content (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceFile(
            @RequestParam UUID conversationId,
            @RequestParam String path) {
        UUID requestId = workspaceQueryService.requestFile(conversationId, path);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @GetMapping("/workspace/review")
    @Operation(summary = "Request live workspace review items (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewList(
            @RequestParam UUID conversationId) {
        UUID requestId = workspaceQueryService.requestReviewList(conversationId);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @GetMapping("/workspace/review/file")
    @Operation(summary = "Request bounded base/agent review content (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canView(#conversationId, authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewFile(
            @RequestParam UUID conversationId,
            @RequestParam String path) {
        UUID requestId = workspaceQueryService.requestReviewFile(conversationId, path);
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @PostMapping("/workspace/review/apply")
    @Operation(summary = "Apply one or all reviewed files (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canEdit(#request.conversationId(), authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewApply(
            @RequestBody ReviewMutationRequest request) {
        UUID requestId = workspaceQueryService.requestApply(request.conversationId(), request.tokens());
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @PostMapping("/workspace/review/undo")
    @Operation(summary = "Undo one or all reviewed files (result arrives over SSE)")
    @PreAuthorize("@conversationAccess.canEdit(#request.conversationId(), authentication)")
    public ResponseEntity<Map<String, Object>> workspaceReviewUndo(
            @RequestBody ReviewMutationRequest request) {
        UUID requestId = workspaceQueryService.requestUndo(request.conversationId(), request.tokens());
        return ResponseEntity.accepted().body(Map.of("requestId", requestId.toString()));
    }

    @GetMapping("/workspace/content/{contentId}")
    @Operation(summary = "Download workspace file/review content by opaque content id")
    public ResponseEntity<Resource> workspaceContent(
            @PathVariable UUID contentId,
            Authentication authentication) {
        WorkspaceContentDownload download =
                workspaceContentService.download(contentId, authentication);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(download.mediaType()))
                .body(new ByteArrayResource(download.bytes()));
    }
}
