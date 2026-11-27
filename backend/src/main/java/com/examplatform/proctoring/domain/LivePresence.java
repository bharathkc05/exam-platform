package com.examplatform.proctoring.domain;

import java.time.Instant;

/**
 * What the SFU says about one participant (PRD LIV-2 tiles, LIV-8): connected, and which tracks it publishes.
 * SFU webhooks may arrive out of order, so a change older than the last applied one is ignored.
 *
 * @param changedAt time of the last applied SFU event ({@link Instant#EPOCH} before any)
 */
public record LivePresence(boolean connected, boolean camera, boolean screen, Instant changedAt) {

    public static final LivePresence NONE = new LivePresence(false, false, false, Instant.EPOCH);

    /** SFU events that change presence. */
    public enum Change {
        JOINED,
        LEFT,
        CAMERA_ON,
        CAMERA_OFF,
        SCREEN_ON,
        SCREEN_OFF
    }

    /** @return the new presence, or this one unchanged when {@code at} is older than the last applied event */
    public LivePresence apply(Change change, Instant at) {
        if (at.isBefore(changedAt)) {
            return this;
        }
        return switch (change) {
            case JOINED -> new LivePresence(true, camera, screen, at);
            case LEFT -> new LivePresence(false, false, false, at);
            case CAMERA_ON -> new LivePresence(true, true, screen, at);
            case CAMERA_OFF -> new LivePresence(connected, false, screen, at);
            case SCREEN_ON -> new LivePresence(true, camera, true, at);
            case SCREEN_OFF -> new LivePresence(connected, camera, false, at);
        };
    }
}
