package com.kriyven;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards the core principle: the application code is industry-agnostic. Industry knowledge lives only in
 * configuration data (templates, demo scripts), never in Java source.
 */
class ArchitectureGuardTest {

    private static final List<String> INDUSTRY_TERMS = List.of("printing", "printer", "construction", "gsm",
            "contractor", "tiffin", "grooming", "kirana", "bungalow", "salon", "cement", "flex banner");

    @Test
    void mainSourceContainsNoIndustrySpecificVocabulary() throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                for (String term : INDUSTRY_TERMS) {
                    if (Pattern.compile("\\b" + Pattern.quote(term) + "s?\\b").matcher(text).find()) {
                        violations.add(file + " mentions '" + term + "'");
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }
}
