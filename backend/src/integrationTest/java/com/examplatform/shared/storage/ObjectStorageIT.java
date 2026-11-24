package com.examplatform.shared.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.IntegrationTestSupport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import testsupport.MutableClock;

/** PRD EVD-1, AD-13: uploads are POST policies enforced by the storage server, never proxied by the app. */
class ObjectStorageIT extends IntegrationTestSupport {

    private static final long MAX_BYTES = 512_000;
    private static final Duration TTL = Duration.ofSeconds(60);
    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired ObjectStorage storage;
    @Autowired StorageProperties props;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;

    @Test
    @DisplayName("EVD-1: a JPEG within the size limit uploads directly and is HEAD-verifiable")
    void uploadWithinPolicy() throws Exception {
        String key = newKey();
        PresignedPost post = storage.presignPost(EVIDENCE_BUCKET, key, "image/jpeg", MAX_BYTES, TTL);

        assertThat(upload(post, post.formFields(), jpeg(1_000))).isEqualTo(204);

        assertThat(storage.head(EVIDENCE_BUCKET, key)).hasValueSatisfying(o -> {
            assertThat(o.sizeBytes()).isEqualTo(1_000);
            assertThat(o.contentType()).isEqualTo("image/jpeg");
        });
    }

    @Test
    @DisplayName("EVD-1: the storage server rejects uploads above content-length-range")
    void rejectsOversize() throws Exception {
        String key = newKey();
        PresignedPost post = storage.presignPost(EVIDENCE_BUCKET, key, "image/jpeg", MAX_BYTES, TTL);

        assertThat(upload(post, post.formFields(), jpeg((int) MAX_BYTES + 1))).isBetween(400, 499);
        assertThat(storage.head(EVIDENCE_BUCKET, key)).isEmpty();
    }

    @Test
    @DisplayName("EVD-1: the storage server rejects a different Content-Type or object key")
    void rejectsTamperedFields() throws Exception {
        String key = newKey();
        PresignedPost post = storage.presignPost(EVIDENCE_BUCKET, key, "image/jpeg", MAX_BYTES, TTL);

        Map<String, String> wrongType = new LinkedHashMap<>(post.formFields());
        wrongType.put("Content-Type", "image/png");
        assertThat(upload(post, wrongType, jpeg(100))).isEqualTo(403);

        Map<String, String> wrongKey = new LinkedHashMap<>(post.formFields());
        wrongKey.put("key", "evidence/other/" + UUID.randomUUID() + ".jpg");
        assertThat(upload(post, wrongKey, jpeg(100))).isEqualTo(403);
    }

    @Test
    @DisplayName("EVD-1: an expired policy is rejected")
    void rejectsExpiredPolicy() throws Exception {
        ObjectStorage pastStorage = new ObjectStorage(props,
                new MutableClock(clock.instant().minus(Duration.ofMinutes(5))));
        PresignedPost post = pastStorage.presignPost(EVIDENCE_BUCKET, newKey(), "image/jpeg", MAX_BYTES, TTL);

        assertThat(upload(post, post.formFields(), jpeg(100))).isEqualTo(403);
    }

    @Test
    @DisplayName("EVD-3: presigned GET downloads the object; HEAD of a missing key is empty")
    void presignedGet() throws Exception {
        String key = newKey();
        PresignedPost post = storage.presignPost(EVIDENCE_BUCKET, key, "image/jpeg", MAX_BYTES, TTL);
        byte[] body = jpeg(321);
        upload(post, post.formFields(), body);

        String url = storage.presignGet(EVIDENCE_BUCKET, key, Duration.ofMinutes(5));
        HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(body);
        assertThat(storage.head(EVIDENCE_BUCKET, "evidence/missing/" + UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("PRV-2: deleting an exam prefix removes all of its evidence")
    void deletePrefix() throws Exception {
        String prefix = "evidence/" + ids.next() + "/";
        for (int i = 0; i < 3; i++) {
            String key = prefix + ids.next() + ".jpg";
            PresignedPost post = storage.presignPost(EVIDENCE_BUCKET, key, "image/jpeg", MAX_BYTES, TTL);
            upload(post, post.formFields(), jpeg(10));
        }
        assertThat(storage.deletePrefix(EVIDENCE_BUCKET, prefix)).isEqualTo(3);
        assertThat(storage.deletePrefix(EVIDENCE_BUCKET, prefix)).isZero();
    }

    private String newKey() {
        return "evidence/" + ids.next() + "/" + ids.next() + "/" + ids.next() + ".jpg";
    }

    private int upload(PresignedPost post, Map<String, String> fields, byte[] file)
            throws IOException, InterruptedException {
        String boundary = "----it" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field.getKey()
                    + "\"\r\n\r\n" + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.jpg\"\r\n"
                + "Content-Type: " + fields.get("Content-Type") + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(file);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder(URI.create(post.url()))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static byte[] jpeg(int size) {
        byte[] bytes = new byte[size];
        Arrays.fill(bytes, (byte) 0x5A);
        if (size >= 2) {
            bytes[0] = (byte) 0xFF;
            bytes[1] = (byte) 0xD8;
        }
        return bytes;
    }
}
