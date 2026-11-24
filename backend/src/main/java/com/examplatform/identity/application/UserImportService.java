package com.examplatform.identity.application;

import com.examplatform.identity.domain.Cohort;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.importing.CsvFormatException;
import com.examplatform.identity.domain.importing.CsvParser;
import com.examplatform.identity.domain.importing.UserImportValidator;
import com.examplatform.identity.persistence.CohortRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CSV user import (PRD USR-1). The whole file is validated first; {@code COMMIT} imports only a clean file,
 * {@code COMMIT_VALID} imports the valid rows of a file with errors ("import valid rows"). Every created user is
 * INVITED and gets an invite link (PRD USR-2).
 */
@Service
public class UserImportService {

    public enum Mode {
        VALIDATE,
        COMMIT,
        COMMIT_VALID
    }

    public record ImportedInvite(int row, UUID userId, String email, String inviteUrl, Instant expiresAt) {
    }

    /** @param committed whether users were created; false for VALIDATE and for COMMIT of a file with errors */
    public record ImportResult(UserImportValidator.Report report, boolean committed, List<ImportedInvite> invites) {
        public ImportResult {
            invites = List.copyOf(invites);
        }
    }

    private static final int LOOKUP_CHUNK = 1_000;

    private final UserRepository users;
    private final CohortRepository cohorts;
    private final UserAdminService admin;
    private final ActionLinks actionLinks;
    private final IdentityAudit audit;
    private final Clock clock;

    UserImportService(UserRepository users, CohortRepository cohorts, UserAdminService admin, ActionLinks actionLinks,
                      IdentityAudit audit, Clock clock) {
        this.users = users;
        this.cohorts = cohorts;
        this.admin = admin;
        this.actionLinks = actionLinks;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public ImportResult importCsv(CurrentUser actor, String content, Mode mode, RequestOrigin origin) {
        List<List<String>> records;
        try {
            records = CsvParser.parse(content);
        } catch (CsvFormatException e) {
            throw ApiException.badRequest(ErrorCodes.MALFORMED_REQUEST, "Malformed CSV: " + e.getMessage());
        }
        UserImportValidator.Report report = UserImportValidator.validate(records, context(records));
        if (mode == Mode.VALIDATE || (mode == Mode.COMMIT && report.hasErrors()) || report.validRows().isEmpty()) {
            return new ImportResult(report, false, List.of());
        }

        Instant now = clock.instant();
        Set<String> referencedCodes = report.validRows().stream()
                .flatMap(row -> row.cohortCodes().stream()).collect(Collectors.toSet());
        Map<String, Cohort> cohortsByCode = cohorts.findAllByCodeIn(referencedCodes).stream()
                .collect(Collectors.toMap(Cohort::code, Function.identity()));

        List<User> created = new ArrayList<>(report.validRows().size());
        for (UserImportValidator.ValidRow row : report.validRows()) {
            User user = admin.newUser(row.email(), row.name(), row.externalId(), row.role(), now);
            created.add(user);
            row.cohortCodes().forEach(code -> cohortsByCode.get(code).addMember(user.id()));
        }
        users.saveAll(created);

        List<ImportedInvite> invites = new ArrayList<>(created.size());
        for (int i = 0; i < created.size(); i++) {
            User user = created.get(i);
            IssuedLink link = actionLinks.issueForNewUser(user.id(), now);
            invites.add(new ImportedInvite(report.validRows().get(i).row(), user.id(), user.email(), link.url(),
                    link.expiresAt()));
        }
        audit.byUser(actor, IdentityAudit.USERS_IMPORTED, IdentityAudit.USER, null, origin, Map.of(
                "mode", mode.name(),
                "created", created.size(),
                "rejectedRows", report.issues().stream().map(UserImportValidator.Issue::row).distinct().count()));
        return new ImportResult(report, true, invites);
    }

    private UserImportValidator.Context context(List<List<String>> records) {
        Set<String> emails = UserImportValidator.columnValues(records, "email");
        Set<String> externalIds = UserImportValidator.columnValues(records, "externalId");
        Set<String> existingEmails = new HashSet<>();
        for (List<String> chunk : chunks(emails)) {
            existingEmails.addAll(users.findExistingEmails(chunk));
        }
        Set<String> existingExternalIds = new HashSet<>();
        for (List<String> chunk : chunks(externalIds)) {
            existingExternalIds.addAll(users.findExistingExternalIds(chunk));
        }
        Set<String> knownCodes = cohorts.findAll().stream().map(Cohort::code).collect(Collectors.toSet());
        return new UserImportValidator.Context(existingEmails, existingExternalIds, knownCodes);
    }

    private static List<List<String>> chunks(Set<String> values) {
        List<String> all = new ArrayList<>(values);
        List<List<String>> chunks = new ArrayList<>();
        for (int i = 0; i < all.size(); i += LOOKUP_CHUNK) {
            chunks.add(all.subList(i, Math.min(all.size(), i + LOOKUP_CHUNK)));
        }
        return chunks;
    }
}
