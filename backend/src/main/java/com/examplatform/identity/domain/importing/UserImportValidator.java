package com.examplatform.identity.domain.importing;

import com.examplatform.shared.security.Role;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates a whole user CSV before anything is written (PRD USR-1). Columns (header row required, any order):
 * {@code name, email, role, externalId, cohortCodes}; cohort codes are separated by {@code ;}. Duplicate emails
 * (within the file or against existing users) are rejected, as are duplicate external IDs, unknown cohort
 * codes, and cohort codes on non-STUDENT rows (PRD USR-3).
 */
public final class UserImportValidator {

    public static final int MAX_ROWS = 5_000;
    public static final List<String> COLUMNS = List.of("name", "email", "role", "externalId", "cohortCodes");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final int MAX_NAME = 200;
    private static final int MAX_EMAIL = 254;
    private static final int MAX_EXTERNAL_ID = 64;

    /** What already exists in the database; emails lowercased, cohort codes uppercased. */
    public record Context(Set<String> existingEmails, Set<String> existingExternalIds, Set<String> knownCohortCodes) {
        public Context {
            existingEmails = Set.copyOf(existingEmails);
            existingExternalIds = Set.copyOf(existingExternalIds);
            knownCohortCodes = Set.copyOf(knownCohortCodes);
        }
    }

    /** A row that passed validation, normalized. {@code row} is the 1-based record number (header is row 1). */
    public record ValidRow(int row, String name, String email, Role role, String externalId, Set<String> cohortCodes) {
        public ValidRow {
            cohortCodes = Set.copyOf(cohortCodes);
        }
    }

    public record Issue(int row, String field, String message) {
    }

    public record Report(int totalRows, List<ValidRow> validRows, List<Issue> issues) {
        public Report {
            validRows = List.copyOf(validRows);
            issues = List.copyOf(issues);
        }

        public boolean hasErrors() {
            return !issues.isEmpty();
        }
    }

    private UserImportValidator() {
    }

    public static Report validate(List<List<String>> records, Context context) {
        if (records.isEmpty()) {
            return new Report(0, List.of(), List.of(new Issue(1, null, "File is empty; expected a header row")));
        }
        Map<String, Integer> columnIndex = new HashMap<>();
        List<String> header = records.getFirst();
        for (int i = 0; i < header.size(); i++) {
            columnIndex.put(header.get(i).trim().toLowerCase(Locale.ROOT), i);
        }
        List<Issue> headerIssues = new ArrayList<>();
        for (String column : COLUMNS) {
            if (!columnIndex.containsKey(column.toLowerCase(Locale.ROOT))) {
                headerIssues.add(new Issue(1, column, "Missing column '" + column + "'"));
            }
        }
        int dataRows = records.size() - 1;
        if (dataRows > MAX_ROWS) {
            headerIssues.add(new Issue(1, null, "At most " + MAX_ROWS + " rows per import"));
        }
        if (!headerIssues.isEmpty()) {
            return new Report(dataRows, List.of(), headerIssues);
        }

        List<ValidRow> valid = new ArrayList<>();
        List<Issue> issues = new ArrayList<>();
        Map<String, Integer> emailsInFile = new HashMap<>();
        Map<String, Integer> externalIdsInFile = new HashMap<>();

        for (int r = 1; r < records.size(); r++) {
            int row = r + 1;
            List<String> record = records.get(r);
            List<Issue> rowIssues = new ArrayList<>();

            String name = cell(record, columnIndex, "name");
            String email = cell(record, columnIndex, "email").toLowerCase(Locale.ROOT);
            String roleText = cell(record, columnIndex, "role").toUpperCase(Locale.ROOT);
            String externalId = cell(record, columnIndex, "externalid");
            String cohortText = cell(record, columnIndex, "cohortcodes");

            if (name.isEmpty()) {
                rowIssues.add(new Issue(row, "name", "Name is required"));
            } else if (name.length() > MAX_NAME) {
                rowIssues.add(new Issue(row, "name", "Name is longer than " + MAX_NAME + " characters"));
            }

            if (email.isEmpty()) {
                rowIssues.add(new Issue(row, "email", "Email is required"));
            } else if (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches()) {
                rowIssues.add(new Issue(row, "email", "Email is not a valid address"));
            } else if (context.existingEmails().contains(email)) {
                rowIssues.add(new Issue(row, "email", "A user with this email already exists"));
            } else if (emailsInFile.containsKey(email)) {
                rowIssues.add(new Issue(row, "email", "Duplicate of row " + emailsInFile.get(email)));
            } else {
                emailsInFile.put(email, row);
            }

            Role role = null;
            try {
                role = Role.valueOf(roleText);
            } catch (IllegalArgumentException e) {
                rowIssues.add(new Issue(row, "role", "Role must be one of " + Arrays.toString(Role.values())));
            }

            if (!externalId.isEmpty()) {
                if (externalId.length() > MAX_EXTERNAL_ID) {
                    rowIssues.add(new Issue(row, "externalId", "External ID is longer than " + MAX_EXTERNAL_ID));
                } else if (context.existingExternalIds().contains(externalId)) {
                    rowIssues.add(new Issue(row, "externalId", "A user with this external ID already exists"));
                } else if (externalIdsInFile.containsKey(externalId)) {
                    rowIssues.add(new Issue(row, "externalId", "Duplicate of row " + externalIdsInFile.get(externalId)));
                } else {
                    externalIdsInFile.put(externalId, row);
                }
            }

            Set<String> cohortCodes = new LinkedHashSet<>();
            for (String code : cohortText.split(";")) {
                String trimmed = code.trim().toUpperCase(Locale.ROOT);
                if (!trimmed.isEmpty()) {
                    cohortCodes.add(trimmed);
                }
            }
            if (!cohortCodes.isEmpty() && role != null && role != Role.STUDENT) {
                rowIssues.add(new Issue(row, "cohortCodes", "Only STUDENT users can belong to cohorts"));
            }
            for (String code : cohortCodes) {
                if (!context.knownCohortCodes().contains(code)) {
                    rowIssues.add(new Issue(row, "cohortCodes", "Unknown cohort code '" + code + "'"));
                }
            }

            if (rowIssues.isEmpty()) {
                valid.add(new ValidRow(row, name, email, role, externalId.isEmpty() ? null : externalId, cohortCodes));
            } else {
                issues.addAll(rowIssues);
            }
        }
        return new Report(dataRows, valid, issues);
    }

    /**
     * Non-blank values of one column across all data rows (lowercased for {@code email}), used to look up which
     * of them already exist before {@link #validate} runs. Empty if the header lacks the column.
     */
    public static Set<String> columnValues(List<List<String>> records, String column) {
        if (records.isEmpty()) {
            return Set.of();
        }
        String wanted = column.toLowerCase(Locale.ROOT);
        Map<String, Integer> columnIndex = new HashMap<>();
        List<String> header = records.getFirst();
        for (int i = 0; i < header.size(); i++) {
            columnIndex.put(header.get(i).trim().toLowerCase(Locale.ROOT), i);
        }
        Set<String> values = new LinkedHashSet<>();
        for (int r = 1; r < records.size(); r++) {
            String value = cell(records.get(r), columnIndex, wanted);
            if (!value.isEmpty()) {
                values.add("email".equals(wanted) ? value.toLowerCase(Locale.ROOT) : value);
            }
        }
        return values;
    }

    private static String cell(List<String> record, Map<String, Integer> columnIndex, String column) {
        Integer index = columnIndex.get(column);
        return index == null || index >= record.size() ? "" : record.get(index).trim();
    }
}
