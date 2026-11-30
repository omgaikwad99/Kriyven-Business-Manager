package com.kriyven.platform;

import com.kriyven.auth.CurrentUser;
import com.kriyven.auth.User;
import com.kriyven.auth.UserRepository;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.KriyvenProperties;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Platform (Kriyven operator) access. An admin's email must be listed in KRIYVEN_PLATFORM_ADMINS and verified,
 * so nobody can gain admin access just by signing up with a listed address.
 */
@Component
public class PlatformAccess {

    private final Set<String> admins;
    private final UserRepository users;

    public PlatformAccess(KriyvenProperties properties, UserRepository users) {
        this.admins = properties.platform().admins().stream()
                .map(e -> e.trim().toLowerCase(Locale.ROOT)).filter(e -> !e.isEmpty()).collect(Collectors.toSet());
        this.users = users;
    }

    public boolean isAdmin(User user) {
        return user != null && user.emailVerified() && admins.contains(user.email());
    }

    public User requireAdmin() {
        User user = users.findById(CurrentUser.id()).orElseThrow(ApiException::unauthenticated);
        if (!isAdmin(user)) {
            throw ApiException.forbidden("Platform administrators only");
        }
        return user;
    }
}
