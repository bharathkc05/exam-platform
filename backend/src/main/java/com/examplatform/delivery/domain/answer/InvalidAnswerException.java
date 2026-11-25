package com.examplatform.delivery.domain.answer;

/** PRD SAV-7: a malformed answer payload; rejected with 400 and never counted as answered. */
public class InvalidAnswerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidAnswerException(String message) {
        super(message);
    }
}
