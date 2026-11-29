package com.examplatform.identity.domain;

import com.examplatform.shared.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * A platform account (PRD §2, §5.1–5.2). Owns its credentials state: status, password hash, lockout counters
 * and {@code tokensValidAfter}, the instant before which every issued access token is rejected
 * (ARCHITECTURE §6.4.2). Any change that must invalidate live sessions moves that instant forward.
 */
@Entity
@Table(schema = "identity", name = "users")
public class User {

    /** PRD AUTH-5: lock after this many consecutive failures. */
    public static final int MAX_FAILED_LOGINS = 5;
    public static final Duration LOCKOUT = Duration.ofMinutes(15);

    @Id
    private UUID id;

    @Column(nullable = false)
    private String email;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Column(name = "external_id")
    private String externalId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(name = "password_hash")
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserStatus status;

    @Column(name = "default_extra_time_pct", nullable = false)
    private short defaultExtraTimePct;

    @Column(name = "default_accessibility_mode", nullable = false)
    private boolean defaultAccessibilityMode;

    @Column(name = "tokens_valid_after", nullable = false)
    private Instant tokensValidAfter;

    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    /** False only for a self sign-up with a password until Google proves the address (PRD AUTH-8/9). */
    @Column(name = "email_verified", nullable = false)
    private boolean emailVerified = true;

    /** The Google account's stable {@code sub} claim once linked (PRD AUTH-9). */
    @Column(name = "google_subject")
    private String googleSubject;

    @Enumerated(EnumType.STRING)
    @Column(name = "gender")
    private PersonalDetails.Gender gender;

    @Column(name = "gender_self_described")
    private String genderSelfDescribed;

    @Column(name = "contact_number")
    private String contactNumber;

    @Column(name = "college")
    private String college;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    protected User() {
    }

    private User(UUID id, String email, String fullName, String externalId, Role role, Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        this.email = normalizeEmail(email);
        this.fullName = requireText(fullName, "fullName");
        this.externalId = blankToNull(externalId);
        this.role = Objects.requireNonNull(role, "role");
        this.status = UserStatus.INVITED;
        this.tokensValidAfter = now.truncatedTo(ChronoUnit.MILLIS);
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** A new account awaiting invite acceptance (PRD USR-2). */
    public static User invite(UUID id, String email, String fullName, String externalId, Role role, Instant now) {
        return new User(id, email, fullName, externalId, role, now);
    }

    /** A directly provisioned, already active account (bootstrap admin). */
    public static User provisionActive(UUID id, String email, String fullName, Role role, String passwordHash,
                                       Instant now) {
        User user = new User(id, email, fullName, null, role, now);
        user.passwordHash = requireText(passwordHash, "passwordHash");
        user.status = UserStatus.ACTIVE;
        return user;
    }

    /**
     * PRD AUTH-8: a self sign-up. Always a candidate, active at once; the address is unverified until Google proves it.
     */
    public static User signUp(UUID id, String email, String fullName, String passwordHash, Instant now) {
        User user = new User(id, email, fullName, null, Role.STUDENT, now);
        user.passwordHash = requireText(passwordHash, "passwordHash");
        user.status = UserStatus.ACTIVE;
        user.emailVerified = false;
        return user;
    }

    /** PRD AUTH-9: a first Google sign-in with an unknown address creates a candidate without a password. */
    public static User fromGoogle(UUID id, String email, String fullName, String googleSubject, Instant now) {
        User user = new User(id, email, fullName, null, Role.STUDENT, now);
        user.googleSubject = requireText(googleSubject, "googleSubject");
        user.status = UserStatus.ACTIVE;
        return user;
    }

    public static String normalizeEmail(String email) {
        return requireText(email, "email").trim().toLowerCase(Locale.ROOT);
    }

    // ---- credentials -------------------------------------------------------------------------------------

    /** Invite acceptance: sets the first password and activates the account. */
    public void acceptInvite(String newPasswordHash, Instant now) {
        if (status != UserStatus.INVITED) {
            throw new IdentityRuleViolation("only invited users can accept an invite (status " + status + ")");
        }
        this.passwordHash = requireText(newPasswordHash, "passwordHash");
        this.status = UserStatus.ACTIVE;
        resetLockout();
        touch(now);
    }

    /** Password reset: replaces the password and invalidates every live session. */
    public void resetPassword(String newPasswordHash, Instant now) {
        if (status != UserStatus.ACTIVE) {
            throw new IdentityRuleViolation("only active users can reset their password (status " + status + ")");
        }
        this.passwordHash = requireText(newPasswordHash, "passwordHash");
        resetLockout();
        revokeSessions(now);
        touch(now);
    }

    /**
     * PRD AUTH-9: links a Google account whose verified address matches this account. If the address was never
     * verified (a self sign-up), whoever registered it may not be its owner: the password is dropped and every session
     * ends before the owner gets in (account pre-hijacking). An invited account becomes active.
     *
     * @return {@code true} if an unverified password was discarded
     */
    public boolean linkGoogle(String subject, Instant now) {
        requireText(subject, "googleSubject");
        if (status != UserStatus.ACTIVE && status != UserStatus.INVITED) {
            throw new IdentityRuleViolation("cannot sign in with Google in status " + status);
        }
        if (googleSubject != null) {
            if (!googleSubject.equals(subject)) {
                throw new IdentityRuleViolation("the account is linked to another Google account");
            }
            return false;
        }
        boolean discarded = false;
        if (!emailVerified) {
            passwordHash = null;
            revokeSessions(now);
            discarded = true;
        }
        googleSubject = subject;
        emailVerified = true;
        status = UserStatus.ACTIVE;
        resetLockout();
        touch(now);
        return discarded;
    }

    /** Google sign-in is open to active accounts; the password lockout does not apply to it. */
    public boolean canSignInWithGoogle() {
        return status == UserStatus.ACTIVE;
    }

    /** Whether a password check may even be attempted now (PRD AUTH-1, AUTH-5). */
    public boolean canAttemptLogin(Instant now) {
        return status == UserStatus.ACTIVE && passwordHash != null && !isLocked(now);
    }

    public boolean isLocked(Instant now) {
        return lockedUntil != null && now.isBefore(lockedUntil);
    }

    /** @return {@code true} if this failure locked the account */
    public boolean recordFailedLogin(Instant now) {
        failedLoginCount++;
        touch(now);
        if (failedLoginCount >= MAX_FAILED_LOGINS) {
            lockedUntil = now.plus(LOCKOUT);
            failedLoginCount = 0;
            return true;
        }
        return false;
    }

    public void recordSuccessfulLogin(Instant now) {
        if (failedLoginCount != 0 || lockedUntil != null) {
            resetLockout();
            touch(now);
        }
    }

    // ---- administration ----------------------------------------------------------------------------------

    /** @return {@code true} if the role changed; sessions carrying the old role are revoked */
    public boolean changeRole(Role newRole, Instant now) {
        Objects.requireNonNull(newRole, "role");
        if (newRole == role) {
            return false;
        }
        requireNotAnonymized();
        this.role = newRole;
        revokeSessions(now);
        touch(now);
        return true;
    }

    /** PRD AUTH-7: deactivation blocks login and revokes every session. */
    public void deactivate(Instant now) {
        deactivate(now, true);
    }

    /**
     * PRD AUTH-7: blocks new logins at once. With {@code revokeNow = false} (a running exam attempt) the live session
     * is kept so the attempt can finish without silent loss; {@link #endDeferredSessions} revokes it afterwards.
     */
    public void deactivate(Instant now, boolean revokeNow) {
        if (status != UserStatus.ACTIVE && status != UserStatus.INVITED) {
            throw new IdentityRuleViolation("cannot deactivate a user in status " + status);
        }
        this.status = UserStatus.DEACTIVATED;
        if (revokeNow) {
            revokeSessions(now);
        }
        touch(now);
    }

    /** PRD AUTH-7: the deferred revocation once the last running attempt ended. Deactivated users only. */
    public void endDeferredSessions(Instant now) {
        if (status != UserStatus.DEACTIVATED) {
            throw new IdentityRuleViolation("only deactivated users have deferred sessions (status " + status + ")");
        }
        revokeSessions(now);
        touch(now);
    }

    /** Back to ACTIVE if a password was ever set, otherwise back to INVITED. */
    public void reactivate(Instant now) {
        if (status != UserStatus.DEACTIVATED) {
            throw new IdentityRuleViolation("only deactivated users can be reactivated (status " + status + ")");
        }
        this.status = passwordHash == null ? UserStatus.INVITED : UserStatus.ACTIVE;
        resetLockout();
        touch(now);
    }

    public void updateProfile(String newFullName, String newExternalId, Instant now) {
        requireNotAnonymized();
        this.fullName = requireText(newFullName, "fullName");
        this.externalId = blankToNull(newExternalId);
        touch(now);
    }

    /** PRD USR-6: the user's own optional personal details. */
    public void updatePersonalDetails(PersonalDetails details, Instant now) {
        Objects.requireNonNull(details, "details");
        requireNotAnonymized();
        this.gender = details.gender();
        this.genderSelfDescribed = details.genderSelfDescribed();
        this.contactNumber = details.contactNumber();
        this.college = details.college();
        touch(now);
    }

    public PersonalDetails personalDetails() {
        return new PersonalDetails(gender, genderSelfDescribed, contactNumber, college);
    }

    /** PRD USR-4: profile default accommodation that pre-fills per-exam accommodations. */
    public void setAccommodationDefaults(int extraTimePct, boolean accessibilityMode, Instant now) {
        if (extraTimePct < 0 || extraTimePct > 100) {
            throw new IdentityRuleViolation("default extra time must be within 0..100 %");
        }
        requireNotAnonymized();
        this.defaultExtraTimePct = (short) extraTimePct;
        this.defaultAccessibilityMode = accessibilityMode;
        touch(now);
    }

    /**
     * PRD PRV-3, USR-5: DPDP erasure. The row stays (attempts reference it) but every personal field is replaced, the
     * account can no longer sign in and all sessions end.
     */
    public void anonymize(Instant now) {
        requireNotAnonymized();
        this.email = "erased-" + id + "@anonymized.invalid";
        this.fullName = "Erased user";
        this.externalId = null;
        this.passwordHash = null;
        this.status = UserStatus.ANONYMIZED;
        this.defaultExtraTimePct = 0;
        this.defaultAccessibilityMode = false;
        this.googleSubject = null;
        this.gender = null;
        this.genderSelfDescribed = null;
        this.contactNumber = null;
        this.college = null;
        resetLockout();
        revokeSessions(now);
        touch(now);
    }

    /** True if an access token issued at {@code issuedAt} predates the latest session revocation. */
    public boolean revokes(Instant issuedAt) {
        return issuedAt.isBefore(tokensValidAfter);
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private void revokeSessions(Instant now) {
        // Millisecond precision matches the JWT iat_ms claim: tokens minted before this instant are revoked, tokens
        // minted afterwards (e.g. a fresh login) are not.
        Instant cutoff = now.truncatedTo(ChronoUnit.MILLIS);
        if (cutoff.isAfter(tokensValidAfter)) {
            tokensValidAfter = cutoff;
        }
    }

    private void resetLockout() {
        failedLoginCount = 0;
        lockedUntil = null;
    }

    private void requireNotAnonymized() {
        if (status == UserStatus.ANONYMIZED) {
            throw new IdentityRuleViolation("anonymized users cannot be modified");
        }
    }

    private void touch(Instant now) {
        this.updatedAt = now;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IdentityRuleViolation(name + " must not be blank");
        }
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    // ---- accessors ---------------------------------------------------------------------------------------

    public UUID id() {
        return id;
    }

    public String email() {
        return email;
    }

    public String fullName() {
        return fullName;
    }

    public String externalId() {
        return externalId;
    }

    public Role role() {
        return role;
    }

    public String passwordHash() {
        return passwordHash;
    }

    public UserStatus status() {
        return status;
    }

    public int defaultExtraTimePct() {
        return defaultExtraTimePct;
    }

    public boolean defaultAccessibilityMode() {
        return defaultAccessibilityMode;
    }

    public Instant tokensValidAfter() {
        return tokensValidAfter;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public boolean emailVerified() {
        return emailVerified;
    }

    public String googleSubject() {
        return googleSubject;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof User other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return User.class.hashCode();
    }
}
