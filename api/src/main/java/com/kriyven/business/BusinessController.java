package com.kriyven.business;

import com.kriyven.audit.AuditService;
import com.kriyven.auth.CurrentUser;
import com.kriyven.business.BusinessRepository.BusinessSummary;
import com.kriyven.business.BusinessService.BusinessView;
import com.kriyven.business.BusinessService.ReferralSummary;
import com.kriyven.business.BusinessService.Workspace;
import com.kriyven.business.MembershipRepository.MemberView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses")
public class BusinessController {

    public record CreateBusinessRequest(@NotBlank @Size(max = 120) String name, @Size(max = 40) String templateKey) {
    }

    public record AddMemberRequest(@NotBlank @Email @Size(max = 254) String email,
                                   @Size(max = 120) String displayName,
                                   @Size(max = 100) String password,
                                   @NotBlank @Size(max = 40) String role) {
    }

    private final BusinessService service;
    private final TenantAccess access;
    private final AuditService audit;

    public BusinessController(BusinessService service, TenantAccess access, AuditService audit) {
        this.service = service;
        this.access = access;
        this.audit = audit;
    }

    @GetMapping
    public List<BusinessSummary> list() {
        return service.list(CurrentUser.id());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BusinessView create(@Valid @RequestBody CreateBusinessRequest request) {
        var business = service.createAdditional(CurrentUser.id(), request.name(), request.templateKey());
        return service.workspace(access.require(business.id())).business();
    }

    @GetMapping("/{businessId}/workspace")
    public Workspace workspace(@PathVariable UUID businessId) {
        return service.workspace(access.require(businessId));
    }

    @GetMapping("/{businessId}/members")
    public List<MemberView> members(@PathVariable UUID businessId) {
        return service.members(access.require(businessId));
    }

    @PostMapping("/{businessId}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public MemberView addMember(@PathVariable UUID businessId, @Valid @RequestBody AddMemberRequest request) {
        return service.addMember(access.require(businessId), request.email(), request.displayName(),
                request.password(), request.role());
    }

    @GetMapping("/{businessId}/referrals")
    public ReferralSummary referrals(@PathVariable UUID businessId) {
        return service.referrals(access.require(businessId));
    }

    @GetMapping("/{businessId}/audit")
    public List<AuditService.AuditEvent> audit(@PathVariable UUID businessId) {
        AccessContext ctx = access.require(businessId);
        ctx.requireOwner();
        return audit.recent(businessId, 200);
    }
}
