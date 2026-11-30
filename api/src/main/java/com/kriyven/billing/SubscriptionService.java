package com.kriyven.billing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyven.audit.AuditService;
import com.kriyven.billing.PlanService.Subscription;
import com.kriyven.billing.PlanService.Usage;
import com.kriyven.business.AccessContext;
import com.kriyven.payments.PaymentService;
import com.kriyven.payments.RazorpayClient;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.KriyvenProperties.Billing.Plan;
import com.kriyven.shared.Secrets;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

/**
 * Kriyven's own SaaS billing via Razorpay Subscriptions on the platform account. The paid plan takes effect only
 * when a verified webhook confirms the subscription; cancellations keep the plan until the paid period ends.
 */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);

    public record BillingView(String planKey, String planName, String status, String pendingPlanKey,
                              Instant currentPeriodEnd, Usage usage, Plan limits, List<Plan> plans, String provider) {
    }

    public record Checkout(String checkoutUrl, String subscriptionId) {
    }

    private final JdbcClient jdbc;
    private final PlanService plans;
    private final PaymentService payments;
    private final AuditService audit;
    private final KriyvenProperties properties;
    private final ObjectMapper mapper;
    private final RestClient.Builder http;
    private final Clock clock;

    public SubscriptionService(JdbcClient jdbc, PlanService plans, PaymentService payments, AuditService audit,
                               KriyvenProperties properties, ObjectMapper mapper, RestClient.Builder http, Clock clock) {
        this.jdbc = jdbc;
        this.plans = plans;
        this.payments = payments;
        this.audit = audit;
        this.properties = properties;
        this.mapper = mapper;
        this.http = http;
        this.clock = clock;
    }

    public BillingView view(AccessContext ctx) {
        Subscription s = plans.subscription(ctx.businessId());
        Plan effective = plans.effectivePlan(ctx.businessId());
        return new BillingView(effective.key(), effective.name(), s.status(), s.pendingPlanKey(), s.currentPeriodEnd(),
                plans.usage(ctx.businessId()), effective, plans.plans(), payments.mockMode() ? "mock" : "razorpay");
    }

    @Transactional
    public Checkout checkout(AccessContext ctx, String planKey) {
        ctx.requireOwner();
        Plan plan = plans.plan(planKey).orElseThrow(() -> ApiException.validation("planKey", "unknown plan"));
        if (PlanService.FREE.equals(plan.key())) {
            throw ApiException.validation("planKey", "the free plan needs no checkout; cancel your subscription instead");
        }
        Subscription current = plans.subscription(ctx.businessId());
        if (plan.key().equals(plans.effectivePlan(ctx.businessId()).key()) && "ACTIVE".equals(current.status())) {
            throw ApiException.unprocessable("ALREADY_ON_PLAN", "You are already on the " + plan.name() + " plan");
        }
        String subscriptionId;
        String url;
        String provider;
        if (payments.mockMode()) {
            provider = "mock";
            subscriptionId = "sub_mock_" + Secrets.randomToken().substring(0, 14);
            url = properties.app().baseUrl() + "/billing/mock-checkout/" + subscriptionId + "?business=" + ctx.businessId();
        } else {
            var rz = properties.payments().razorpay();
            if (rz.keyId() == null || rz.keyId().isBlank() || plan.razorpayPlanId() == null || plan.razorpayPlanId().isBlank()) {
                throw ApiException.unprocessable("BILLING_NOT_CONFIGURED", "Online plan purchase is not configured yet");
            }
            provider = "razorpay";
            RazorpayClient.Link sub = new RazorpayClient(http, mapper, rz.baseUrl(), rz.keyId(), rz.keySecret())
                    .createSubscription(plan.razorpayPlanId(),
                            Map.of("business_id", ctx.businessId().toString(), "plan_key", plan.key()));
            subscriptionId = sub.id();
            url = sub.url();
        }
        upsert(ctx.businessId());
        jdbc.sql("""
                        update subscriptions set pending_plan_key = ?, provider = ?, provider_subscription_id = ?, updated_at = ?
                        where business_id = ?""")
                .params(plan.key(), provider, subscriptionId, Db.ts(clock.instant()), ctx.businessId()).update();
        audit.record(ctx.businessId(), ctx.userId(), "CHECKOUT_STARTED", "business", ctx.businessId().toString(),
                Map.of("plan", plan.key()));
        return new Checkout(url, subscriptionId);
    }

    /** Demo mode only: completes the simulated checkout as if Razorpay had confirmed the first charge. */
    @Transactional
    public BillingView mockComplete(AccessContext ctx, String subscriptionId) {
        ctx.requireOwner();
        Subscription s = plans.subscription(ctx.businessId());
        if (!payments.mockMode() || subscriptionId == null || !subscriptionId.equals(s.providerSubscriptionId())) {
            throw ApiException.notFound("Checkout");
        }
        activate(ctx.businessId(), s.pendingPlanKey(), clock.instant().plus(Duration.ofDays(30)));
        return view(ctx);
    }

    @Transactional
    public BillingView cancel(AccessContext ctx) {
        ctx.requireOwner();
        Subscription s = plans.subscription(ctx.businessId());
        if (PlanService.FREE.equals(s.planKey())) {
            throw ApiException.unprocessable("NOTHING_TO_CANCEL", "You are on the free plan");
        }
        if ("razorpay".equals(s.provider()) && s.providerSubscriptionId() != null) {
            var rz = properties.payments().razorpay();
            new RazorpayClient(http, mapper, rz.baseUrl(), rz.keyId(), rz.keySecret())
                    .cancelSubscriptionAtCycleEnd(s.providerSubscriptionId());
        }
        jdbc.sql("update subscriptions set status = 'CANCELLED', pending_plan_key = null, updated_at = ? where business_id = ?")
                .params(Db.ts(clock.instant()), ctx.businessId()).update();
        audit.record(ctx.businessId(), ctx.userId(), "SUBSCRIPTION_CANCELLED", "business", ctx.businessId().toString(),
                Map.of("plan", s.planKey()));
        return view(ctx);
    }

    /** Platform Razorpay webhook (subscription lifecycle). */
    @Transactional
    public void handleWebhook(String body, String signature, String eventId) {
        String secret = properties.payments().razorpay().webhookSecret();
        if (!Secrets.validHexSignature(secret, body, signature)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Webhook signature is invalid");
        }
        if (!payments.firstDelivery("rzp-platform", eventId, body)) {
            return;
        }
        JsonNode event;
        try {
            event = mapper.readTree(body);
        } catch (IOException e) {
            throw ApiException.validation("body", "is not valid JSON");
        }
        JsonNode sub = event.path("payload").path("subscription").path("entity");
        String subId = sub.path("id").asText("");
        UUID businessId = jdbc.sql("select business_id from subscriptions where provider_subscription_id = ?")
                .param(subId).query(UUID.class).optional().orElse(null);
        if (businessId == null) {
            log.warn("Subscription webhook for unknown subscription");
            return;
        }
        switch (event.path("event").asText()) {
            case "subscription.activated", "subscription.charged" -> {
                String planKey = plans.subscription(businessId).pendingPlanKey();
                if (planKey == null) {
                    planKey = sub.path("notes").path("plan_key").asText(plans.subscription(businessId).planKey());
                }
                long end = sub.path("current_end").asLong(0);
                activate(businessId, planKey, end > 0 ? Instant.ofEpochSecond(end) : clock.instant().plus(Duration.ofDays(31)));
            }
            case "subscription.pending" -> setStatus(businessId, "PAST_DUE");
            case "subscription.halted", "subscription.cancelled", "subscription.completed" -> downgrade(businessId);
            default -> {
                // other events are not relevant
            }
        }
    }

    private void activate(UUID businessId, String planKey, Instant periodEnd) {
        if (planKey == null || plans.plan(planKey).isEmpty()) {
            return;
        }
        jdbc.sql("""
                        update subscriptions set plan_key = ?, status = 'ACTIVE', pending_plan_key = null,
                            current_period_end = ?, updated_at = ?
                        where business_id = ?""")
                .params(planKey, Db.ts(periodEnd), Db.ts(clock.instant()), businessId).update();
        audit.record(businessId, null, "SUBSCRIPTION_ACTIVATED", "business", businessId.toString(), Map.of("plan", planKey));
    }

    private void downgrade(UUID businessId) {
        jdbc.sql("""
                        update subscriptions set plan_key = ?, status = 'ACTIVE', pending_plan_key = null, provider = null,
                            provider_subscription_id = null, current_period_end = null, updated_at = ?
                        where business_id = ?""")
                .params(PlanService.FREE, Db.ts(clock.instant()), businessId).update();
        audit.record(businessId, null, "SUBSCRIPTION_ENDED", "business", businessId.toString(), Map.of());
    }

    private void setStatus(UUID businessId, String status) {
        jdbc.sql("update subscriptions set status = ?, updated_at = ? where business_id = ?")
                .params(status, Db.ts(clock.instant()), businessId).update();
    }

    private void upsert(UUID businessId) {
        if (jdbc.sql("select count(*) from subscriptions where business_id = ?").param(businessId).query(Integer.class).single() == 0) {
            plans.initialize(businessId);
        }
    }
}
