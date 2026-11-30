package com.kriyven.config;

import com.kriyven.shared.Db;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ConfigVersionRepository {

    public record ConfigVersion(UUID id, UUID businessId, int version, String status, String source, String summary,
                                Integer baseVersion, String configJson, UUID createdBy, Instant createdAt,
                                UUID decidedBy, Instant decidedAt) {
    }

    private static final RowMapper<ConfigVersion> MAPPER = (rs, i) -> new ConfigVersion(
            Db.uuid(rs, "id"), Db.uuid(rs, "business_id"), rs.getInt("version"), rs.getString("status"),
            rs.getString("source"), rs.getString("summary"), (Integer) rs.getObject("base_version"),
            rs.getString("config_json"), Db.uuid(rs, "created_by"), Db.instant(rs, "created_at"),
            Db.uuid(rs, "decided_by"), Db.instant(rs, "decided_at"));

    private final JdbcClient jdbc;

    public ConfigVersionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ConfigVersion v) {
        jdbc.sql("""
                        insert into business_config_versions (id, business_id, version, status, source, summary, base_version,
                                                              config_json, created_by, created_at, decided_by, decided_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(v.id(), v.businessId(), v.version(), v.status(), v.source(), v.summary(), v.baseVersion(),
                        v.configJson(), v.createdBy(), Db.ts(v.createdAt()), v.decidedBy(), Db.ts(v.decidedAt()))
                .update();
    }

    public Optional<ConfigVersion> active(UUID businessId) {
        return jdbc.sql("select * from business_config_versions where business_id = ? and status = 'ACTIVE'")
                .param(businessId).query(MAPPER).optional();
    }

    public Optional<ConfigVersion> find(UUID businessId, int version) {
        return jdbc.sql("select * from business_config_versions where business_id = ? and version = ?")
                .params(businessId, version).query(MAPPER).optional();
    }

    public List<ConfigVersion> list(UUID businessId) {
        return jdbc.sql("select * from business_config_versions where business_id = ? order by version desc")
                .param(businessId).query(MAPPER).list();
    }

    public int nextVersion(UUID businessId) {
        Integer max = jdbc.sql("select max(version) from business_config_versions where business_id = ?")
                .param(businessId).query(Integer.class).optional().orElse(null);
        return max == null ? 1 : max + 1;
    }

    public void decide(UUID id, String status, UUID decidedBy, Instant decidedAt) {
        jdbc.sql("update business_config_versions set status = ?, decided_by = ?, decided_at = ? where id = ?")
                .params(status, decidedBy, Db.ts(decidedAt), id).update();
    }

    public void supersede(UUID id) {
        jdbc.sql("update business_config_versions set status = 'SUPERSEDED' where id = ?").param(id).update();
    }
}
