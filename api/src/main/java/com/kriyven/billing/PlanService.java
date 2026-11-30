package com.kriyven.billing;

import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.KriyvenProperties.Billing.Plan;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Subscription plans and their limits. plan_key is always the plan currently in effect. */
@Service
public class PlanService {

    public static final String FREE = "free";

    public record Subscription(UUID businessId, String planKey, String status, String provider,
                               String providerSubscriptionId, String pendingPlanKey, Instant currentPeriodEnd,
                               Instant updatedAt) {
    }

    public record Usage(int members, int recordsThisMonth) {
    }

    static final RowMapper<Subscription> MAPPER = (rs, i) -> new Subscription(Db.uuid(rs, "business_id"),
            rs.getString("plan_key"), rs.getString("status"), rs.getString("provider"),
            rs.getString("provider_subscription_id"), rs.getString("pending_plan_key"),
            Db.instant(rs, "current_period_end"), Db.instant(rs, "updated_at"));

    private final JdbcClient jdbc;
    private final KriyvenProperties properties;
    private final Clock clock;

    public PlanService(JdbcClient jdbc, KriyvenProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
        if (plan(FREE).isEmpty()) {
            throw new IllegalStateException("kriyven.billing.plans must include a 'free' plan");
        }
    }

    public List<Plan> plans() {
        return properties.billing().plans();
    }

    public Optional<Plan> plan(String key) {
        return plans().stream().filter(p -> p.key().equals(key)).findFirst();
    }

    public void initialize(UUID businessId) {
        jdbc.sql("insert into subscriptions (business_id, plan_key, status, updated_at) values (?, ?, 'ACTIVE', ?)")
                .params(businessId, FREE, Db.ts(clock.instant())).update();
    }

    public Subscription subscription(UUID businessId) {
        return jdbc.sql("select * from subscriptions where business_id = ?").param(businessId).query(MAPPER).optional()
                .orElse(new Subscription(businessId, FREE, "ACTIVE", null, null, null, null, null));
    }

    public Plan effectivePlan(UUID businessId) {
        Subscription s = subscription(businessId);
        boolean lapsed = "CANCELLED".equals(s.status())
                && (s.currentPeriodEnd() == null || !s.currentPeriodEnd().isAfter(clock.instant()));
        return (lapsed ? Optional.<Plan>empty() : plan(s.planKey())).orElseGet(() -> plan(FREE).orElseThrow());
    }

    public Usage usage(UUID businessId) {
        int members = jdbc.sql("select count(*) from memberships where business_id = ?").param(businessId)
                .query(Integer.class).single();
        return new Usage(members, recordsThisMonth(businessId));
    }

    public void checkCanAddMember(UUID businessId) {
        Plan plan = effectivePlan(businessId);
        if (usage(businessId).members() >= plan.maxUsers()) {
            throw limit("Your " + plan.name() + " plan allows " + plan.maxUsers() + " users. Upgrade to add more.");
        }
    }

    public void checkCanCreateRecord(UUID businessId) {
        Plan plan = effectivePlan(businessId);
        if (plan.maxRecordsPerMonth() != null && recordsThisMonth(businessId) >= plan.maxRecordsPerMonth()) {
            throw limit("Your " + plan.name() + " plan allows " + plan.maxRecordsPerMonth()
                    + " new records per month. Upgrade for unlimited records.");
        }
    }

    private int recordsThisMonth(UUID businessId) {
        LocalDate first = LocalDate.now(clock.withZone(Db.BUSINESS_ZONE)).withDayOfMonth(1);
        Instant start = ZonedDateTime.of(first.atStartOfDay(), Db.BUSINESS_ZONE).toInstant();
        return jdbc.sql("select count(*) from records where business_id = ? and created_at >= ?")
                .params(businessId, Db.ts(start)).query(Integer.class).single();
    }

    private static ApiException limit(String message) {
        return new ApiException(HttpStatus.PAYMENT_REQUIRED, "PLAN_LIMIT_REACHED", message);
    }
}
