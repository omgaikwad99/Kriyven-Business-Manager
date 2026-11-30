package com.kriyven.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.shared.ApiException;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/templates")
public class TemplateController {

    public record TemplateSummary(String key, String name, String description, String industry,
                                  List<String> entityLabels) {
    }

    public record TemplateDetail(String key, String name, String description, String industry, JsonNode config) {
    }

    private final TemplateCatalog catalog;
    private final ConfigCodec codec;

    public TemplateController(TemplateCatalog catalog, ConfigCodec codec) {
        this.catalog = catalog;
        this.codec = codec;
    }

    @GetMapping
    public List<TemplateSummary> list() {
        return catalog.all().stream()
                .map(t -> new TemplateSummary(t.key(), t.name(), t.description(), t.industry(),
                        t.config().entities().stream().map(EntityDef::pluralLabel).toList()))
                .toList();
    }

    @GetMapping("/{key}")
    public TemplateDetail get(@PathVariable String key) {
        var t = catalog.find(key).orElseThrow(() -> ApiException.notFound("Template"));
        return new TemplateDetail(t.key(), t.name(), t.description(), t.industry(), codec.tree(t.config()));
    }
}
