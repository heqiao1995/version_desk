package com.autopack.dto;

import lombok.Data;
import lombok.Value;
import java.util.*;

/** Separates workbook rule violations from differences against the uploaded release. */
@Data
public class FlowValidationResult {
    private String fileName;
    private String source;
    // Business validation is advisory. File size/type and unsafe archive input remain transport errors.
    public boolean isPackAllowed() { return true; }
    private final List<Issue> errors = new ArrayList<>();
    private final List<Issue> suggestions = new ArrayList<>();
    public boolean isRulesValid() { return errors.isEmpty(); }
    public boolean isContentMatches() { return suggestions.isEmpty(); }
    public void error(String code, String sheet, int row, String message) { errors.add(new Issue(code, sheet, row, message)); }
    public void suggest(String code, String sheet, int row, String message) { suggestions.add(new Issue(code, sheet, row, message)); }
    @Value
    public static class Issue {
        String code;
        String sheet;
        int row;
        String message;
    }
}
