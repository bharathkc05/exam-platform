package com.examplatform.proctoring.domain;

/**
 * The PRD FLG-2 catalog: weight, severity, phase, and whether a browser may report it. Risk scoring (FLG-3) and the
 * review queue use the same table (M8).
 */
public enum FlagCode {

    TAB_SWITCH(5, 1, Severity.MEDIUM, true),
    WINDOW_BLUR(3, 1, Severity.LOW, true),
    FULLSCREEN_EXIT(5, 1, Severity.MEDIUM, true),
    CLIPBOARD_ATTEMPT(1, 1, Severity.LOW, true),
    EXTENDED_DISPLAY_DETECTED(20, 1, Severity.HIGH, true),
    SCREEN_SHARE_ENDED(15, 1, Severity.HIGH, true),
    CAMERA_ENDED(15, 1, Severity.HIGH, true),
    WATERMARK_TAMPERED(25, 1, Severity.CRITICAL, true),
    HEARTBEAT_LOST(10, 1, Severity.MEDIUM, false),
    DEVICE_CHANGE(15, 1, Severity.HIGH, false),
    LATE_SYNC_REJECTED(0, 1, Severity.INFO, false),
    ACCOUNT_DEACTIVATED(0, 1, Severity.INFO, false),
    FACE_MISSING(8, 2, Severity.MEDIUM, true),
    MULTIPLE_FACES(20, 2, Severity.HIGH, true),
    HEAD_POSE_DEVIATION(4, 2, Severity.LOW, true),
    TRACKER_SILENT(20, 2, Severity.HIGH, false),
    LARGE_EXTERNAL_PASTE(15, 3, Severity.HIGH, true),
    CODE_SIMILARITY(25, 3, Severity.CRITICAL, false),
    PROCTOR_WARNING(0, 4, Severity.INFO, false);

    private final int weight;
    private final int phase;
    private final Severity severity;
    private final boolean clientReportable;

    FlagCode(int weight, int phase, Severity severity, boolean clientReportable) {
        this.weight = weight;
        this.phase = phase;
        this.severity = severity;
        this.clientReportable = clientReportable;
    }

    public int weight() {
        return weight;
    }

    /** The PRD §4 phase that introduces the code (1 = P1). */
    public int phase() {
        return phase;
    }

    public Severity severity() {
        return severity;
    }

    /** Server-observed codes (heartbeat, takeover, late saves, similarity, proctor actions) are never accepted from browsers. */
    public boolean clientReportable() {
        return clientReportable;
    }
}
