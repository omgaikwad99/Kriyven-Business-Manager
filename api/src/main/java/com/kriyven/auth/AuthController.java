package com.kriyven.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.account.AccountService;
import com.kriyven.business.BusinessService;
import com.kriyven.business.BusinessService.AuthResult;
import com.kriyven.business.BusinessService.Me;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record RegisterRequest(@NotBlank @Email @Size(max = 254) String email,
                                  @NotBlank @Size(min = 8, max = 100) String password,
                                  @NotBlank @Size(max = 120) String displayName,
                                  @NotBlank @Size(max = 120) String businessName,
                                  @Size(max = 40) String templateKey,
                                  JsonNode config,
                                  @Size(max = 12) String referralCode) {
    }

    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 100) String password) {
    }

    public record ResetRequest(@NotBlank @Size(max = 254) String email) {
    }

    public record ResetConfirm(@NotBlank @Size(max = 100) String token, @NotBlank @Size(min = 8, max = 100) String password) {
    }

    public record TokenRequest(@NotBlank @Size(max = 100) String token) {
    }

    public record ProfileUpdate(@Size(max = 120) String displayName, @Size(max = 20) String phone) {
    }

    private final BusinessService businesses;
    private final AccountService accounts;
    private final RateLimiter rateLimiter;
    private final KriyvenProperties properties;

    public AuthController(BusinessService businesses, AccountService accounts, RateLimiter rateLimiter,
                          KriyvenProperties properties) {
        this.businesses = businesses;
        this.accounts = accounts;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResult register(@Valid @RequestBody RegisterRequest r, HttpServletRequest http) {
        rateLimiter.check("register:" + http.getRemoteAddr(), properties.rateLimit().publicPerMinute());
        return businesses.register(new BusinessService.Registration(r.email(), r.password(), r.displayName(),
                r.businessName(), r.templateKey(), r.config(), r.referralCode()));
    }

    @PostMapping("/login")
    public AuthResult login(@Valid @RequestBody LoginRequest r, HttpServletRequest http) {
        rateLimiter.check("login:" + http.getRemoteAddr(), properties.rateLimit().publicPerMinute());
        return businesses.login(r.email(), r.password());
    }

    @GetMapping("/me")
    public Me me() {
        return businesses.me(CurrentUser.id());
    }

    @PatchMapping("/me")
    public Me updateMe(@Valid @RequestBody ProfileUpdate r) {
        accounts.updateProfile(CurrentUser.id(), r.displayName(), r.phone());
        return businesses.me(CurrentUser.id());
    }

    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestReset(@Valid @RequestBody ResetRequest r, HttpServletRequest http) {
        rateLimiter.check("reset:" + http.getRemoteAddr(), Math.max(1, properties.rateLimit().publicPerMinute() / 3));
        accounts.requestPasswordReset(r.email());
    }

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmReset(@Valid @RequestBody ResetConfirm r, HttpServletRequest http) {
        rateLimiter.check("reset-confirm:" + http.getRemoteAddr(), properties.rateLimit().publicPerMinute());
        accounts.confirmPasswordReset(r.token(), r.password());
    }

    @PostMapping("/verify-email/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestVerification() {
        rateLimiter.check("verify:" + CurrentUser.id(), 5);
        accounts.requestVerification(CurrentUser.id());
    }

    @PostMapping("/verify-email/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmVerification(@Valid @RequestBody TokenRequest r, HttpServletRequest http) {
        rateLimiter.check("verify-confirm:" + http.getRemoteAddr(), properties.rateLimit().publicPerMinute());
        accounts.confirmVerification(r.token());
    }
}
