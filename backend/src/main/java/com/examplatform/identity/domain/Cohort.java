package com.examplatform.identity.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A named batch of candidates with a unique code (PRD USR-3). Members are referenced by user ID; the
 * application service guarantees they are STUDENT accounts.
 */
@Entity
@Table(schema = "identity", name = "cohorts")
public class Cohort {

    public static final Pattern CODE_FORMAT = Pattern.compile("[A-Z0-9][A-Z0-9_-]{1,31}");

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(schema = "identity", name = "cohort_members", joinColumns = @JoinColumn(name = "cohort_id"))
    @Column(name = "user_id", nullable = false)
    private Set<UUID> memberIds = new HashSet<>();

    protected Cohort() {
    }

    public Cohort(UUID id, String code, String name, UUID createdBy, Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        this.code = normalizeCode(code);
        if (name == null || name.isBlank()) {
            throw new IdentityRuleViolation("cohort name must not be blank");
        }
        this.name = name.trim();
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy");
        this.createdAt = now;
    }

    public static String normalizeCode(String code) {
        String normalized = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (!CODE_FORMAT.matcher(normalized).matches()) {
            throw new IdentityRuleViolation("cohort code must be 2-32 characters of A-Z, 0-9, '_' or '-'");
        }
        return normalized;
    }

    /** Replaces the membership; returns the IDs that were added and removed. */
    public MembershipChange replaceMembers(Set<UUID> newMembers) {
        Set<UUID> added = new HashSet<>(newMembers);
        added.removeAll(memberIds);
        Set<UUID> removed = new HashSet<>(memberIds);
        removed.removeAll(newMembers);
        memberIds.retainAll(newMembers);
        memberIds.addAll(added);
        return new MembershipChange(Set.copyOf(added), Set.copyOf(removed));
    }

    public void addMember(UUID userId) {
        memberIds.add(Objects.requireNonNull(userId, "userId"));
    }

    public record MembershipChange(Set<UUID> added, Set<UUID> removed) {
    }

    public UUID id() {
        return id;
    }

    public String code() {
        return code;
    }

    public String name() {
        return name;
    }

    public Set<UUID> memberIds() {
        return Set.copyOf(memberIds);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Cohort other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return Cohort.class.hashCode();
    }
}
