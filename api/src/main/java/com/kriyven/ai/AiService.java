package com.kriyven.ai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.ai.AiProvider.AiUnavailableException;
import com.kriyven.ai.AiProvider.ConfigurationRequest;
import com.kriyven.ai.AiProvider.NoSuggestionException;
import com.kriyven.ai.AiProvider.SupportReply;
import com.kriyven.ai.AiProvider.TemplateHint;
import com.kriyven.business.AccessContext;
import com.kriyven.config.ConfigCodec;
import com.kriyven.config.ConfigService;
import com.kriyven.config.ConfigService.ProposalView;
import com.kriyven.config.ConfigValidator;
import com.kriyven.config.TemplateCatalog;
import com.kriyven.config.ValidationResult;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.shared.ApiException;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * AI is assistive only: it can suggest configurations and answer support questions, but every suggestion is
 * validated against the allowlist, and configuration changes still require explicit owner approval.
 */
@Service
public class AiService {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);
    private static final Set<String> LANGUAGES = Set.of("en", "hi", "mr");

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record OnboardingSuggestion(String templateKey, String rationale, JsonNode config, String provider) {
    }

    public record SupportAnswer(String answer, List<String> sources, String provider) {
    }

    private final AiProvider provider;
    private final ConfigCodec codec;
    private final ConfigValidator validator;
    private final ConfigService configs;
    private final TemplateCatalog templates;

    public AiService(AiProvider provider, ConfigCodec codec, ConfigValidator validator, ConfigService configs,
                     TemplateCatalog templates) {
        this.provider = provider;
        this.codec = codec;
        this.validator = validator;
        this.configs = configs;
        this.templates = templates;
    }

    public OnboardingSuggestion suggestOnboarding(String description, String language) {
        JsonNode out = call(new ConfigurationRequest(description.strip(), language(language), null, hints()));
        BusinessConfig config = validated(out.get("config"));
        String templateKey = out.path("templateKey").isTextual() && templates.find(out.path("templateKey").asText()).isPresent()
                ? out.path("templateKey").asText() : null;
        return new OnboardingSuggestion(templateKey, rationale(out), codec.tree(config), provider.name());
    }

    public ProposalView proposeChange(AccessContext ctx, String request, String language) {
        ctx.requireOwner();
        JsonNode out = call(new ConfigurationRequest(request.strip(), language(language), codec.tree(ctx.config()), hints()));
        BusinessConfig config = validated(out.get("config"));
        return configs.propose(ctx, codec.tree(config), "AI: " + rationale(out), "AI");
    }

    public SupportAnswer support(String question, String language) {
        try {
            SupportReply reply = provider.answerSupport(question.strip(), language(language));
            return new SupportAnswer(reply.answer(), reply.sources(), provider.name());
        } catch (AiUnavailableException e) {
            throw unavailable(e);
        }
    }

    private JsonNode call(ConfigurationRequest request) {
        try {
            JsonNode out = provider.proposeConfiguration(request);
            if (out == null || !out.isObject()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_INVALID", "The AI returned an unusable answer");
            }
            return out;
        } catch (NoSuggestionException e) {
            throw ApiException.unprocessable("AI_NO_SUGGESTION", e.getMessage());
        } catch (AiUnavailableException e) {
            throw unavailable(e);
        }
    }

    /** Model output is untrusted: it must pass the same strict parser and validator as human input. */
    private BusinessConfig validated(JsonNode node) {
        BusinessConfig config;
        try {
            config = codec.parse(node);
        } catch (ApiException e) {
            log.warn("AI provider {} returned a configuration that failed parsing ({} issues)", provider.name(), e.errors().size());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_INVALID",
                    "The AI suggestion was not a valid configuration", e.errors());
        }
        ValidationResult result = validator.validate(config);
        if (!result.valid()) {
            log.warn("AI provider {} returned a configuration with {} validation errors", provider.name(), result.errors().size());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "AI_OUTPUT_INVALID",
                    "The AI suggestion was not a valid configuration", result.errors());
        }
        return config;
    }

    private static String rationale(JsonNode out) {
        String text = out.path("rationale").asText("");
        return text.length() > 400 ? text.substring(0, 400) : text;
    }

    private List<TemplateHint> hints() {
        return templates.all().stream().map(t -> new TemplateHint(t.key(), t.name(), t.description())).toList();
    }

    private static String language(String language) {
        return language != null && LANGUAGES.contains(language) ? language : "en";
    }

    private ApiException unavailable(AiUnavailableException e) {
        log.warn("AI provider {} unavailable: {}", provider.name(), e.getMessage());
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                "The AI assistant is unavailable right now; everything else keeps working");
    }
}
