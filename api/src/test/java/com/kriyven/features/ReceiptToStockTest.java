package com.kriyven.features;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Receipt photo/PDF/text → AI draft → human review → stock, purchase record and supplier bill. */
class ReceiptToStockTest extends FeatureTestSupport {

    private static final String RECEIPT = """
            Supplier: Shree Traders
            Invoice: ST-1042
            Date: 2025-12-01
            10 pcs Sugar @ 42
            5 pcs Tea pack @ 120
            Total: 1020
            """;

    @ParameterizedTest
    @ValueSource(strings = {"printing", "construction", "retail", "other"})
    void purchaseSaleAndPaymentsReconcileAcrossProfiles(String profile) throws Exception {
        Session owner = register(profile);
        String item = itemId(owner, "QA-1", "Supplies", profile.equals("construction") ? "nos" : "pcs");
        String base = base(owner);
        String confirm = base + "/purchases/drafts/" + post(base + "/purchases/drafts", owner, Map.of()).at("/id").asText() + "/confirm";
        var unpriced = Map.of("supplierName", "QA Supplier", "lines", List.of(Map.of("itemId", item, "quantity", 10)));
        assertThat(post(confirm, owner, unpriced).status()).isEqualTo(422);
        assertThat(item(owner, item).path("balance").decimalValue()).isZero();

        var purchase = Map.of("supplierName", "QA Supplier", "paidAmount", 80,
                "lines", List.of(Map.of("itemId", item, "quantity", 10, "unitPrice", 20)));
        var bought = post(confirm, owner, purchase);
        assertThat(bought.status()).as(bought.body().toString()).isEqualTo(201);
        assertThat(post(confirm, owner, purchase).at("/id")).isEqualTo(bought.at("/id"));
        assertThat(item(owner, item).path("balance").decimalValue()).isEqualByComparingTo("10");
        var summary = get(base + "/money/summary", owner);
        assertThat(summary.at("/cashOut").decimalValue()).isEqualByComparingTo("80");
        assertThat(summary.at("/totalPayable").decimalValue()).isEqualByComparingTo("120");

        assertThat(post(base + "/money/entries", owner, Map.of("kind", "PAYMENT_OUT", "partyName", "QA Supplier",
                "amount", 120)).status()).isEqualTo(201);
        assertThat(item(owner, item).path("balance").decimalValue()).isEqualByComparingTo("10");
        summary = get(base + "/money/summary", owner);
        assertThat(summary.at("/cashOut").decimalValue()).isEqualByComparingTo("200");
        assertThat(summary.at("/totalPayable").decimalValue()).isZero();

        var sale = Map.of("buyer", Map.of("name", "QA Buyer"), "deductStock", true,
                "lines", List.of(Map.of("itemId", item, "quantity", 3, "unitPrice", 50)));
        var invoice = postWithKey(base + "/invoices", owner, sale, "sale");
        assertThat(invoice.status()).as(invoice.body().toString()).isEqualTo(201);
        String invoiceId = invoice.at("/id").asText();
        assertThat(postWithKey(base + "/invoices", owner, sale, "sale").at("/id").asText()).isEqualTo(invoiceId);
        assertThat(item(owner, item).path("balance").decimalValue()).isEqualByComparingTo("7");
        var payment = Map.of("kind", "PAYMENT_IN", "partyName", "QA Buyer", "amount", 50, "invoiceId", invoiceId);
        var received = postWithKey(base + "/money/entries", owner, payment, "installment");
        assertThat(received.status()).isEqualTo(201);
        assertThat(postWithKey(base + "/money/entries", owner, payment, "installment").at("/id")).isEqualTo(received.at("/id"));
        assertThat(post(base + "/money/entries", owner, Map.of("kind", "PAYMENT_IN", "partyName", "QA Buyer",
                "amount", 101, "invoiceId", invoiceId)).status()).isEqualTo(422);
        summary = get(base + "/money/summary", owner);
        assertThat(summary.at("/cashIn").decimalValue()).isEqualByComparingTo("50");
        assertThat(summary.at("/totalReceivable").decimalValue()).isEqualByComparingTo("100");
        assertThat(post(base + "/money/entries", owner, Map.of("kind", "PAYMENT_IN", "partyName", "QA Buyer",
                "amount", 100, "invoiceId", invoiceId)).status()).isEqualTo(201);
        summary = get(base + "/money/summary", owner);
        assertThat(summary.at("/totalReceivable").decimalValue()).isZero();
        assertThat(summary.at("/net").decimalValue()).isEqualByComparingTo("-50");
        assertThat(item(owner, item).path("balance").decimalValue()).isEqualByComparingTo("7");

        var second = post(base + "/invoices", owner, sale);
        assertThat(second.status()).isEqualTo(201);
        String cancel = base + "/invoices/" + second.at("/id").asText() + "/cancel";
        assertThat(item(owner, item).path("balance").decimalValue()).isEqualByComparingTo("4");
        for (int i = 0; i < 2; i++) {
            assertThat(post(cancel, owner, Map.of("reason", "Duplicate order")).at("/status").asText()).isEqualTo("CANCELLED");
            assertThat(item(owner, item).path("balance").decimalValue()).isEqualByComparingTo("7");
        }
        assertThat(get(base + "/money/summary", owner).at("/totalReceivable").decimalValue()).isZero();
    }

    @Test
    void scannedWeightIsConvertedBeforeReviewAndKeepsItsValue() throws Exception {
        Session owner = register("printing");
        String ink = itemId(owner, "INK", "Ink", "kg");
        String bill = "Supplier: QA Supplier\n250 g Ink @ 2\n2 boxes Ink @ 20\nTotal: 540\n";
        var doc = upload(owner, base(owner) + "/documents", "file", "ink.txt", "text/plain",
                bill.getBytes(StandardCharsets.UTF_8), Map.of("kind", "receipt"));
        var draft = post(base(owner) + "/purchases/drafts", owner, Map.of("documentId", doc.at("/id").asText()));
        var saved = get(base(owner) + "/purchases/drafts/" + draft.at("/id").asText(), owner);
        for (var view : List.of(draft, saved)) {
            assertThat(view.at("/lines/0/itemId").asText()).isEqualTo(ink);
            assertThat(view.at("/lines/0/quantity").decimalValue()).isEqualByComparingTo("0.25");
            assertThat(view.at("/lines/0/unitPrice").decimalValue()).isEqualByComparingTo("2000");
            assertThat(view.at("/lines/0/lineTotal").decimalValue()).isEqualByComparingTo("500");
            assertThat(view.at("/lines/1/quantity").isNull()).isTrue();
            assertThat(view.at("/lines/1/unitPrice").isNull()).isTrue();
        }
    }

    @Test
    void scannedBillBecomesStockOnlyAfterConfirmationAndOnlyOnce() throws Exception {
        Session owner = register("other");
        String sugar = itemId(owner, "SUG-1", "Sugar", "pcs");

        Response doc = upload(owner, base(owner) + "/documents", "file", "bill.txt", "text/plain",
                RECEIPT.getBytes(StandardCharsets.UTF_8), Map.of("kind", "receipt"));
        assertThat(doc.status()).isEqualTo(201);
        assertThat(doc.at("/contentType").asText()).isEqualTo("text/plain");

        Response draft = post(base(owner) + "/purchases/drafts", owner, Map.of("documentId", doc.at("/id").asText()));
        assertThat(draft.status()).isEqualTo(201);
        assertThat(draft.at("/supplierName").asText()).isEqualTo("Shree Traders");
        assertThat(draft.at("/invoiceNumber").asText()).isEqualTo("ST-1042");
        assertThat(draft.at("/lines/0/itemId").asText()).isEqualTo(sugar);
        assertThat(draft.at("/lines/0/match").asText()).isEqualTo("name");
        assertThat(draft.at("/lines/1/match").asText()).isEqualTo("none");
        assertThat(draft.at("/warnings")).isEmpty();
        // Nothing has touched stock yet: the AI only proposes.
        assertThat(item(owner, sugar).path("balance").decimalValue()).isZero();

        String draftId = draft.at("/id").asText();
        Map<String, Object> confirm = Map.of(
                "supplierName", "Shree Traders", "invoiceNumber", "ST-1042", "invoiceDate", "2025-12-01",
                "total", 1020, "paidAmount", 500, "paymentMode", "upi",
                "lines", List.of(
                        Map.of("itemId", sugar, "description", "Sugar", "quantity", 10, "unitPrice", 42),
                        Map.of("newItem", Map.of("sku", "TEA-1", "name", "Tea pack", "unit", "pcs"),
                                "description", "Tea pack", "quantity", 5, "unitPrice", 120)));
        Response receipt = post(base(owner) + "/purchases/drafts/" + draftId + "/confirm", owner, confirm);
        assertThat(receipt.status()).as(receipt.body().toString()).isEqualTo(201);
        assertThat(receipt.at("/total").decimalValue()).isEqualByComparingTo("1020");
        assertThat(receipt.at("/billRecorded").asBoolean()).isTrue();
        assertThat(item(owner, sugar).path("balance").decimalValue()).isEqualByComparingTo("10");
        String tea = receipt.at("/lines/1/itemId").asText();
        assertThat(item(owner, tea).path("balance").decimalValue()).isEqualByComparingTo("5");

        // Supplier bill (payable) minus what was paid at purchase.
        JsonNode parties = get(base(owner) + "/money/parties", owner).body();
        JsonNode shree = find(parties, "partyName", "Shree Traders");
        assertThat(shree.path("payable").decimalValue()).isEqualByComparingTo("520");

        // Retrying the same confirmation (e.g. flaky network) returns the same receipt without double stock.
        Response again = post(base(owner) + "/purchases/drafts/" + draftId + "/confirm", owner, confirm);
        assertThat(again.at("/id").asText()).isEqualTo(receipt.at("/id").asText());
        assertThat(item(owner, sugar).path("balance").decimalValue()).isEqualByComparingTo("10");

        // Scanning the same bill again is flagged, and recording it twice is refused.
        Response second = post(base(owner) + "/purchases/drafts", owner, Map.of("documentId", doc.at("/id").asText()));
        assertThat(second.at("/warnings").toString()).contains("already recorded");
        Response duplicate = post(base(owner) + "/purchases/drafts/" + second.at("/id").asText() + "/confirm", owner, confirm);
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.at("/code").asText()).isEqualTo("DUPLICATE_INVOICE");
    }

    @Test
    void reviewFlagsTotalsThatDoNotAddUp() throws Exception {
        Session owner = register("other");
        Response doc = upload(owner, base(owner) + "/documents", "file", "bill.txt", "text/plain",
                "Supplier: Om Agencies\n2 pcs Glue @ 50\nTotal: 400\n".getBytes(StandardCharsets.UTF_8), null);
        Response draft = post(base(owner) + "/purchases/drafts", owner, Map.of("documentId", doc.at("/id").asText()));
        assertThat(draft.at("/warnings").toString()).contains("bill total is Rs 400");
    }

    @Test
    void uploadsAreCheckedByContentNotByName() throws Exception {
        Session owner = register("other");
        byte[] executable = {0x4D, 0x5A, (byte) 0x90, 0x00, 0x03, 0x00, 0x00, 0x00, 0x04, 0x00};
        Response r = upload(owner, base(owner) + "/documents", "file", "photo.jpg", "image/jpeg", executable, null);
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.at("/code").asText()).isEqualTo("UNSUPPORTED_FILE");

        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
        Response ok = upload(owner, base(owner) + "/documents", "file", "scan.bin", "application/octet-stream", png, null);
        assertThat(ok.status()).isEqualTo(201);
        assertThat(ok.at("/contentType").asText()).isEqualTo("image/png");
        Response dup = upload(owner, base(owner) + "/documents", "file", "again.png", "image/png", png, null);
        assertThat(dup.at("/duplicate").asBoolean()).isTrue();
        assertThat(dup.at("/id").asText()).isEqualTo(ok.at("/id").asText());

        // Another business cannot read it.
        Session other = register("other");
        assertThat(get("/api/businesses/" + owner.businessId() + "/documents/" + ok.at("/id").asText() + "/content", other)
                .status()).isEqualTo(404);
    }

    @Test
    void barcodesFindItemsAndMustBeUnique() throws Exception {
        Session owner = register("other");
        Response created = post(base(owner) + "/items", owner,
                Map.of("sku", "BIS-1", "name", "Biscuits", "unit", "pcs", "barcode", "8901234567890"));
        assertThat(created.status()).isEqualTo(201);
        Response found = get(base(owner) + "/items?barcode=8901234567890", owner);
        assertThat(found.body()).hasSize(1);
        assertThat(found.at("/0/sku").asText()).isEqualTo("BIS-1");
        assertThat(get(base(owner) + "/items?barcode=0000000", owner).body()).isEmpty();
        Response clash = post(base(owner) + "/items", owner,
                Map.of("sku", "BIS-2", "name", "Other biscuits", "unit", "pcs", "barcode", "8901234567890"));
        assertThat(clash.status()).isEqualTo(422);
        assertThat(clash.at("/errors/0/path").asText()).isEqualTo("barcode");
    }

    static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        throw new AssertionError("no " + field + "=" + value + " in " + array);
    }
}
