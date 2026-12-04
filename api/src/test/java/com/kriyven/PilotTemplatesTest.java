package com.kriyven;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
        String item = post(base(owner) + "/items", owner, Map.of("sku", "P1", "name", "Art paper", "unit", "ream"))
                .at("/id").asText();
        post(base(owner) + "/stock/movements", owner, Map.of("type", "RECEIPT", "itemId", item, "quantity", 3));
        String advance = records(owner, "job") + "/" + job + "/transitions";
        assertThat(transition(owner, "job", job, "delivered").status()).isEqualTo(422);
        assertThat(post(advance, owner, Map.of("to", "delivered", "materials", Map.of(item, 4))).status()).isEqualTo(422);
        String ink = post(base(owner) + "/items", owner, Map.of("name", "Ink", "unit", "kg")).at("/id").asText();
        String moves = base(owner) + "/stock/movements";
        post(moves, owner, Map.of("type", "RECEIPT", "itemId", ink, "quantity", 1));
        // Three sheets from a 500-sheet ream and one milligram from a kilogram.
        Map<String, Object> delivery = Map.of("to", "delivered", "materials", Map.of(item, 0.006, ink, 0.000001));
        Response delivered = post(advance, owner, delivery);
        assertThat(delivered.at("/record/stage").asText()).isEqualTo("delivered");
        assertThat(post(advance, owner, delivery).status()).isEqualTo(422);
        assertThat(get(base(owner) + "/items/" + item, owner).at("/balance").decimalValue()).isEqualByComparingTo("2.994");
        assertThat(get(base(owner) + "/items/" + ink, owner).at("/balance").decimalValue()).isEqualByComparingTo("0.999999");
        assertThat(post(moves, owner, Map.of("type", "COUNT", "itemId", ink, "quantity", 0, "expectedBalance", 1)).status())
                .isEqualTo(409);
        var count = Map.of("type", "COUNT", "itemId", ink, "quantity", 0, "expectedBalance", 0.999999);
        var headers = Map.of("Idempotency-Key", "ink-stocktake");
        Response counted = call(HttpMethod.POST, moves, owner.token(), count, headers);
        assertThat(counted.at("/movement/quantity").decimalValue()).isEqualByComparingTo("-0.999999");
        post(moves, owner, Map.of("type", "RECEIPT", "itemId", ink, "quantity", 2));
        Response retry = call(HttpMethod.POST, moves, owner.token(), count, headers);
        assertThat(retry.at("/balance").decimalValue()).isEqualByComparingTo("2");
        assertThat(retry.at("/movement/id")).isEqualTo(counted.at("/movement/id"));
        assertThat(transition(owner, "job", job, "paid").at("/code").asText()).isEqualTo("PAYMENT_OUTSTANDING");
        assertThat(delivered.at("/record/data/paymentsReceived").decimalValue()).isEqualByComparingTo("1000");
        assertThat(delivered.at("/record/data/balanceDue").decimalValue()).isEqualByComparingTo("1500");
        assertThat(delivered.at("/record/data/totalCost").decimalValue()).isEqualByComparingTo("1250");
        assertThat(delivered.at("/record/data/margin").decimalValue()).isEqualByComparingTo("1250");
        assertThat(get(base(owner) + "/notifications", owner).body().findValuesAsText("message"))
                .contains("1000 visiting cards delivered with ₹1500 still due");

        createId(owner, "payment", Map.of("receiptNo", "R-2", "job", job, "amount", 1500, "paidOn", "2026-11-28"));
        assertThat(transition(owner, "job", job, "paid").at("/record/data/balanceDue").decimalValue())
                .isEqualByComparingTo("0");
        Response settled = get(records(owner, "job") + "/" + job, owner);
        Response requoted = patch(records(owner, "job") + "/" + job, owner,
                Map.of("version", settled.at("/version").asInt(), "data", Map.of("quotedAmount", 5000)));
        assertThat(requoted.at("/stage").asText()).isEqualTo("delivered");
        assertThat(requoted.at("/data/balanceDue").decimalValue()).isEqualByComparingTo("2500");
        patch(records(owner, "job") + "/" + job, owner,
                Map.of("version", requoted.at("/version").asInt(), "data", Map.of("quotedAmount", 2500)));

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

    @ParameterizedTest
    @CsvSource({"retail,order,orderNo,packed,delivered,paid,due", "other,workItem,title,inProgress,done,advance,balance"})
    void orderCompletionReviewsStockAndLinkedPaymentsReduceTheBalance(String template, String entity,
            String title, String active, String completed, String received, String balance) throws Exception {
        Session owner = register(template);
        Session staff = addMember(owner, "staff");
        String buyer = createId(owner, "customer", Map.of("name", "Mehta Stores"));
        String id = createId(owner, entity, Map.of(title, "Order 7", "amount", 300, "customer", buyer));
        String url = records(staff, entity) + "/" + id;
        Response order = get(url, staff);
        assertThat(order.at("/canRecordPayment").asBoolean()).isTrue();
        assertThat(order.at("/payment/received").asText()).isEqualTo(received);
        assertThat(transition(staff, entity, id, active).status()).isEqualTo(200);
        assertThat(transition(staff, entity, id, completed).status()).isEqualTo(422);
        String item = post(base(owner) + "/items", owner, Map.of("name", "Pack", "unit", "pcs")).at("/id").asText();
        post(base(staff) + "/stock/movements", staff, Map.of("itemId", item, "type", "RECEIPT", "quantity", 5));
        assertThat(post(url + "/transitions", staff, Map.of("to", completed, "materials", Map.of(item, 2)))
                .at("/record/stage").asText()).isEqualTo(completed);
        assertThat(get(base(staff) + "/items/" + item, staff).at("/balance").decimalValue()).isEqualByComparingTo("3");

        var payment = Map.of("kind", "PAYMENT_IN", "recordId", id, "partyRecordId", buyer, "amount", 100);
        String ledger = base(staff) + "/money/entries";
        for (int i = 0; i < 2; i++) {
            assertThat(call(HttpMethod.POST, ledger, staff.token(), payment, Map.of("Idempotency-Key", "partial"))
                    .status()).isEqualTo(201);
        }
        assertThat(get(url, staff).at("/data/" + balance).decimalValue()).isEqualByComparingTo("200");
        assertThat(get(base(staff) + "/money/summary", staff).at("/cashIn").decimalValue()).isEqualByComparingTo("100");
    }

    @Test
    void milestoneInstallmentReducesBothBalancesAndCountsOnceInCashFlow() throws Exception {
        Session owner = register("construction");
        String project = createId(owner, "project", Map.of("name", "Villa", "contractValue", 5000));
        String milestone = createId(owner, "milestone", Map.of("name", "Roof", "project", project, "installmentDue", 800));
        String contractor = createId(owner, "contractor", Map.of("name", "Builder", "agreedAmount", 1000));
        Session accounts = addMember(owner, "accounts");
        String summary = base(owner) + "/money/summary";
        String today = get(summary, owner).at("/to").asText();
        assertThat(get(records(accounts, "milestone") + "/" + milestone, accounts).at("/canRecordPayment").asBoolean()).isTrue();
        assertThat(get(records(accounts, "contractor") + "/" + contractor, accounts).at("/payment/outgoing").asBoolean()).isTrue();
        createId(accounts, "customerInstallment", Map.of("refNo", "I1", "project", project, "milestone", milestone,
                "amount", 500, "receivedOn", today));
        createId(accounts, "contractorPayment", Map.of("refNo", "C1", "project", project, "contractor", contractor,
                "amount", 200, "paidOn", today));
        assertThat(get(records(owner, "project") + "/" + project, owner).at("/data/receivable").decimalValue()).isEqualByComparingTo("4500");
        assertThat(get(records(owner, "milestone") + "/" + milestone, owner).at("/data/balanceDue").decimalValue()).isEqualByComparingTo("300");
        Response cash = get(summary, owner);
        assertThat(cash.at("/cashIn").decimalValue()).isEqualByComparingTo("500");
        assertThat(cash.at("/cashOut").decimalValue()).isEqualByComparingTo("200");
        Session supervisor = addMember(owner, "supervisor");
        assertThat(get(records(supervisor, "milestone") + "/" + milestone, supervisor).at("/canRecordPayment").asBoolean()).isFalse();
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
