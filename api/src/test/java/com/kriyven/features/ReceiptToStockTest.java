package com.kriyven.features;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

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
