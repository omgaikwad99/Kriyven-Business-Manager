package com.kriyven.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.config.ConfigCodec;
import com.kriyven.config.TemplateCatalog;
import com.kriyven.config.TemplateCatalog.Template;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Deterministic, offline "AI" used by default, in tests and whenever no paid provider is approved.
 * It matches templates by keywords, adapts the general template's vocabulary for unknown business types,
 * and understands a small set of explicit change commands. It is intentionally predictable.
 */
@Component
@ConditionalOnProperty(name = "kriyven.ai.provider", havingValue = "mock", matchIfMissing = true)
public class MockAiProvider implements AiProvider {

    private record Term(String singular, String plural) {
    }

    private static final Map<String, Term> WORK_TERMS = new LinkedHashMap<>();
    private static final Map<String, Term> PARTY_TERMS = new LinkedHashMap<>();
    private static final Map<String, String[]> UNIT_TERMS = new LinkedHashMap<>();

    static {
        WORK_TERMS.put("appointment", new Term("Appointment", "Appointments"));
        WORK_TERMS.put("booking", new Term("Booking", "Bookings"));
        WORK_TERMS.put("repair", new Term("Repair job", "Repair jobs"));
        WORK_TERMS.put("rental", new Term("Rental", "Rentals"));
        WORK_TERMS.put("class", new Term("Class", "Classes"));
        WORK_TERMS.put("batch", new Term("Batch", "Batches"));
        WORK_TERMS.put("event", new Term("Event", "Events"));
        WORK_TERMS.put("ticket", new Term("Ticket", "Tickets"));
        WORK_TERMS.put("delivery", new Term("Delivery", "Deliveries"));
        WORK_TERMS.put("subscription", new Term("Subscription", "Subscriptions"));
        WORK_TERMS.put("order", new Term("Order", "Orders"));
        WORK_TERMS.put("job", new Term("Job", "Jobs"));
        WORK_TERMS.put("project", new Term("Project", "Projects"));
        WORK_TERMS.put("visit", new Term("Visit", "Visits"));
        PARTY_TERMS.put("patient", new Term("Patient", "Patients"));
        PARTY_TERMS.put("client", new Term("Client", "Clients"));
        PARTY_TERMS.put("student", new Term("Student", "Students"));
        PARTY_TERMS.put("member", new Term("Member", "Members"));
        PARTY_TERMS.put("guest", new Term("Guest", "Guests"));
        PARTY_TERMS.put("tenant", new Term("Tenant", "Tenants"));
        PARTY_TERMS.put("customer", new Term("Customer", "Customers"));
        UNIT_TERMS.put("kg|kilo|kilogram", new String[]{"kg", "Kilogram", "3"});
        UNIT_TERMS.put("litre|liter|ml", new String[]{"l", "Litre", "3"});
        UNIT_TERMS.put("meter|metre", new String[]{"m", "Metre", "2"});
        UNIT_TERMS.put("hour", new String[]{"hour", "Hour", "2"});
        UNIT_TERMS.put("box", new String[]{"box", "Box", "0"});
        UNIT_TERMS.put("packet", new String[]{"pkt", "Packet", "0"});
        UNIT_TERMS.put("dozen", new String[]{"dozen", "Dozen", "0"});
    }

    private static final Pattern ADD_FIELD = Pattern.compile(
            "^add (?:an? )?(?:(text|number|money|amount|price|date|yes/no|boolean|checkbox|phone|email|long text|notes) )?"
                    + "field (?:called |named )?[\"']?(.+?)[\"']? (?:to|on|in|for) (?:the |each |every )?(.+?)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ADD_STAGE = Pattern.compile(
            "^add (?:a )?stage [\"']?(.+?)[\"']? (after|before) [\"']?(.+?)[\"']? (?:in|to|for) (?:the )?(.+?)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RENAME = Pattern.compile("^rename (?:the )?[\"']?(.+?)[\"']? to [\"']?(.+?)[\"']?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ADD_UNIT = Pattern.compile("^add (?:a )?unit [\"']?(.+?)[\"']?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENABLE_MODULE = Pattern.compile(
            "^(?:enable|add|turn on|switch on|start using) (?:the )?(money|inventory|stock|approvals|automations|dashboards|reports)(?: module)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ADD_CATEGORY = Pattern.compile("^add (?:a )?(?:product |item )?category [\"']?(.+?)[\"']?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ADD_ENTITY = Pattern.compile(
            "^(?:add|track|create) (?:a |an )?(?:new )?(?:record type|entity|list of|module for) [\"']?(.+?)[\"']?$",
            Pattern.CASE_INSENSITIVE);

    private final TemplateCatalog templates;
    private final ConfigCodec codec;
    private final ObjectMapper mapper;
    private final List<FaqEntry> faq;

    private record FaqEntry(String id, List<String> keywords, Map<String, String> answers) {
    }

    public MockAiProvider(TemplateCatalog templates, ConfigCodec codec, ObjectMapper mapper) throws IOException {
        this.templates = templates;
        this.codec = codec;
        this.mapper = mapper;
        this.faq = loadFaq(mapper);
    }

    @Override
    public String name() {
        return "mock";
    }

    @Override
    public JsonNode proposeConfiguration(ConfigurationRequest request) {
        return request.currentConfig() == null ? onboarding(request.description()) : change(request);
    }

    // ---------------------------------------------------------------- onboarding

    private JsonNode onboarding(String description) {
        String text = description.toLowerCase(Locale.ROOT);
        Template best = null;
        List<String> bestHits = List.of();
        for (Template t : templates.all()) {
            if (TemplateCatalog.OTHER.equals(t.key())) {
                continue;
            }
            List<String> hits = t.keywords().stream().filter(k -> containsWord(text, k)).toList();
            if (hits.size() > bestHits.size()) {
                best = t;
                bestHits = hits;
            }
        }
        ObjectNode out = mapper.createObjectNode();
        if (best != null) {
            ObjectNode config = (ObjectNode) codec.tree(best.config());
            config.put("businessLabel", label(description));
            out.put("templateKey", best.key());
            out.put("rationale", "Matched the '" + best.name() + "' template because your description mentions: "
                    + String.join(", ", bestHits) + ". Review the setup and approve it.");
            out.set("config", config);
            return out;
        }
        Template other = templates.require(TemplateCatalog.OTHER);
        ObjectNode config = (ObjectNode) codec.tree(other.config());
        config.put("businessLabel", label(description));
        List<String> notes = new ArrayList<>();
        Term work = earliest(text, WORK_TERMS);
        if (work != null) {
            relabelEntity(config, "workItem", work);
            notes.add("your main records are called '" + work.plural() + "'");
        }
        Term party = earliest(text, PARTY_TERMS);
        if (party != null) {
            relabelEntity(config, "customer", party);
            ObjectNode terminology = config.withObject("/terminology");
            terminology.put("customer", party.singular());
            terminology.put("customers", party.plural());
            notes.add("customers are called '" + party.plural() + "'");
        }
        ArrayNode units = config.withArray("/units");
        Set<String> codes = new HashSet<>();
        units.forEach(u -> codes.add(u.path("code").asText()));
        for (var entry : UNIT_TERMS.entrySet()) {
            if (Pattern.compile("\\b(" + entry.getKey() + ")s?\\b").matcher(text).find() && codes.add(entry.getValue()[0])) {
                units.addObject().put("code", entry.getValue()[0]).put("label", entry.getValue()[1])
                        .put("decimals", Integer.parseInt(entry.getValue()[2]));
                notes.add("added unit '" + entry.getValue()[1] + "'");
            }
        }
        out.putNull("templateKey");
        out.put("rationale", "No industry template matched, so this starts from the general business template"
                + (notes.isEmpty() ? "" : ": " + String.join("; ", notes))
                + ". You can add fields, stages and units later with the configuration assistant.");
        out.set("config", config);
        return out;
    }

    private static boolean containsWord(String text, String word) {
        return Pattern.compile("\\b" + Pattern.quote(word.toLowerCase(Locale.ROOT)) + "(s|es)?\\b").matcher(text).find();
    }

    private static Term earliest(String text, Map<String, Term> terms) {
        Term best = null;
        int bestIndex = Integer.MAX_VALUE;
        for (var entry : terms.entrySet()) {
            Matcher m = Pattern.compile("\\b" + entry.getKey() + "(s|es|ies)?\\b").matcher(text);
            if (m.find() && m.start() < bestIndex) {
                bestIndex = m.start();
                best = entry.getValue();
            }
        }
        if (best == null && text.contains("deliver")) {
            return WORK_TERMS.get("delivery");
        }
        return best;
    }

    private static void relabelEntity(ObjectNode config, String key, Term term) {
        for (JsonNode e : config.path("entities")) {
            if (key.equals(e.path("key").asText())) {
                ((ObjectNode) e).put("label", term.singular()).put("pluralLabel", term.plural());
            }
        }
    }

    private static String label(String description) {
        String clean = description.strip().replaceAll("\\s+", " ");
        return clean.length() <= 80 ? clean : clean.substring(0, 77) + "...";
    }

    // ---------------------------------------------------------------- change requests

    private JsonNode change(ConfigurationRequest request) {
        ObjectNode config = request.currentConfig().deepCopy();
        List<String> applied = new ArrayList<>();
        for (String raw : request.description().split("[\\n;]+")) {
            String clause = raw.strip().replaceAll("[.!]+$", "");
            if (clause.isEmpty()) {
                continue;
            }
            String result = applyClause(config, clause);
            if (result == null) {
                throw new NoSuggestionException("The offline assistant did not understand: \"" + clause + "\". Try: "
                        + "'add number field Weight to Appointment', 'add stage Packed after Ready in Order', "
                        + "'rename Order to Booking', 'add unit Bottle', 'add category Spices', 'add entity Vehicles'.");
            }
            applied.add(result);
        }
        if (applied.isEmpty()) {
            throw new NoSuggestionException("Describe the change you want, e.g. 'add date field Next visit to Appointment'.");
        }
        ObjectNode out = mapper.createObjectNode();
        out.putNull("templateKey");
        out.put("rationale", String.join("; ", applied));
        out.set("config", config);
        return out;
    }

    private String applyClause(ObjectNode config, String clause) {
        Matcher m;
        if ((m = ENABLE_MODULE.matcher(clause)).matches()) {
            String module = m.group(1).equalsIgnoreCase("stock") ? "inventory" : m.group(1).toLowerCase(Locale.ROOT);
            ensureModule(config, module);
            if (module.equals("money")) {
                ObjectNode money = config.withObject("/money");
                ArrayNode parties = money.withArray("/partyEntities");
                if (parties.isEmpty()) {
                    for (JsonNode e : config.path("entities")) {
                        // People and firms you deal with are the entities that carry contact details.
                        boolean contact = false;
                        for (JsonNode f : e.path("fields")) {
                            contact |= f.path("type").asText().equals("phone") || f.path("type").asText().equals("email");
                        }
                        if (contact) {
                            parties.add(e.path("key").asText());
                        }
                    }
                }
                ArrayNode expense = money.withArray("/expenseCategories");
                if (expense.isEmpty()) {
                    for (String[] c : new String[][]{{"purchase", "Purchases"}, {"rent", "Rent"}, {"salary", "Salaries"},
                            {"utilities", "Utilities"}, {"transport", "Transport"}, {"other", "Other"}}) {
                        expense.addObject().put("code", c[0]).put("label", c[1]);
                    }
                }
                ArrayNode income = money.withArray("/incomeCategories");
                if (income.isEmpty()) {
                    income.addObject().put("code", "sales").put("label", "Sales");
                }
            }
            return "Turned on the " + module + " module";
        }
        if ((m = ADD_FIELD.matcher(clause)).matches()) {
            ObjectNode entity = findEntity(config, m.group(3));
            if (entity == null) {
                return null;
            }
            String type = fieldType(m.group(1));
            String label = capitalize(m.group(2));
            String key = uniqueKey(label, keys(entity.path("fields")));
            ObjectNode field = entity.withArray("/fields").addObject().put("key", key).put("label", label).put("type", type);
            if (type.equals("money") || type.equals("number")) {
                field.put("min", 0);
            }
            return "Added " + type + " field '" + label + "' to " + entity.path("label").asText();
        }
        if ((m = ADD_STAGE.matcher(clause)).matches()) {
            ObjectNode entity = findEntity(config, m.group(4));
            if (entity == null || !entity.hasNonNull("workflow")) {
                return null;
            }
            ObjectNode workflow = findByKey(config.path("workflows"), entity.path("workflow").asText());
            if (workflow == null) {
                return null;
            }
            ArrayNode stages = workflow.withArray("/stages");
            ObjectNode anchor = findLabelled(stages, m.group(3));
            if (anchor == null) {
                return null;
            }
            String label = capitalize(m.group(1));
            String key = uniqueKey(label, keys(stages));
            String anchorKey = anchor.path("key").asText();
            boolean after = m.group(2).equalsIgnoreCase("after");
            int index = indexOf(stages, anchorKey);
            int neighbourIndex = after ? index + 1 : index - 1;
            String neighbour = neighbourIndex >= 0 && neighbourIndex < stages.size()
                    ? stages.get(neighbourIndex).path("key").asText() : null;
            ObjectNode stage = mapper.createObjectNode().put("key", key).put("label", label);
            stages.insert(after ? index + 1 : index, stage);
            rewire(workflow.withArray("/transitions"), anchorKey, key, neighbour, after);
            return "Added stage '" + label + "' " + (after ? "after " : "before ") + anchor.path("label").asText();
        }
        if ((m = ADD_UNIT.matcher(clause)).matches()) {
            String label = capitalize(m.group(1));
            ArrayNode units = config.withArray("/units");
            units.addObject().put("code", uniqueKey(label, codes(units))).put("label", label).put("decimals", 2);
            return "Added unit '" + label + "'";
        }
        if ((m = ADD_CATEGORY.matcher(clause)).matches()) {
            String label = capitalize(m.group(1));
            ArrayNode categories = config.withArray("/categories");
            categories.addObject().put("code", uniqueKey(label, codes(categories))).put("label", label);
            return "Added category '" + label + "'";
        }
        if ((m = ADD_ENTITY.matcher(clause)).matches()) {
            String plural = capitalize(m.group(1));
            String singular = plural.endsWith("ies") ? plural.substring(0, plural.length() - 3) + "y"
                    : plural.endsWith("s") ? plural.substring(0, plural.length() - 1) : plural;
            ArrayNode entities = config.withArray("/entities");
            ObjectNode entity = entities.addObject();
            entity.put("key", uniqueKey(singular, keys(entities))).put("label", singular).put("pluralLabel", plural)
                    .put("titleField", "name");
            ArrayNode fields = entity.putArray("fields");
            fields.addObject().put("key", "name").put("label", "Name").put("type", "text").put("required", true)
                    .put("showInList", true);
            fields.addObject().put("key", "notes").put("label", "Notes").put("type", "longText");
            ensureModule(config, "records");
            return "Added '" + plural + "' with name and notes fields";
        }
        if ((m = RENAME.matcher(clause)).matches()) {
            String target = m.group(1);
            String label = capitalize(m.group(2));
            ObjectNode entity = findEntity(config, target);
            if (entity != null) {
                String old = entity.path("label").asText();
                entity.put("label", label).put("pluralLabel", label.endsWith("s") ? label : label + "s");
                return "Renamed '" + old + "' to '" + label + "'";
            }
            for (JsonNode wf : config.path("workflows")) {
                ObjectNode stage = findLabelled((ArrayNode) wf.path("stages"), target);
                if (stage != null) {
                    String old = stage.path("label").asText();
                    stage.put("label", label);
                    return "Renamed stage '" + old + "' to '" + label + "'";
                }
            }
            return null;
        }
        return null;
    }

    private static void ensureModule(ObjectNode config, String module) {
        ArrayNode modules = config.withArray("/modules");
        for (JsonNode m : modules) {
            if (module.equals(m.asText())) {
                return;
            }
        }
        modules.add(module);
    }

    /**
     * Inserts the new stage on the natural path between the anchor and its neighbour in stage order:
     * the anchor→neighbour transition (if any) is re-routed through the new stage; other transitions are untouched.
     */
    private static void rewire(ArrayNode transitions, String anchor, String added, String neighbour, boolean after) {
        String from = after ? anchor : neighbour;
        String to = after ? neighbour : anchor;
        Set<String> pairs = new HashSet<>();
        transitions.forEach(t -> pairs.add(t.path("from").asText() + ">" + t.path("to").asText()));
        ObjectNode direct = null;
        for (JsonNode t : transitions) {
            if (from != null && to != null && from.equals(t.path("from").asText()) && to.equals(t.path("to").asText())) {
                direct = (ObjectNode) t;
            }
        }
        if (direct != null) {
            pairs.remove(from + ">" + to);
            if (after) {
                direct.put("to", added);
                pairs.add(anchor + ">" + added);
                addTransition(transitions, pairs, added, neighbour);
            } else {
                direct.put("to", added);
                pairs.add(neighbour + ">" + added);
                addTransition(transitions, pairs, added, anchor);
            }
            direct.remove("label");
            return;
        }
        if (after) {
            addTransition(transitions, pairs, anchor, added);
            if (neighbour != null) {
                addTransition(transitions, pairs, added, neighbour);
            }
        } else {
            addTransition(transitions, pairs, added, anchor);
            if (neighbour != null) {
                addTransition(transitions, pairs, neighbour, added);
            }
        }
    }

    private static void addTransition(ArrayNode transitions, Set<String> pairs, String from, String to) {
        if (pairs.add(from + ">" + to)) {
            transitions.addObject().put("from", from).put("to", to);
        }
    }

    private static ObjectNode findEntity(ObjectNode config, String name) {
        String n = name.strip().toLowerCase(Locale.ROOT);
        for (JsonNode e : config.path("entities")) {
            if (n.equals(e.path("key").asText().toLowerCase(Locale.ROOT))
                    || n.equals(e.path("label").asText().toLowerCase(Locale.ROOT))
                    || n.equals(e.path("pluralLabel").asText().toLowerCase(Locale.ROOT))) {
                return (ObjectNode) e;
            }
        }
        return null;
    }

    private static ObjectNode findByKey(JsonNode array, String key) {
        for (JsonNode n : array) {
            if (key.equals(n.path("key").asText())) {
                return (ObjectNode) n;
            }
        }
        return null;
    }

    private static ObjectNode findLabelled(ArrayNode array, String name) {
        String n = name.strip().toLowerCase(Locale.ROOT);
        for (JsonNode s : array) {
            if (n.equals(s.path("key").asText().toLowerCase(Locale.ROOT))
                    || n.equals(s.path("label").asText().toLowerCase(Locale.ROOT))) {
                return (ObjectNode) s;
            }
        }
        return null;
    }

    private static int indexOf(ArrayNode array, String key) {
        for (int i = 0; i < array.size(); i++) {
            if (key.equals(array.get(i).path("key").asText())) {
                return i;
            }
        }
        return array.size() - 1;
    }

    private static Set<String> keys(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.path("key").asText()));
        return out;
    }

    private static Set<String> codes(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.path("code").asText()));
        return out;
    }

    private static String fieldType(String word) {
        if (word == null) {
            return "text";
        }
        return switch (word.toLowerCase(Locale.ROOT)) {
            case "number" -> "number";
            case "money", "amount", "price" -> "money";
            case "date" -> "date";
            case "yes/no", "boolean", "checkbox" -> "boolean";
            case "phone" -> "phone";
            case "email" -> "email";
            case "long text", "notes" -> "longText";
            default -> "text";
        };
    }

    /** camelCase key from a human label, unique within {@code taken}. */
    static String uniqueKey(String label, Set<String> taken) {
        String[] words = label.replaceAll("[^A-Za-z0-9 ]", " ").trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) {
                continue;
            }
            String lower = w.toLowerCase(Locale.ROOT);
            sb.append(sb.isEmpty() ? lower : Character.toUpperCase(lower.charAt(0)) + lower.substring(1));
        }
        String base = sb.isEmpty() || !Character.isLetter(sb.charAt(0)) ? "field" + sb : sb.toString();
        base = base.length() > 36 ? base.substring(0, 36) : base;
        String key = base;
        for (int i = 2; taken.contains(key) || Set.of("id", "stage", "createdAt", "updatedAt", "createdBy").contains(key); i++) {
            key = base + i;
        }
        return key;
    }

    private static String capitalize(String s) {
        String t = s.strip();
        if (t.length() > 60) {
            t = t.substring(0, 60).strip();
        }
        return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    // ---------------------------------------------------------------- support

    @Override
    public SupportReply answerSupport(String question, String language) {
        String lang = language == null ? "en" : language;
        String text = question.toLowerCase(Locale.ROOT);
        FaqEntry best = null;
        int bestScore = 0;
        for (FaqEntry entry : faq) {
            int score = 0;
            for (String keyword : entry.keywords()) {
                if (text.contains(keyword)) {
                    score++;
                }
            }
            if (score > bestScore) {
                best = entry;
                bestScore = score;
            }
        }
        if (best == null) {
            best = faq.stream().filter(f -> f.id().equals("fallback")).findFirst().orElseThrow();
        }
        String answer = best.answers().getOrDefault(lang, best.answers().get("en"));
        return new SupportReply(answer, List.of(best.id()));
    }

    @Override
    public JsonNode extractInvoice(DocumentInput document) {
        return MockBusinessAi.extractInvoice(mapper, document);
    }

    @Override
    public String transcribe(byte[] audio, String contentType, String language) {
        throw new AiUnavailableException("Voice transcription needs the OpenAI provider; use the device's speech typing", null);
    }

    @Override
    public JsonNode interpretEntry(String text, String language, EntryContext context) {
        return MockBusinessAi.interpret(mapper, text, context);
    }

    @Override
    public AssistantReply assist(String question, String language, List<ToolSpec> tools, ToolExecutor executor) {
        return MockBusinessAi.assist(mapper, question, tools, executor);
    }

    private static List<FaqEntry> loadFaq(ObjectMapper mapper) throws IOException {
        List<FaqEntry> out = new ArrayList<>();
        try (InputStream in = new ClassPathResource("ai/support-faq.json").getInputStream()) {
            for (JsonNode n : mapper.readTree(in)) {
                List<String> keywords = new ArrayList<>();
                n.path("keywords").forEach(k -> keywords.add(k.asText().toLowerCase(Locale.ROOT)));
                Map<String, String> answers = new LinkedHashMap<>();
                n.path("answers").fields().forEachRemaining(e -> answers.put(e.getKey(), e.getValue().asText()));
                out.add(new FaqEntry(n.path("id").asText(), keywords, answers));
            }
        }
        return out;
    }
}
