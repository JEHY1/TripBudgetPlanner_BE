package com.ssafy.planner.config;

import com.ssafy.planner.external.LocalReceiptImageStorage;
import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.external.S3ReceiptImageStorage;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/** `ssafy.receipt.storage.type` 값(local|s3)으로 영수증 이미지 저장소 구현을 하나 고른다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReceiptStorageProperties.class)
public class ReceiptStorageConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceiptStorageConfiguration.class);

    @Bean
    ReceiptImageStorage receiptImageStorage(
            ReceiptStorageProperties properties, @Value("${ssafy.receipt.storage-dir}") String storageDir) {
        return switch (properties.getType()) {
            case LOCAL -> {
                LOGGER.info("Receipt image storage: local file system");
                yield new LocalReceiptImageStorage(storageDir);
            }
            case S3 -> {
                ReceiptStorageProperties.S3 s3 = properties.getS3();
                if (s3.getBucket() == null || s3.getBucket().isBlank()) {
                    throw new IllegalStateException(
                            "ssafy.receipt.storage.s3.bucket(RECEIPT_S3_BUCKET) is required when storage type is s3.");
                }
                LOGGER.info("Receipt image storage: S3 compatible (region {}, custom endpoint: {})",
                        s3.getRegion(), hasText(s3.getEndpoint()));
                yield new S3ReceiptImageStorage(createClient(s3), s3.getBucket(), s3.getServerSideEncryption());
            }
        };
    }

    /** 자격 증명은 기본 체인(환경변수 AWS_ACCESS_KEY_ID 등, 프로필, IAM 역할)에서만 읽는다. */
    public static S3Client createClient(ReceiptStorageProperties.S3 s3) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(s3.getRegion()))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .forcePathStyle(s3.isPathStyle());
        if (hasText(s3.getEndpoint())) {
            builder.endpointOverride(URI.create(s3.getEndpoint().trim()));
        }
        return builder.build();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
