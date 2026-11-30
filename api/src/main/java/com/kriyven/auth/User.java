package com.kriyven.auth;

import java.time.Instant;
import java.util.UUID;

public record User(UUID id, String email, String passwordHash, String displayName, Instant createdAt,
                   Instant emailVerifiedAt, String phone, int tokenVersion) {

    public static User create(UUID id, String email, String passwordHash, String displayName, Instant createdAt) {
        return new User(id, email, passwordHash, displayName, createdAt, null, null, 0);
    }

    public boolean emailVerified() {
        return emailVerifiedAt != null;
    }
}
