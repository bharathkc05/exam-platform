package com.examplatform.shared.storage;

/** Object storage was unreachable or refused an operation (PRD F10: callers degrade, e.g. "evidence missing"). */
public class ObjectStorageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ObjectStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
