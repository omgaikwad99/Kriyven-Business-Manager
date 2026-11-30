package com.kriyven.auth;

import com.kriyven.shared.KriyvenProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/**
 * Issues access tokens that identify the user only; business access is resolved from memberships per request.
 * The "tv" (token version) claim lets a password reset revoke every earlier token.
 */
@Component
public class TokenService {

    public static final String TOKEN_VERSION_CLAIM = "tv";

    private final JwtEncoder encoder;
    private final Clock clock;
    private final Duration ttl;

    public TokenService(JwtEncoder encoder, Clock clock, KriyvenProperties properties) {
        this.encoder = encoder;
        this.clock = clock;
        Duration configured = properties.security().tokenTtl();
        this.ttl = configured == null ? Duration.ofHours(12) : configured;
    }

    public String issue(User user) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(SecurityConfig.ISSUER)
                .subject(user.id().toString())
                .claim(TOKEN_VERSION_CLAIM, user.tokenVersion())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
