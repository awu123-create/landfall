package com.landfall.support;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;

/**
 * 真实 PostgreSQL 16 + Redis 7 + MinIO 集成测试基类：按测试 JVM 动态建删空库与临时 S3 桶，
 * Redis 固定隔离在 DB 15，其余连接参数沿用 application.yml 与 .env。
 *
 * <p>数据库与 S3 连接都拒绝非本地回环地址：防误连云端生产实例删数据。全部 {@code *IT} 共享单一 Spring 上下文。
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    protected static final int REDIS_TEST_DATABASE = 15;
    private static final Logger log = LoggerFactory.getLogger(AbstractIntegrationTest.class);
    private static final List<String> LOCAL_HOSTS = List.of("localhost", "127.0.0.1", "::1");
    private static final Properties DOT_ENV = loadDotEnv();
    private static final String POSTGRES_HOST = setting("POSTGRES_HOST", "localhost");
    private static final String POSTGRES_PORT = setting("POSTGRES_PORT", "5432");
    private static final String POSTGRES_USER = setting("POSTGRES_USER", "landfall");
    private static final String POSTGRES_PASSWORD = setting("POSTGRES_PASSWORD", "landfall123");
    private static final String S3_ENDPOINT = setting("S3_ENDPOINT", "http://localhost:9000");
    private static final String S3_REGION = setting("S3_REGION", "us-east-1");
    private static final String S3_ACCESS_KEY = setting("S3_ACCESS_KEY", "landfall");
    private static final String S3_SECRET_KEY = setting("S3_SECRET_KEY", "landfall123");
    private static final String TEST_BUCKET = ensureLocalS3AndCreateTempBucketName();

    private static volatile String tempDatabaseName;

    @Autowired
    protected StringRedisTemplate stringRedisTemplate;

    @Autowired
    private Environment environment;

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        String dbName = ensureTempDatabaseCreated();
        String jdbcUrl = "jdbc:postgresql://" + POSTGRES_HOST + ":" + POSTGRES_PORT + "/" + dbName;
        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.data.redis.database", () -> REDIS_TEST_DATABASE);
        registry.add("landfall.storage.bucket", () -> TEST_BUCKET);
        registry.add("landfall.media.cleanup-enabled", () -> "false");
        registry.add("landfall.ai.audit-compensation-enabled", () -> "false");
    }

    @BeforeEach
    void clearRedisTestDatabase() {
        // Redis 只固定隔离在 DB 15，仍拒绝任何非本地回环地址的 flushDb，防误连生产实例清库。
        String redisHost = environment.getProperty("spring.data.redis.host", "localhost");
        if (!LOCAL_HOSTS.contains(redisHost)) {
            throw new IllegalStateException("Refusing to flush non-local Redis database: " + redisHost);
        }
        stringRedisTemplate.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
    }

    /**
     * 校验 S3 endpoint 必须是本地回环（防误连云端生产桶删数据），并为每个测试 JVM 生成唯一临时桶名。
     */
    private static String ensureLocalS3AndCreateTempBucketName() {
        String host = hostOf(S3_ENDPOINT);
        if (!LOCAL_HOSTS.contains(host)) {
            throw new IllegalStateException("Refusing integration tests against non-local S3 endpoint: " + S3_ENDPOINT);
        }
        String bucket =
                "landfall-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropTempBucket(bucket), "landfall-it-bucket-cleanup"));
        return bucket;
    }

    private static String hostOf(String endpoint) {
        String host = java.net.URI.create(endpoint).getHost();
        if (host == null) {
            throw new IllegalStateException("S3_ENDPOINT is not a valid URI: " + endpoint);
        }
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    private static void dropTempBucket(String bucket) {
        try (S3Client client = S3Client.builder()
                .endpointOverride(java.net.URI.create(S3_ENDPOINT))
                .region(Region.of(S3_REGION))
                .credentialsProvider(
                        StaticCredentialsProvider.create(AwsBasicCredentials.create(S3_ACCESS_KEY, S3_SECRET_KEY)))
                .forcePathStyle(true)
                .build()) {
            List<ObjectIdentifier> objects = new ArrayList<>();
            client.listObjectsV2Paginator(b -> b.bucket(bucket)).forEach(response -> response.contents()
                    .forEach(object -> objects.add(
                            ObjectIdentifier.builder().key(object.key()).build())));
            if (!objects.isEmpty()) {
                client.deleteObjects(DeleteObjectsRequest.builder()
                        .bucket(bucket)
                        .delete(Delete.builder().objects(objects).build())
                        .build());
            }
            client.deleteBucket(DeleteBucketRequest.builder().bucket(bucket).build());
        } catch (RuntimeException ex) {
            log.warn("Failed to drop temporary integration test bucket {}", bucket, ex);
        }
    }

    private static synchronized String ensureTempDatabaseCreated() {
        if (tempDatabaseName != null) {
            return tempDatabaseName;
        }
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String dbName = "landfall_it_" + suffix;
        executeMaintenanceSql("CREATE DATABASE " + dbName);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropTempDatabase(dbName), "landfall-it-db-cleanup"));
        tempDatabaseName = dbName;
        return dbName;
    }

    private static void executeMaintenanceSql(String sql) {
        String adminUrl = "jdbc:postgresql://" + POSTGRES_HOST + ":" + POSTGRES_PORT + "/postgres";
        try (Connection connection = DriverManager.getConnection(adminUrl, POSTGRES_USER, POSTGRES_PASSWORD);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to execute PostgreSQL maintenance SQL: " + sql, ex);
        }
    }

    private static void dropTempDatabase(String dbName) {
        try {
            executeMaintenanceSql("DROP DATABASE IF EXISTS " + dbName + " WITH (FORCE)");
        } catch (RuntimeException ex) {
            log.warn("Failed to drop temporary integration test database {}", dbName, ex);
        }
    }

    private static Properties loadDotEnv() {
        Properties props = new Properties();
        // 与 application.yml 的 spring.config.import 顺序一致：先 ../.env 再 .env，后者覆盖同名键。
        for (Path candidate : List.of(Path.of("../.env"), Path.of(".env"))) {
            if (Files.isRegularFile(candidate)) {
                try (Reader reader = Files.newBufferedReader(candidate, StandardCharsets.UTF_8)) {
                    props.load(reader);
                } catch (java.io.IOException ex) {
                    throw new IllegalStateException("Failed to read " + candidate, ex);
                }
            }
        }
        return props;
    }

    private static String setting(String name, String fallback) {
        String env = System.getenv(name);
        if (env != null && !env.isBlank()) {
            return env;
        }
        String fileVal = DOT_ENV.getProperty(name);
        return (fileVal == null || fileVal.isBlank()) ? fallback : fileVal.trim();
    }

    /** 测试辅助：为直传预签名生成内容的 SHA-256 小写十六进制摘要。 */
    protected static String sha256Hex(byte[] content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * 按外键依赖序物理删除测试用户：先清理用户名下 {@code ON DELETE RESTRICT} 的 {@code posts} 与
     * {@code media_assets}（含在途并发或负例接口创建但未记入 {@code createdPostIds} 的记录），再删除
     * {@code sys_user}（其余关联子表均由 {@code ON DELETE CASCADE / SET NULL} 自动级联）。
     */
    protected static void deleteUsersCascade(JdbcTemplate jdbcTemplate, Collection<UUID> userIds) {
        for (UUID userId : userIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }
}
