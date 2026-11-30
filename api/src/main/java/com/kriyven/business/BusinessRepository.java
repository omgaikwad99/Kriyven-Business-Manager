package com.kriyven.business;

import com.kriyven.shared.Db;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BusinessRepository {

    public record BusinessSummary(UUID id, String name, String businessType, String role) {
    }

    public record Referred(String businessName, Instant createdAt) {
    }

    private static final RowMapper<Business> MAPPER = (rs, i) -> new Business(
            Db.uuid(rs, "id"), rs.getString("name"), rs.getString("business_type"), rs.getString("currency"),
            rs.getString("timezone"), rs.getString("referral_code"), Db.uuid(rs, "referred_by_business_id"),
            Db.instant(rs, "created_at"));

    private final JdbcClient jdbc;

    public BusinessRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Business b) {
        jdbc.sql("""
                        insert into businesses (id, name, business_type, currency, timezone, referral_code,
                                                referred_by_business_id, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(b.id(), b.name(), b.businessType(), b.currency(), b.timezone(), b.referralCode(),
                        b.referredBy(), Db.ts(b.createdAt()))
                .update();
    }

    public Optional<Business> findById(UUID id) {
        return jdbc.sql("select * from businesses where id = ?").param(id).query(MAPPER).optional();
    }

    public Optional<Business> findByReferralCode(String code) {
        return jdbc.sql("select * from businesses where referral_code = ?").param(code).query(MAPPER).optional();
    }

    /** Serializes configuration changes for one business. */
    public void lock(UUID id) {
        jdbc.sql("select id from businesses where id = ? for update").param(id).query(UUID.class).optional();
    }

    public void updateType(UUID id, String businessType) {
        jdbc.sql("update businesses set business_type = ? where id = ?").params(businessType, id).update();
    }

    public List<BusinessSummary> listForUser(UUID userId) {
        return jdbc.sql("""
                        select b.id, b.name, b.business_type, m.role from businesses b
                        join memberships m on m.business_id = b.id
                        where m.user_id = ? order by b.name""")
                .param(userId)
                .query((rs, i) -> new BusinessSummary(Db.uuid(rs, "id"), rs.getString("name"),
                        rs.getString("business_type"), rs.getString("role")))
                .list();
    }

    public List<Referred> referredBy(UUID businessId) {
        return jdbc.sql("select name, created_at from businesses where referred_by_business_id = ? order by created_at desc")
                .param(businessId)
                .query((rs, i) -> new Referred(rs.getString("name"), Db.instant(rs, "created_at")))
                .list();
    }
}
