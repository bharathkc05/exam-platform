package com.examplatform.identity.domain.importing;

/** The uploaded file is not well-formed CSV; nothing is imported. */
public class CsvFormatException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int line;

    public CsvFormatException(String message, int line) {
        super(message + " (line " + line + ")");
        this.line = line;
    }

    public int line() {
        return line;
    }
}
