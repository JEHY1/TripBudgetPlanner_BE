package com.ssafy.planner.external;

import com.ssafy.planner.config.ReceiptStorageProperties.ServerSideEncryption;
import java.util.Optional;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * AWS SDK v2 기반 S3 호환 저장소(AWS S3, NCP Object Storage 등). 비공개 버킷에 서버 자격 증명으로만 접근하고
 * 공개 URL·서명 URL을 만들지 않는다(계약 5.2: 서버가 owner 확인 뒤 스트리밍).
 * 예외 메시지에는 버킷 이름과 키를 넣지 않는다.
 */
public class S3ReceiptImageStorage implements ReceiptImageStorage, AutoCloseable {
    private static final String CONTENT_TYPE = "application/octet-stream";

    private final S3Client client;
    private final String bucket;
    private final ServerSideEncryption serverSideEncryption;

    public S3ReceiptImageStorage(S3Client client, String bucket, ServerSideEncryption serverSideEncryption) {
        this.client = client;
        this.bucket = bucket;
        this.serverSideEncryption = serverSideEncryption;
    }

    @Override
    public void store(String storageKey, byte[] content) {
        PutObjectRequest.Builder request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(storageKey)
                .contentType(CONTENT_TYPE)
                .contentLength((long) content.length);
        switch (serverSideEncryption) {
            case AES256 -> request.serverSideEncryption(software.amazon.awssdk.services.s3.model.ServerSideEncryption.AES256);
            case AWS_KMS -> request.serverSideEncryption(software.amazon.awssdk.services.s3.model.ServerSideEncryption.AWS_KMS);
            case NONE -> {
                // 버킷 기본 암호화에 맡긴다.
            }
        }
        try {
            client.putObject(request.build(), RequestBody.fromBytes(content));
        } catch (SdkException exception) {
            throw new ReceiptImageStorageException("Receipt image could not be stored.", exception);
        }
    }

    @Override
    public Optional<byte[]> read(String storageKey) {
        try {
            return Optional.of(client.getObjectAsBytes(builder -> builder.bucket(bucket).key(storageKey)).asByteArray());
        } catch (NoSuchKeyException exception) {
            return Optional.empty();
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                return Optional.empty();
            }
            throw new ReceiptImageStorageException("Receipt image could not be read.", exception);
        } catch (SdkException exception) {
            throw new ReceiptImageStorageException("Receipt image could not be read.", exception);
        }
    }

    @Override
    public void delete(String storageKey) {
        try {
            // S3 DeleteObject는 키가 없어도 성공(204)한다.
            client.deleteObject(builder -> builder.bucket(bucket).key(storageKey));
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                return;
            }
            throw new ReceiptImageStorageException("Receipt image could not be deleted.", exception);
        } catch (SdkException exception) {
            throw new ReceiptImageStorageException("Receipt image could not be deleted.", exception);
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
