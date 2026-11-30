package com.kriyven.business;

import com.kriyven.auth.CurrentUser;
import com.kriyven.config.ConfigService;
import com.kriyven.platform.ActivityTracker;
import com.kriyven.shared.ApiException;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Resolves tenant access for each request. Non-members get 404 so business ids are not enumerable. */
@Component
public class TenantAccess {

    private final MembershipRepository memberships;
    private final ConfigService configService;
    private final ActivityTracker activity;

    public TenantAccess(MembershipRepository memberships, ConfigService configService, ActivityTracker activity) {
        this.memberships = memberships;
        this.configService = configService;
        this.activity = activity;
    }

    public AccessContext require(UUID businessId) {
        AccessContext ctx = forUser(businessId, CurrentUser.id());
        activity.touch(businessId, ctx.userId());
        return ctx;
    }

    public AccessContext forUser(UUID businessId, UUID userId) {
        var membership = memberships.find(businessId, userId).orElseThrow(() -> ApiException.notFound("Business"));
        ConfigService.Active active = configService.active(businessId);
        return new AccessContext(businessId, userId, membership.role(), active.version(), active.config(),
                Permissions.of(membership.role(), active.config()));
    }
}
