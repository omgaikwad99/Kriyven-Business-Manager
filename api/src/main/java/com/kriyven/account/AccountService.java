package com.kriyven.account;

import com.kriyven.auth.User;
import com.kriyven.auth.UserRepository;
import com.kriyven.messaging.OutboxService;
import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import com.kriyven.shared.KriyvenProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Password reset and email verification with single-use, hashed, expiring tokens delivered by email.
 * Responses never reveal whether an email address has an account.
 */
@Service
public class AccountService {

    private static final Duration RESET_TTL = Duration.ofHours(1);
    private static final Duration VERIFY_TTL = Duration.ofHours(48);

    private final JdbcClient jdbc;
    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final OutboxService outbox;
    private final KriyvenProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public AccountService(JdbcClient jdbc, UserRepository users, PasswordEncoder passwords, OutboxService outbox,
                          KriyvenProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.passwords = passwords;
        this.outbox = outbox;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public void requestPasswordReset(String email) {
        users.findByEmail(email).ifPresent(user -> {
            String token = issue(user.id(), "RESET", RESET_TTL);
            String link = properties.app().baseUrl() + "/reset-password?token=" + url(token);
            outbox.enqueue(null, Channel.EMAIL, user.email(), "Reset your Kriyven password",
                    "Hello " + user.displayName() + ",\n\nUse this link within 1 hour to choose a new password:\n" + link
                            + "\n\nIf you did not ask for this, you can ignore this email; your password stays the same.");
        });
    }

    @Transactional
    public void confirmPasswordReset(String token, String newPassword) {
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 100) {
            throw ApiException.validation("password", "must be 8 to 100 characters");
        }
        UUID userId = consume(token, "RESET");
        users.updatePassword(userId, passwords.encode(newPassword));
        // Possession of the emailed link also proves ownership of the address.
        users.markEmailVerified(userId, clock.instant());
    }

    @Transactional
    public void sendVerification(User user) {
        if (user.emailVerified()) {
            return;
        }
        String token = issue(user.id(), "VERIFY", VERIFY_TTL);
        String link = properties.app().baseUrl() + "/verify-email?token=" + url(token);
        outbox.enqueue(null, Channel.EMAIL, user.email(), "Confirm your email for Kriyven",
                "Hello " + user.displayName() + ",\n\nPlease confirm your email address:\n" + link
                        + "\n\nThe link is valid for 48 hours.");
    }

    @Transactional
    public void requestVerification(UUID userId) {
        sendVerification(users.findById(userId).orElseThrow(ApiException::unauthenticated));
    }

    @Transactional
    public void confirmVerification(String token) {
        users.markEmailVerified(consume(token, "VERIFY"), clock.instant());
    }

    @Transactional
    public User updateProfile(UUID userId, String displayName, String phone) {
        User user = users.findById(userId).orElseThrow(ApiException::unauthenticated);
        String name = displayName == null || displayName.isBlank() ? user.displayName() : displayName.strip();
        String normalizedPhone = null;
        if (phone != null && !phone.isBlank()) {
            normalizedPhone = OutboxService.normalizePhone(phone);
            if (normalizedPhone == null) {
                throw ApiException.validation("phone", "must be a valid mobile number, e.g. +91 98765 43210");
            }
        }
        users.updateProfile(userId, name, normalizedPhone);
        return users.findById(userId).orElseThrow();
    }

    private String issue(UUID userId, String purpose, Duration ttl) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = clock.instant();
        // Only the newest link of each kind stays valid.
        jdbc.sql("update user_tokens set used_at = ? where user_id = ? and purpose = ? and used_at is null")
                .params(Db.ts(now), userId, purpose).update();
        jdbc.sql("insert into user_tokens (id, user_id, purpose, token_hash, expires_at, created_at) values (?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), userId, purpose, hash(token), Db.ts(now.plus(ttl)), Db.ts(now)).update();
        return token;
    }

    private UUID consume(String token, String purpose) {
        ApiException invalid = new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TOKEN_INVALID",
                "This link is invalid or has expired; please request a new one");
        if (token == null || token.isBlank() || token.length() > 100) {
            throw invalid;
        }
        Instant now = clock.instant();
        var row = jdbc.sql("""
                        select id, user_id from user_tokens
                        where token_hash = ? and purpose = ? and used_at is null and expires_at > ? for update""")
                .params(hash(token), purpose, Db.ts(now))
                .query((rs, i) -> new UUID[]{Db.uuid(rs, "id"), Db.uuid(rs, "user_id")})
                .optional().orElseThrow(() -> invalid);
        jdbc.sql("update user_tokens set used_at = ? where id = ?").params(Db.ts(now), row[0]).update();
        return row[1];
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String url(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
