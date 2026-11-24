package com.examplatform.identity.domain.importing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.shared.security.Role;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CsvImportTest {

    private static final UserImportValidator.Context CONTEXT = new UserImportValidator.Context(
            Set.of("taken@example.com"), Set.of("EXT-TAKEN"), Set.of("CSE-A", "CSE-B"));

    @Test
    @DisplayName("USR-1: RFC 4180 quoting, escaped quotes, embedded commas/newlines, CRLF and BOM")
    void parsesRfc4180() {
        String csv = "﻿name,email\r\n\"Doe, Jane\",jane@example.com\r\n\"Say \"\"hi\"\"\nthere\",x@y.z\n\n";
        List<List<String>> records = CsvParser.parse(csv);
        assertThat(records).containsExactly(
                List.of("name", "email"),
                List.of("Doe, Jane", "jane@example.com"),
                List.of("Say \"hi\"\nthere", "x@y.z"));
    }

    @Test
    @DisplayName("USR-1: malformed CSV is rejected with the line number")
    void rejectsMalformed() {
        assertThatThrownBy(() -> CsvParser.parse("name,email\n\"unterminated,x@y.z\n"))
                .isInstanceOf(CsvFormatException.class)
                .satisfies(e -> assertThat(((CsvFormatException) e).line()).isEqualTo(2));
        assertThatThrownBy(() -> CsvParser.parse("a\"b,c\n")).isInstanceOf(CsvFormatException.class);
    }

    @Test
    @DisplayName("USR-1: a clean file yields normalized valid rows with cohort codes")
    void validFile() {
        var report = UserImportValidator.validate(CsvParser.parse("""
                name,email,role,externalId,cohortCodes
                Asha Rao,ASHA@Example.com,student,R001,cse-a;CSE-B
                Ravi Kumar,ravi@example.com,EXAMINER,,
                """), CONTEXT);

        assertThat(report.hasErrors()).isFalse();
        assertThat(report.totalRows()).isEqualTo(2);
        assertThat(report.validRows()).extracting(UserImportValidator.ValidRow::email)
                .containsExactly("asha@example.com", "ravi@example.com");
        assertThat(report.validRows().getFirst().role()).isEqualTo(Role.STUDENT);
        assertThat(report.validRows().getFirst().cohortCodes()).containsExactlyInAnyOrder("CSE-A", "CSE-B");
        assertThat(report.validRows().get(1).externalId()).isNull();
    }

    @Test
    @DisplayName("USR-1/USR-3: per-row errors for duplicates, existing users, bad roles and cohort rules")
    void reportsRowErrors() {
        var report = UserImportValidator.validate(CsvParser.parse("""
                name,email,role,externalId,cohortCodes
                A,a@example.com,STUDENT,E1,
                B,a@example.com,STUDENT,E1,
                C,taken@example.com,STUDENT,EXT-TAKEN,
                D,not-an-email,STUDENT,,
                E,e@example.com,SUPERUSER,,
                F,f@example.com,PROCTOR,,CSE-A
                ,g@example.com,STUDENT,,NOPE
                """), CONTEXT);

        assertThat(report.validRows()).extracting(UserImportValidator.ValidRow::row).containsExactly(2);
        assertThat(report.issues()).extracting(i -> i.row() + ":" + i.field()).containsExactlyInAnyOrder(
                "3:email", "3:externalId",
                "4:email", "4:externalId",
                "5:email",
                "6:role",
                "7:cohortCodes",
                "8:name", "8:cohortCodes");
    }

    @Test
    @DisplayName("USR-1: missing header columns are reported before any row")
    void missingColumns() {
        var report = UserImportValidator.validate(CsvParser.parse("name,email\nA,a@example.com\n"), CONTEXT);
        assertThat(report.validRows()).isEmpty();
        assertThat(report.issues()).extracting(UserImportValidator.Issue::field)
                .containsExactlyInAnyOrder("role", "externalId", "cohortCodes");
    }

    @Test
    @DisplayName("USR-1: column values feed the existence lookups")
    void columnValues() {
        var records = CsvParser.parse("Name,EMAIL,role\nA,A@X.io,STUDENT\nB,,STUDENT\n");
        assertThat(UserImportValidator.columnValues(records, "email")).containsExactly("a@x.io");
        assertThat(UserImportValidator.columnValues(records, "externalId")).isEmpty();
    }
}
