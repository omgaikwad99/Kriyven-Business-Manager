package com.kriyven.platform;

import com.kriyven.business.TenantAccess;
import com.kriyven.messaging.OutboxService;
import com.kriyven.messaging.OutboxService.Message;
import com.kriyven.platform.PlatformAnalyticsService.Analytics;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PlatformController {

    /** Message log entry without the body (bodies can contain links with tokens). */
    public record MessageView(UUID id, String channel, String recipient, String subject, String status, String provider,
                              int attempts, String lastError, java.time.Instant createdAt, java.time.Instant sentAt) {
        static MessageView of(Message m) {
            return new MessageView(m.id(), m.channel().name(), m.recipient(), m.subject(), m.status(), m.provider(),
                    m.attempts(), m.lastError(), m.createdAt(), m.sentAt());
        }
    }

    private final PlatformAccess platform;
    private final PlatformAnalyticsService analytics;
    private final TenantAccess access;
    private final OutboxService outbox;

    public PlatformController(PlatformAccess platform, PlatformAnalyticsService analytics, TenantAccess access,
                              OutboxService outbox) {
        this.platform = platform;
        this.analytics = analytics;
        this.access = access;
        this.outbox = outbox;
    }

    @GetMapping("/api/platform/analytics")
    public Analytics analytics() {
        platform.requireAdmin();
        return analytics.compute();
    }

    @GetMapping("/api/businesses/{businessId}/messages")
    public List<MessageView> messages(@PathVariable UUID businessId) {
        access.require(businessId).requireOwner();
        return outbox.recent(businessId, 100).stream().map(MessageView::of).toList();
    }
}
