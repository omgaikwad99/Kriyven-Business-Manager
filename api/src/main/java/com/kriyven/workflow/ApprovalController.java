package com.kriyven.workflow;

import com.kriyven.automation.NotificationService;
import com.kriyven.automation.NotificationService.NotificationView;
import com.kriyven.business.TenantAccess;
import com.kriyven.workflow.WorkflowService.ApprovalView;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}")
public class ApprovalController {

    public record DecisionRequest(@Size(max = 500) String comment) {
    }

    private final TenantAccess access;
    private final WorkflowService workflows;
    private final NotificationService notifications;

    public ApprovalController(TenantAccess access, WorkflowService workflows, NotificationService notifications) {
        this.access = access;
        this.workflows = workflows;
        this.notifications = notifications;
    }

    @GetMapping("/approvals")
    public List<ApprovalView> approvals(@PathVariable UUID businessId,
                                        @RequestParam(required = false, defaultValue = "PENDING") String status) {
        return workflows.list(access.require(businessId), "ALL".equalsIgnoreCase(status) ? null : status);
    }

    @PostMapping("/approvals/{id}/approve")
    public ApprovalView approve(@PathVariable UUID businessId, @PathVariable UUID id,
                                @RequestBody(required = false) DecisionRequest request) {
        return workflows.approve(access.require(businessId), id, request == null ? null : request.comment());
    }

    @PostMapping("/approvals/{id}/reject")
    public ApprovalView reject(@PathVariable UUID businessId, @PathVariable UUID id,
                               @RequestBody(required = false) DecisionRequest request) {
        return workflows.reject(access.require(businessId), id, request == null ? null : request.comment());
    }

    @GetMapping("/notifications")
    public List<NotificationView> notifications(@PathVariable UUID businessId,
                                                @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return notifications.list(access.require(businessId), unreadOnly);
    }

    @PostMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@PathVariable UUID businessId, @PathVariable UUID id) {
        notifications.markRead(access.require(businessId), id);
    }
}
