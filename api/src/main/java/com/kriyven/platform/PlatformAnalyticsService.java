package com.kriyven.platform;

import com.kriyven.billing.PlanService;
import com.kriyven.shared.Db;
import com.kriyven.shared.KriyvenProperties.Billing.Plan;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * SaaS health metrics for the Kriyven operator: growth, activation, weekly cohort retention, churn, plans/MRR and
 * referrals. Aggregates only — no business's records are exposed. Activity comes from one row per member per day.
 */
@Service
public class PlatformAnalyticsService {

    public record WeekCount(LocalDate weekStart, int count) {
    }

    public record Cohort(LocalDate weekStart, int size, List<Integer> retainedPercent) {
    }

    public record Analytics(int users, int verifiedUsers, int businesses, int dailyActiveUsers, int weeklyActiveUsers,
                            int monthlyActiveUsers, int activeBusinesses30d, List<WeekCount> signupsByWeek,
                            int activationPercent, String activationDefinition, List<Cohort> cohorts,
                            int churnPercent30d, Map<String, Integer> businessesByType, Map<String, Integer> plans,
                            BigDecimal monthlyRecurringRevenue, int referredBusinesses, int referringBusinesses,
                            Instant generatedAt) {
    }

    private record Biz(UUID id, String type, LocalDate created, UUID referredBy) {
    }

    private record Activity(UUID businessId, UUID userId, LocalDate day) {
    }

    private final JdbcClient jdbc;
    private final PlanService plans;
    private final Clock clock;

    public PlatformAnalyticsService(JdbcClient jdbc, PlanService plans, Clock clock) {
        this.jdbc = jdbc;
        this.plans = plans;
        this.clock = clock;
    }

    public Analytics compute() {
        LocalDate today = LocalDate.now(clock.withZone(Db.BUSINESS_ZONE));
        int users = count("select count(*) from users");
        int verified = count("select count(*) from users where email_verified_at is not null");
        List<Biz> businesses = jdbc.sql("select id, business_type, created_at, referred_by_business_id from businesses")
                .query((rs, i) -> new Biz(Db.uuid(rs, "id"), rs.getString("business_type"),
                        LocalDate.ofInstant(Db.instant(rs, "created_at"), Db.BUSINESS_ZONE), Db.uuid(rs, "referred_by_business_id")))
                .list();
        List<Activity> activity = jdbc.sql("select business_id, user_id, active_on from activity_days where active_on >= ?")
                .param(today.minusDays(120))
                .query((rs, i) -> new Activity(Db.uuid(rs, "business_id"), Db.uuid(rs, "user_id"),
                        rs.getObject("active_on", LocalDate.class)))
                .list();

        int dau = distinctUsers(activity, today, today);
        int wau = distinctUsers(activity, today.minusDays(6), today);
        int mau = distinctUsers(activity, today.minusDays(29), today);
        Set<UUID> active30 = activeBusinesses(activity, today.minusDays(29), today);
        Set<UUID> activePrev30 = activeBusinesses(activity, today.minusDays(59), today.minusDays(30));

        LocalDate thisWeek = today.with(DayOfWeek.MONDAY);
        List<WeekCount> signups = new ArrayList<>();
        for (int w = 11; w >= 0; w--) {
            LocalDate start = thisWeek.minusWeeks(w);
            LocalDate end = start.plusDays(6);
            signups.add(new WeekCount(start, (int) businesses.stream()
                    .filter(b -> !b.created().isBefore(start) && !b.created().isAfter(end)).count()));
        }

        // Activation: a business created at least 7 days ago (within the last 90) created a record in its first 7 days.
        List<Biz> eligible = businesses.stream()
                .filter(b -> !b.created().isAfter(today.minusDays(7)) && b.created().isAfter(today.minusDays(97))).toList();
        Map<UUID, Instant> firstRecord = new HashMap<>();
        jdbc.sql("select business_id, min(created_at) as first_at from records group by business_id")
                .query(rs -> {
                    firstRecord.put(Db.uuid(rs, "business_id"), Db.instant(rs, "first_at"));
                });
        long activated = eligible.stream().filter(b -> {
            Instant first = firstRecord.get(b.id());
            return first != null && !LocalDate.ofInstant(first, Db.BUSINESS_ZONE).isAfter(b.created().plusDays(7));
        }).count();

        // Weekly cohorts: share of each signup week's businesses active in week N after signing up.
        List<Cohort> cohorts = new ArrayList<>();
        for (int w = 7; w >= 0; w--) {
            LocalDate start = thisWeek.minusWeeks(w);
            LocalDate end = start.plusDays(6);
            List<Biz> cohort = businesses.stream()
                    .filter(b -> !b.created().isBefore(start) && !b.created().isAfter(end)).toList();
            List<Integer> retained = new ArrayList<>();
            for (int n = 0; n <= w; n++) {
                LocalDate ws = start.plusWeeks(n);
                Set<UUID> active = activeBusinesses(activity, ws, ws.plusDays(6));
                long kept = cohort.stream().filter(b -> active.contains(b.id())).count();
                retained.add(cohort.isEmpty() ? 0 : (int) Math.round(100.0 * kept / cohort.size()));
            }
            cohorts.add(new Cohort(start, cohort.size(), retained));
        }

        long churned = activePrev30.stream().filter(id -> !active30.contains(id)).count();

        Map<String, Integer> byType = new LinkedHashMap<>();
        businesses.forEach(b -> byType.merge(b.type(), 1, Integer::sum));

        Map<String, Integer> planCounts = new LinkedHashMap<>();
        BigDecimal mrr = BigDecimal.ZERO;
        for (Biz b : businesses) {
            Plan p = plans.effectivePlan(b.id());
            planCounts.merge(p.key(), 1, Integer::sum);
            if (p.priceInr() != null) {
                mrr = mrr.add(p.priceInr());
            }
        }
        Set<UUID> referrers = new HashSet<>();
        businesses.stream().filter(b -> b.referredBy() != null).forEach(b -> referrers.add(b.referredBy()));

        return new Analytics(users, verified, businesses.size(), dau, wau, mau, active30.size(), signups,
                eligible.isEmpty() ? 0 : (int) Math.round(100.0 * activated / eligible.size()),
                "Created a record within 7 days of signing up (businesses created 7-97 days ago)", cohorts,
                activePrev30.isEmpty() ? 0 : (int) Math.round(100.0 * churned / activePrev30.size()),
                byType, planCounts, mrr, (int) businesses.stream().filter(b -> b.referredBy() != null).count(),
                referrers.size(), clock.instant());
    }

    private static int distinctUsers(List<Activity> activity, LocalDate from, LocalDate to) {
        return (int) activity.stream().filter(a -> !a.day().isBefore(from) && !a.day().isAfter(to))
                .map(Activity::userId).distinct().count();
    }

    private static Set<UUID> activeBusinesses(List<Activity> activity, LocalDate from, LocalDate to) {
        Set<UUID> out = new HashSet<>();
        activity.stream().filter(a -> !a.day().isBefore(from) && !a.day().isAfter(to)).forEach(a -> out.add(a.businessId()));
        return out;
    }

    private int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
    }
}
