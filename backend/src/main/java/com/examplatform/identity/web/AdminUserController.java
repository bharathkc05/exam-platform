package com.examplatform.identity.web;

import com.examplatform.identity.application.UserAdminService;
import com.examplatform.identity.application.UserImportService;
import com.examplatform.identity.application.UserView;
import com.examplatform.identity.domain.ActionToken;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.PageDto;
import com.examplatform.shared.web.Problems;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** ADMIN user management (PRD USR-1, USR-2, USR-4; ARCHITECTURE §6.2). */
@RestController
@RequestMapping("/api/admin/users")
@PreAuthorize("hasRole('ADMIN')")
class AdminUserController {

    static final long MAX_IMPORT_BYTES = 2L * 1024 * 1024;

    record CreateUserRequest(@NotBlank @Email @Size(max = 254) String email,
                             @NotBlank @Size(max = 200) String fullName,
                             @NotNull Role role,
                             @Size(max = 64) String externalId,
                             Set<@NotBlank @Size(max = 32) String> cohortCodes) {
    }

    record UpdateUserRequest(@Size(min = 1, max = 200) String fullName,
                             @Size(max = 64) String externalId,
                             Role role,
                             UserStatus status,
                             @Min(0) @Max(100) Integer defaultExtraTimePct,
                             Boolean defaultAccessibilityMode) {
    }

    record ActionLinkRequest(@NotNull ActionToken.Purpose purpose) {
    }

    record ActionLinkResponse(String url, Instant expiresAt) {
    }

    record CreatedUserResponse(UserView user, ActionLinkResponse invite) {
    }

    private final UserAdminService users;
    private final UserImportService imports;

    AdminUserController(UserAdminService users, UserImportService imports) {
        this.users = users;
        this.imports = imports;
    }

    @GetMapping
    PageDto<UserView> list(@RequestParam(required = false) String cursor,
                           @RequestParam(required = false) Integer limit,
                           @RequestParam(required = false) Role role,
                           @RequestParam(required = false) UserStatus status,
                           @RequestParam(required = false) String q) {
        return users.list(cursor, limit, role, status, q);
    }

    @GetMapping("/{id}")
    UserView get(@PathVariable UUID id) {
        return users.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CreatedUserResponse create(@AuthenticationPrincipal CurrentUser actor,
                               @Valid @RequestBody CreateUserRequest request, HttpServletRequest http) {
        var created = users.create(actor, new UserAdminService.CreateUser(request.email(), request.fullName(),
                request.role(), request.externalId(), request.cohortCodes()), RequestOrigin.of(http));
        return new CreatedUserResponse(created.user(),
                new ActionLinkResponse(created.invite().url(), created.invite().expiresAt()));
    }

    @PatchMapping("/{id}")
    UserView update(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                    @Valid @RequestBody UpdateUserRequest request, HttpServletRequest http) {
        return users.update(actor, id, new UserAdminService.UpdateUser(request.fullName(), request.externalId(),
                request.role(), request.status(), request.defaultExtraTimePct(), request.defaultAccessibilityMode()),
                RequestOrigin.of(http));
    }

    /** PRD USR-2 in-app link generation: a new invite link or a password-reset link to hand to the user. */
    @PostMapping("/{id}/action-links")
    @ResponseStatus(HttpStatus.CREATED)
    ActionLinkResponse actionLink(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID id,
                                  @Valid @RequestBody ActionLinkRequest request, HttpServletRequest http) {
        var link = users.issueActionLink(actor, id, request.purpose(), RequestOrigin.of(http));
        return new ActionLinkResponse(link.url(), link.expiresAt());
    }

    /**
     * PRD USR-1: {@code mode=validate} reports row errors only; {@code commit} imports a clean file or answers 422
     * with the report; {@code commitValid} imports the valid rows.
     */
    @PostMapping(path = "/import", consumes = "multipart/form-data")
    ResponseEntity<?> importUsers(@AuthenticationPrincipal CurrentUser actor,
                                  @RequestParam("file") MultipartFile file,
                                  @RequestParam(defaultValue = "validate") String mode,
                                  HttpServletRequest http) throws IOException {
        UserImportService.Mode importMode = switch (mode) {
            case "validate" -> UserImportService.Mode.VALIDATE;
            case "commit" -> UserImportService.Mode.COMMIT;
            case "commitValid" -> UserImportService.Mode.COMMIT_VALID;
            default -> throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "mode must be validate, commit or commitValid");
        };
        if (file.isEmpty() || file.getSize() > MAX_IMPORT_BYTES) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "CSV file must be 1 byte to 2 MB");
        }
        UserImportService.ImportResult result =
                imports.importCsv(actor, utf8(file.getBytes()), importMode, RequestOrigin.of(http));
        if (importMode == UserImportService.Mode.COMMIT && !result.committed() && result.report().hasErrors()) {
            ProblemDetail problem = Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, ErrorCodes.IMPORT_HAS_ERRORS,
                    "The file has errors; nothing was imported");
            problem.setProperty("report", result.report());
            return ResponseEntity.unprocessableContent().body(problem);
        }
        return ResponseEntity.ok(result);
    }

    private static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw ApiException.badRequest(ErrorCodes.MALFORMED_REQUEST, "CSV must be UTF-8 encoded");
        }
    }
}
