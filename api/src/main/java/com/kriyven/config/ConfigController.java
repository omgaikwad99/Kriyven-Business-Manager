package com.kriyven.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.business.TenantAccess;
import com.kriyven.config.ConfigService.ProposalView;
import com.kriyven.config.ConfigService.VersionView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/businesses/{businessId}/config")
public class ConfigController {

    public record ProposalRequest(@NotNull JsonNode config, @Size(max = 500) String summary) {
    }

    public record TemplateProposalRequest(@NotBlank @Size(max = 40) String templateKey) {
    }

    private final TenantAccess access;
    private final ConfigService configs;
    private final TemplateCatalog templates;

    public ConfigController(TenantAccess access, ConfigService configs, TemplateCatalog templates) {
        this.access = access;
        this.configs = configs;
        this.templates = templates;
    }

    @GetMapping
    public VersionView active(@PathVariable UUID businessId) {
        return configs.activeView(access.require(businessId));
    }

    @GetMapping("/versions")
    public List<VersionView> versions(@PathVariable UUID businessId) {
        return configs.list(access.require(businessId));
    }

    @GetMapping("/versions/{version}")
    public VersionView version(@PathVariable UUID businessId, @PathVariable int version) {
        return configs.get(access.require(businessId), version);
    }

    @PostMapping("/versions/{version}/restore")
    @ResponseStatus(HttpStatus.CREATED)
    public ProposalView restore(@PathVariable UUID businessId, @PathVariable int version) {
        return configs.restore(access.require(businessId), version);
    }

    @PostMapping("/proposals")
    @ResponseStatus(HttpStatus.CREATED)
    public ProposalView propose(@PathVariable UUID businessId, @Valid @RequestBody ProposalRequest request) {
        return configs.propose(access.require(businessId), request.config(), request.summary(), "MANUAL");
    }

    @PostMapping("/template-proposals")
    @ResponseStatus(HttpStatus.CREATED)
    public ProposalView proposeTemplate(@PathVariable UUID businessId,
                                        @Valid @RequestBody TemplateProposalRequest request) {
        var ctx = access.require(businessId);
        var template = templates.require(request.templateKey());
        return configs.propose(ctx, configs.tree(template.config()), "Apply template: " + template.name(), "TEMPLATE");
    }

    @GetMapping("/proposals/{version}")
    public ProposalView proposal(@PathVariable UUID businessId, @PathVariable int version) {
        return configs.preview(access.require(businessId), version);
    }

    @PostMapping("/proposals/{version}/approve")
    public VersionView approve(@PathVariable UUID businessId, @PathVariable int version) {
        return configs.approve(access.require(businessId), version);
    }

    @PostMapping("/proposals/{version}/reject")
    public VersionView reject(@PathVariable UUID businessId, @PathVariable int version) {
        return configs.reject(access.require(businessId), version);
    }
}
