package com.examplatform.proctoring.web;

import com.examplatform.delivery.api.ExamQueryFacade;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.security.StompDestinationAuthorizer;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.stereotype.Component;

/**
 * {@code /topic/exams/{examId}/live|alerts|hands} (ARCHITECTURE §6.3): ADMIN and proctors assigned to the live exam may subscribe;
 * nobody sends. Depends on the delivery facade only: the STOMP interceptor is built before {@code WsFanout}.
 */
@Component
class LiveDestinations implements StompDestinationAuthorizer {

    private static final Pattern LIVE = Pattern.compile("^/topic/exams/([0-9a-fA-F-]{36})/(live|alerts|hands)$");

    private final ExamQueryFacade exams;

    LiveDestinations(ExamQueryFacade exams) {
        this.exams = exams;
    }

    @Override
    public boolean supports(String destination) {
        return LIVE.matcher(destination).matches();
    }

    @Override
    public boolean authorize(StompCommand command, String destination, CurrentUser user) {
        if (command != StompCommand.SUBSCRIBE || (user.role() != Role.ADMIN && user.role() != Role.PROCTOR)) {
            return false;
        }
        return examOf(destination).map(examId -> exams.liveExam(examId).isPresent()
                && (user.role() == Role.ADMIN || exams.isAssignedProctor(examId, user.userId(), null))).orElse(false);
    }

    private static Optional<UUID> examOf(String destination) {
        Matcher m = LIVE.matcher(destination);
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(m.group(1)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
