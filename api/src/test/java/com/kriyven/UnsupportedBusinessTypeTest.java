package com.kriyven;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/**
 * Acceptance: a business type that Kriyven has never seen (no template, no code) is set up purely through
 * configuration and then operated end to end — records, references, validation, computed and rollup fields,
 * roles and restricted fields, workflow with approval, automations, dashboard, report and inventory.
 * Everything happens through the public HTTP API; no application source code is involved.
 */
class UnsupportedBusinessTypeTest extends ApiTestSupport {

    @Test
    void petGroomingSalonIsConfiguredAndOperatedWithoutCodeChanges() throws Exception {
        // There is no template (and no code) for this business type.
        Response templates = get("/api/templates", null);
        assertThat(templates.body().findValuesAsText("key")).contains("other").doesNotContain("petGrooming");

        // 1. Self-service sign-up as "Other business", then submit a configuration proposal.
        Session owner = register("other");
        JsonNode config = resource("configs/pet-grooming.json");
        Response proposal = post(base(owner) + "/config/proposals", owner,
                Map.of("config", config, "summary", "Set up the salon"));
        assertThat(proposal.status()).isEqualTo(201);
        assertThat(proposal.at("/proposal/status").asText()).isEqualTo("PROPOSED");
        assertThat(paths(proposal.at("/diff")))
                .contains("entities.appointment", "workflows.visitFlow", "units.bottle", "roles.groomer");

        // Nothing changes until the owner approves.
        assertThat(get(base(owner) + "/workspace", owner).at("/config/businessType").asText()).isEqualTo("other");
        int version = proposal.at("/proposal/version").asInt();
        assertThat(post(base(owner) + "/config/proposals/" + version + "/approve", owner, null).status()).isEqualTo(200);

        Response workspace = get(base(owner) + "/workspace", owner);
        assertThat(workspace.at("/configVersion").asInt()).isEqualTo(version);
        assertThat(workspace.at("/config/businessType").asText()).isEqualTo("petGrooming");
        assertThat(workspace.at("/config/terminology/customers").asText()).isEqualTo("Pet parents");
        assertThat(workspace.body().at("/config/entities").findValuesAsText("key"))
                .contains("petParent", "pet", "appointment");

        // 2. Custom entities, references and field validation.
        String parent = createId(owner, "petParent", Map.of("name", "Anita Rao", "phone", "+91 90000 00001"));
        String pet = createId(owner, "pet", Map.of("name", "Bruno", "parent", parent, "species", "dog", "weightKg", 18.5));
        Response badOption = createRecord(owner, "pet", Map.of("name", "Polly", "parent", parent, "species", "parrot"));
        assertThat(badOption.status()).isEqualTo(422);
        assertThat(badOption.body().findValuesAsText("path")).contains("data.species");
        Response unknownField = createRecord(owner, "pet", Map.of("name", "Tom", "parent", parent, "species", "cat",
                "favouriteToy", "ball"));
        assertThat(unknownField.status()).isEqualTo(422);
        Response danglingReference = createRecord(owner, "pet", Map.of("name", "Tom", "species", "cat",
                "parent", "00000000-0000-0000-0000-000000000000"));
        assertThat(danglingReference.status()).isEqualTo(422);

        // 3. A custom role defined in configuration; restricted (financial) fields are hidden from it.
        Session groomer = addMember(owner, "groomer");
        Response forbiddenCost = createRecord(groomer, "appointment", Map.of("summary", "Bruno full bath", "pet", pet,
                "service", "bath", "visitDate", "2026-12-01", "price", 799, "productCost", 120));
        assertThat(forbiddenCost.status()).isEqualTo(422);
        String appointment = createId(groomer, "appointment", Map.of("summary", "Bruno full bath", "pet", pet,
                "service", "bath", "visitDate", "2026-12-01", "price", 799));

        Response ownerView = get(records(owner, "appointment") + "/" + appointment, owner);
        Response edited = patch(records(owner, "appointment") + "/" + appointment, owner,
                Map.of("data", Map.of("productCost", 250), "version", ownerView.at("/version").asInt()));
        assertThat(edited.status()).isEqualTo(200);
        assertThat(edited.at("/data/margin").decimalValue()).isEqualByComparingTo("549.00");
        assertThat(edited.at("/data/paid").asBoolean(true)).isFalse();

        Response groomerView = get(records(groomer, "appointment") + "/" + appointment, groomer);
        assertThat(groomerView.at("/stage").asText()).isEqualTo("booked");
        assertThat(groomerView.at("/title").asText()).isEqualTo("Bruno full bath");
        assertThat(groomerView.at("/data").has("productCost")).isFalse();
        assertThat(groomerView.at("/data").has("margin")).isFalse();
        Response groomerWorkspace = get(base(groomer) + "/workspace", groomer);
        assertThat(groomerWorkspace.at("/permissions/canManageConfig").asBoolean()).isFalse();
        assertThat(groomerWorkspace.body().at("/config/entities").findValuesAsText("key")).doesNotContain("margin");
        assertThat(post(base(groomer) + "/config/proposals", groomer, Map.of("config", config)).status()).isEqualTo(403);
        Response stale = patch(records(owner, "appointment") + "/" + appointment, owner,
                Map.of("data", Map.of("price", 899), "version", ownerView.at("/version").asInt()));
        assertThat(stale.status()).isEqualTo(409);

        // 4. Configured workflow: role-based transition, required fields and an approval step.
        assertThat(transition(groomer, "appointment", appointment, "done").status()).isEqualTo(422);
        assertThat(transition(groomer, "appointment", appointment, "inProgress").at("/record/stage").asText())
                .isEqualTo("inProgress");
        Response options = get(records(groomer, "appointment") + "/" + appointment + "/transitions", groomer);
        assertThat(options.at("/0/to").asText()).isEqualTo("done");
        assertThat(options.at("/0/requiresApproval").asBoolean()).isTrue();

        Response requested = post(records(groomer, "appointment") + "/" + appointment + "/transitions", groomer,
                Map.of("to", "done", "materials", Map.of()));
        assertThat(requested.status()).isEqualTo(202);
        assertThat(requested.at("/record/stage").asText()).isEqualTo("inProgress");
        String approvalId = requested.at("/approval/id").asText();
        assertThat(post(base(groomer) + "/approvals/" + approvalId + "/approve", groomer, null).status()).isEqualTo(403);

        Response pending = get(base(owner) + "/approvals", owner);
        assertThat(pending.body().findValuesAsText("id")).contains(approvalId);
        Response approved = post(base(owner) + "/approvals/" + approvalId + "/approve", owner, Map.of("comment", "ok"));
        assertThat(approved.status()).isEqualTo(200);
        assertThat(approved.at("/status").asText()).isEqualTo("APPROVED");

        // 5. Automations: notification with rendered template + setField action.
        Response done = get(records(owner, "appointment") + "/" + appointment, owner);
        assertThat(done.at("/stage").asText()).isEqualTo("done");
        assertThat(done.at("/data/followUp").asBoolean()).isTrue();
        Response notes = get(base(owner) + "/notifications", owner);
        assertThat(notes.body().findValuesAsText("message")).contains("Bruno full bath is done but unpaid (₹799)");
        assertThat(get(records(owner, "pet") + "/" + pet, owner).at("/data/visits").asInt()).isEqualTo(1);

        // 6. Configured dashboard and report (restricted widgets/columns hidden from the groomer).
        Response dashboard = get(base(owner) + "/dashboards/main", owner);
        assertThat(widget(dashboard, "open").path("value").asInt()).isZero();
        assertThat(widget(dashboard, "revenue").path("value").decimalValue()).isEqualByComparingTo("799");
        assertThat(widget(dashboard, "margin").path("value").decimalValue()).isEqualByComparingTo("549");
        assertThat(widget(dashboard, "byService").path("groups").findValuesAsText("label")).contains("Bath");
        assertThat(get(base(groomer) + "/dashboards/main", groomer).body().at("/widgets").findValuesAsText("key"))
                .contains("revenue").doesNotContain("margin");

        Response report = get(base(owner) + "/reports/visits", owner);
        assertThat(report.at("/totals/sum_margin").decimalValue()).isEqualByComparingTo("549");
        assertThat(report.at("/groups/0/label").asText()).isEqualTo("Bath");
        Response groomerReport = get(base(groomer) + "/reports/visits", groomer);
        assertThat(groomerReport.body().at("/columns").findValuesAsText("key")).doesNotContain("margin");
        assertThat(groomerReport.at("/totals").has("sum_margin")).isFalse();

        // 7. Inventory with configured units, categories and item fields; idempotent stock movements.
        Response badUnit = post(base(owner) + "/items", owner, Map.of("sku", "SH-1", "name", "Shampoo", "unit", "kg"));
        assertThat(badUnit.status()).isEqualTo(422);
        Response item = post(base(owner) + "/items", owner, Map.of("sku", "SH-OAT", "name", "Oatmeal shampoo",
                "unit", "bottle", "category", "shampoo", "lowStockThreshold", 2, "data", Map.of("fragrance", "oatmeal")));
        assertThat(item.status()).isEqualTo(201);
        String itemId = item.at("/id").asText();
        Map<String, Object> receipt = Map.of("itemId", itemId, "type", "RECEIPT", "quantity", 5, "reason", "Purchase");
        Map<String, String> key = Map.of("Idempotency-Key", "receipt-001");
        assertThat(call(HttpMethod.POST, base(groomer) + "/stock/movements", groomer.token(), receipt, key)
                .at("/balance").decimalValue()).isEqualByComparingTo("5");
        assertThat(call(HttpMethod.POST, base(groomer) + "/stock/movements", groomer.token(), receipt, key)
                .at("/balance").decimalValue()).isEqualByComparingTo("5");
        Response fraction = post(base(groomer) + "/stock/movements", groomer,
                Map.of("itemId", itemId, "type", "ISSUE", "quantity", 0.5));
        assertThat(fraction.status()).isEqualTo(422);
        Response tooMuch = post(base(groomer) + "/stock/movements", groomer,
                Map.of("itemId", itemId, "type", "ISSUE", "quantity", 10));
        assertThat(tooMuch.at("/code").asText()).isEqualTo("INSUFFICIENT_STOCK");
        Response issue = post(base(groomer) + "/stock/movements", groomer,
                Map.of("itemId", itemId, "type", "ISSUE", "quantity", 3, "recordId", appointment));
        assertThat(issue.at("/balance").decimalValue()).isEqualByComparingTo("2");
        assertThat(get(base(owner) + "/items/" + itemId, owner).at("/lowStock").asBoolean()).isTrue();
        assertThat(get(base(groomer) + "/notifications", groomer).body().findValuesAsText("message"))
                .contains("Running low on Oatmeal shampoo: 2 Bottle");

        // 8. Tenant isolation still applies to configured entities.
        Session stranger = register("other");
        assertThat(get(base(owner) + "/workspace", stranger).status()).isEqualTo(404);
        assertThat(get(records(owner, "appointment") + "/" + appointment, stranger).status()).isEqualTo(404);
        assertThat(get(records(stranger, "workItem") + "/" + appointment, stranger).status()).isEqualTo(404);
    }

    @Test
    void aiOnboardingTurnsADescriptionIntoAnApprovedWorkingSetup() throws Exception {
        Response suggestion = post("/api/ai/onboarding/suggest", null, Map.of("description",
                "We run a tiffin delivery service for office workers. Meals are packed in a box and customers pay monthly."));
        assertThat(suggestion.status()).isEqualTo(200);
        assertThat(suggestion.at("/templateKey").isNull()).isTrue();
        assertThat(suggestion.at("/provider").asText()).isEqualTo("mock");
        JsonNode config = suggestion.at("/config");
        assertThat(config.at("/units").findValuesAsText("code")).contains("box");

        // The owner reviewed the suggestion in the UI and accepts it at sign-up.
        Session owner = register(Map.of("config", config, "businessName", "Annapurna Tiffins"));
        Response workspace = get(base(owner) + "/workspace", owner);
        assertThat(workspace.body().at("/config/entities").findValuesAsText("pluralLabel")).contains("Deliveries");

        // Later customization in plain language becomes a validated proposal that still needs approval.
        Response change = post(base(owner) + "/ai/config-proposals", owner, Map.of("request",
                "add number field Spice level to Delivery; add stage Packed after New in Delivery"));
        assertThat(change.status()).isEqualTo(201);
        assertThat(change.at("/proposal/source").asText()).isEqualTo("AI");
        assertThat(paths(change.at("/diff"))).contains("entities.workItem.fields.spiceLevel", "workflows.workFlow.stages.packed");
        assertThat(get(base(owner) + "/workspace", owner).at("/configVersion").asInt()).isEqualTo(1);
        int version = change.at("/proposal/version").asInt();
        assertThat(post(base(owner) + "/config/proposals/" + version + "/approve", owner, null).status()).isEqualTo(200);

        String order = createId(owner, "workItem", Map.of("title", "Office lunch - Mehta & Co", "spiceLevel", 2,
                "amount", 1500, "advance", 500));
        assertThat(transition(owner, "workItem", order, "packed").at("/record/stage").asText()).isEqualTo("packed");
        Response moved = transition(owner, "workItem", order, "inProgress");
        assertThat(moved.at("/record/stage").asText()).isEqualTo("inProgress");
        assertThat(moved.at("/record/data/balance").decimalValue()).isEqualByComparingTo("1000");

        Response notUnderstood = post(base(owner) + "/ai/config-proposals", owner, Map.of("request", "make it nicer"));
        assertThat(notUnderstood.status()).isEqualTo(422);
        assertThat(notUnderstood.at("/code").asText()).isEqualTo("AI_NO_SUGGESTION");
    }

    @Test
    void evolvingTheConfigurationKeepsExistingDataAndRejectsDestructiveChanges() throws Exception {
        Session owner = register("other");
        JsonNode config = resource("configs/pet-grooming.json");

        // Replacing the setup would orphan an existing record of the starter template: rejected, nothing lost.
        createId(owner, "workItem", Map.of("title", "First job"));
        Response destructive = post(base(owner) + "/config/proposals", owner, Map.of("config", config));
        assertThat(destructive.status()).isEqualTo(422);
        assertThat(destructive.at("/code").asText()).isEqualTo("CONFIG_INVALID");
        assertThat(destructive.body().at("/errors").toString()).contains("workItem");

        Session fresh = register("other");
        applyConfig(fresh, config, "salon");
        String parent = createId(fresh, "petParent", Map.of("name", "Kiran", "phone", "+91 90000 00002"));

        // Removing a field keeps its stored value; restoring the old version brings it back.
        com.fasterxml.jackson.databind.node.ObjectNode withoutPhone = config.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) withoutPhone.at("/entities/0/fields")).remove(1);
        Response proposal = applyConfig(fresh, withoutPhone, "drop phone");
        assertThat(proposal.body().at("/warnings").toString()).contains("Phone");
        assertThat(get(records(fresh, "petParent") + "/" + parent, fresh).at("/data").has("phone")).isFalse();

        Response restore = post(base(fresh) + "/config/versions/2/restore", fresh, null);
        assertThat(restore.status()).isEqualTo(201);
        assertThat(restore.at("/proposal/source").asText()).isEqualTo("RESTORE");
        post(base(fresh) + "/config/proposals/" + restore.at("/proposal/version").asInt() + "/approve", fresh, null);
        assertThat(get(records(fresh, "petParent") + "/" + parent, fresh).at("/data/phone").asText())
                .isEqualTo("+91 90000 00002");

        // A proposal based on an outdated version cannot be approved.
        Response first = post(base(fresh) + "/config/proposals", fresh, Map.of("config", config));
        Response second = post(base(fresh) + "/config/proposals", fresh, Map.of("config", config));
        post(base(fresh) + "/config/proposals/" + second.at("/proposal/version").asInt() + "/approve", fresh, null);
        Response outdated = post(base(fresh) + "/config/proposals/" + first.at("/proposal/version").asInt() + "/approve",
                fresh, null);
        assertThat(outdated.status()).isEqualTo(409);
    }

    private static List<String> paths(JsonNode diff) {
        List<String> out = new ArrayList<>();
        diff.forEach(d -> out.add(d.path("path").asText()));
        return out;
    }

    private static JsonNode widget(Response dashboard, String key) {
        for (JsonNode w : dashboard.at("/widgets")) {
            if (key.equals(w.path("key").asText())) {
                return w;
            }
        }
        throw new AssertionError("widget " + key + " not found in " + dashboard.body());
    }
}
