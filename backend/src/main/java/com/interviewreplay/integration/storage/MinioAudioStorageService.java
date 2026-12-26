package com.interviewreplay.integration.storage;

import com.interviewreplay.config.MinioProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedUploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

/**
 * 本地 MinIO 实现（S3 协议），用来替代阿里云 OSS 跑通整条分片直传链路。
 * 通过 interview-replay.storage.type=minio 启用。
 */
@Service
@ConditionalOnProperty(name = "interview-replay.storage.type", havingValue = "minio")
public class MinioAudioStorageService implements AudioStorageService {

    private final MinioProperties properties;
    private S3Client client;
    private S3Presigner presigner;

    public MinioAudioStorageService(MinioProperties properties) {
        this.properties = properties;
    }

    private synchronized void init() {
        if (client != null) {
            return;
        }
        String endpoint = properties.getEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalStateException("interview-replay.minio.endpoint 未配置");
        }
        Region region = Region.of(properties.getRegion() == null || properties.getRegion().isBlank()
                ? "us-east-1" : properties.getRegion());
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.getAccessKey(), properties.getSecretKey()));
        S3Configuration s3Configuration = S3Configuration.builder()
                .pathStyleAccessEnabled(true)
                .build();
        S3Client newClient = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(region)
                .credentialsProvider(credentials)
                .serviceConfiguration(s3Configuration)
                .build();
        S3Presigner newPresigner = S3Presigner.builder()
                .endpointOverride(URI.create(endpoint))
                .region(region)
                .credentialsProvider(credentials)
                .serviceConfiguration(s3Configuration)
                .build();
        ensureBucket(newClient);
        this.client = newClient;
        this.presigner = newPresigner;
    }

    private void ensureBucket(S3Client s3) {
        String bucket = properties.getBucketName();
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException ex) {
            s3.createBucket(b -> b.bucket(bucket));
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                s3.createBucket(b -> b.bucket(bucket));
            } else {
                throw ex;
            }
        }
    }

    private synchronized S3Client client() {
        if (client == null) {
            init();
        }
        return client;
    }

    private synchronized S3Presigner presigner() {
        if (presigner == null) {
            init();
        }
        return presigner;
    }

    @Override
    public void upload(String objectKey, InputStream inputStream, long contentLength, String contentType) {
        PutObjectRequest.Builder builder = PutObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(objectKey);
        if (contentType != null && !contentType.isBlank()) {
            builder.contentType(contentType);
        }
        client().putObject(builder.build(), RequestBody.fromInputStream(inputStream, contentLength));
    }

    @Override
    public Path downloadToTempFile(String objectKey, String suffix) {
        Path file;
        try {
            file = Files.createTempFile("interview-download-", suffix);
        } catch (IOException ex) {
            throw new UncheckedIOException("MinIO 临时文件创建失败", ex);
        }
        boolean complete = false;
        try {
            try (ResponseInputStream<GetObjectResponse> object = client().getObject(
                    GetObjectRequest.builder()
                            .bucket(properties.getBucketName())
                            .key(objectKey)
                            .build());
                 OutputStream output = Files.newOutputStream(file)) {
                object.transferTo(output);
            }
            complete = true;
            return file;
        } catch (IOException ex) {
            throw new UncheckedIOException("MinIO 临时文件下载失败", ex);
        } finally {
            if (!complete) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    @Override
    public PresignedUrlResult generatePresignedUrl(String objectKey, Duration ttl) {
        Duration lifetime = ttl == null ? properties.getSignedUrlTtl() : ttl;
        if (lifetime == null) {
            lifetime = Duration.ofMinutes(30);
        }
        if (lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("签名有效期必须大于零");
        }
        Instant expires = Instant.now().plus(lifetime).truncatedTo(ChronoUnit.SECONDS);
        PresignedGetObjectRequest presigned = presigner().presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(lifetime)
                .getObjectRequest(GetObjectRequest.builder()
                        .bucket(properties.getBucketName())
                        .key(objectKey)
                        .build())
                .build());
        return new PresignedUrlResult(presigned.url().toExternalForm(), expires.atOffset(ZoneOffset.UTC));
    }

    @Override
    public void deleteIfExists(String objectKey) {
        try {
            client().deleteObject(DeleteObjectRequest.builder()
                    .bucket(properties.getBucketName())
                    .key(objectKey)
                    .build());
        } catch (S3Exception ex) {
            if (!StorageErrors.isNoSuchKey(ex)) {
                throw ex;
            }
        }
    }

    @Override
    public String initiateMultipartUpload(String objectKey, String contentType) {
        CreateMultipartUploadRequest.Builder builder = CreateMultipartUploadRequest.builder()
                .bucket(properties.getBucketName())
                .key(objectKey);
        if (contentType != null && !contentType.isBlank()) {
            builder.contentType(contentType);
        }
        return client().createMultipartUpload(builder.build()).uploadId();
    }

    @Override
    public PresignedUrlResult generatePresignedPartUploadUrl(
            String objectKey, String uploadId, int partNumber, Duration ttl) {
        if (partNumber <= 0) {
            throw new IllegalArgumentException("分片编号必须大于零");
        }
        Duration lifetime = ttl == null ? properties.getPartSignedUrlTtl() : ttl;
        if (lifetime == null) {
            lifetime = Duration.ofMinutes(15);
        }
        if (lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("签名有效期必须大于零");
        }
        Instant expires = Instant.now().plus(lifetime).truncatedTo(ChronoUnit.SECONDS);
        UploadPartRequest uploadPartRequest = UploadPartRequest.builder()
                .bucket(properties.getBucketName())
                .key(objectKey)
                .uploadId(uploadId)
                .partNumber(partNumber)
                .build();
        PresignedUploadPartRequest presigned = presigner().presignUploadPart(UploadPartPresignRequest.builder()
                .signatureDuration(lifetime)
                .uploadPartRequest(uploadPartRequest)
                .build());
        return new PresignedUrlResult(presigned.url().toExternalForm(), expires.atOffset(ZoneOffset.UTC));
    }

    @Override
    public List<UploadedPartInfo> listUploadedParts(String objectKey, String uploadId) {
        List<UploadedPartInfo> parts = new ArrayList<>();
        Integer marker = null;
        while (true) {
            ListPartsRequest.Builder builder = ListPartsRequest.builder()
                    .bucket(properties.getBucketName())
                    .key(objectKey)
                    .uploadId(uploadId);
            if (marker != null) {
                builder.partNumberMarker(marker);
            }
            ListPartsResponse response = client().listParts(builder.build());
            if (response.parts() != null) {
                for (Part part : response.parts()) {
                    parts.add(new UploadedPartInfo(
                            part.partNumber(),
                            part.size() == null ? 0L : part.size(),
                            stripQuotes(part.eTag())));
                }
            }
            if (!Boolean.TRUE.equals(response.isTruncated())) {
                break;
            }
            Integer next = response.nextPartNumberMarker();
            if (next == null || next.equals(marker)) {
                break;
            }
            marker = next;
        }
        return parts;
    }

    @Override
    public void completeMultipartUpload(String objectKey, String uploadId, List<UploadedPartInfo> parts) {
        List<CompletedPart> completedParts = parts.stream()
                .sorted(Comparator.comparingInt(UploadedPartInfo::partNumber))
                .map(part -> CompletedPart.builder()
                        .partNumber(part.partNumber())
                        .eTag(stripQuotes(part.eTag()))
                        .build())
                .toList();
        client().completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                .bucket(properties.getBucketName())
                .key(objectKey)
                .uploadId(uploadId)
                .multipartUpload(CompletedMultipartUpload.builder().parts(completedParts).build())
                .build());
    }

    @Override
    public void abortMultipartUpload(String objectKey, String uploadId) {
        try {
            client().abortMultipartUpload(AbortMultipartUploadRequest.builder()
                    .bucket(properties.getBucketName())
                    .key(objectKey)
                    .uploadId(uploadId)
                    .build());
        } catch (S3Exception ex) {
            if (!StorageErrors.isNoSuchUpload(ex)) {
                throw ex;
            }
        }
    }

    @Override
    public boolean doesObjectExist(String objectKey) {
        try {
            client().headObject(HeadObjectRequest.builder()
                    .bucket(properties.getBucketName())
                    .key(objectKey)
                    .build());
            return true;
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                return false;
            }
            throw ex;
        }
    }

    @Override
    public void copyObject(String sourceKey, String destinationKey) {
        client().copyObject(CopyObjectRequest.builder()
                .sourceBucket(properties.getBucketName())
                .sourceKey(sourceKey)
                .destinationBucket(properties.getBucketName())
                .destinationKey(destinationKey)
                .build());
    }

    private static String stripQuotes(String eTag) {
        if (eTag == null) {
            return null;
        }
        return eTag.replace("\"", "");
    }

    @PreDestroy
    synchronized void close() {
        if (client != null) {
            client.close();
            client = null;
        }
        if (presigner != null) {
            presigner.close();
            presigner = null;
        }
    }
}
