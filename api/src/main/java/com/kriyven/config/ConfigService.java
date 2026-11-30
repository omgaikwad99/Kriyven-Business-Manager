package com.kriyven.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.audit.AuditService;
import com.kriyven.business.AccessContext;
import com.kriyven.business.BusinessRepository;
import com.kriyven.business.MembershipRepository;
import com.kriyven.config.ConfigVersionRepository.ConfigVersion;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.inventory.InventoryRepository;
import com.kriyven.records.RecordRepository;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.FieldIssue;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configuration lifecycle: propose → validate (schema + data compatibility) → preview diff → owner approves →
 * new active version. Prior versions are retained; restoring creates a new proposal.
 */
@Service
public class ConfigService {

    public record Active(int version, BusinessConfig config) {
    }

    public record VersionView(int version, String status, String source, String summary, Integer baseVersion,
                              UUID createdBy, Instant createdAt, UUID decidedBy, Instant decidedAt,
                              @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode config) {
    }

    public record ProposalView(VersionView proposal, List<ConfigDiff.Entry> diff, List<String> warnings) {
    }

    private final ConfigVersionRepository versions;
    private final ConfigCodec codec;
    private final ConfigValidator validator;
    private final RecordRepository records;
    private final InventoryRepository inventory;
    private final MembershipRepository memberships;
    private final BusinessRepository businesses;
    private final AuditService audit;
    private final Clock clock;
    private final Map<UUID, BusinessConfig> parsed = new ConcurrentHashMap<>();

    public ConfigService(ConfigVersionRepository versions, ConfigCodec codec, ConfigValidator validator,
                         RecordRepository records, InventoryRepository inventory, MembershipRepository memberships,
                         BusinessRepository businesses, AuditService audit, Clock clock) {
        this.versions = versions;
        this.codec = codec;
        this.validator = validator;
        this.records = records;
        this.inventory = inventory;
        this.memberships = memberships;
        this.businesses = businesses;
        this.audit = audit;
        this.clock = clock;
    }

    public Active active(UUID businessId) {
        ConfigVersion v = versions.active(businessId)
                .orElseThrow(() -> new IllegalStateException("Business " + businessId + " has no active configuration"));
        return new Active(v.version(), config(v));
    }

    private BusinessConfig config(ConfigVersion v) {
        if (parsed.size() > 1_000) {
            parsed.clear();
        }
        return parsed.computeIfAbsent(v.id(), id -> codec.parse(v.configJson()));
    }

    /** Parses and validates a configuration, throwing {@code CONFIG_INVALID} with all problems found. */
    public BusinessConfig parseValid(JsonNode node) {
        BusinessConfig config = codec.parse(node);
        ValidationResult result = validator.validate(config);
        if (!result.valid()) {
            throw ConfigCodec.invalid(result.errors());
        }
        return config;
    }

    public JsonNode tree(BusinessConfig config) {
        return codec.tree(config);
    }

    @Transactional
    public void createInitial(UUID businessId, BusinessConfig config, String source, String summary, UUID actor) {
        Instant now = clock.instant();
        versions.insert(new ConfigVersion(UUID.randomUUID(), businessId, 1, "ACTIVE", source, truncate(summary),
                null, codec.write(config), actor, now, actor, now));
        audit.record(businessId, actor, "CONFIG_INITIALIZED", "config", "1", Map.of("source", source));
    }

    public List<VersionView> list(AccessContext ctx) {
        return versions.list(ctx.businessId()).stream().map(v -> view(v, false)).toList();
    }

    public VersionView get(AccessContext ctx, int version) {
        ConfigVersion v = versions.find(ctx.businessId(), version)
                .orElseThrow(() -> ApiException.notFound("Configuration version"));
        ctx.requireOwner();
        return view(v, true);
    }

    public VersionView activeView(AccessContext ctx) {
        ctx.requireOwner();
        return view(versions.active(ctx.businessId()).orElseThrow(), true);
    }

    @Transactional
    public ProposalView propose(AccessContext ctx, JsonNode node, String summary, String source) {
        ctx.requireOwner();
        BusinessConfig next = codec.parse(node);
        ValidationResult result = validator.validate(next);
        List<FieldIssue> errors = new ArrayList<>(result.errors());
        if (errors.isEmpty()) {
            errors.addAll(compatibility(ctx.businessId(), next));
        }
        if (!errors.isEmpty()) {
            throw ConfigCodec.invalid(errors);
        }
        int number = versions.nextVersion(ctx.businessId());
        ConfigVersion proposal = new ConfigVersion(UUID.randomUUID(), ctx.businessId(), number, "PROPOSED", source,
                truncate(summary), ctx.configVersion(), codec.write(next), ctx.userId(), clock.instant(), null, null);
        versions.insert(proposal);
        audit.record(ctx.businessId(), ctx.userId(), "CONFIG_PROPOSED", "config", String.valueOf(number),
                Map.of("source", source, "baseVersion", ctx.configVersion()));
        return proposalView(proposal, ctx.config(), next, result.warnings());
    }

    public ProposalView preview(AccessContext ctx, int version) {
        ctx.requireOwner();
        ConfigVersion v = versions.find(ctx.businessId(), version)
                .orElseThrow(() -> ApiException.notFound("Configuration version"));
        BusinessConfig next = config(v);
        return proposalView(v, ctx.config(), next, validator.validate(next).warnings());
    }

    @Transactional
    public VersionView approve(AccessContext ctx, int version) {
        ctx.requireOwner();
        businesses.lock(ctx.businessId());
        ConfigVersion proposal = versions.find(ctx.businessId(), version)
                .orElseThrow(() -> ApiException.notFound("Configuration version"));
        if (!"PROPOSED".equals(proposal.status())) {
            throw ApiException.conflict("Only proposed versions can be approved (this one is " + proposal.status() + ")");
        }
        ConfigVersion active = versions.active(ctx.businessId()).orElseThrow();
        if (proposal.baseVersion() == null || proposal.baseVersion() != active.version()) {
            throw ApiException.conflict("This proposal was based on version " + proposal.baseVersion()
                    + " but version " + active.version() + " is now active; please create a new proposal");
        }
        BusinessConfig next = codec.parse(proposal.configJson());
        List<FieldIssue> errors = new ArrayList<>(validator.validate(next).errors());
        if (errors.isEmpty()) {
            errors.addAll(compatibility(ctx.businessId(), next));
        }
        if (!errors.isEmpty()) {
            throw ConfigCodec.invalid(errors);
        }
        Instant now = clock.instant();
        versions.supersede(active.id());
        versions.decide(proposal.id(), "ACTIVE", ctx.userId(), now);
        for (EntityDef e : next.entities()) {
            next.workflowOf(e).ifPresent(w -> records.assignInitialStage(ctx.businessId(), e.key(), w.initialStage()));
        }
        businesses.updateType(ctx.businessId(), next.businessType());
        audit.record(ctx.businessId(), ctx.userId(), "CONFIG_APPROVED", "config", String.valueOf(version),
                Map.of("previousVersion", active.version(), "source", proposal.source()));
        return view(versions.find(ctx.businessId(), version).orElseThrow(), true);
    }

    @Transactional
    public VersionView reject(AccessContext ctx, int version) {
        ctx.requireOwner();
        ConfigVersion proposal = versions.find(ctx.businessId(), version)
                .orElseThrow(() -> ApiException.notFound("Configuration version"));
        if (!"PROPOSED".equals(proposal.status())) {
            throw ApiException.conflict("Only proposed versions can be rejected");
        }
        versions.decide(proposal.id(), "REJECTED", ctx.userId(), clock.instant());
        audit.record(ctx.businessId(), ctx.userId(), "CONFIG_REJECTED", "config", String.valueOf(version), Map.of());
        return view(versions.find(ctx.businessId(), version).orElseThrow(), true);
    }

    @Transactional
    public ProposalView restore(AccessContext ctx, int version) {
        ctx.requireOwner();
        ConfigVersion old = versions.find(ctx.businessId(), version)
                .orElseThrow(() -> ApiException.notFound("Configuration version"));
        return propose(ctx, codec.tree(config(old)), "Restore version " + version, "RESTORE");
    }

    /** Changes that would orphan existing data are rejected rather than silently destroying it. */
    List<FieldIssue> compatibility(UUID businessId, BusinessConfig next) {
        List<FieldIssue> issues = new ArrayList<>();
        records.countByEntity(businessId).forEach((entity, count) -> {
            if (count > 0 && next.entity(entity).isEmpty()) {
                issues.add(new FieldIssue("entities", "entity '" + entity + "' has " + count
                        + " existing records and cannot be removed"));
            }
        });
        records.stagesInUse(businessId).forEach((entity, stages) ->
                next.entity(entity).flatMap(next::workflowOf).ifPresent(w -> {
                    for (String stage : stages) {
                        if (w.stage(stage).isEmpty()) {
                            issues.add(new FieldIssue("workflows." + w.key(), "stage '" + stage
                                    + "' is used by existing '" + entity + "' records and cannot be removed"));
                        }
                    }
                }));
        for (String role : memberships.rolesInUse(businessId)) {
            if (!ConfigValidator.OWNER.equals(role) && next.role(role).isEmpty()) {
                issues.add(new FieldIssue("roles", "role '" + role + "' is assigned to members and cannot be removed"));
            }
        }
        for (String unit : inventory.unitsInUse(businessId)) {
            if (next.unit(unit).isEmpty()) {
                issues.add(new FieldIssue("units", "unit '" + unit + "' is used by items and cannot be removed"));
            }
        }
        for (String category : inventory.categoriesInUse(businessId)) {
            if (next.category(category).isEmpty()) {
                issues.add(new FieldIssue("categories", "category '" + category + "' is used by items and cannot be removed"));
            }
        }
        return issues;
    }

    private ProposalView proposalView(ConfigVersion v, BusinessConfig current, BusinessConfig next, List<String> base) {
        List<String> warnings = new ArrayList<>(base);
        for (EntityDef before : current.entities()) {
            next.entity(before.key()).ifPresent(after -> {
                for (FieldDef f : before.fields()) {
                    if (after.field(f.key()).isEmpty()) {
                        warnings.add("Field '" + f.label() + "' removed from " + before.label()
                                + ": existing values are kept but hidden");
                    }
                }
            });
        }
        for (String module : current.modules()) {
            if (!next.moduleEnabled(module)) {
                warnings.add("Module '" + module + "' will be disabled");
            }
        }
        return new ProposalView(view(v, true), ConfigDiff.diff(codec.tree(current), codec.tree(next)), warnings);
    }

    private VersionView view(ConfigVersion v, boolean withConfig) {
        return new VersionView(v.version(), v.status(), v.source(), v.summary(), v.baseVersion(), v.createdBy(),
                v.createdAt(), v.decidedBy(), v.decidedAt(), withConfig ? codec.tree(config(v)) : null);
    }

    private static String truncate(String s) {
        return s == null ? null : (s.length() > 500 ? s.substring(0, 500) : s);
    }

    public static final Set<String> SOURCES = Set.of("TEMPLATE", "MANUAL", "AI", "RESTORE", "ONBOARDING");
}
