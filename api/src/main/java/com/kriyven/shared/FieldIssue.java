package com.kriyven.shared;

/** A single validation problem, addressed by a JSON-style path such as {@code entities[0].fields[2].type}. */
public record FieldIssue(String path, String message) {
}
