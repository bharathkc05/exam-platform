package com.examplatform.support;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.errors.MinioException;
import java.nio.file.Path;
import java.util.List;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import testsupport.TestJwtKeys;

/**
 * Real PostgreSQL 16, Redis 7, Kafka (KRaft) and MinIO for every Spring-backed test (CLAUDE.md §7). The
 * containers are started once per JVM and shared by every integration test, so all tests reuse one Spring
 * context. PostgreSQL is initialised with the same roles script as docker compose, so least-privilege grants
 * are exercised exactly as in production.
 */

public abstract class InfrastructureContainers {

    protected static final String EVIDENCE_BUCKET = "evidence";
    protected static final String REPORTS_BUCKET = "reports";

    private static final Path REPO_ROOT = Path.of(System.getProperty("repo.root", ".."));
    /** The schema owner (Flyway role); tests use it only to simulate tampering the app role cannot do (AUD-2). */
    protected static final String OWNER_PASSWORD = "owner-it-password";
    private static final String APP_PASSWORD = "app-it-password";
    private static final String JWT_PEM = TestJwtKeys.newPem();
    /** Throwaway LiveKit key pair: tests sign webhooks and inspect join tokens with it. */
    protected static final String LIVEKIT_KEY = "it-live-key";
    protected static final String LIVEKIT_SECRET = "it-live-secret-0123456789abcdef0123456789abcdef";

    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:16"))
            .withDatabaseName("exam")
            .withEnv("DB_OWNER_PASSWORD", OWNER_PASSWORD)
            .withEnv("DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TZ", "UTC")
            // Same limit as docker compose; several cached Spring contexts share this server.
            .withCommand("postgres", "-c", "max_connections=200", "-c", "timezone=UTC")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPO_ROOT.resolve("deploy/postgres/init/00-roles.sh"), 0755),
                    "/docker-entrypoint-initdb.d/00-roles.sh");

    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);

    protected static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.0"));

    protected static final MinIOContainer MINIO = new MinIOContainer(DockerImageName
            .parse(new ImageFromDockerfile("examplatform/minio:2025-10-15", false)
                    .withFileFromPath(".", REPO_ROOT.resolve("deploy/minio"))
                    .get())
            .asCompatibleSubstituteFor("minio/minio"));

    static {
        Startables.deepStart(POSTGRES, REDIS, KAFKA, MINIO).join();
        createBuckets();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "exam_app");
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        // Small pools: each cached test context (full app, module tests) keeps its own pool open.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
        registry.add("spring.flyway.user", () -> "exam_owner");
        registry.add("spring.flyway.password", () -> OWNER_PASSWORD);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("app.storage.internal-endpoint", MINIO::getS3URL);
        registry.add("app.storage.public-endpoint", MINIO::getS3URL);
        registry.add("app.storage.access-key", MINIO::getUserName);
        registry.add("app.storage.secret-key", MINIO::getPassword);
        registry.add("app.jwt.signing-key-pem", () -> JWT_PEM);
        registry.add("app.livekit.api-key", () -> LIVEKIT_KEY);
        registry.add("app.livekit.api-secret", () -> LIVEKIT_SECRET);
        registry.add("app.livekit.public-url", () -> "wss://live.test");
        // Scheduled delivery jobs are driven explicitly by the tests that need them.
        registry.add("app.jobs.enabled", () -> "false");
    }

    private static void createBuckets() {
        MinioClient client = MinioClient.builder()
                .endpoint(MINIO.getS3URL())
                .credentials(MINIO.getUserName(), MINIO.getPassword())
                .build();
        try {
            for (String bucket : List.of(EVIDENCE_BUCKET, REPORTS_BUCKET)) {
                if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                    client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                }
            }
        } catch (MinioException e) {
            throw new IllegalStateException("Could not create test buckets", e);
        }
    }
}
