package com.kriyven.business;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.account.AccountService;
import com.kriyven.audit.AuditService;
import com.kriyven.auth.TokenService;
import com.kriyven.auth.User;
import com.kriyven.auth.UserRepository;
import com.kriyven.billing.PlanService;
import com.kriyven.business.BusinessRepository.BusinessSummary;
import com.kriyven.business.BusinessRepository.Referred;
import com.kriyven.business.MembershipRepository.MemberView;
import com.kriyven.business.MembershipRepository.Membership;
import com.kriyven.config.ConfigService;
import com.kriyven.config.ConfigValidator;
import com.kriyven.config.ConfigVisibility;
import com.kriyven.config.TemplateCatalog;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.platform.ActivityTracker;
import com.kriyven.platform.PlatformAccess;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.Db;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BusinessService {

    public record UserView(UUID id, String email, String displayName, boolean emailVerified, String phone,
                           boolean platformAdmin) {
    }

    public record BusinessView(UUID id, String name, String businessType, String currency, String timezone,
                               String referralCode) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AuthResult(String token, UserView user, BusinessView business) {
    }

    public record MembershipView(UUID businessId, String businessName, String businessType, String role) {
    }

    public record Me(UserView user, List<MembershipView> memberships) {
    }

    public record Workspace(BusinessView business, String role, int configVersion, BusinessConfig config,
                            Permissions permissions) {
    }

    public record ReferralSummary(String referralCode, int referredCount, List<Referred> referred) {
    }

    public record Registration(String email, String password, String displayName, String businessName,
                               String templateKey, JsonNode config, String referralCode) {
    }

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final String dummyHash;

    private final UserRepository users;
    private final BusinessRepository businesses;
    private final MembershipRepository memberships;
    private final ConfigService configs;
    private final TemplateCatalog templates;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final AuditService audit;
    private final AccountService accounts;
    private final PlanService plans;
    private final PlatformAccess platform;
    private final ActivityTracker activity;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public BusinessService(UserRepository users, BusinessRepository businesses, MembershipRepository memberships,
                           ConfigService configs, TemplateCatalog templates, PasswordEncoder passwords,
                           TokenService tokens, AuditService audit, AccountService accounts, PlanService plans,
                           PlatformAccess platform, ActivityTracker activity, Clock clock) {
        this.users = users;
        this.businesses = businesses;
        this.memberships = memberships;
        this.configs = configs;
        this.templates = templates;
        this.passwords = passwords;
        this.tokens = tokens;
        this.audit = audit;
        this.accounts = accounts;
        this.plans = plans;
        this.platform = platform;
        this.activity = activity;
        this.clock = clock;
        // Used so unknown emails take as long to reject as wrong passwords.
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public AuthResult register(Registration r) {
        String email = UserRepository.normalizeEmail(r.email());
        if (users.findByEmail(email).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "An account with this email already exists");
        }
        BusinessConfig config;
        String source;
        String summary;
        if (r.config() != null && !r.config().isNull()) {
            config = configs.parseValid(r.config());
            source = "ONBOARDING";
            summary = "Initial setup from onboarding";
        } else {
            var template = templates.require(r.templateKey() == null ? TemplateCatalog.OTHER : r.templateKey());
            config = template.config();
            source = "TEMPLATE";
            summary = "Initial setup from template: " + template.name();
        }
        User user = User.create(UUID.randomUUID(), email, passwords.encode(r.password()), r.displayName().strip(),
                clock.instant());
        users.insert(user);
        Business business = createBusiness(user.id(), r.businessName(), config, source, summary, r.referralCode());
        accounts.sendVerification(user);
        return new AuthResult(tokens.issue(user), userView(user), businessView(business));
    }

    @Transactional
    public Business createBusiness(UUID ownerId, String name, BusinessConfig config, String source, String summary,
                                   String referralCode) {
        Instant now = clock.instant();
        UUID referrer = referralCode == null || referralCode.isBlank() ? null
                : businesses.findByReferralCode(referralCode.trim().toUpperCase(Locale.ROOT)).map(Business::id).orElse(null);
        Business business = new Business(UUID.randomUUID(), name.strip(), config.businessType(), "INR",
                Db.BUSINESS_ZONE.getId(), newReferralCode(), referrer, now);
        businesses.insert(business);
        memberships.insert(new Membership(UUID.randomUUID(), business.id(), ownerId, ConfigValidator.OWNER, now));
        plans.initialize(business.id());
        // Signing up counts as day-0 activity for retention cohorts.
        activity.touch(business.id(), ownerId);
        configs.createInitial(business.id(), config, source, summary, ownerId);
        audit.record(business.id(), ownerId, "BUSINESS_CREATED", "business", business.id().toString(),
                referrer == null ? Map.of("businessType", config.businessType())
                        : Map.of("businessType", config.businessType(), "referredBy", referrer.toString()));
        return business;
    }

    @Transactional
    public Business createAdditional(UUID ownerId, String name, String templateKey) {
        var template = templates.require(templateKey == null ? TemplateCatalog.OTHER : templateKey);
        return createBusiness(ownerId, name, template.config(), "TEMPLATE",
                "Initial setup from template: " + template.name(), null);
    }

    public AuthResult login(String email, String password) {
        var user = users.findByEmail(email);
        boolean ok = passwords.matches(password, user.map(User::passwordHash).orElse(dummyHash));
        if (user.isEmpty() || !ok) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is incorrect");
        }
        return new AuthResult(tokens.issue(user.get()), userView(user.get()), null);
    }

    public Me me(UUID userId) {
        User user = users.findById(userId).orElseThrow(ApiException::unauthenticated);
        List<MembershipView> list = businesses.listForUser(userId).stream()
                .map(b -> new MembershipView(b.id(), b.name(), b.businessType(), b.role()))
                .toList();
        return new Me(userView(user), list);
    }

    public List<BusinessSummary> list(UUID userId) {
        return businesses.listForUser(userId);
    }

    public Workspace workspace(AccessContext ctx) {
        Business business = businesses.findById(ctx.businessId()).orElseThrow(() -> ApiException.notFound("Business"));
        return new Workspace(businessView(business), ctx.role(), ctx.configVersion(),
                ConfigVisibility.forMember(ctx.config(), ctx.role(), ctx.permissions()), ctx.permissions());
    }

    public List<MemberView> members(AccessContext ctx) {
        ctx.requireOwner();
        return memberships.members(ctx.businessId());
    }

    @Transactional
    public MemberView addMember(AccessContext ctx, String email, String displayName, String password, String role) {
        ctx.requireOwner();
        if (!ConfigValidator.OWNER.equals(role) && ctx.config().role(role).isEmpty()) {
            throw ApiException.validation("role", "unknown role '" + role + "'");
        }
        String normalized = UserRepository.normalizeEmail(email);
        User user = users.findByEmail(normalized).orElse(null);
        if (user != null && memberships.find(ctx.businessId(), user.id()).isPresent()) {
            throw ApiException.conflict("This person is already a member");
        }
        plans.checkCanAddMember(ctx.businessId());
        if (user == null) {
            if (password == null || password.length() < 8) {
                throw ApiException.validation("password", "an initial password of at least 8 characters is required");
            }
            user = User.create(UUID.randomUUID(), normalized, passwords.encode(password),
                    displayName == null || displayName.isBlank() ? normalized : displayName.strip(), clock.instant());
            users.insert(user);
            accounts.sendVerification(user);
        }
        memberships.insert(new Membership(UUID.randomUUID(), ctx.businessId(), user.id(), role, clock.instant()));
        audit.record(ctx.businessId(), ctx.userId(), "MEMBER_ADDED", "user", user.id().toString(), Map.of("role", role));
        return new MemberView(user.id(), user.email(), user.displayName(), role);
    }

    public ReferralSummary referrals(AccessContext ctx) {
        Business business = businesses.findById(ctx.businessId()).orElseThrow(() -> ApiException.notFound("Business"));
        List<Referred> referred = ctx.owner() ? businesses.referredBy(ctx.businessId()) : List.of();
        return new ReferralSummary(business.referralCode(), referred.size(), referred);
    }

    private String newReferralCode() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            }
            if (businesses.findByReferralCode(sb.toString()).isEmpty()) {
                return sb.toString();
            }
        }
        throw new IllegalStateException("Could not generate a unique referral code");
    }

    private UserView userView(User u) {
        return new UserView(u.id(), u.email(), u.displayName(), u.emailVerified(), u.phone(), platform.isAdmin(u));
    }

    private static BusinessView businessView(Business b) {
        return new BusinessView(b.id(), b.name(), b.businessType(), b.currency(), b.timezone(), b.referralCode());
    }
}
