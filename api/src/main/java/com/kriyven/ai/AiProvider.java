package com.kriyven.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * Pluggable AI provider. Output is treated as untrusted: callers parse and validate it with the same strict
 * allowlist used for human-authored configuration. Providers never touch the database.
 */
public interface AiProvider {

    String name();

    /**
     * Proposes a full configuration. When {@code currentConfig} is null this is onboarding (describe your business);
     * otherwise it is a change request against the current configuration.
     *
     * @return JSON of the form {@code {"templateKey": string|null, "rationale": string, "config": {...}}}
     */
    JsonNode proposeConfiguration(ConfigurationRequest request);

    SupportReply answerSupport(String question, String language);

    /**
     * Reads a supplier invoice / receipt (photo, PDF or text). Returns JSON:
     * {@code {"supplierName","supplierGstin","invoiceNumber","invoiceDate":"YYYY-MM-DD","total",
     * "lines":[{"description","quantity","unit","unitPrice","lineTotal"}],"uncertain":["field paths"]}}.
     * Unknown values are null. The result is a draft that a person reviews before anything is saved.
     */
    JsonNode extractInvoice(DocumentInput document);

    /** Speech to text. Throws {@link AiUnavailableException} when the provider has no transcription. */
    String transcribe(byte[] audio, String contentType, String language);

    /**
     * Turns a short spoken/typed sentence into a draft entry, one of:
     * {@code {"type":"stockMovement","movementType":"RECEIPT|ISSUE","item","quantity","unit"}},
     * {@code {"type":"moneyEntry","kind":"INCOME|EXPENSE|PAYMENT_IN|PAYMENT_OUT","amount","party","category","mode"}},
     * {@code {"type":"record","entity","title"}} or {@code {"type":"unknown"}}.
     */
    JsonNode interpretEntry(String text, String language, EntryContext context);

    /** Answers a business question using only the read-only tools provided (function calling). */
    AssistantReply assist(String question, String language, List<ToolSpec> tools, ToolExecutor executor);

    record DocumentInput(String contentType, byte[] content, String fileName) {
    }

    record EntryContext(List<String> items, List<String> units, List<String> parties, List<EntityHint> entities,
                        List<String> expenseCategories) {
    }

    record EntityHint(String key, String label, String pluralLabel) {
    }

    record ToolSpec(String name, String description, JsonNode parameters) {
    }

    record ToolResult(String summary, JsonNode data) {
    }

    @FunctionalInterface
    interface ToolExecutor {
        ToolResult execute(String tool, JsonNode arguments);
    }

    record AssistantReply(String answer, List<String> toolsUsed) {
    }

    record ConfigurationRequest(String description, String language, JsonNode currentConfig,
                                List<TemplateHint> templates) {
    }

    record TemplateHint(String key, String name, String description) {
    }

    record SupportReply(String answer, List<String> sources) {
    }

    /** The provider could not be reached or returned something unusable. */
    class AiUnavailableException extends RuntimeException {
        public AiUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The provider understood the request but has no safe suggestion. */
    class NoSuggestionException extends RuntimeException {
        public NoSuggestionException(String message) {
            super(message);
        }
    }
}
