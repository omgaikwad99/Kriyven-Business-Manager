package com.kriyven.ai;

import com.kriyven.ai.AiService.OnboardingSuggestion;
import com.kriyven.ai.AiService.SupportAnswer;
import com.kriyven.business.TenantAccess;
import com.kriyven.config.ConfigService.ProposalView;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AiController {

    public record OnboardingRequest(@NotBlank @Size(max = 2000) String description, @Size(max = 5) String language) {
    }

    public record ChangeRequest(@NotBlank @Size(max = 2000) String request, @Size(max = 5) String language) {
    }

    public record SupportRequest(@NotBlank @Size(max = 1000) String question, @Size(max = 5) String language) {
    }

    private final AiService ai;
    private final TenantAccess access;
    private final RateLimiter rateLimiter;
    private final KriyvenProperties properties;

    public AiController(AiService ai, TenantAccess access, RateLimiter rateLimiter, KriyvenProperties properties) {
        this.ai = ai;
        this.access = access;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @PostMapping("/api/ai/onboarding/suggest")
    public OnboardingSuggestion suggest(@Valid @RequestBody OnboardingRequest r, HttpServletRequest http) {
        rateLimiter.check("ai:" + http.getRemoteAddr(), properties.rateLimit().aiPerMinute());
        return ai.suggestOnboarding(r.description(), r.language());
    }

    @PostMapping("/api/ai/support")
    public SupportAnswer support(@Valid @RequestBody SupportRequest r, HttpServletRequest http) {
        rateLimiter.check("ai:" + http.getRemoteAddr(), properties.rateLimit().aiPerMinute());
        return ai.support(r.question(), r.language());
    }

    @PostMapping("/api/businesses/{businessId}/ai/config-proposals")
    @ResponseStatus(HttpStatus.CREATED)
    public ProposalView propose(@PathVariable UUID businessId, @Valid @RequestBody ChangeRequest r) {
        var ctx = access.require(businessId);
        rateLimiter.check("ai-business:" + businessId, properties.rateLimit().aiPerMinute());
        return ai.proposeChange(ctx, r.request(), r.language());
    }
}
