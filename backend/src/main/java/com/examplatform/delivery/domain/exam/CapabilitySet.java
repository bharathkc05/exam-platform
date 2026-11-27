package com.examplatform.delivery.domain.exam;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Value object over the enabled capabilities (PRD EXM-2, ARCHITECTURE §3.5): composable proctoring without a
 * strategy per mode. Presets are just named sets.
 */
public final class CapabilitySet {

    private static final Set<ProctoringCapability> CONSENT_REQUIRED = EnumSet.of(
            ProctoringCapability.WEBCAM_REQUIRED, ProctoringCapability.SCREEN_SHARE_REQUIRED,
            ProctoringCapability.AI_FACE_MONITORING, ProctoringCapability.EVIDENCE_SNAPSHOTS,
            ProctoringCapability.LIVE_PROCTORING);

    private final EnumSet<ProctoringCapability> values;

    private CapabilitySet(EnumSet<ProctoringCapability> values) {
        this.values = values;
    }

    public static CapabilitySet of(Collection<ProctoringCapability> capabilities) {
        return new CapabilitySet(capabilities.isEmpty()
                ? EnumSet.noneOf(ProctoringCapability.class)
                : EnumSet.copyOf(capabilities));
    }

    public static CapabilitySet fromNames(String[] names) {
        EnumSet<ProctoringCapability> set = EnumSet.noneOf(ProctoringCapability.class);
        for (String name : names) {
            set.add(ProctoringCapability.valueOf(name));
        }
        return new CapabilitySet(set);
    }

    public boolean has(ProctoringCapability capability) {
        return values.contains(capability);
    }

    /** PRD §5.6 step 7: any camera/screen/AI/live capability requires DPDP consent. */
    public boolean requiresConsent() {
        return values.stream().anyMatch(CONSENT_REQUIRED::contains);
    }

    /**
     * Dependency rules of PRD EXM-2 and the deployment's enabled capabilities (AD-20).
     *
     * @param enabled the capabilities this deployment offers
     * @return human-readable violations, empty when valid
     */
    public List<String> violations(Set<ProctoringCapability> enabled) {
        List<String> problems = new ArrayList<>();
        for (ProctoringCapability capability : values) {
            if (!enabled.contains(capability)) {
                problems.add(capability + " is not enabled on this platform");
            }
            for (ProctoringCapability required : capability.requires()) {
                if (!values.contains(required)) {
                    problems.add(capability + " requires " + required);
                }
            }
            Set<ProctoringCapability> anyOf = capability.requiresAnyOf();
            if (!anyOf.isEmpty() && Collections.disjoint(values, anyOf)) {
                problems.add(capability + " requires one of " + anyOf);
            }
        }
        return problems;
    }

    public Set<ProctoringCapability> values() {
        return Collections.unmodifiableSet(values);
    }

    public String[] toNames() {
        return values.stream().map(Enum::name).toArray(String[]::new);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CapabilitySet other && values.equals(other.values);
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
