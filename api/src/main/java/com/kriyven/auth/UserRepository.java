package com.kriyven.auth;

import com.kriyven.shared.Db;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private static final RowMapper<User> MAPPER = (rs, i) -> new User(
            Db.uuid(rs, "id"), rs.getString("email"), rs.getString("password_hash"),
            rs.getString("display_name"), Db.instant(rs, "created_at"), Db.instant(rs, "email_verified_at"),
            rs.getString("phone"), rs.getInt("token_version"));

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    public void insert(User user) {
        jdbc.sql("insert into users (id, email, password_hash, display_name, created_at) values (?, ?, ?, ?, ?)")
                .params(user.id(), user.email(), user.passwordHash(), user.displayName(), Db.ts(user.createdAt()))
                .update();
    }

    public Optional<User> findByEmail(String email) {
        return jdbc.sql("select * from users where email = ?").param(normalizeEmail(email)).query(MAPPER).optional();
    }

    public Optional<User> findById(UUID id) {
        return jdbc.sql("select * from users where id = ?").param(id).query(MAPPER).optional();
    }

    public Optional<Integer> tokenVersion(UUID id) {
        return jdbc.sql("select token_version from users where id = ?").param(id).query(Integer.class).optional();
    }

    /** Changes the password and invalidates every previously issued access token. */
    public void updatePassword(UUID id, String passwordHash) {
        jdbc.sql("update users set password_hash = ?, token_version = token_version + 1 where id = ?")
                .params(passwordHash, id).update();
    }

    public void markEmailVerified(UUID id, java.time.Instant at) {
        jdbc.sql("update users set email_verified_at = coalesce(email_verified_at, ?) where id = ?")
                .params(Db.ts(at), id).update();
    }

    public void updateProfile(UUID id, String displayName, String phone) {
        jdbc.sql("update users set display_name = ?, phone = ? where id = ?").params(displayName, phone, id).update();
    }
}
