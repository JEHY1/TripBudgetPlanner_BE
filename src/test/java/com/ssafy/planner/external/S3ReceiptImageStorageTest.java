package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.adobe.testing.s3mock.junit5.S3MockExtension;
import com.ssafy.planner.config.ReceiptStorageConfiguration;
import com.ssafy.planner.config.ReceiptStorageProperties;
import com.ssafy.planner.config.ReceiptStorageProperties.ServerSideEncryption;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

/**
 * 인프로세스 S3 호환 목(Adobe S3Mock)으로 S3 구현을 검증한다. 실제 AWS는 호출하지 않는다.
 * 클라이언트는 운영과 같은 경로(endpoint override + 기본 자격 증명 체인)로 만든다.
 */
class S3ReceiptImageStorageTest {
    private static final String BUCKET = "receipt-images-test";
    private static final String REGION = "ap-northeast-2";

    /*
     * S3Mock은 같은 JVM에서 별도 Spring Boot 컨텍스트로 뜬다. 이 프로젝트의 application.properties가
     * 클래스패스에서 S3Mock 기본 설정 파일을 가리므로, 우리 설정을 읽지 않게 하고 필요한 값만 직접 준다.
     * 같은 클래스패스의 DB·JPA·Flyway·Security 자동 구성도 목 컨텍스트에서는 끈다(DB 접속 없음).
     */
    @RegisterExtension
    static final S3MockExtension S3_MOCK = S3MockExtension.builder()
            .silent()
            .withProperty("spring.config.name", "s3mock-receipt-storage-test")
            .withProperty("com.adobe.testing.s3mock.httpPort", "0")
            .withProperty("com.adobe.testing.s3mock.max-payload-size", "11MB")
            .withProperty("spring.main.lazy-initialization", "true")
            .withProperty("spring.jmx.enabled", "false")
            .withProperty("management.otlp.metrics.export.enabled", "false")
            .withProperty("springdoc.api-docs.enabled", "false")
            .withProperty("springdoc.swagger-ui.enabled", "false")
            .withProperty("spring.autoconfigure.exclude", String.join(",",
                    "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                    "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
                    "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration"))
            .withProperty("management.endpoints.access.default", "none")
            .withSecureConnection(false)
            .withRegion(REGION)
            .withInitialBuckets(BUCKET)
            .build();

    private static String previousAccessKey;
    private static String previousSecretKey;

    private S3Client client;
    private S3ReceiptImageStorage storage;

    @BeforeAll
    static void useDummyCredentialsFromDefaultChain() {
        // 기본 자격 증명 체인의 첫 단계(JVM 시스템 속성)에 목 전용 더미 값을 넣는다.
        previousAccessKey = System.setProperty("aws.accessKeyId", "test-access-key");
        previousSecretKey = System.setProperty("aws.secretAccessKey", "test-secret-key");
    }

    @AfterAll
    static void restoreCredentials() {
        restore("aws.accessKeyId", previousAccessKey);
        restore("aws.secretAccessKey", previousSecretKey);
    }

    @BeforeEach
    void setUp() {
        ReceiptStorageProperties.S3 settings = new ReceiptStorageProperties().getS3();
        settings.setBucket(BUCKET);
        settings.setRegion(REGION);
        settings.setEndpoint(S3_MOCK.getServiceEndpoint());
        settings.setPathStyle(true);
        client = ReceiptStorageConfiguration.createClient(settings);
        storage = new S3ReceiptImageStorage(client, BUCKET, ServerSideEncryption.AES256);
    }

    @AfterEach
    void tearDown() {
        storage.close();
    }

    @Test
    void storesReadsAndDeletesObject() {
        String key = "receipts/11111111-2222-3333-4444-555555555555.png";
        byte[] content = "png-bytes".getBytes(StandardCharsets.UTF_8);

        storage.store(key, content);

        Optional<byte[]> read = storage.read(key);
        assertTrue(read.isPresent());
        assertArrayEquals(content, read.get());

        storage.delete(key);
        assertFalse(storage.read(key).isPresent());
    }

    @Test
    void uploadRequestsServerSideEncryption() {
        String key = "receipts/sse-check.jpg";
        storage.store(key, new byte[] {1, 2, 3});

        HeadObjectResponse head = client.headObject(builder -> builder.bucket(BUCKET).key(key));
        assertEquals(software.amazon.awssdk.services.s3.model.ServerSideEncryption.AES256, head.serverSideEncryption());
        assertEquals(3L, head.contentLength());
    }

    @Test
    void overwritesSameKey() {
        String key = "receipts/overwrite.webp";
        storage.store(key, new byte[] {1});
        storage.store(key, new byte[] {2, 2});

        assertArrayEquals(new byte[] {2, 2}, storage.read(key).orElseThrow());
    }

    @Test
    void missingObjectReadsEmptyAndDeleteSucceeds() {
        String key = "receipts/does-not-exist.png";

        assertFalse(storage.read(key).isPresent());
        storage.delete(key);
        storage.delete(key);
    }

    @Test
    void missingBucketIsReportedWithoutLeakingNames() {
        S3ReceiptImageStorage wrongBucket = new S3ReceiptImageStorage(client, "no-such-bucket", ServerSideEncryption.NONE);

        ReceiptImageStorageException exception =
                assertThrows(ReceiptImageStorageException.class, () -> wrongBucket.store("receipts/a.png", new byte[] {1}));
        assertFalse(exception.getMessage().contains("no-such-bucket"));
        assertFalse(exception.getMessage().contains("receipts/a.png"));
        assertInstanceOf(software.amazon.awssdk.core.exception.SdkException.class, exception.getCause());
    }

    private static void restore(String name, String previous) {
        if (previous == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, previous);
        }
    }
}
