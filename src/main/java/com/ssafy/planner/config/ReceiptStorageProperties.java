package com.ssafy.planner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 영수증 원본 이미지 저장소 설정. `type`으로 구현을 고른다(기본 local).
 * 자격 증명은 여기에 두지 않고 AWS 기본 자격 증명 체인(환경변수, IAM 역할 등)으로만 받는다.
 */
@ConfigurationProperties(prefix = "ssafy.receipt.storage")
public class ReceiptStorageProperties {
    public enum Type {
        LOCAL,
        S3
    }

    /** 서버 측 암호화 방식. 버킷 기본 암호화만 쓰거나 호환 저장소가 헤더를 지원하지 않으면 NONE. */
    public enum ServerSideEncryption {
        AES256,
        AWS_KMS,
        NONE
    }

    private Type type = Type.LOCAL;
    private final S3 s3 = new S3();

    public Type getType() {
        return type;
    }

    public void setType(Type type) {
        this.type = type;
    }

    public S3 getS3() {
        return s3;
    }

    public static class S3 {
        private String bucket = "";
        private String region = "ap-northeast-2";
        /** 비우면 AWS 기본 엔드포인트. NCP 등 S3 호환 저장소는 엔드포인트 URL을 넣는다. */
        private String endpoint = "";
        private boolean pathStyle = false;
        private ServerSideEncryption serverSideEncryption = ServerSideEncryption.AES256;

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket;
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public boolean isPathStyle() {
            return pathStyle;
        }

        public void setPathStyle(boolean pathStyle) {
            this.pathStyle = pathStyle;
        }

        public ServerSideEncryption getServerSideEncryption() {
            return serverSideEncryption;
        }

        public void setServerSideEncryption(ServerSideEncryption serverSideEncryption) {
            this.serverSideEncryption = serverSideEncryption;
        }
    }
}
