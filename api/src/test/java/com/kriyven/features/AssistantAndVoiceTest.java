package com.kriyven.features;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** "What are my dues?" assistant and voice quick entry (mock AI provider: deterministic, offline). */
class AssistantAndVoiceTest extends FeatureTestSupport {

    private Response ask(Session s, String question) throws Exception {
        return post(base(s) + "/ai/assistant", s, Map.of("question", question, "language", "en"));
    }

    private Response say(Session s, String text) throws Exception {
        return post(base(s) + "/ai/voice", s, Map.of("text", text, "language", "en"));
    }

    @Test
    void assistantAnswersFromTheBusinessesOwnData() throws Exception {
        Session owner = register("other");
        String ravi = createId(owner, "customer", Map.of("name", "Ravi Stores"));
        post(base(owner) + "/money/entries", owner, Map.of("kind", "BILL", "amount", 750, "partyName", "Shree Traders"));
        post(base(owner) + "/invoices", owner, Map.of("buyer", Map.of("partyRecordId", ravi),
                "lines", java.util.List.of(Map.of("description", "Order", "quantity", 1, "unitPrice", 4200))));
        post(base(owner) + "/money/entries", owner, Map.of("kind", "EXPENSE", "amount", 900, "category", "rent"));
        Response sugar = post(base(owner) + "/items", owner,
                Map.of("sku", "SUG", "name", "Sugar", "unit", "pcs", "lowStockThreshold", 5));
        post(base(owner) + "/stock/movements", owner,
                Map.of("itemId", sugar.at("/id").asText(), "type", "RECEIPT", "quantity", 3));

        Response dues = ask(owner, "What are my dues this month?");
        assertThat(dues.status()).isEqualTo(200);
        assertThat(dues.at("/answer").asText()).contains("Ravi Stores Rs 4200").contains("Shree Traders Rs 750");
        assertThat(dues.at("/toolsUsed/0").asText()).isEqualTo("get_dues");
        assertThat(dues.at("/facts")).hasSize(1);

        assertThat(ask(owner, "Which items are running out? low stock").at("/answer").asText()).contains("Sugar (3 pcs");
        assertThat(ask(owner, "Which items are low on stock?").at("/toolsUsed/0").asText()).isEqualTo("get_low_stock");
        assertThat(ask(owner, "How much did we spend this month?").at("/answer").asText()).contains("money out Rs 900");
        assertThat(ask(owner, "How many customers do we have?").at("/answer").asText()).contains("1 Customer");
        assertThat(ask(owner, "kitna sugar bacha hai").at("/answer").asText()).contains("Sugar: 3 pcs");
        assertThat(ask(owner, "इस महीने मेरा कितना बकाया है?").at("/answer").asText()).contains("Ravi Stores Rs 4200");
        assertThat(ask(owner, "कोणता माल कमी आहे?").at("/toolsUsed/0").asText()).isEqualTo("get_low_stock");
    }

    @Test
    void assistantOnlySeesWhatTheMemberMaySee() throws Exception {
        Session owner = register("printing");
        post(base(owner) + "/money/entries", owner, Map.of("kind", "BILL", "amount", 750, "partyName", "Paper House"));
        Session staff = addMember(owner, "staff");
        Response r = ask(staff, "What are my dues?");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.at("/answer").asText()).doesNotContain("750");
        assertThat(r.at("/toolsUsed")).isEmpty();
    }

    @Test
    void quickEntryResolvesPaperBySizeAndLeavesAmbiguousReceiptsUnassigned() throws Exception {
        Session owner = register("printing");
        itemId(owner, "A3", "A3 paper", "ream");
        String command = "add 10 ream of A4 sized papers";
        Response missing = say(owner, command);
        assertThat(missing.at("/type").asText()).isEqualTo("stockMovement");
        assertThat(missing.at("/itemId").isNull()).isTrue();

        String a4 = itemId(owner, "A4-80", "A4 paper 80 GSM", "ream");
        Response draft = say(owner, command);
        assertThat(draft.at("/movementType").asText()).isEqualTo("RECEIPT");
        assertThat(draft.at("/itemId").asText()).isEqualTo(a4);
        assertThat(draft.at("/quantity").decimalValue()).isEqualByComparingTo("10");
        assertThat(draft.at("/unit").asText()).isEqualTo("ream");
        assertThat(draft.at("/warnings")).isEmpty();
        assertThat(say(owner, "add 10 reams of A4 paper").at("/warnings")).isEmpty();

        itemId(owner, "A4-100", "A4 paper 100 GSM", "ream");
        Response ambiguous = say(owner, command);
        assertThat(ambiguous.at("/itemId").isNull()).isTrue();
        assertThat(ambiguous.at("/warnings/0").asText()).contains("Several materials");
        assertThat(say(owner, "add 10 reams of A4-80").at("/itemId").asText()).isEqualTo(a4);
    }

    @Test
    void voiceUsageRespectsTheStockingUnit() throws Exception {
        Session owner = register("printing");
        itemId(owner, "INK", "Ink", "kg");
        assertThat(say(owner, "used 1 mg ink").at("/quantity").decimalValue()).isEqualByComparingTo("0.000001");
        assertThat(say(owner, "used 1.001 g ink").at("/quantity").decimalValue()).isEqualByComparingTo("0.001001");
        var mismatch = say(owner, "used 2 boxes ink");
        assertThat(mismatch.at("/quantity").isNull()).isTrue();
        assertThat(mismatch.at("/warnings/0").asText()).contains("kg");
    }

    @Test
    void voiceEntriesBecomeReviewableDrafts() throws Exception {
        Session owner = register("other");
        String sugar = itemId(owner, "SUG", "Sugar", "pcs");
        String ramesh = createId(owner, "customer", Map.of("name", "Ramesh Traders"));

        Response stock = say(owner, "Received 20 pcs sugar");
        assertThat(stock.at("/type").asText()).isEqualTo("stockMovement");
        assertThat(stock.at("/movementType").asText()).isEqualTo("RECEIPT");
        assertThat(stock.at("/itemId").asText()).isEqualTo(sugar);
        assertThat(stock.at("/quantity").decimalValue()).isEqualByComparingTo("20");

        Response used = say(owner, "used 4 sugar");
        assertThat(used.at("/movementType").asText()).isEqualTo("ISSUE");
        assertThat(used.at("/itemId").asText()).isEqualTo(sugar);

        Response paid = say(owner, "Paid ₹500 to Ramesh Traders");
        assertThat(paid.at("/type").asText()).isEqualTo("moneyEntry");
        assertThat(paid.at("/kind").asText()).isEqualTo("PAYMENT_OUT");
        assertThat(paid.at("/amount").decimalValue()).isEqualByComparingTo("500");
        assertThat(paid.at("/partyRecordId").asText()).isEqualTo(ramesh);

        Response hindi = say(owner, "Ramesh Traders se 300 mile");
        assertThat(hindi.at("/kind").asText()).isEqualTo("PAYMENT_IN");
        assertThat(hindi.at("/partyRecordId").asText()).isEqualTo(ramesh);

        Response rent = say(owner, "paid 1200 for rent");
        assertThat(rent.at("/kind").asText()).isEqualTo("EXPENSE");
        assertThat(rent.at("/category").asText()).isEqualTo("rent");

        Response record = say(owner, "new customer Asha Stores");
        assertThat(record.at("/type").asText()).isEqualTo("record");
        assertThat(record.at("/entity").asText()).isEqualTo("customer");
        assertThat(record.at("/title").asText()).isEqualTo("Asha Stores");

        Response unknown = say(owner, "the weather is nice");
        assertThat(unknown.at("/type").asText()).isEqualTo("unknown");
        assertThat(unknown.at("/warnings/0").asText()).contains("didn't understand");

        // Drafts never save anything by themselves.
        assertThat(item(owner, sugar).path("balance").decimalValue()).isZero();

        // The mock provider has no speech-to-text; the app falls back to the device keyboard microphone.
        Response audio = upload(owner, base(owner) + "/ai/voice", "audio", "voice.webm", "audio/webm",
                "fake".getBytes(StandardCharsets.UTF_8), null);
        assertThat(audio.status()).isEqualTo(503);
        assertThat(audio.at("/code").asText()).isEqualTo("TRANSCRIPTION_UNAVAILABLE");
    }
}
