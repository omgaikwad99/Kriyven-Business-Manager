package com.kriyven.workflow;

import com.kriyven.shared.Db;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ApprovalRepository {

    public record Approval(UUID id, UUID businessId, UUID recordId, String entityKey, String fromStage, String toStage,
                           String status, String requestComment, UUID requestedBy, Instant requestedAt,
                           String decisionComment, UUID decidedBy, Instant decidedAt, String deliveryMaterials) {
    }

    private static final RowMapper<Approval> MAPPER = (rs, i) -> new Approval(Db.uuid(rs, "id"),
            Db.uuid(rs, "business_id"), Db.uuid(rs, "record_id"), rs.getString("entity_key"),
            rs.getString("from_stage"), rs.getString("to_stage"), rs.getString("status"),
            rs.getString("request_comment"), Db.uuid(rs, "requested_by"), Db.instant(rs, "requested_at"),
            rs.getString("decision_comment"), Db.uuid(rs, "decided_by"), Db.instant(rs, "decided_at"), rs.getString("delivery_materials"));

    private final JdbcClient jdbc;

    public ApprovalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Approval a) {
        jdbc.sql("""
                        insert into approval_requests (id, business_id, record_id, entity_key, from_stage, to_stage, status,
                                                       request_comment, requested_by, requested_at, delivery_materials)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(a.id(), a.businessId(), a.recordId(), a.entityKey(), a.fromStage(), a.toStage(), a.status(),
                        a.requestComment(), a.requestedBy(), Db.ts(a.requestedAt()), a.deliveryMaterials())
                .update();
    }

    public Optional<Approval> find(UUID businessId, UUID id) {
        return jdbc.sql("select * from approval_requests where business_id = ? and id = ?")
                .params(businessId, id).query(MAPPER).optional();
    }

    public Optional<Approval> findForUpdate(UUID businessId, UUID id) {
        return jdbc.sql("select * from approval_requests where business_id = ? and id = ? for update")
                .params(businessId, id).query(MAPPER).optional();
    }

    public Optional<Approval> pendingForRecord(UUID businessId, UUID recordId) {
        return jdbc.sql("select * from approval_requests where business_id = ? and record_id = ? and status = 'PENDING'")
                .params(businessId, recordId).query(MAPPER).optional();
    }

    public Map<UUID, Approval> pendingForEntity(UUID businessId, String entityKey) {
        Map<UUID, Approval> out = new HashMap<>();
        jdbc.sql("select * from approval_requests where business_id = ? and entity_key = ? and status = 'PENDING'")
                .params(businessId, entityKey).query(MAPPER).list()
                .forEach(a -> out.put(a.recordId(), a));
        return out;
    }

    public List<Approval> list(UUID businessId, String status) {
        if (status == null) {
            return jdbc.sql("select * from approval_requests where business_id = ? order by requested_at desc limit 500")
                    .param(businessId).query(MAPPER).list();
        }
        return jdbc.sql("""
                        select * from approval_requests where business_id = ? and status = ?
                        order by requested_at desc limit 500""")
                .params(businessId, status).query(MAPPER).list();
    }

    public void decide(UUID id, String status, UUID decidedBy, Instant decidedAt, String comment) {
        jdbc.sql("""
                        update approval_requests set status = ?, decided_by = ?, decided_at = ?, decision_comment = ?
                        where id = ? and status = 'PENDING'""")
                .params(status, decidedBy, Db.ts(decidedAt), comment, id).update();
    }
}
