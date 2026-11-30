package com.kriyven.config;

import com.kriyven.shared.FieldIssue;
import java.util.List;

public record ValidationResult(List<FieldIssue> errors, List<String> warnings) {

    public boolean valid() {
        return errors.isEmpty();
    }
}
