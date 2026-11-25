package com.examplatform.delivery.domain.attempt;

import java.util.Optional;

/**
 * A command or action that the attempt's current state does not allow (PRD §7.1); mapped to 409 with the current
 * state and audited.
 */
public class IllegalTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final AttemptState from;
    private final transient AttemptCommand command;

    public IllegalTransitionException(AttemptState from, AttemptCommand command) {
        super(command + " is not allowed from " + from);
        this.from = from;
        this.command = command;
    }

    /** For actions that are not state transitions themselves (e.g. changing section) but need a given state. */
    public IllegalTransitionException(AttemptState from, String action) {
        super("Cannot " + action + " while the attempt is " + from);
        this.from = from;
        this.command = null;
    }

    public AttemptState from() {
        return from;
    }

    /** The rejected transition command, empty for non-transition actions. */
    public Optional<AttemptCommand> command() {
        return Optional.ofNullable(command);
    }
}
