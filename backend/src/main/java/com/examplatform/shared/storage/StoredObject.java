package com.examplatform.shared.storage;

/** Metadata returned by a HEAD on an object. */
public record StoredObject(String key, long sizeBytes, String contentType) {
}
