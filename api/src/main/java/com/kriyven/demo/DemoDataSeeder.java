package com.kriyven.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.kriyven.auth.UserRepository;
import com.kriyven.business.AccessContext;
import com.kriyven.business.BusinessService;
import com.kriyven.business.TenantAccess;
import com.kriyven.inventory.InventoryService;
import com.kriyven.inventory.InventoryService.ItemInput;
import com.kriyven.inventory.InventoryService.MoveInput;
import com.kriyven.messaging.OutboxService;
import com.kriyven.records.RecordService;
import com.kriyven.workflow.WorkflowService;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * Seeds fictional demo businesses from {@code classpath:demo/*.json} scripts (local profile only). The scripts are
 * data; this runner only knows generic steps: create record, transition, create item, move stock.
 * String values starting with {@code $} refer to ids created by earlier steps.
 */
@Component
@ConditionalOnProperty(name = "kriyven.demo.seed", havingValue = "true")
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    public static final String PASSWORD = "demo-pass-123";

    private final BusinessService businesses;
    private final TenantAccess access;
    private final RecordService records;
    private final WorkflowService workflows;
    private final InventoryService inventory;
    private final UserRepository users;
    private final OutboxService outbox;
    private final Clock clock;
    private final ObjectMapper mapper;

    public DemoDataSeeder(BusinessService businesses, TenantAccess access, RecordService records,
                          WorkflowService workflows, InventoryService inventory, UserRepository users,
                          OutboxService outbox, Clock clock, ObjectMapper mapper) {
        this.businesses = businesses;
        this.access = access;
        this.records = records;
        this.workflows = workflows;
        this.inventory = inventory;
        this.users = users;
        this.outbox = outbox;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        Resource[] scripts = new PathMatchingResourcePatternResolver().getResources("classpath*:demo/*.json");
        for (Resource script : scripts) {
            JsonNode root;
            try (InputStream in = script.getInputStream()) {
                root = mapper.readTree(in);
            }
            String ownerEmail = root.path("owner").path("email").asText();
            if (users.findByEmail(ownerEmail).isPresent()) {
                continue;
            }
            seed(root);
            log.info("Demo business '{}' ready: log in as {} with password '{}'",
                    root.path("businessName").asText(), ownerEmail, PASSWORD);
        }
    }

    private void seed(JsonNode root) {
        var result = businesses.register(new BusinessService.Registration(root.path("owner").path("email").asText(),
                PASSWORD, root.path("owner").path("displayName").asText(), root.path("businessName").asText(),
                root.path("templateKey").asText(), null, null));
        AccessContext ctx = access.forUser(result.business().id(), result.user().id());
        List<String> demoEmails = new ArrayList<>(List.of(result.user().email()));
        for (JsonNode m : root.path("members")) {
            demoEmails.add(businesses.addMember(ctx, m.path("email").asText(), m.path("displayName").asText(), PASSWORD,
                    m.path("role").asText()).email());
        }
        // Demo accounts use fictional addresses: treat them as verified and never email them.
        for (String email : demoEmails) {
            users.findByEmail(email).ifPresent(u -> users.markEmailVerified(u.id(), clock.instant()));
            outbox.discardQueued(email);
        }
        Map<String, UUID> refs = new HashMap<>();
        for (JsonNode step : root.path("steps")) {
            if (step.has("create")) {
                UUID id = records.create(ctx, step.path("create").asText(), resolve(step.path("data"), refs), null).id();
                refs.put(step.path("ref").asText(id.toString()), id);
            } else if (step.has("transition")) {
                workflows.transition(ctx, step.path("entity").asText(), refs.get(step.path("transition").asText()),
                        step.path("to").asText(), step.path("comment").asText(null), Map.of());
            } else if (step.has("item")) {
                JsonNode d = step.path("data");
                var item = inventory.create(ctx, new ItemInput(d.path("sku").asText(), d.path("name").asText(),
                        d.path("unit").asText(), d.path("category").asText(null),
                        d.hasNonNull("lowStockThreshold") ? d.get("lowStockThreshold").decimalValue() : null,
                        d.path("data").isMissingNode() ? null : d.get("data")));
                refs.put(step.path("item").asText(), item.id());
            } else if (step.has("move")) {
                inventory.move(ctx, new MoveInput(refs.get(step.path("move").asText()), step.path("type").asText(),
                        new BigDecimal(step.path("quantity").asText()), step.path("reason").asText(null),
                        step.hasNonNull("record") ? refs.get(step.path("record").asText()) : null), null);
            }
        }
    }

    private JsonNode resolve(JsonNode data, Map<String, UUID> refs) {
        ObjectNode out = data.deepCopy();
        for (Iterator<Map.Entry<String, JsonNode>> it = out.fields(); it.hasNext(); ) {
            var entry = it.next();
            String text = entry.getValue().asText();
            if (entry.getValue().isTextual() && text.startsWith("$") && refs.containsKey(text.substring(1))) {
                entry.setValue(TextNode.valueOf(refs.get(text.substring(1)).toString()));
            }
        }
        return out;
    }
}
