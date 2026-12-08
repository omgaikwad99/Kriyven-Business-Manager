package com.kriyven.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.kriyven.ai.AiProvider;
import com.kriyven.ai.AiProvider.AiUnavailableException;
import com.kriyven.ai.AiProvider.EntityHint;
import com.kriyven.ai.AiProvider.EntryContext;
import com.kriyven.business.AccessContext;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.inventory.InventoryRepository;
import com.kriyven.inventory.InventoryRepository.Item;
import com.kriyven.inventory.StockUnits;
import com.kriyven.money.MoneyService;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordRow;
import com.kriyven.records.RecordService;
import com.kriyven.shared.ApiException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Voice (or typed) quick entry: "received 20 kg sugar", "paid 500 to Ramesh", "Ramesh ko 500 diye".
 * Produces a resolved draft only; the app shows it for confirmation and saves it through the normal APIs,
 * so all validation and permissions still apply.
 */
@Service
public class VoiceService {

    private static final Set<String> LANGUAGES = Set.of("en", "hi", "mr");
    private static final Set<String> KINDS = Set.of("INCOME", "EXPENSE", "PAYMENT_IN", "PAYMENT_OUT");

    public record VoiceDraft(String transcript, String type, String movementType, UUID itemId, String itemName,
                             BigDecimal quantity, String unit, String kind, BigDecimal amount, UUID partyRecordId,
                             String partyName, String category, String mode, String notes, String entity, String title,
                             List<String> warnings, String provider) {
    }

    private final AiProvider ai;
    private final InventoryRepository items;
    private final RecordRepository records;

    public VoiceService(AiProvider ai, InventoryRepository items, RecordRepository records) {
        this.ai = ai;
        this.items = items;
        this.records = records;
    }

    public VoiceDraft fromAudio(AccessContext ctx, byte[] audio, String contentType, String language) {
        if (audio == null || audio.length == 0 || audio.length > 2 * 1024 * 1024) {
            throw ApiException.validation("audio", "must be between 1 byte and 2 MB");
        }
        String text;
        try {
            text = ai.transcribe(audio, contentType, lang(language));
        } catch (AiUnavailableException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRANSCRIPTION_UNAVAILABLE",
                    "Voice recognition is not available on this server. Use your keyboard's microphone instead.");
        }
        return fromText(ctx, text, language);
    }

    public VoiceDraft fromText(AccessContext ctx, String text, String language) {
        if (text == null || text.isBlank() || text.length() > 500) {
            throw ApiException.validation("text", "must be 1-500 characters");
        }
        List<Item> allItems = ctx.config().moduleEnabled("inventory") && ctx.permissions().canInventory("read")
                ? items.listItems(ctx.businessId()) : List.of();
        List<Party> parties = parties(ctx);
        List<EntityDef> creatable = ctx.config().entities().stream()
                .filter(e -> ctx.permissions().can(e.key(), "create")).toList();
        EntryContext context = new EntryContext(
                allItems.stream().map(Item::name).toList(),
                ctx.config().units().stream().map(u -> u.code()).toList(),
                parties.stream().map(Party::name).toList(),
                creatable.stream().map(e -> new EntityHint(e.key(), e.label(), e.pluralLabel())).toList(),
                ctx.config().money().expenseCategories().stream().map(c -> c.code()).toList());
        JsonNode d;
        try {
            d = ai.interpretEntry(text.strip(), lang(language), context);
        } catch (AiUnavailableException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "The assistant is unavailable right now; please enter it manually");
        }
        String type = d == null ? "unknown" : d.path("type").asText("unknown");
        List<String> warnings = new ArrayList<>();
        String transcript = text.strip();
        switch (type) {
            case "stockMovement" -> {
                String movement = "ISSUE".equals(d.path("movementType").asText()) ? "ISSUE" : "RECEIPT";
                BigDecimal qty = positive(d.get("quantity"));
                String itemText = d.path("item").asText("").trim();
                List<Item> matches = matchingItems(itemText, allItems);
                Item item = matches.size() == 1 ? matches.get(0) : null;
                if (matches.isEmpty()) {
                    warnings.add("No material matches '" + itemText + "'. Create it first or enter its name or SKU.");
                } else if (item == null) {
                    warnings.add("Several materials match '" + itemText + "'. Enter the exact material name or SKU.");
                }
                String unit = d.hasNonNull("unit") ? d.path("unit").asText() : null;
                if (qty == null) {
                    warnings.add("I didn't catch the quantity.");
                } else if (item != null) {
                    String stockUnit = item.unit();
                    var divisor = StockUnits.divisor(unit, stockUnit, ctx.config().unit(stockUnit).map(u -> u.label()).orElse(stockUnit));
                    if (divisor == null) {
                        warnings.add("Enter the quantity of " + item.name() + " in " + stockUnit + ".");
                        qty = null;
                    } else {
                        qty = qty.divide(divisor);
                    }
                }
                return new VoiceDraft(transcript, type, movement, item == null ? null : item.id(),
                        item == null ? itemText : item.name(), qty, item == null ? unit : item.unit(), null, null, null,
                        null, null, null, null, null, null, warnings, ai.name());
            }
            case "moneyEntry" -> {
                String kind = d.path("kind").asText("EXPENSE").toUpperCase(Locale.ROOT);
                if (!KINDS.contains(kind)) {
                    kind = "EXPENSE";
                }
                BigDecimal amount = positive(d.get("amount"));
                if (amount == null) {
                    warnings.add("I didn't catch the amount.");
                }
                String partyText = d.hasNonNull("party") ? d.path("party").asText().trim() : null;
                Party party = partyText == null ? null : bestParty(partyText, parties);
                if (partyText != null && party == null) {
                    warnings.add("'" + partyText + "' is not in your list yet; it will be saved as a new name.");
                }
                String category = d.hasNonNull("category") && ctx.config().money().expenseCategories().stream()
                        .anyMatch(c -> c.code().equals(d.path("category").asText())) ? d.path("category").asText() : null;
                String mode = d.hasNonNull("mode") && MoneyService.MODES.contains(d.path("mode").asText()) ? d.path("mode").asText() : null;
                if (!ctx.config().moduleEnabled("money")) {
                    warnings.add("The money module is not enabled for this business.");
                }
                return new VoiceDraft(transcript, type, null, null, null, null, null, kind,
                        amount == null ? null : MoneyService.money(amount), party == null ? null : party.id(),
                        party == null ? partyText : party.name(), "EXPENSE".equals(kind) ? category : null, mode,
                        d.hasNonNull("notes") ? truncate(d.path("notes").asText(), 200) : null, null, null, warnings, ai.name());
            }
            case "record" -> {
                String entityKey = d.path("entity").asText("");
                EntityDef e = creatable.stream().filter(x -> x.key().equals(entityKey)).findFirst().orElse(null);
                if (e == null) {
                    warnings.add("I'm not sure what kind of record to create.");
                }
                return new VoiceDraft(transcript, e == null ? "unknown" : type, null, null, null, null, null, null, null,
                        null, null, null, null, null, e == null ? null : e.key(), truncate(d.path("title").asText(""), 160),
                        warnings, ai.name());
            }
            default -> {
                warnings.add("Sorry, I didn't understand. Try: \"received 10 kg sugar\" or \"paid 500 to Ramesh\".");
                return new VoiceDraft(transcript, "unknown", null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null, warnings, ai.name());
            }
        }
    }

    private record Party(UUID id, String name) {
    }

    private List<Party> parties(AccessContext ctx) {
        if (!ctx.config().moduleEnabled("money")) {
            return List.of();
        }
        List<Party> out = new ArrayList<>();
        for (String key : ctx.config().money().partyEntities()) {
            EntityDef e = ctx.config().entity(key).orElse(null);
            if (e == null || !ctx.permissions().can(key, "read")) {
                continue;
            }
            for (RecordRow r : records.listByEntity(ctx.businessId(), key)) {
                out.add(new Party(r.id(), RecordService.title(ctx.config(), e, r.data())));
            }
        }
        return out;
    }

    private static List<Item> matchingItems(String text, List<Item> all) {
        String t = norm(text);
        if (t.isEmpty()) {
            return List.of();
        }
        List<Item> exact = all.stream().filter(i -> norm(i.sku()).equals(t) || norm(i.name()).equals(t)).toList();
        if (!exact.isEmpty()) return exact;
        List<String> words = Arrays.stream(t.split(" ")).filter(w -> !w.equals("sized")).toList();
        if (words.isEmpty()) return List.of();
        return all.stream().filter(i -> {
            List<String> name = List.of(norm(i.name()).split(" "));
            return words.stream().allMatch(w -> name.stream().anyMatch(n ->
                    n.equals(w) || (n + "s").equals(w) || (w + "s").equals(n)));
        }).toList();
    }

    private static Party bestParty(String text, List<Party> all) {
        String t = norm(text);
        return all.stream().filter(p -> norm(p.name()).equals(t)).findFirst()
                .orElseGet(() -> all.stream().filter(p -> t.length() >= 3 && norm(p.name()).startsWith(t)).findFirst().orElse(null));
    }

    private static BigDecimal positive(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        try {
            BigDecimal v = n.isNumber() ? n.decimalValue() : new BigDecimal(n.asText());
            return v.signum() > 0 ? v.stripTrailingZeros() : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static String lang(String language) {
        return language != null && LANGUAGES.contains(language) ? language : "en";
    }

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
