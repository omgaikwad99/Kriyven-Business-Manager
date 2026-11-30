package com.kriyven.business;

import com.kriyven.shared.Db;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MembershipRepository {

    public record Membership(UUID id, UUID businessId, UUID userId, String role, Instant createdAt) {
    }

    public record MemberView(UUID userId, String email, String displayName, String role) {
    }

    private final JdbcClient jdbc;

    public MembershipRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Membership m) {
        jdbc.sql("insert into memberships (id, business_id, user_id, role, created_at) values (?, ?, ?, ?, ?)")
                .params(m.id(), m.businessId(), m.userId(), m.role(), Db.ts(m.createdAt()))
                .update();
    }

    public Optional<Membership> find(UUID businessId, UUID userId) {
        return jdbc.sql("select * from memberships where business_id = ? and user_id = ?")
                .params(businessId, userId)
                .query((rs, i) -> new Membership(Db.uuid(rs, "id"), Db.uuid(rs, "business_id"), Db.uuid(rs, "user_id"),
                        rs.getString("role"), Db.instant(rs, "created_at")))
                .optional();
    }

    public List<MemberView> members(UUID businessId) {
        return jdbc.sql("""
                        select u.id, u.email, u.display_name, m.role from memberships m
                        join users u on u.id = m.user_id where m.business_id = ? order by u.display_name""")
                .param(businessId)
                .query((rs, i) -> new MemberView(Db.uuid(rs, "id"), rs.getString("email"),
                        rs.getString("display_name"), rs.getString("role")))
                .list();
    }

    public Set<String> rolesInUse(UUID businessId) {
        return new HashSet<>(jdbc.sql("select distinct role from memberships where business_id = ?")
                .param(businessId).query(String.class).list());
    }

    public List<UUID> userIdsWithRoles(UUID businessId, Collection<String> roles) {
        if (roles.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select user_id from memberships where business_id = :b and role in (:roles)")
                .param("b", businessId)
                .param("roles", List.copyOf(roles))
                .query(UUID.class).list();
    }
}
