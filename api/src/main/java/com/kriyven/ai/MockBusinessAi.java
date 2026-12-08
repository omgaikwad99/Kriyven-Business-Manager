package com.kriyven.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.ai.AiProvider.AssistantReply;
import com.kriyven.ai.AiProvider.DocumentInput;
import com.kriyven.ai.AiProvider.EntityHint;
import com.kriyven.ai.AiProvider.EntryContext;
import com.kriyven.ai.AiProvider.ToolExecutor;
import com.kriyven.ai.AiProvider.ToolResult;
import com.kriyven.ai.AiProvider.ToolSpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, offline stand-ins for the AI features so the product works (and is testable) without an API key:
 * receipts in a simple text format, a small English/Hindi grammar for voice entries, and keyword-routed assistant
 * questions. Photos need a real vision model, so the mock returns an empty draft for manual entry.
 */
final class MockBusinessAi {

    static final Set<String> UNIT_WORDS = Set.of("kg", "g", "gm", "gram", "grams", "mg", "milligram", "milligrams", "l", "ltr", "litre", "liter", "litres",
            "ml", "pc", "pcs", "piece", "pieces", "nos", "no", "box", "boxes", "bag", "bags", "m", "mtr", "metre", "meter",
            "sqft", "ft", "dozen", "pack", "packs", "packet", "packets", "roll", "rolls", "sheet", "sheets", "ream", "reams",
            "unit", "units", "bundle", "bundles", "ton", "tons", "tonne", "quintal", "bottle", "bottles", "can", "cans");

    private static final Pattern LINE = Pattern.compile(
            "^\\s*(\\d+(?:\\.\\d+)?)\\s+(.+?)\\s*@\\s*(?:rs\\.?|₹|inr)?\\s*(\\d+(?:\\.\\d+)?)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEADER = Pattern.compile("^\\s*(supplier|vendor|from|gstin|invoice(?:\\s*no\\.?)?|bill(?:\\s*no\\.?)?|date|total)\\s*[:#-]\\s*(.+?)\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$|^(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4})$");
    private static final String AMOUNT = "(\\d+(?:\\.\\d{1,2})?)";
    private static final String CURRENCY = "(?:rs\\.?|₹|inr|rupees|rupaye|rupay)";
    private static final Pattern PAID = Pattern.compile("^(?:paid|gave|pay|spent)\\s+" + CURRENCY + "?\\s*" + AMOUNT
            + "\\s*" + CURRENCY + "?(?:\\s+to\\s+(.+?))?(?:\\s+(?:for|on)\\s+(.+?))?$");
    private static final Pattern RECEIVED_MONEY = Pattern.compile("^(?:received|got|collected)\\s+" + CURRENCY + "?\\s*" + AMOUNT
            + "\\s*" + CURRENCY + "?(?:\\s+from\\s+(.+?))?(?:\\s+for\\s+(.+?))?$");
    private static final Pattern HI_GAVE = Pattern.compile("^(.+?)\\s+ko\\s+" + CURRENCY + "?\\s*" + AMOUNT + "\\s*" + CURRENCY
            + "?\\s*(?:diye|de diye|diya|bheje|bheja|de)$");
    private static final Pattern HI_GOT = Pattern.compile("^(.+?)\\s+se\\s+" + CURRENCY + "?\\s*" + AMOUNT + "\\s*" + CURRENCY
            + "?\\s*(?:mile|mila|liye|liya|aaye|aaya)$");
    private static final String STOCK_QUANTITY = "(\\d+(?:\\.\\d{1,6})?)";
    private static final Pattern STOCK_IN = Pattern.compile(
            "^(?:received|got|bought|purchased|add|added|stock in|aaya|aaye|aayi|mila|kharida|kharide)\\s+" + STOCK_QUANTITY + "\\s+(.+)$");
    private static final Pattern STOCK_OUT = Pattern.compile(
            "^(?:used|issued|sold|consumed|took|stock out|gaya|gaye|becha|beche|lagaya|lagaye)\\s+" + STOCK_QUANTITY + "\\s+(.+)$");
    private static final Pattern NEW_RECORD = Pattern.compile("^(?:new|add|create|naya|nayi|naye)\\s+(.+)$");

    private MockBusinessAi() {
    }

    static JsonNode extractInvoice(ObjectMapper mapper, DocumentInput doc) {
        ObjectNode out = mapper.createObjectNode();
        out.putNull("supplierName");
        out.putNull("supplierGstin");
        out.putNull("invoiceNumber");
        out.putNull("invoiceDate");
        out.putNull("total");
        ArrayNode lines = out.putArray("lines");
        ArrayNode uncertain = out.putArray("uncertain");
        if (!"text/plain".equals(doc.contentType())) {
            uncertain.add("lines");
            out.put("note", "Automatic reading of photos and PDFs needs the OpenAI provider. Please type the lines.");
            return out;
        }
        for (String raw : new String(doc.content(), StandardCharsets.UTF_8).split("\\R")) {
            Matcher h = HEADER.matcher(raw);
            Matcher l = LINE.matcher(raw);
            if (l.matches()) {
                String rest = l.group(2).trim();
                String unit = null;
                String[] parts = rest.split("\\s+", 2);
                if (parts.length == 2 && UNIT_WORDS.contains(parts[0].toLowerCase(Locale.ROOT))) {
                    unit = parts[0];
                    rest = parts[1];
                }
                BigDecimal qty = new BigDecimal(l.group(1));
                BigDecimal price = new BigDecimal(l.group(3));
                ObjectNode line = lines.addObject();
                line.put("description", rest);
                line.put("quantity", qty);
                if (unit == null) {
                    line.putNull("unit");
                } else {
                    line.put("unit", unit);
                }
                line.put("unitPrice", price);
                line.put("lineTotal", qty.multiply(price).setScale(2, java.math.RoundingMode.HALF_UP));
            } else if (h.matches()) {
                String key = h.group(1).toLowerCase(Locale.ROOT);
                String value = h.group(2);
                if (key.startsWith("supplier") || key.startsWith("vendor") || key.equals("from")) {
                    out.put("supplierName", value);
                } else if (key.equals("gstin")) {
                    out.put("supplierGstin", value.toUpperCase(Locale.ROOT));
                } else if (key.startsWith("invoice") || key.startsWith("bill")) {
                    out.put("invoiceNumber", value);
                } else if (key.equals("date")) {
                    String iso = isoDate(value);
                    if (iso == null) {
                        uncertain.add("invoiceDate");
                    } else {
                        out.put("invoiceDate", iso);
                    }
                } else if (key.equals("total")) {
                    try {
                        out.put("total", new BigDecimal(value.replaceAll("[^0-9.]", "")));
                    } catch (NumberFormatException e) {
                        uncertain.add("total");
                    }
                }
            }
        }
        if (lines.isEmpty()) {
            uncertain.add("lines");
        }
        return out;
    }

    private static String isoDate(String value) {
        Matcher m = DATE.matcher(value.trim());
        if (!m.matches()) {
            return null;
        }
        if (m.group(1) != null) {
            return m.group(1) + "-" + m.group(2) + "-" + m.group(3);
        }
        return String.format("%s-%02d-%02d", m.group(6), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(4)));
    }

    static JsonNode interpret(ObjectMapper mapper, String input, EntryContext ctx) {
        String text = input.toLowerCase(Locale.ROOT).replaceAll("[,!?।]", " ").replaceAll("\\s+", " ").trim();
        text = text.replaceAll("\\.$", "");
        ObjectNode out = mapper.createObjectNode();
        Matcher m;
        if ((m = HI_GAVE.matcher(text)).matches()) {
            return money(out, "PAYMENT_OUT", m.group(2), m.group(1), null, ctx);
        }
        if ((m = HI_GOT.matcher(text)).matches()) {
            return money(out, "PAYMENT_IN", m.group(2), m.group(1), null, ctx);
        }
        if ((m = PAID.matcher(text)).matches()) {
            return money(out, m.group(2) != null ? "PAYMENT_OUT" : "EXPENSE", m.group(1), m.group(2), m.group(3), ctx);
        }
        boolean moneyWords = text.matches(".*(₹|\\brs\\b|rupees|rupaye|\\bfrom\\b).*");
        if (moneyWords && (m = RECEIVED_MONEY.matcher(text)).matches()) {
            return money(out, m.group(2) != null ? "PAYMENT_IN" : "INCOME", m.group(1), m.group(2), m.group(3), ctx);
        }
        if ((m = STOCK_IN.matcher(text)).matches()) {
            return stock(out, "RECEIPT", m.group(1), m.group(2), ctx);
        }
        if ((m = STOCK_OUT.matcher(text)).matches()) {
            return stock(out, "ISSUE", m.group(1), m.group(2), ctx);
        }
        if ((m = NEW_RECORD.matcher(text)).matches()) {
            String rest = m.group(1);
            for (EntityHint e : ctx.entities()) {
                for (String label : List.of(e.label().toLowerCase(Locale.ROOT), e.pluralLabel().toLowerCase(Locale.ROOT),
                        e.key().toLowerCase(Locale.ROOT))) {
                    if (rest.startsWith(label + " ")) {
                        String title = rest.substring(label.length()).replaceFirst("^\\s*(?:called|named|for|:)?\\s*", "");
                        out.put("type", "record");
                        out.put("entity", e.key());
                        out.put("title", restoreCase(input, title));
                        return out;
                    }
                }
            }
        }
        out.put("type", "unknown");
        return out;
    }

    private static JsonNode money(ObjectNode out, String kind, String amount, String party, String purpose,
                                  EntryContext ctx) {
        out.put("type", "moneyEntry");
        out.put("kind", kind);
        out.put("amount", new BigDecimal(amount));
        if (party == null) {
            out.putNull("party");
        } else {
            out.put("party", party.trim());
        }
        String category = null;
        if (purpose != null) {
            String p = purpose.trim();
            category = ctx.expenseCategories().stream().filter(c -> c.equalsIgnoreCase(p) || p.contains(c.toLowerCase(Locale.ROOT)))
                    .findFirst().orElse(null);
            out.put("notes", p);
        }
        if (category == null) {
            out.putNull("category");
        } else {
            out.put("category", category);
        }
        out.put("mode", "cash");
        return out;
    }

    private static JsonNode stock(ObjectNode out, String type, String qty, String rest, EntryContext ctx) {
        String[] parts = rest.split("\\s+", 2);
        String unit = null;
        String item = rest;
        if (parts.length == 2) {
            String word = parts[0];
            String configured = ctx.units().stream().filter(u -> u.equalsIgnoreCase(word)).findFirst()
                    .orElseGet(() -> ctx.units().stream().filter(u -> (u + "s").equalsIgnoreCase(word)).findFirst().orElse(null));
            if (configured != null || UNIT_WORDS.contains(word)) {
                unit = configured != null ? configured : word;
                item = parts[1];
            }
        }
        item = item.replaceFirst("^of\\s+", "").replaceFirst("\\s+(?:aaya|aaye|aayi|gaya|gaye|liya|use kiya)$", "").trim();
        out.put("type", "stockMovement");
        out.put("movementType", type);
        out.put("item", item);
        out.put("quantity", new BigDecimal(qty));
        if (unit == null) {
            out.putNull("unit");
        } else {
            out.put("unit", unit);
        }
        return out;
    }

    /** Keeps the user's capitalisation for titles (we matched on a lower-cased copy). */
    private static String restoreCase(String original, String lowerFragment) {
        int at = original.toLowerCase(Locale.ROOT).lastIndexOf(lowerFragment);
        return at >= 0 ? original.substring(at, at + lowerFragment.length()).trim() : lowerFragment;
    }

    /** Hindi / Marathi (Devanagari) keywords mapped to the English intent words the router understands. */
    private static final String[][] DEVANAGARI_HINTS = {
            {"बकाया", "dues"}, {"उधार", "dues"}, {"थकबाकी", "dues"}, {"येणे", "receivable"}, {"देणे", "payable"},
            {"कम है", "low stock"}, {"कमी", "low stock"}, {"खत्म", "low stock"}, {"संपत", "low stock"},
            {"खर्च", "expenses"}, {"कमाई", "income"}, {"बिक्री", "sales"}, {"विक्री", "sales"},
            {"मंज़ूरी", "approvals"}, {"मंजूरी", "approvals"}, {"मंजुरी", "approvals"},
            {"आज", "today"}, {"हफ्ते", "week"}, {"आठवड", "week"}, {"पिछले महीने", "last month"}, {"मागील महिन", "last month"},
    };

    private static String withDevanagariHints(String q) {
        StringBuilder hints = new StringBuilder(q);
        for (String[] h : DEVANAGARI_HINTS) {
            if (q.contains(h[0])) {
                hints.append(' ').append(h[1]);
            }
        }
        return hints.toString();
    }

    static AssistantReply assist(ObjectMapper mapper, String question, List<ToolSpec> tools, ToolExecutor executor) {
        String q = withDevanagariHints(question.toLowerCase(Locale.ROOT));
        ObjectNode args = mapper.createObjectNode();
        String tool;
        if (q.matches(".*\\b(low (?:on )?stock|reorder|running out|kam stock|khatam|stock low|out of stock)\\b.*")) {
            tool = "get_low_stock";
        } else if (q.matches(".*\\b(dues?|owe|owes|outstanding|receivable|payable|udhaar|udhar|baki|baaki|pending payments?|collect)\\b.*")) {
            tool = "get_dues";
            args.put("direction", q.matches(".*\\b(payable|we owe|i owe|suppliers?|vendors?|pay to)\\b.*") ? "payable"
                    : q.matches(".*\\b(receivable|customers?|collect|owe us|owe me)\\b.*") ? "receivable" : "both");
        } else if (q.matches(".*\\b(approvals?|approve|manzoori)\\b.*")) {
            tool = "get_pending_approvals";
        } else if (q.matches(".*\\b(cash|sales|income|expenses?|spent|spend|earned|profit|kharcha|kamai|bikri|revenue)\\b.*")) {
            tool = "get_cash_summary";
            args.put("period", q.matches(".*\\b(today|aaj)\\b.*") ? "today"
                    : q.matches(".*\\b(last month|pichle mahine)\\b.*") ? "last_month"
                    : q.matches(".*\\b(week|hafte|hafta)\\b.*") ? "this_week" : "this_month");
        } else if (q.matches(".*\\b(stock|how much|kitna|kitni|left|bacha|bachi)\\b.*")) {
            tool = "get_item_stock";
            args.put("item", q.replaceAll("\\b(how much|how many|stock|of|do|we|i|have|is|are|there|left|in|the|kitna|kitni|hai|bacha|bachi|what|our|my)\\b", " ")
                    .replaceAll("[?.!]", " ").replaceAll("\\s+", " ").trim());
        } else if (q.matches(".*\\b(how many|count|kitne|number of)\\b.*")) {
            tool = "count_records";
            args.put("entity", q);
        } else {
            tool = "search_records";
            args.put("query", question.replaceAll("[?]", "").trim());
        }
        String chosen = tool;
        if (tools.stream().noneMatch(t -> t.name().equals(chosen))) {
            return new AssistantReply("I can't look that up with your current permissions.", List.of());
        }
        ToolResult result = executor.execute(tool, args);
        List<String> used = new ArrayList<>();
        used.add(tool);
        return new AssistantReply(result.summary(), used);
    }
}
