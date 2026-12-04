package com.kriyven.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.ai.AiProvider;
import com.kriyven.ai.AiProvider.AiUnavailableException;
import com.kriyven.ai.AiProvider.AssistantReply;
import com.kriyven.ai.AiProvider.ToolResult;
import com.kriyven.ai.AiProvider.ToolSpec;
import com.kriyven.business.AccessContext;
import com.kriyven.analytics.AnalyticsService;
import com.kriyven.config.ConfigVisibility;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.inventory.InventoryService;
import com.kriyven.inventory.InventoryService.ItemView;
import com.kriyven.money.MoneyService;
import com.kriyven.money.MoneyService.PartyBalance;
import com.kriyven.money.MoneyService.Summary;
import com.kriyven.records.RecordRepository;
import com.kriyven.records.RecordService;
import com.kriyven.records.RecordService.RecordView;
import com.kriyven.shared.ApiException;
import com.kriyven.workflow.WorkflowService;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Business Q&A ("what are my dues this month?"). The AI can only call these read-only tools, each of which applies
 * the asking member's permissions, so it can never reveal data the person could not already see in the app.
 */
@Service
public class AssistantService {

    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);
    private static final Set<String> LANGUAGES = Set.of("en", "hi", "mr");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    public record Answer(String answer, List<String> facts, List<String> toolsUsed, String provider) {
    }

    private final AiProvider ai;
    private final MoneyService money;
    private final AnalyticsService analytics;
    private final InventoryService inventory;
    private final RecordRepository records;
    private final RecordService recordService;
    private final WorkflowService workflows;
    private final ObjectMapper mapper;

    public AssistantService(AiProvider ai, MoneyService money, InventoryService inventory, RecordRepository records,
                            WorkflowService workflows, ObjectMapper mapper, AnalyticsService analytics, RecordService recordService) {
        this.ai = ai;
        this.money = money;
        this.analytics = analytics;
        this.inventory = inventory;
        this.records = records;
        this.recordService = recordService;
        this.workflows = workflows;
        this.mapper = mapper;
    }

    public Answer ask(AccessContext ctx, String question, String language) {
        String lang = language != null && LANGUAGES.contains(language) ? language : "en";
        List<ToolSpec> tools = tools(ctx);
        if (tools.isEmpty()) {
            return new Answer("There is nothing I can look up with your current permissions.", List.of(), List.of(), ai.name());
        }
        List<String> facts = new ArrayList<>();
        try {
            AssistantReply reply = ai.assist(question.strip(), lang, tools, (name, args) -> {
                ToolResult r = run(ctx, name, args == null ? mapper.createObjectNode() : args);
                facts.add(r.summary());
                return r;
            });
            return new Answer(reply.answer(), facts, reply.toolsUsed(), ai.name());
        } catch (AiUnavailableException e) {
            log.warn("Assistant unavailable: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "The assistant is unavailable right now; everything else keeps working");
        }
    }

    List<ToolSpec> tools(AccessContext ctx) {
        List<ToolSpec> out = new ArrayList<>();
        boolean moneyOk = ctx.config().moduleEnabled("money") && ctx.permissions().canMoney("read");
        boolean stockOk = ctx.config().moduleEnabled("inventory") && ctx.permissions().canInventory("read");
        if (moneyOk) {
            out.add(new ToolSpec("get_dues", "Who owes the business money (receivable) and whom the business owes (payable), per party.",
                    schema(Map.of("direction", enumProp("receivable", "payable", "both")))));
            out.add(new ToolSpec("get_cash_summary", "Money in, money out, income, expenses by category for a period.",
                    schema(Map.of("period", enumProp("today", "this_week", "this_month", "last_month")))));
        }
        if (stockOk) {
            out.add(new ToolSpec("get_low_stock", "Items at or below their low-stock threshold.", schema(Map.of())));
            out.add(new ToolSpec("get_item_stock", "Current stock of an item, found by name or SKU.",
                    schema(Map.of("item", stringProp("item name or SKU")))));
        }
        List<EntityDef> readable = readable(ctx);
        if (!readable.isEmpty()) {
            String entities = readable.stream().map(e -> e.key() + " (" + e.pluralLabel() + ")").collect(Collectors.joining(", "));
            out.add(new ToolSpec("count_records", "Count records of one type, optionally by stage. Types: " + entities,
                    schema(Map.of("entity", stringProp("entity key or name"), "stage", stringProp("optional stage key")))));
            out.add(new ToolSpec("search_records", "Find records whose title contains the text. Types: " + entities,
                    schema(Map.of("query", stringProp("text to search for")))));
            out.add(new ToolSpec("get_pending_approvals", "Stage changes waiting for approval.", schema(Map.of())));
        }
        return out;
    }

    ToolResult run(AccessContext ctx, String name, JsonNode args) {
        return switch (name) {
            case "get_dues" -> dues(ctx, args.path("direction").asText("both"));
            case "get_cash_summary" -> cash(ctx, args.path("period").asText("this_month"));
            case "get_low_stock" -> lowStock(ctx);
            case "get_item_stock" -> itemStock(ctx, args.path("item").asText(""));
            case "count_records" -> count(ctx, args.path("entity").asText(""), args.path("stage").asText(null));
            case "search_records" -> search(ctx, args.path("query").asText(""));
            case "get_pending_approvals" -> approvals(ctx);
            default -> new ToolResult("That lookup is not available.", mapper.createObjectNode());
        };
    }

    private ToolResult dues(AccessContext ctx, String direction) {
        List<PartyBalance> balances = money.balances(ctx);
        ObjectNode data = mapper.createObjectNode();
        StringBuilder sb = new StringBuilder("Current money ledger: ");
        if (!"payable".equals(direction)) {
            List<PartyBalance> owing = balances.stream().filter(b -> b.receivable().signum() > 0)
                    .sorted(Comparator.comparing(PartyBalance::receivable).reversed()).toList();
            BigDecimal total = owing.stream().map(PartyBalance::receivable).reduce(BigDecimal.ZERO, BigDecimal::add);
            sb.append(owing.isEmpty() ? "No customer receivables are recorded. "
                    : "Customers owe you Rs " + rs(total) + " in total (" + top(owing, true) + "). ");
            data.put("totalReceivable", total);
            ArrayNode list = data.putArray("receivable");
            owing.stream().limit(20).forEach(b -> list.addObject().put("party", b.partyName()).put("amount", b.receivable()));
        }
        if (!"receivable".equals(direction)) {
            List<PartyBalance> owed = balances.stream().filter(b -> b.payable().signum() > 0)
                    .sorted(Comparator.comparing(PartyBalance::payable).reversed()).toList();
            BigDecimal total = owed.stream().map(PartyBalance::payable).reduce(BigDecimal.ZERO, BigDecimal::add);
            sb.append(owed.isEmpty() ? "No supplier payables are recorded."
                    : "You owe Rs " + rs(total) + " to suppliers (" + top(owed, false) + ").");
            data.put("totalPayable", total);
            ArrayNode list = data.putArray("payable");
            owed.stream().limit(20).forEach(b -> list.addObject().put("party", b.partyName()).put("amount", b.payable()));
        }
        if (!"payable".equals(direction) && ctx.config().moduleEnabled("dashboards")) {
            for (var dashboard : ctx.config().dashboards()) {
                for (var widget : dashboard.widgets()) {
                    var payment = ctx.config().entity(widget.entity()).map(com.kriyven.workflow.WorkflowRules::payment).orElse(null);
                    if (!"sum".equals(widget.type()) || payment == null || payment.outgoing() || !payment.balance().equals(widget.field())
                            || !ConfigVisibility.widgetVisible(ctx.config(), widget, ctx.permissions())) continue;
                    var value = analytics.dashboard(ctx, dashboard.key()).widgets().stream()
                            .filter(w -> w.key().equals(widget.key())).findFirst().orElseThrow().value();
                    if (value == null) continue;
                    String entity = ctx.config().entity(widget.entity()).orElseThrow().pluralLabel();
                    sb.append(" Separate dashboard figure for ").append(entity).append(": ")
                            .append(widget.label()).append(" Rs ").append(rs(value)).append(".");
                    data.withArray("dashboardBalances").addObject().put("entity", entity)
                            .put("label", widget.label()).put("amount", value);
                }
            }
        }
        return new ToolResult(sb.toString().trim(), data);
    }

    private ToolResult cash(AccessContext ctx, String period) {
        LocalDate today = money.today();
        LocalDate from;
        LocalDate to = today;
        String label;
        switch (period) {
            case "today" -> {
                from = today;
                label = "Today";
            }
            case "this_week" -> {
                from = today.with(DayOfWeek.MONDAY);
                label = "This week";
            }
            case "last_month" -> {
                from = today.withDayOfMonth(1).minusMonths(1);
                to = from.withDayOfMonth(from.lengthOfMonth());
                label = "Last month";
            }
            default -> {
                from = today.withDayOfMonth(1);
                label = "This month";
            }
        }
        Summary s = money.summary(ctx, from, to);
        String biggest = s.expensesByCategory().entrySet().stream().max(Map.Entry.comparingByValue())
                .map(e -> " Biggest expense: " + e.getKey() + " (Rs " + rs(e.getValue()) + ").").orElse("");
        String text = label + " (" + DAY.format(from) + " – " + DAY.format(to) + "): money in Rs " + rs(s.cashIn())
                + ", money out Rs " + rs(s.cashOut()) + ", net Rs " + rs(s.net()) + "." + biggest;
        return new ToolResult(text, mapper.valueToTree(s));
    }

    private ToolResult lowStock(AccessContext ctx) {
        List<ItemView> low = inventory.list(ctx, null, null, true);
        if (low.isEmpty()) {
            return new ToolResult("No items are low on stock.", mapper.createArrayNode());
        }
        String list = low.stream().limit(10)
                .map(i -> i.name() + " (" + i.balance().toPlainString() + " " + i.unit() + ", reorder at "
                        + i.lowStockThreshold().toPlainString() + ")")
                .collect(Collectors.joining(", "));
        return new ToolResult(low.size() + (low.size() == 1 ? " item is" : " items are") + " low: " + list + ".",
                mapper.valueToTree(low.stream().limit(30).toList()));
    }

    private ToolResult itemStock(AccessContext ctx, String query) {
        String q = query.toLowerCase(Locale.ROOT).trim();
        List<ItemView> all = inventory.list(ctx, null, null, false);
        List<ItemView> hits = q.isEmpty() ? List.of() : all.stream()
                .filter(i -> i.sku().equalsIgnoreCase(q) || i.name().toLowerCase(Locale.ROOT).contains(q)
                        || q.contains(i.name().toLowerCase(Locale.ROOT)))
                .limit(5).toList();
        if (hits.isEmpty()) {
            return new ToolResult("I couldn't find an item matching '" + query + "'.", mapper.createArrayNode());
        }
        String text = hits.stream().map(i -> i.name() + ": " + i.balance().toPlainString() + " " + i.unit() + " in stock"
                + (i.lowStock() ? " (low)" : "")).collect(Collectors.joining("; ")) + ".";
        return new ToolResult(text, mapper.valueToTree(hits));
    }

    private ToolResult count(AccessContext ctx, String entityText, String stage) {
        EntityDef e = findEntity(ctx, entityText);
        if (e == null) {
            return new ToolResult("I'm not sure which kind of record you mean.", mapper.createObjectNode());
        }
        List<RecordView> rows = recordService.views(ctx, e, records.listByEntity(ctx.businessId(), e.key()));
        Map<String, Long> byStage = rows.stream().filter(r -> r.stage() != null)
                .collect(Collectors.groupingBy(RecordView::stage, LinkedHashMap::new, Collectors.counting()));
        long n = stage == null || stage.isBlank() ? rows.size() : byStage.getOrDefault(stage, 0L);
        String stages = byStage.isEmpty() ? "" : " By stage: " + byStage.entrySet().stream()
                .map(en -> stageLabel(ctx, e, en.getKey()) + " " + en.getValue()).collect(Collectors.joining(", ")) + ".";
        ObjectNode data = mapper.createObjectNode().put("entity", e.key()).put("count", n);
        data.set("byStage", mapper.valueToTree(byStage));
        return new ToolResult("You have " + n + " " + (n == 1 ? e.label() : e.pluralLabel()) + "." + stages, data);
    }

    private ToolResult search(AccessContext ctx, String query) {
        String q = query.toLowerCase(Locale.ROOT).trim();
        if (q.length() < 2) {
            return new ToolResult("Please tell me what to search for.", mapper.createArrayNode());
        }
        ArrayNode hits = mapper.createArrayNode();
        List<String> lines = new ArrayList<>();
        for (EntityDef e : readable(ctx)) {
            for (RecordView r : recordService.views(ctx, e, records.listByEntity(ctx.businessId(), e.key()))) {
                String title = r.title();
                if (title.toLowerCase(Locale.ROOT).contains(q) || q.contains(title.toLowerCase(Locale.ROOT))) {
                    hits.addObject().put("entity", e.key()).put("id", r.id().toString()).put("title", title)
                            .put("stage", r.stage());
                    lines.add(e.label() + " '" + title + "'" + (r.stage() == null ? "" : " (" + stageLabel(ctx, e, r.stage()) + ")"));
                    if (hits.size() >= 10) {
                        break;
                    }
                }
            }
        }
        return new ToolResult(hits.isEmpty() ? "No records match '" + query + "'."
                : "Found " + hits.size() + ": " + String.join(", ", lines) + ".", hits);
    }

    private ToolResult approvals(AccessContext ctx) {
        var pending = workflows.list(ctx, "PENDING");
        if (pending.isEmpty()) {
            return new ToolResult("Nothing is waiting for approval.", mapper.createArrayNode());
        }
        String list = pending.stream().limit(10).map(a -> a.recordTitle() + " → " + a.toStage()).collect(Collectors.joining(", "));
        return new ToolResult(pending.size() + " waiting for approval: " + list + ".", mapper.valueToTree(pending));
    }

    private List<EntityDef> readable(AccessContext ctx) {
        return ctx.config().entities().stream().filter(e -> ctx.permissions().can(e.key(), "read")).toList();
    }

    private EntityDef findEntity(AccessContext ctx, String text) {
        String t = text.toLowerCase(Locale.ROOT);
        for (EntityDef e : readable(ctx)) {
            if (e.key().equalsIgnoreCase(text.trim())) {
                return e;
            }
        }
        return readable(ctx).stream()
                .filter(e -> t.contains(e.pluralLabel().toLowerCase(Locale.ROOT)) || t.contains(e.label().toLowerCase(Locale.ROOT)))
                .max(Comparator.comparingInt(e -> e.label().length()))
                .orElse(null);
    }

    private static String stageLabel(AccessContext ctx, EntityDef e, String stage) {
        return ctx.config().workflowOf(e).flatMap(w -> w.stage(stage)).map(s -> s.label()).orElse(stage);
    }

    private static String top(List<PartyBalance> list, boolean receivable) {
        return list.stream().limit(3)
                .map(b -> b.partyName() + " Rs " + rs(receivable ? b.receivable() : b.payable()))
                .collect(Collectors.joining(", ")) + (list.size() > 3 ? ", and " + (list.size() - 3) + " more" : "");
    }

    private static String rs(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return (s.scale() < 0 ? s.setScale(0) : s).toPlainString();
    }

    private ObjectNode schema(Map<String, ObjectNode> props) {
        ObjectNode s = mapper.createObjectNode().put("type", "object");
        ObjectNode p = s.putObject("properties");
        props.forEach(p::set);
        s.put("additionalProperties", false);
        return s;
    }

    private ObjectNode enumProp(String... values) {
        ObjectNode n = mapper.createObjectNode().put("type", "string");
        ArrayNode e = n.putArray("enum");
        for (String v : values) {
            e.add(v);
        }
        return n;
    }

    private ObjectNode stringProp(String description) {
        return mapper.createObjectNode().put("type", "string").put("description", description);
    }
}
