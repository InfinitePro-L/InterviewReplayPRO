package com.interviewreplay.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("interview-replay.minio")
public class MinioProperties {
    private String endpoint = "http://127.0.0.1:9000";
    private String bucketName = "interview-replay";
    private String accessKey = "minioadmin";
    private String secretKey = "minioadmin";
    private String region = "us-east-1";
    private Duration signedUrlTtl = Duration.ofMinutes(30);
    private Duration partSignedUrlTtl = Duration.ofMinutes(15);
}
