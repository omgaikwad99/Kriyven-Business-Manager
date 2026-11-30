package com.kriyven.analytics;

import com.kriyven.analytics.AnalyticsService.DashboardView;
import com.kriyven.analytics.AnalyticsService.ReportView;
import com.kriyven.business.TenantAccess;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}")
public class AnalyticsController {

    private final TenantAccess access;
    private final AnalyticsService analytics;

    public AnalyticsController(TenantAccess access, AnalyticsService analytics) {
        this.access = access;
        this.analytics = analytics;
    }

    @GetMapping("/dashboards/{key}")
    public DashboardView dashboard(@PathVariable UUID businessId, @PathVariable String key) {
        return analytics.dashboard(access.require(businessId), key);
    }

    @GetMapping("/reports/{key}")
    public ReportView report(@PathVariable UUID businessId, @PathVariable String key) {
        return analytics.report(access.require(businessId), key);
    }
}
