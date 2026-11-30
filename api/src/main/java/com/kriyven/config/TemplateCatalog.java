package com.kriyven.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.shared.ApiException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * Industry templates are JSON data files under {@code classpath:templates/}. Adding a template never
 * requires code changes. Every template is validated at startup so a bad template fails fast.
 */
@Component
public class TemplateCatalog {

    public static final String OTHER = "other";

    public record Template(String key, String name, String description, String industry, int order,
                           List<String> keywords, BusinessConfig config) {
    }

    private final Map<String, Template> templates = new LinkedHashMap<>();

    public TemplateCatalog(ObjectMapper mapper, ConfigCodec codec, ConfigValidator validator) throws IOException {
        Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath*:templates/*.json");
        List<Template> loaded = new ArrayList<>();
        for (Resource resource : resources) {
            JsonNode root;
            try (InputStream in = resource.getInputStream()) {
                root = mapper.readTree(in);
            }
            String key = root.path("key").asText();
            BusinessConfig config = codec.parse(root.get("config"));
            ValidationResult result = validator.validate(config);
            if (!result.valid()) {
                throw new IllegalStateException("Template '" + key + "' is invalid: " + result.errors());
            }
            List<String> keywords = new ArrayList<>();
            root.path("keywords").forEach(k -> keywords.add(k.asText()));
            loaded.add(new Template(key, root.path("name").asText(), root.path("description").asText(),
                    root.path("industry").asText(), root.path("order").asInt(100), List.copyOf(keywords), config));
        }
        loaded.sort(Comparator.comparingInt(Template::order).thenComparing(Template::key));
        loaded.forEach(t -> templates.put(t.key(), t));
        if (!templates.containsKey(OTHER)) {
            throw new IllegalStateException("The 'other' template is required");
        }
    }

    public Collection<Template> all() {
        return templates.values();
    }

    public Optional<Template> find(String key) {
        return Optional.ofNullable(key == null ? null : templates.get(key));
    }

    public Template require(String key) {
        return find(key).orElseThrow(() -> ApiException.validation("templateKey", "unknown template '" + key + "'"));
    }
}
