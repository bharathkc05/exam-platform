package com.examplatform.shared.storage;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.Http;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.PostPolicy;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectsArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.MinioException;
import io.minio.messages.DeleteRequest;
import io.minio.messages.DeleteResult;
import io.minio.messages.Item;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Object storage operations (ARCHITECTURE §2.3 {@code shared.storage}, AD-13, AD-19). Uploads are presigned
 * POST policies so the storage server enforces content type and size; downloads are short-lived presigned
 * GETs. Both are signed for the public endpoint, so evidence never transits the app server (PRD EVD-1).
 */
@Component
public class ObjectStorage {

    private static final int DELETE_BATCH = 1000;

    private final MinioClient internal;
    private final MinioClient presigner;
    private final StorageProperties props;
    private final Clock clock;

    public ObjectStorage(StorageProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
        this.internal = MinioClient.builder()
                .endpoint(props.internalEndpoint())
                .region(props.region())
                .credentials(props.accessKey(), props.secretKey())
                .build();
        this.presigner = MinioClient.builder()
                .endpoint(props.publicEndpoint())
                .region(props.region())
                .credentials(props.accessKey(), props.secretKey())
                .build();
    }

    /**
     * Grants a single-key browser upload.
     *
     * @param maxBytes upper bound of the {@code content-length-range} condition (lower bound is 1)
     * @param ttl      policy lifetime; reuse within it is bounded by the unique key (PRD EVD-1)
     */
    public PresignedPost presignPost(String bucket, String key, String contentType, long maxBytes, Duration ttl) {
        Instant expiresAt = clock.instant().plus(ttl);
        PostPolicy policy = new PostPolicy(bucket, ZonedDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
        policy.addEqualsCondition("key", key);
        policy.addEqualsCondition("Content-Type", contentType);
        policy.addContentLengthRangeCondition(1, maxBytes);
        try {
            Map<String, String> fields = new java.util.LinkedHashMap<>(presigner.getPresignedPostFormData(policy));
            fields.put("key", key);
            fields.put("Content-Type", contentType);
            String url = stripTrailingSlash(props.publicEndpoint()) + "/" + bucket;
            return new PresignedPost(url, key, fields, expiresAt);
        } catch (MinioException e) {
            throw new ObjectStorageException("Could not presign upload for " + bucket, e);
        }
    }

    /** A time-limited download URL on the public endpoint (PRD EVD-3: 5 minutes for evidence). */
    public String presignGet(String bucket, String key, Duration ttl) {
        try {
            return presigner.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Http.Method.GET)
                    .bucket(bucket)
                    .object(key)
                    .expiry(Math.toIntExact(ttl.toSeconds()), TimeUnit.SECONDS)
                    .build());
        } catch (MinioException e) {
            throw new ObjectStorageException("Could not presign download for " + bucket, e);
        }
    }

    /** HEAD-verifies an object; empty if it does not exist. */
    public Optional<StoredObject> head(String bucket, String key) {
        try {
            StatObjectResponse stat = internal.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
            return Optional.of(new StoredObject(key, stat.size(), stat.contentType()));
        } catch (ErrorResponseException e) {
            String code = e.errorResponse() == null ? null : e.errorResponse().code();
            if ("NoSuchKey".equals(code) || "NoSuchObject".equals(code) || "NotFound".equals(code)) {
                return Optional.empty();
            }
            throw new ObjectStorageException("HEAD failed for " + bucket, e);
        } catch (MinioException e) {
            throw new ObjectStorageException("HEAD failed for " + bucket, e);
        }
    }

    /**
     * Writes a small server-generated object (e.g. a DPDP export, PRD PRV-3) through the internal endpoint. Never used
     * for candidate uploads, which go straight to storage with presigned POST policies (EVD-1).
     */
    public void put(String bucket, String key, byte[] content, String contentType) {
        try {
            internal.putObject(PutObjectArgs.builder().bucket(bucket).object(key).data(content, content.length)
                    .contentType(contentType).build());
        } catch (MinioException e) {
            throw new ObjectStorageException("PUT failed for " + bucket, e);
        }
    }

    /** Deletes every object under {@code prefix}; returns the number of objects deleted. */
    public int deletePrefix(String bucket, String prefix) {
        try {
            int deleted = 0;
            List<DeleteRequest.Object> batch = new ArrayList<>(DELETE_BATCH);
            for (Result<Item> result : internal.listObjects(ListObjectsArgs.builder()
                    .bucket(bucket).prefix(prefix).recursive(true).build())) {
                batch.add(new DeleteRequest.Object(result.get().objectName()));
                if (batch.size() == DELETE_BATCH) {
                    deleted += removeBatch(bucket, batch);
                    batch = new ArrayList<>(DELETE_BATCH);
                }
            }
            if (!batch.isEmpty()) {
                deleted += removeBatch(bucket, batch);
            }
            return deleted;
        } catch (MinioException e) {
            throw new ObjectStorageException("Prefix delete failed for " + bucket, e);
        }
    }

    private int removeBatch(String bucket, List<DeleteRequest.Object> objects) throws MinioException {
        for (Result<DeleteResult.Error> error : internal.removeObjects(
                RemoveObjectsArgs.builder().bucket(bucket).objects(objects).build())) {
            DeleteResult.Error e = error.get();
            throw new ObjectStorageException("Delete failed for an object in " + bucket + ": " + e.code(), null);
        }
        return objects.size();
    }

    public StorageProperties properties() {
        return props;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
