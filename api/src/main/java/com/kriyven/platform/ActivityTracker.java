package com.kriyven.platform;

import com.kriyven.shared.Db;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Records one row per member per business per active day (Asia/Kolkata). Feeds retention analytics. */
@Component
public class ActivityTracker {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();
    private volatile LocalDate seenDay;

    public ActivityTracker(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void touch(UUID businessId, UUID userId) {
        LocalDate today = LocalDate.now(clock.withZone(Db.BUSINESS_ZONE));
        if (!today.equals(seenDay)) {
            seen.clear();
            seenDay = today;
        }
        if (!seen.add(businessId + ":" + userId)) {
            return;
        }
        try {
            int exists = jdbc.sql("select count(*) from activity_days where business_id = ? and user_id = ? and active_on = ?")
                    .params(businessId, userId, today).query(Integer.class).single();
            if (exists == 0) {
                jdbc.sql("insert into activity_days (business_id, user_id, active_on) values (?, ?, ?)")
                        .params(businessId, userId, today).update();
            }
        } catch (DataIntegrityViolationException concurrent) {
            // Another request recorded the same day first.
        }
    }
}
