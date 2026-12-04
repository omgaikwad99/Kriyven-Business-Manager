package com.kriyven.records;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.shared.Db;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Every query is scoped by business_id; there is no method that reads records across tenants. */
@Repository
public class RecordRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final RowMapper<RecordRow> rowMapper;

    public RecordRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.rowMapper = (rs, i) -> new RecordRow(Db.uuid(rs, "id"), Db.uuid(rs, "business_id"),
                rs.getString("entity_key"), rs.getString("stage"), Db.object(mapper, rs.getString("data_json")),
                rs.getInt("row_version"), Db.uuid(rs, "created_by"), Db.uuid(rs, "updated_by"),
                Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"), rs.getString("idempotency_key"));
    }

    public void insert(RecordRow r) {
        jdbc.sql("""
                        insert into records (id, business_id, entity_key, stage, data_json, idempotency_key, row_version,
                                             deleted, created_by, updated_by, created_at, updated_at)
                        values (?, ?, ?, ?, ?, ?, ?, false, ?, ?, ?, ?)""")
                .params(r.id(), r.businessId(), r.entityKey(), r.stage(), Db.json(mapper, r.data()), r.idempotencyKey(),
                        r.version(), r.createdBy(), r.updatedBy(), Db.ts(r.createdAt()), Db.ts(r.updatedAt()))
                .update();
    }

    public Optional<RecordRow> find(UUID businessId, UUID id) {
        return jdbc.sql("select * from records where business_id = ? and id = ? and deleted = false")
                .params(businessId, id).query(rowMapper).optional();
    }

    public Optional<RecordRow> findForUpdate(UUID businessId, UUID id) {
        return jdbc.sql("select * from records where business_id = ? and id = ? and deleted = false for update")
                .params(businessId, id).query(rowMapper).optional();
    }

    public Optional<RecordRow> findByIdempotencyKey(UUID businessId, String key) {
        return jdbc.sql("select * from records where business_id = ? and idempotency_key = ?")
                .params(businessId, key).query(rowMapper).optional();
    }

    public List<RecordRow> receiptsWithoutLedgerEntry(UUID businessId, String entityKey, boolean outgoing) {
        return jdbc.sql("""
                        select r.* from records r
                        where r.business_id = ? and r.entity_key = ? and r.deleted = false
                          and not exists (
                            select 1 from money_entries m where m.business_id = r.business_id
                            and m.record_id = r.id and m.voided = false and m.kind in (?, ?)
                          )""")
                .params(businessId, entityKey, outgoing ? "PAYMENT_OUT" : "PAYMENT_IN", outgoing ? "EXPENSE" : "INCOME").query(rowMapper).list();
    }

    public List<RecordRow> listByEntity(UUID businessId, String entityKey) {
        return jdbc.sql("""
                        select * from records where business_id = ? and entity_key = ? and deleted = false
                        order by created_at desc, id""")
                .params(businessId, entityKey).query(rowMapper).list();
    }

    public List<RecordRow> findAll(UUID businessId, Set<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select * from records where business_id = :b and id in (:ids) and deleted = false")
                .param("b", businessId).param("ids", List.copyOf(ids)).query(rowMapper).list();
    }

    /** Optimistic update: returns false when the stored version no longer matches. */
    public boolean update(UUID businessId, UUID id, int expectedVersion, String stage, ObjectNode data, UUID actor,
                          Instant now) {
        return jdbc.sql("""
                        update records set stage = ?, data_json = ?, row_version = row_version + 1, updated_by = ?,
                               updated_at = ?
                        where business_id = ? and id = ? and row_version = ? and deleted = false""")
                .params(stage, Db.json(mapper, data), actor, Db.ts(now), businessId, id, expectedVersion)
                .update() == 1;
    }

    public boolean softDelete(UUID businessId, UUID id, UUID actor, Instant now) {
        return jdbc.sql("""
                        update records set deleted = true, row_version = row_version + 1, updated_by = ?, updated_at = ?
                        where business_id = ? and id = ? and deleted = false""")
                .params(actor, Db.ts(now), businessId, id).update() == 1;
    }

    public Map<String, Integer> countByEntity(UUID businessId) {
        Map<String, Integer> out = new HashMap<>();
        jdbc.sql("select entity_key, count(*) as n from records where business_id = ? and deleted = false group by entity_key")
                .param(businessId)
                .query(rs -> {
                    out.put(rs.getString("entity_key"), rs.getInt("n"));
                });
        return out;
    }

    public Map<String, Set<String>> stagesInUse(UUID businessId) {
        Map<String, Set<String>> out = new HashMap<>();
        jdbc.sql("""
                        select distinct entity_key, stage from records
                        where business_id = ? and deleted = false and stage is not null""")
                .param(businessId)
                .query(rs -> {
                    out.computeIfAbsent(rs.getString("entity_key"), k -> new HashSet<>()).add(rs.getString("stage"));
                });
        return out;
    }

    public int assignInitialStage(UUID businessId, String entityKey, String stage) {
        return jdbc.sql("update records set stage = ? where business_id = ? and entity_key = ? and stage is null")
                .params(stage, businessId, entityKey).update();
    }
}
