package com.kriyven.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyven.shared.Db;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Append-only audit trail: who did what, to which target, when. Values of restricted fields are never logged. */
@Service
public class AuditService {

    public record AuditEvent(UUID id, UUID actorUserId, String action, String targetType, String targetId,
                             JsonNode details, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final RowMapper<AuditEvent> rowMapper;

    public AuditService(JdbcClient jdbc, ObjectMapper mapper, Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.clock = clock;
        this.rowMapper = (rs, i) -> new AuditEvent(Db.uuid(rs, "id"), Db.uuid(rs, "actor_user_id"),
                rs.getString("action"), rs.getString("target_type"), rs.getString("target_id"),
                Db.object(mapper, rs.getString("details_json")), Db.instant(rs, "created_at"));
    }

    public void record(UUID businessId, UUID actor, String action, String targetType, String targetId,
                       Map<String, ?> details) {
        jdbc.sql("""
                        insert into audit_events (id, business_id, actor_user_id, action, target_type, target_id, details_json, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(UUID.randomUUID(), businessId, actor, action, targetType, targetId,
                        Db.json(mapper, mapper.valueToTree(details == null ? Map.of() : details)),
                        Db.ts(clock.instant()))
                .update();
    }

    public List<AuditEvent> forTarget(UUID businessId, String targetType, String targetId) {
        return jdbc.sql("""
                        select * from audit_events where business_id = ? and target_type = ? and target_id = ?
                        order by created_at, id""")
                .params(businessId, targetType, targetId)
                .query(rowMapper).list();
    }

    public List<AuditEvent> recent(UUID businessId, int limit) {
        return jdbc.sql("select * from audit_events where business_id = ? order by created_at desc limit ?")
                .params(businessId, limit)
                .query(rowMapper).list();
    }
}
