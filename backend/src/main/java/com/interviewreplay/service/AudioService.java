package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class AudioService {
    private static final Logger log = LoggerFactory.getLogger(AudioService.class);
    public static final long MAX_AUDIO_FILE_SIZE = 200L * 1024 * 1024;
    public static final Duration DEFAULT_SIGNED_URL_TTL = Duration.ofMinutes(30);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("mp3", "m4a", "wav", "aac", "flac", "ogg");

    private final InterviewService interviewService;
    private final InterviewRecordMapper interviewRecordMapper;
    private final AudioStorageService audioStorageService;
    private final AnalysisDispatcher analysisDispatcher;
    private final OssProperties ossProperties;
    private final AnalysisJobMapper analysisJobMapper;
    private final AudioUploadSessionMapper sessionMapper;
    private final TransactionTemplate transactionTemplate;

    public AudioService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            AudioStorageService audioStorageService,
            AnalysisDispatcher analysisDispatcher,
            OssProperties ossProperties) {
        this(interviewService, interviewRecordMapper, audioStorageService, analysisDispatcher,
                ossProperties, null, null, null);
    }

    @Autowired
    public AudioService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            AudioStorageService audioStorageService,
            AnalysisDispatcher analysisDispatcher,
            OssProperties ossProperties,
            AnalysisJobMapper analysisJobMapper,
            AudioUploadSessionMapper sessionMapper,
            PlatformTransactionManager transactionManager) {
        this.interviewService = interviewService;
        this.interviewRecordMapper = interviewRecordMapper;
        this.audioStorageService = audioStorageService;
        this.analysisDispatcher = analysisDispatcher;
        this.ossProperties = ossProperties;
        this.analysisJobMapper = analysisJobMapper;
        this.sessionMapper = sessionMapper;
        this.transactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }

    public JobAccepted uploadAudio(Long interviewId, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_AUDIO_FILE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String extension = extractAndValidateExtension(file.getOriginalFilename());

        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        if ((record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING)
                || hasText(record.getOriginalAudioKey())) {
            throw new BusinessException(ErrorCode.INVALID_STATE);
        }

        String objectKey = buildOriginalObjectKey(interviewId, extension);
        String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";

        try (InputStream inputStream = file.getInputStream()) {
            audioStorageService.upload(objectKey, inputStream, file.getSize(), contentType);
        } catch (IOException ex) {
            safeDeleteObjectIfExists(objectKey);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        } catch (RuntimeException ex) {
            safeDeleteObjectIfExists(objectKey);
            throw ex;
        }

        int updated;
        try {
            updated = interviewRecordMapper.update(
                    null,
                    Wrappers.<InterviewRecord>lambdaUpdate()
                            .eq(InterviewRecord::getId, interviewId)
                            .eq(InterviewRecord::getDeleted, false)
                            .eq(InterviewRecord::getAnalysisStatus, AnalysisStatus.PENDING)
                            .isNull(InterviewRecord::getOriginalAudioKey)
                            .set(InterviewRecord::getOriginalAudioKey, objectKey)
                            .set(InterviewRecord::getNormalizedAudioKey, null)
                            .set(InterviewRecord::getAudioDurationMs, null)
                            .set(InterviewRecord::getAudioFileSize, file.getSize())
                            .set(InterviewRecord::getAudioMd5, null)
                            .set(InterviewRecord::getLastErrorMessage, null));
        } catch (RuntimeException ex) {
            cleanupAfterAmbiguousBindFailure(interviewId, objectKey);
            throw ex;
        }
        if (updated == 0) {
            audioStorageService.deleteIfExists(objectKey);
            throw new BusinessException(ErrorCode.INVALID_STATE);
        }

        try {
            Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
            return new JobAccepted(jobId, AnalysisStatus.TRANSCODING);
        } catch (BusinessException ex) {
            if (ex.getErrorCode() == ErrorCode.INVALID_STATE) {
                InterviewRecord latest = interviewRecordMapper.selectById(interviewId);
                if (latest != null
                        && !Boolean.TRUE.equals(latest.getDeleted())
                        && objectKey.equals(latest.getOriginalAudioKey())
                        && latest.getAnalysisStatus() != null
                        && latest.getAnalysisStatus() != AnalysisStatus.PENDING) {
                    Long existingJobId = findLatestJobId(interviewId);
                    if (existingJobId != null) {
                        log.info("StageOne already dispatched concurrently (jobId={}) for interviewId={} after legacy upload {}",
                                existingJobId, interviewId, objectKey);
                        return new JobAccepted(existingJobId, latest.getAnalysisStatus());
                    }
                    log.warn("StageOne state transitioned for interviewId={} after legacy upload {}, "
                            + "but no jobId could be confirmed; propagating INVALID_STATE",
                            interviewId, objectKey);
                }
            }
            throw ex;
        }
    }

    private Long findLatestJobId(Long interviewId) {
        if (analysisJobMapper == null) {
            return null;
        }
        AnalysisJob latestJob = analysisJobMapper.selectOne(
                Wrappers.<AnalysisJob>lambdaQuery()
                        .eq(AnalysisJob::getInterviewId, interviewId)
                        .orderByDesc(AnalysisJob::getId)
                        .last("LIMIT 1"));
        return latestJob != null ? latestJob.getId() : null;
    }

    /**
     * B2: Never delete an OSS object on an ambiguous DB update error based on a plain SELECT returning null,
     * because the original UPDATE might still be in flight and commit afterwards (creating a dangling reference).
     * Only delete when a locked current-read proves the original conditional UPDATE can NEVER succeed
     * (interview deleted, already bound to a DIFFERENT key, or no longer PENDING).
     */
    private void cleanupAfterAmbiguousBindFailure(Long interviewId, String objectKey) {
        if (transactionTemplate == null || sessionMapper == null) {
            log.error("Ambiguous DB bind failure for interviewId={}, objectKey={} without locking support; "
                    + "skipped blind OSS delete to avoid dangling reference",
                    interviewId, objectKey);
            return;
        }
        try {
            Boolean safeToDelete = transactionTemplate.execute(txStatus -> {
                InterviewRecord locked = sessionMapper.lockInterviewRecordForUpdate(interviewId);
                if (locked == null || Boolean.TRUE.equals(locked.getDeleted())) {
                    return true;
                }
                if (objectKey.equals(locked.getOriginalAudioKey())) {
                    return false;
                }
                if (hasText(locked.getOriginalAudioKey())
                        || (locked.getAnalysisStatus() != null && locked.getAnalysisStatus() != AnalysisStatus.PENDING)) {
                    return true;
                }
                // Still PENDING + original_audio_key IS NULL: original UPDATE may still be in flight. Stay conservative.
                return false;
            });
            if (Boolean.TRUE.equals(safeToDelete)) {
                safeDeleteObjectIfExists(objectKey);
            } else {
                log.warn("Ambiguous DB bind failure for interviewId={}, objectKey={}: ownership not ruled out; "
                        + "kept OSS object to avoid dangling reference",
                        interviewId, objectKey);
            }
        } catch (RuntimeException probeEx) {
            log.error("Failed to lock interviewId={} for bind ownership check (objectKey={}); "
                    + "skipped blind OSS delete to avoid dangling reference: {}",
                    interviewId, objectKey, probeEx.getMessage());
        }
    }

    private void safeDeleteObjectIfExists(String objectKey) {
        try {
            audioStorageService.deleteIfExists(objectKey);
        } catch (RuntimeException ex) {
            log.warn("Best-effort deleteIfExists failed for objectKey={}: {}", objectKey, ex.getMessage());
        }
    }

    public PresignedUrlResult getAudioUrl(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        String audioKey = hasText(record.getNormalizedAudioKey())
                ? record.getNormalizedAudioKey()
                : record.getOriginalAudioKey();
        if (!hasText(audioKey)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        Duration ttl = ossProperties != null && ossProperties.getSignedUrlTtl() != null
                ? ossProperties.getSignedUrlTtl()
                : DEFAULT_SIGNED_URL_TTL;
        return audioStorageService.generatePresignedUrl(audioKey, ttl);
    }

    private String extractAndValidateExtension(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        int dotIndex = originalFilename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == originalFilename.length() - 1) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String ext = originalFilename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        return ext;
    }

    private String buildOriginalObjectKey(Long interviewId, String extension) {
        return "interviews/" + interviewId + "/original/" + UUID.randomUUID() + "." + extension;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
