package com.kriyven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/** The pilot "definition of done" scenarios, driven through the API using the shipped templates. */
class PilotTemplatesTest extends ApiTestSupport {

    @Test
    void ownerSeesTheRightModulesForEachTemplate() throws Exception {
        Session printing = register("printing");
        Session construction = register("construction");
        assertThat(get(base(printing) + "/workspace", printing).body().at("/config/entities").findValuesAsText("pluralLabel"))
                .contains("Customers", "Print jobs", "Payments");
        assertThat(get(base(construction) + "/workspace", construction).body().at("/config/entities")
                .findValuesAsText("pluralLabel"))
                .contains("Projects", "Site expenses", "Contractors", "Milestones", "Buyer installments");
    }

    @Test
    void printingJobMovesFromQuotationToDeliveryWithPaymentsAndCosts() throws Exception {
        Session owner = register("printing");
        String customer = createId(owner, "customer", Map.of("name", "Fictional Traders"));
        String job = createId(owner, "job", Map.of("title", "1000 visiting cards", "customer", customer, "copies", 1000,
                "gsm", 300, "paperCost", 600, "inkCost", 250, "laborCost", 400));

        Response blocked = transition(owner, "job", job, "quoted");
        assertThat(blocked.status()).isEqualTo(422);
        assertThat(blocked.body().findValuesAsText("path")).contains("data.quotedAmount");

        Response current = get(records(owner, "job") + "/" + job, owner);
        patch(records(owner, "job") + "/" + job, owner,
                Map.of("data", Map.of("quotedAmount", 2500), "version", current.at("/version").asInt()));
        for (String stage : new String[]{"quoted", "advanceReceived", "designing", "customerApproval"}) {
            assertThat(transition(owner, "job", job, stage).status()).isEqualTo(200);
        }
        assertThat(transition(owner, "job", job, "printing").status()).isEqualTo(422);
        current = get(records(owner, "job") + "/" + job, owner);
        patch(records(owner, "job") + "/" + job, owner,
                Map.of("data", Map.of("designApproved", true), "version", current.at("/version").asInt()));
        assertThat(transition(owner, "job", job, "printing").status()).isEqualTo(200);

        createId(owner, "payment", Map.of("receiptNo", "R-1", "job", job, "amount", 1000, "paidOn", "2026-11-20"));
        Response delivered = transition(owner, "job", job, "delivered");
        assertThat(delivered.at("/record/stage").asText()).isEqualTo("delivered");
        assertThat(delivered.at("/record/data/paymentsReceived").decimalValue()).isEqualByComparingTo("1000");
        assertThat(delivered.at("/record/data/balanceDue").decimalValue()).isEqualByComparingTo("1500");
        assertThat(delivered.at("/record/data/totalCost").decimalValue()).isEqualByComparingTo("1250");
        assertThat(delivered.at("/record/data/margin").decimalValue()).isEqualByComparingTo("1250");
        assertThat(get(base(owner) + "/notifications", owner).body().findValuesAsText("message"))
                .contains("1000 visiting cards delivered with ₹1500 still due");

        createId(owner, "payment", Map.of("receiptNo", "R-2", "job", job, "amount", 1500, "paidOn", "2026-11-28"));
        assertThat(transition(owner, "job", job, "paid").at("/record/data/balanceDue").decimalValue())
                .isEqualByComparingTo("0");

        Response costing = get(base(owner) + "/reports/jobCosting", owner);
        assertThat(costing.at("/totals/sum_margin").decimalValue()).isEqualByComparingTo("1250");

        // Staff can run the job but never see costs or margin.
        Session staff = addMember(owner, "staff");
        Response staffView = get(records(staff, "job") + "/" + job, staff);
        assertThat(staffView.at("/data").has("margin")).isFalse();
        assertThat(staffView.at("/data").has("paperCost")).isFalse();
        assertThat(get(base(staff) + "/reports/jobCosting", staff).body().at("/columns").findValuesAsText("key"))
                .doesNotContain("margin", "totalCost");
    }

    @Test
    void constructionProjectTracksMaterialsExpensesPaymentsAndBudgetVariance() throws Exception {
        Session owner = register("construction");
        String project = createId(owner, "project", Map.of("name", "Fictional villa", "budget", 1000000,
                "contractValue", 1400000));
        String contractor = createId(owner, "contractor", Map.of("name", "Demo Plumbing", "trade", "plumbing",
                "agreedAmount", 90000));

        Response cement = post(base(owner) + "/items", owner, Map.of("sku", "CEM-1", "name", "Cement", "unit", "bag",
                "category", "cement", "lowStockThreshold", 10));
        String cementId = cement.at("/id").asText();
        post(base(owner) + "/stock/movements", owner, Map.of("itemId", cementId, "type", "RECEIPT", "quantity", 100));
        String usage = createId(owner, "materialUsage", Map.of("description", "Slab", "project", project,
                "material", cementId, "quantity", 40, "cost", 16000));
        Response issued = post(base(owner) + "/stock/movements", owner,
                Map.of("itemId", cementId, "type", "ISSUE", "quantity", 40, "recordId", usage));
        assertThat(issued.at("/balance").decimalValue()).isEqualByComparingTo("60");

        createId(owner, "siteExpense", Map.of("description", "Labour week 1", "project", project, "amount", 30000,
                "spentOn", "2026-11-02"));
        createId(owner, "contractorPayment", Map.of("refNo", "CP-1", "contractor", contractor, "project", project,
                "amount", 50000, "paidOn", "2026-11-10"));
        createId(owner, "customerInstallment", Map.of("refNo", "I-1", "project", project, "amount", 400000,
                "receivedOn", "2026-11-01"));

        Response view = get(records(owner, "project") + "/" + project, owner);
        assertThat(view.at("/data/actualCost").decimalValue()).isEqualByComparingTo("96000");
        assertThat(view.at("/data/variance").decimalValue()).isEqualByComparingTo("904000");
        assertThat(view.at("/data/receivable").decimalValue()).isEqualByComparingTo("1000000");
        assertThat(get(records(owner, "contractor") + "/" + contractor, owner).at("/data/dues").decimalValue())
                .isEqualByComparingTo("40000");
        Response report = get(base(owner) + "/reports/budgetVsActual", owner);
        assertThat(report.at("/totals/sum_variance").decimalValue()).isEqualByComparingTo("904000");

        // A large expense triggers the configured owner alert.
        createId(owner, "siteExpense", Map.of("description", "Crane hire", "project", project, "amount", 75000,
                "spentOn", "2026-11-12"));
        assertThat(get(base(owner) + "/notifications", owner).body().findValuesAsText("message"))
                .contains("Large site expense: Crane hire (₹75000)");

        // The site supervisor works on site but cannot see financials or contractor payments.
        Session supervisor = addMember(owner, "supervisor");
        assertThat(get(records(supervisor, "project") + "/" + project, supervisor).at("/data").has("budget")).isFalse();
        assertThat(get(records(supervisor, "contractorPayment"), supervisor).status()).isEqualTo(403);
        assertThat(get(base(supervisor) + "/reports/budgetVsActual", supervisor).status()).isEqualTo(200);
        assertThat(get(base(supervisor) + "/reports/budgetVsActual", supervisor).body().at("/columns")
                .findValuesAsText("key")).doesNotContain("budget", "variance");
    }

    @Test
    void confirmedStockReceiptIncreasesStockOnceEvenOnRetry() throws Exception {
        Session owner = register("printing");
        String item = post(base(owner) + "/items", owner, Map.of("sku", "P-1", "name", "Paper", "unit", "ream"))
                .at("/id").asText();
        Map<String, Object> body = Map.of("itemId", item, "type", "RECEIPT", "quantity", 12, "reason", "Invoice INV-9");
        for (int attempt = 0; attempt < 3; attempt++) {
            Response r = call(HttpMethod.POST, base(owner) + "/stock/movements", owner.token(), body,
                    Map.of("Idempotency-Key", "invoice-INV-9"));
            assertThat(r.status()).isEqualTo(201);
        }
        assertThat(get(base(owner) + "/items/" + item, owner).at("/balance").decimalValue()).isEqualByComparingTo("12");
        assertThat(get(base(owner) + "/stock/movements?itemId=" + item, owner).body().size()).isEqualTo(1);
        Response reused = call(HttpMethod.POST, base(owner) + "/stock/movements", owner.token(),
                Map.of("itemId", item, "type", "RECEIPT", "quantity", 99), Map.of("Idempotency-Key", "invoice-INV-9"));
        assertThat(reused.status()).isEqualTo(409);
    }
}
