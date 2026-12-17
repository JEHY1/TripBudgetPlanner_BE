package com.ssafy.planner.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ssafy.planner.external.LocalReceiptImageStorage;
import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.external.S3ReceiptImageStorage;
import com.ssafy.planner.config.ReceiptStorageProperties.ServerSideEncryption;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** `ssafy.receipt.storage.type`으로 구현이 하나만 선택되는지 확인한다. 외부 호출은 없다. */
class ReceiptStorageConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ReceiptStorageConfiguration.class)
            .withPropertyValues("ssafy.receipt.storage-dir=target/receipt-storage-config-test");

    @Test
    void defaultsToLocalStorage() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(ReceiptImageStorage.class);
            assertThat(context.getBean(ReceiptImageStorage.class)).isInstanceOf(LocalReceiptImageStorage.class);
        });
    }

    @Test
    void selectsS3StorageAndBindsCompatibleEndpointSettings() {
        runner.withPropertyValues(
                        "ssafy.receipt.storage.type=s3",
                        "ssafy.receipt.storage.s3.bucket=receipt-images",
                        "ssafy.receipt.storage.s3.region=kr-standard",
                        "ssafy.receipt.storage.s3.endpoint=https://kr.object.ncloudstorage.com",
                        "ssafy.receipt.storage.s3.path-style=true",
                        "ssafy.receipt.storage.s3.server-side-encryption=none")
                .run(context -> {
                    assertThat(context).hasSingleBean(ReceiptImageStorage.class);
                    assertThat(context.getBean(ReceiptImageStorage.class)).isInstanceOf(S3ReceiptImageStorage.class);
                    ReceiptStorageProperties.S3 s3 = context.getBean(ReceiptStorageProperties.class).getS3();
                    assertThat(s3.getRegion()).isEqualTo("kr-standard");
                    assertThat(s3.isPathStyle()).isTrue();
                    assertThat(s3.getServerSideEncryption()).isEqualTo(ServerSideEncryption.NONE);
                });
    }

    @Test
    void bindsKmsEncryptionName() {
        runner.withPropertyValues(
                        "ssafy.receipt.storage.type=s3",
                        "ssafy.receipt.storage.s3.bucket=receipt-images",
                        "ssafy.receipt.storage.s3.server-side-encryption=aws-kms")
                .run(context -> assertThat(context.getBean(ReceiptStorageProperties.class).getS3().getServerSideEncryption())
                        .isEqualTo(ServerSideEncryption.AWS_KMS));
    }

    @Test
    void s3WithoutBucketFailsAtStartup() {
        runner.withPropertyValues("ssafy.receipt.storage.type=s3")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("RECEIPT_S3_BUCKET"));
    }

    @Test
    void unknownTypeFailsAtStartup() {
        runner.withPropertyValues("ssafy.receipt.storage.type=gcs").run(context -> assertThat(context).hasFailed());
    }
}
