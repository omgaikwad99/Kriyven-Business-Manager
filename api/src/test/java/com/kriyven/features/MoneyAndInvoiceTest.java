package com.kriyven.features;

import static com.kriyven.features.ReceiptToStockTest.find;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Money ledger, GST invoices, sending, public invoice page and (mock) online payment. */
class MoneyAndInvoiceTest extends FeatureTestSupport {

    private static final String SELLER_GSTIN = gstin("27", "ABCDE1234F");
    private static final String BUYER_OTHER_STATE = gstin("29", "PQRST6789K");

    @ParameterizedTest
    @CsvSource({"printing,job,title,quotedAmount,customer", "construction,project,name,contractValue,buyer",
            "retail,order,orderNo,amount,customer", "other,workItem,title,amount,customer"})
    void ledgerIncludesWorkBeforeInvoicingAndCountsEachPaymentOnce(String profile, String entity, String title,
                                                                  String total, String partyEntity) throws Exception {
        Session owner = register(profile);
        String party = createId(owner, partyEntity, Map.of("name", "Meera Textiles"));
        String work = createId(owner, entity, Map.of(title, "QA work", total, 2500, partyEntity, party));
        String ledger = base(owner) + "/money";
        String today = get(ledger + "/summary", owner).at("/to").asText();
        assertThat(get(ledger + "/summary", owner).at("/totalReceivable").decimalValue()).isEqualByComparingTo("2500");
        String milestone = profile.equals("construction") ? createId(owner, "milestone",
                Map.of("name", "First installment", "project", work, "installmentDue", 2500)) : null;
        for (int amount : List.of(2000, 500)) {
            if (profile.equals("printing")) {
                createId(owner, "payment", Map.of("receiptNo", "R-" + amount, "job", work, "amount", amount, "paidOn", today));
            } else if (profile.equals("construction")) {
                createId(owner, "customerInstallment", Map.of("refNo", "R-" + amount, "project", work, "milestone", milestone,
                        "amount", amount, "receivedOn", today));
            } else {
                var result = post(ledger + "/entries", owner, Map.of("kind", "PAYMENT_IN", "partyRecordId", party,
                        "recordId", work, "amount", amount));
                assertThat(result.status()).isEqualTo(201);
            }
            String due = amount == 2000 ? "500" : "0";
            var summary = get(ledger + "/summary", owner);
            assertThat(summary.at("/totalReceivable").decimalValue()).isEqualByComparingTo(due);
            assertThat(summary.at("/cashIn").decimalValue()).isEqualByComparingTo(amount == 2000 ? "2000" : "2500");
            if (amount == 2000) {
                var balance = find(get(ledger + "/parties", owner).body(), "partyName", "Meera Textiles");
                assertThat(balance.path("receivable").decimalValue()).isEqualByComparingTo(due);
                var invoice = post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("partyRecordId", party),
                        "recordId", work, "lines", List.of(Map.of("description", "QA work", "quantity", 1, "unitPrice", 2500))));
                assertThat(invoice.status()).as(invoice.body().toString()).isEqualTo(201);
                assertThat(get(ledger + "/summary", owner).at("/totalReceivable").decimalValue()).isEqualByComparingTo(due);
            }
        }
    }

    private Session gstBusiness() throws Exception {
        Session owner = register("other");
        Response profile = put(base(owner) + "/profile", owner, Map.of("legalName", "Asha Enterprises",
                "gstin", SELLER_GSTIN, "address", "12 Market Road, Pune", "upiId", "asha@upi", "invoicePrefix", "AE"));
        assertThat(profile.status()).as(profile.body().toString()).isEqualTo(200);
        assertThat(profile.at("/stateCode").asText()).isEqualTo("27");
        return owner;
    }

    @Test
    void ledgerCreditsTheWorkAdvanceToTheBuyerAssignedAtInvoicing() throws Exception {
        Session owner = register("other");
        String order = createId(owner, "workItem", Map.of("title", "Walk-in order", "amount", 2500, "advance", 2000));
        var invoice = post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("name", "Meera Textiles"),
                "recordId", order, "lines", List.of(Map.of("description", "Work", "quantity", 1, "unitPrice", 2500))));
        assertThat(invoice.status()).isEqualTo(201);
        var summary = get(base(owner) + "/money/summary", owner);
        assertThat(summary.at("/totalReceivable").decimalValue()).isEqualByComparingTo("500");
        var party = find(get(base(owner) + "/money/parties", owner).body(), "partyName", "Meera Textiles");
        assertThat(party.path("receivable").decimalValue()).isEqualByComparingTo("500");
    }

    @Test
    void cashSummaryCountsJobReceiptsByPaidDateAndCountsLinkedLedgerEntriesOnce() throws Exception {
        Session owner = register("printing");
        String summary = base(owner) + "/money/summary";
        String today = get(summary, owner).at("/to").asText();
        String previous = java.time.LocalDate.parse(today).minusMonths(1).toString();
        String customer = createId(owner, "customer", Map.of("name", "Sunrise School"));
        String job = createId(owner, "job", Map.of("title", "Flex banner", "customer", customer));
        String receipt = createId(owner, "payment", Map.of("receiptNo", "546", "amount", 4700, "job", job, "paidOn", today));
        createId(owner, "payment", Map.of("receiptNo", "123456", "amount", 100, "job", job, "paidOn", today));
        createId(owner, "payment", Map.of("receiptNo", "Older", "amount", 1000, "job", job, "paidOn", previous));
        assertThat(get(summary, owner).at("/cashIn").decimalValue()).isEqualByComparingTo("4800");
        assertThat(get(summary + "?from=" + previous + "&to=" + previous, owner).at("/cashIn").decimalValue())
                .isEqualByComparingTo("1000");
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "PAYMENT_IN", "amount", 4700,
                "partyRecordId", customer, "recordId", receipt)).status()).isEqualTo(201);
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "INCOME", "amount", 50)).status())
                .isEqualTo(201);
        Response totals = get(summary, owner);
        assertThat(totals.at("/cashIn").decimalValue()).isEqualByComparingTo("4850");
        assertThat(totals.at("/net").decimalValue()).isEqualByComparingTo("4850");
        assertThat(totals.at("/jobPaymentsIn").decimalValue()).isEqualByComparingTo("100");
    }

    @Test
    void cancellingAnInvoiceReturnsTheExactMilligramIssued() throws Exception {
        Session owner = register("printing");
        String ink = itemId(owner, "INK", "Ink", "kg");
        assertThat(post(base(owner) + "/stock/movements", owner, Map.of("itemId", ink, "type", "RECEIPT", "quantity", 1)).status())
                .isEqualTo(201);
        var lines = List.of(Map.of("itemId", ink, "quantity", new java.math.BigDecimal("0.000001"), "unitPrice", 1000000));
        var issued = post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("name", "Walk-in"),
                "deductStock", true, "lines", lines));
        assertThat(issued.status()).as(issued.body().toString()).isEqualTo(201);
        assertThat(issued.at("/lines/0/quantity").decimalValue()).isEqualByComparingTo("0.000001");
        assertThat(item(owner, ink).path("balance").decimalValue()).isEqualByComparingTo("0.999999");
        var mismatch = post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("name", "Walk-in"),
                "deductStock", true, "lines", List.of(Map.of("itemId", ink, "quantity", 1, "unit", "mg", "unitPrice", 1))));
        assertThat(mismatch.status()).isEqualTo(422);
        assertThat(mismatch.at("/errors/0/path").asText()).isEqualTo("lines[0].unit");
        assertThat(post(base(owner) + "/invoices/" + issued.at("/id").asText() + "/cancel", owner, Map.of("reason", "Correction"))
                .at("/status").asText()).isEqualTo("CANCELLED");
        assertThat(item(owner, ink).path("balance").decimalValue()).isEqualByComparingTo("1");
    }

    @Test
    void invoiceTaxesStockLedgerPaymentsAndCancellation() throws Exception {
        Session owner = gstBusiness();
        String customer = createId(owner, "customer", Map.of("name", "Ravi Stores", "phone", "9876543210"));
        String chair = itemId(owner, "CHR-1", "Chair", "pcs");
        post(base(owner) + "/stock/movements", owner, Map.of("itemId", chair, "type", "RECEIPT", "quantity", 10));

        Map<String, Object> body = Map.of("buyer", Map.of("partyRecordId", customer), "deductStock", true,
                "lines", List.of(Map.of("itemId", chair, "quantity", 2, "unitPrice", 1000, "gstRate", 18, "hsnSac", "9401")));
        Response inv = postWithKey(base(owner) + "/invoices", owner, body, "inv-key-1");
        assertThat(inv.status()).as(inv.body().toString()).isEqualTo(201);
        assertThat(inv.at("/number").asText()).matches("AE/\\d{4}/0001");
        assertThat(inv.at("/title").asText()).isEqualTo("Tax Invoice");
        assertThat(inv.at("/intraState").asBoolean()).isTrue();
        assertThat(inv.at("/cgstTotal").decimalValue()).isEqualByComparingTo("180");
        assertThat(inv.at("/sgstTotal").decimalValue()).isEqualByComparingTo("180");
        assertThat(inv.at("/grandTotal").decimalValue()).isEqualByComparingTo("2360");
        assertThat(inv.at("/amountInWords").asText()).isEqualTo("Rupees Two Thousand Three Hundred Sixty Only");
        assertThat(inv.at("/buyer/name").asText()).isEqualTo("Ravi Stores");
        assertThat(inv.at("/buyer/phone").asText()).isEqualTo("9876543210");
        assertThat(item(owner, chair).path("balance").decimalValue()).isEqualByComparingTo("8");
        String invoiceId = inv.at("/id").asText();

        // Same idempotency key → same invoice, no second number.
        Response retry = postWithKey(base(owner) + "/invoices", owner, body, "inv-key-1");
        assertThat(retry.at("/id").asText()).isEqualTo(invoiceId);

        JsonNode party = find(get(base(owner) + "/money/parties", owner).body(), "partyName", "Ravi Stores");
        assertThat(party.path("receivable").decimalValue()).isEqualByComparingTo("2360");

        Response paid = post(base(owner) + "/money/entries", owner, Map.of("kind", "PAYMENT_IN", "amount", 1000,
                "partyRecordId", customer, "invoiceId", invoiceId, "mode", "upi"));
        assertThat(paid.status()).isEqualTo(201);
        assertThat(get(base(owner) + "/invoices/" + invoiceId, owner).at("/balanceDue").decimalValue())
                .isEqualByComparingTo("1360");

        // Public page: no login, contact details hidden.
        String publicUrl = inv.at("/publicUrl").asText();
        assertThat(publicUrl).startsWith("https://app.example.test/i/");
        Response pub = get("/api/public/invoices/" + publicUrl.substring(publicUrl.lastIndexOf('/') + 1), null);
        assertThat(pub.status()).isEqualTo(200);
        assertThat(pub.at("/number").asText()).isEqualTo(inv.at("/number").asText());
        assertThat(pub.at("/buyer/phone").isNull()).isTrue();
        assertThat(get("/api/public/invoices/" + "x".repeat(32), null).status()).isEqualTo(404);

        // Online payment (mock provider): link → customer pays → ledger updated from the provider side.
        Response link = post(base(owner) + "/invoices/" + invoiceId + "/payment-link", owner, null);
        assertThat(link.status()).isEqualTo(201);
        String linkId = link.at("/url").asText().substring(link.at("/url").asText().lastIndexOf('/') + 1);
        assertThat(get("/api/public/mock-payments/" + linkId, null).at("/amountDue").decimalValue())
                .isEqualByComparingTo("1360");
        assertThat(post("/api/public/mock-payments/" + linkId + "/pay", null, null).status()).isEqualTo(200);
        assertThat(get(base(owner) + "/invoices/" + invoiceId, owner).at("/balanceDue").decimalValue()).isZero();
        assertThat(post("/api/public/mock-payments/" + linkId + "/pay", null, null).status()).isEqualTo(422);

        // Send by SMS: queued through the outbox to the buyer's number.
        Response sent = post(base(owner) + "/invoices/" + invoiceId + "/send", owner, Map.of("channels", List.of("sms")));
        assertThat(sent.at("/queued").toString()).contains("sms");
        assertThat(messagesTo("+919876543210")).anySatisfy(m -> assertThat(m.body()).contains(publicUrl));

        // Second invoice continues the series; cancelling it voids the receivable and returns stock.
        Response inv2 = post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("name", "Walk-in"), "deductStock", true,
                "lines", List.of(Map.of("itemId", chair, "quantity", 1, "unitPrice", 500, "gstRate", 5))));
        assertThat(inv2.at("/number").asText()).endsWith("/0002");
        assertThat(item(owner, chair).path("balance").decimalValue()).isEqualByComparingTo("7");
        Response cancelled = post(base(owner) + "/invoices/" + inv2.at("/id").asText() + "/cancel", owner,
                Map.of("reason", "Wrong buyer"));
        assertThat(cancelled.at("/status").asText()).isEqualTo("CANCELLED");
        assertThat(item(owner, chair).path("balance").decimalValue()).isEqualByComparingTo("8");
        assertThat(get(base(owner) + "/money/parties", owner).body().findValuesAsText("partyName"))
                .as("the cancelled invoice no longer counts as owed").doesNotContain("Walk-in");
    }

    @Test
    void interStateUsesIgstAndUnregisteredSellersCannotChargeGst() throws Exception {
        Session owner = gstBusiness();
        Response inv = post(base(owner) + "/invoices", owner, Map.of(
                "buyer", Map.of("name", "Blue Hills Pvt Ltd", "gstin", BUYER_OTHER_STATE),
                "lines", List.of(Map.of("description", "Design service", "hsnSac", "998391", "quantity", 1,
                        "unitPrice", 1000, "gstRate", 12))));
        assertThat(inv.status()).isEqualTo(201);
        assertThat(inv.at("/intraState").asBoolean()).isFalse();
        assertThat(inv.at("/placeOfSupply").asText()).isEqualTo("29");
        assertThat(inv.at("/igstTotal").decimalValue()).isEqualByComparingTo("120");
        assertThat(inv.at("/cgstTotal").decimalValue()).isZero();

        Session unregistered = register("other");
        Response refused = post(base(unregistered) + "/invoices", unregistered, Map.of("buyer", Map.of("name", "X"),
                "lines", List.of(Map.of("description", "Work", "quantity", 1, "unitPrice", 100, "gstRate", 18))));
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.at("/errors/0/message").asText()).contains("GSTIN");
        Response billOfSupply = post(base(unregistered) + "/invoices", unregistered, Map.of("buyer", Map.of("name", "X"),
                "lines", List.of(Map.of("description", "Work", "quantity", 1, "unitPrice", 100))));
        assertThat(billOfSupply.at("/title").asText()).isEqualTo("Bill of Supply");
        assertThat(put(base(unregistered) + "/profile", unregistered, Map.of("gstin", "27ABCDE1234F1Z9")).status())
                .isEqualTo(422);
    }

    @Test
    void ledgerSummaryVoidingIdempotencyAndPermissions() throws Exception {
        Session owner = register("other");
        Response expense = postWithKey(base(owner) + "/money/entries", owner,
                Map.of("kind", "EXPENSE", "amount", 1200, "category", "rent", "mode", "bank"), "rent-may");
        assertThat(expense.status()).isEqualTo(201);
        assertThat(postWithKey(base(owner) + "/money/entries", owner,
                Map.of("kind", "EXPENSE", "amount", 1200, "category", "rent"), "rent-may").at("/id").asText())
                .isEqualTo(expense.at("/id").asText());
        post(base(owner) + "/money/entries", owner, Map.of("kind", "INCOME", "amount", 5000, "category", "sales"));
        post(base(owner) + "/money/entries", owner, Map.of("kind", "BILL", "amount", 800, "partyName", "Shree Traders"));

        JsonNode summary = get(base(owner) + "/money/summary", owner).body();
        assertThat(summary.path("cashIn").decimalValue()).isEqualByComparingTo("5000");
        assertThat(summary.path("cashOut").decimalValue()).isEqualByComparingTo("1200");
        assertThat(summary.path("expensesByCategory").path("rent").decimalValue()).isEqualByComparingTo("1200");
        assertThat(summary.path("totalPayable").decimalValue()).isEqualByComparingTo("800");

        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "EXPENSE", "amount", 10, "category", "nope"))
                .status()).isEqualTo(422);
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "INVOICE", "amount", 10)).status())
                .isEqualTo(422);
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "PAYMENT_IN", "amount", 10)).status())
                .as("payments need a party").isEqualTo(422);

        Response voided = post(base(owner) + "/money/entries/" + expense.at("/id").asText() + "/void", owner,
                Map.of("reason", "Entered twice"));
        assertThat(voided.at("/voided").asBoolean()).isTrue();
        assertThat(get(base(owner) + "/money/summary", owner).at("/cashOut").decimalValue()).isZero();

        // "other" staff may read and record money but not issue invoices.
        Session staff = addMember(owner, "staff");
        assertThat(post(base(staff) + "/money/entries", staff, Map.of("kind", "EXPENSE", "amount", 50)).status()).isEqualTo(201);
        assertThat(post(base(staff) + "/invoices", staff, Map.of("buyer", Map.of("name", "X"),
                "lines", List.of(Map.of("description", "Y", "quantity", 1, "unitPrice", 1)))).status()).isEqualTo(403);
        // Another tenant cannot see this ledger.
        Session stranger = register("other");
        assertThat(get(base(owner) + "/money/entries", stranger).status()).isEqualTo(404);
    }

    /** An owner without the money module can switch it on in plain language; it still goes through approval. */
    @Test
    void ownerCanTurnOnMoneyByAskingTheAssistant() throws Exception {
        Session owner = register("other");
        ObjectNode config = (ObjectNode) resource("configs/pet-grooming.json");
        applyConfig(owner, config, "Pet care without money");
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "EXPENSE", "amount", 10)).at("/code").asText())
                .isEqualTo("MODULE_DISABLED");

        Response proposal = post(base(owner) + "/ai/config-proposals", owner, Map.of("request", "add money module"));
        assertThat(proposal.status()).as(proposal.body().toString()).isEqualTo(201);
        int version = proposal.at("/proposal/version").asInt();
        assertThat(post(base(owner) + "/config/proposals/" + version + "/approve", owner, null).status()).isEqualTo(200);

        JsonNode money = get(base(owner) + "/workspace", owner).at("/config/money");
        assertThat(money.path("partyEntities").toString()).contains("petParent");
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "EXPENSE", "amount", 10, "category", "rent"))
                .status()).isEqualTo(201);
    }

    /** A business type with no template gets invoicing and a ledger purely through configuration. */
    @Test
    void unsupportedBusinessTypeGetsMoneyThroughConfigurationOnly() throws Exception {
        Session owner = register("other");
        ObjectNode config = (ObjectNode) resource("configs/pet-grooming.json");
        ((ArrayNode) config.withArray("modules")).add("money");
        ObjectNode money = config.putObject("money");
        money.putArray("partyEntities").add("petParent");
        money.putArray("expenseCategories").addObject().put("code", "shampoo").put("label", "Shampoo & supplies");
        applyConfig(owner, config, "Enable money for pet care");

        String parent = createId(owner, "petParent", Map.of("name", "Meera Joshi", "phone", "9123456780"));
        Response inv = post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("partyRecordId", parent),
                "lines", List.of(Map.of("description", "Full grooming", "quantity", 1, "unitPrice", 900))));
        assertThat(inv.status()).as(inv.body().toString()).isEqualTo(201);
        assertThat(post(base(owner) + "/money/entries", owner, Map.of("kind", "EXPENSE", "amount", 300,
                "category", "shampoo")).status()).isEqualTo(201);
        JsonNode party = find(get(base(owner) + "/money/parties", owner).body(), "partyRecordId", parent);
        assertThat(party.path("receivable").decimalValue()).isEqualByComparingTo("900");

        // Parties must come from the configured party entities.
        String pet = createId(owner, "pet", Map.of("name", "Bruno", "parent", parent, "species", "dog"));
        Response wrongParty = post(base(owner) + "/money/entries", owner, Map.of("kind", "PAYMENT_IN", "amount", 10,
                "partyRecordId", pet));
        assertThat(wrongParty.status()).isEqualTo(422);
        assertThat(UUID.fromString(parent)).isNotNull();
    }
}
