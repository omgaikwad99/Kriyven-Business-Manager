package com.kriyven.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.shared.ApiException;
import com.kriyven.shared.FieldIssue;
import java.io.InputStream;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class ConfigValidatorTest {

    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private final ConfigCodec codec = new ConfigCodec(mapper);
    private final ConfigValidator validator = new ConfigValidator();
    private ObjectNode base;

    @BeforeEach
    void load() throws Exception {
        try (InputStream in = new ClassPathResource("configs/pet-grooming.json").getInputStream()) {
            base = (ObjectNode) mapper.readTree(in);
        }
    }

    private List<FieldIssue> errorsAfter(Consumer<ObjectNode> change) {
        ObjectNode copy = base.deepCopy();
        change.accept(copy);
        return validator.validate(codec.parse(copy)).errors();
    }

    @Test
    void shippedTemplatesAndTheSampleConfigAreValid() throws Exception {
        TemplateCatalog catalog = new TemplateCatalog(mapper, codec, validator);
        assertThat(catalog.all()).extracting(TemplateCatalog.Template::key)
                .contains("printing", "construction", "retail", "other");
        assertThat(validator.validate(codec.parse(base)).errors()).isEmpty();
    }

    @Test
    void unknownPropertiesAreRejectedByTheAllowlist() {
        ObjectNode copy = base.deepCopy();
        ((ObjectNode) copy.at("/entities/0")).put("script", "alert(1)");
        assertThatThrownBy(() -> codec.parse(copy))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).errors().get(0).path()).isEqualTo("entities[0].script"));
    }

    @Test
    void rejectsUnknownTypesDanglingReferencesAndReservedKeys() {
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/0/fields/0")).put("type", "sql")))
                .extracting(FieldIssue::path).contains("entities[0].fields[0].type");
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/1/fields/1")).put("target", "vet")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("unknown entity 'vet'"));
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/0/fields/0")).put("key", "id")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("reserved"));
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/0")).put("key", "Bad Key!")))
                .extracting(FieldIssue::path).contains("entities[0].key");
        assertThat(errorsAfter(c -> c.withArray("/modules").add("payroll")))
                .extracting(FieldIssue::path).anyMatch(p -> p.startsWith("modules["));
    }

    @Test
    void formulasAreArithmeticOnlyAndCannotLeakRestrictedData() {
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/2/fields/6")).put("formula", "price; System.exit(0)")))
                .extracting(FieldIssue::path).contains("entities[2].fields[6].formula");
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/2/fields/6")).put("formula", "price - summary")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("not numeric"));
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/entities/2/fields/6")).remove("restricted")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("restricted"));
        assertThat(errorsAfter(c -> ((ArrayNode) c.at("/entities/2/fields")).addObject()
                .put("key", "loop").put("label", "Loop").put("type", "computed").put("formula", "loop + 1")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("cycle"));
    }

    @Test
    void workflowAutomationAndWidgetReferencesAreChecked() {
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/workflows/0/transitions/0")).put("to", "teleported")))
                .extracting(FieldIssue::path).contains("workflows[0].transitions[0].to");
        assertThat(errorsAfter(c -> ((ArrayNode) c.at("/modules")).remove(2)))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("'approvals' module"));
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/automations/0/actions/0")).put("message", "Cost {{productCost}}")
                .putArray("roles").add("groomer")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("restricted"));
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/automations/0/actions/0")).put("type", "runShell")))
                .extracting(FieldIssue::path).contains("automations[0].actions[0].type");
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/dashboards/0/widgets/1")).put("field", "summary")))
                .extracting(FieldIssue::path).contains("dashboards[0].widgets[1].field");
        assertThat(errorsAfter(c -> ((ObjectNode) c.at("/roles/0")).put("key", "owner")))
                .extracting(FieldIssue::message).anyMatch(m -> m.contains("built-in"));
    }

    @Test
    void diffIsKeyedByIdentity() {
        ObjectNode changed = base.deepCopy();
        ((ObjectNode) changed.at("/entities/2/fields/4")).put("label", "Fee");
        ((ArrayNode) changed.at("/units")).addObject().put("code", "pack").put("label", "Pack");
        JsonNode before = codec.tree(codec.parse(base));
        JsonNode after = codec.tree(codec.parse(changed));
        assertThat(ConfigDiff.diff(before, after)).extracting(ConfigDiff.Entry::path)
                .containsExactlyInAnyOrder("units.pack", "entities.appointment.fields.price.label");
    }
}
