package com.interviewreplay.service;

import com.aliyun.oss.OSSException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.CleanupStatus;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.GradInterviewExt;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.JobInterviewExt;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.GradInterviewExtMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.JobInterviewExtMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InterviewCleanupService {
    private static final Logger log = LoggerFactory.getLogger(InterviewCleanupService.class);
    private static final Duration FALLBACK_COMPLETING_TIMEOUT = Duration.ofMinutes(2);

    private final InterviewRecordMapper interviewRecordMapper;
    private final AnalysisJobMapper analysisJobMapper;
    private final TranscriptSegmentMapper transcriptSegmentMapper;
    private final InterviewQaMapper interviewQaMapper;
    private final InterviewSummaryMapper interviewSummaryMapper;
    private final JobInterviewExtMapper jobInterviewExtMapper;
    private final GradInterviewExtMapper gradInterviewExtMapper;
    private final AudioUploadSessionMapper audioUploadSessionMapper;
    private final AudioStorageService audioStorageService;
    private final ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider;

    public InterviewCleanupService(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            AudioStorageService audioStorageService) {
        this(interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper,
                interviewQaMapper, null, null, null, null, audioStorageService, null);
    }

    public InterviewCleanupService(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper,
            AudioStorageService audioStorageService) {
        this(interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper,
                interviewQaMapper, interviewSummaryMapper, null, null, null, audioStorageService, null);
    }

    public InterviewCleanupService(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper,
            JobInterviewExtMapper jobInterviewExtMapper,
            GradInterviewExtMapper gradInterviewExtMapper,
            AudioStorageService audioStorageService) {
        this(interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper,
                interviewQaMapper, interviewSummaryMapper, jobInterviewExtMapper,
                gradInterviewExtMapper, null, audioStorageService, null);
    }

    @Autowired
    public InterviewCleanupService(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper,
            JobInterviewExtMapper jobInterviewExtMapper,
            GradInterviewExtMapper gradInterviewExtMapper,
            AudioUploadSessionMapper audioUploadSessionMapper,
            AudioStorageService audioStorageService,
            ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider) {
        this.interviewRecordMapper = interviewRecordMapper;
        this.analysisJobMapper = analysisJobMapper;
        this.transcriptSegmentMapper = transcriptSegmentMapper;
        this.interviewQaMapper = interviewQaMapper;
        this.interviewSummaryMapper = interviewSummaryMapper;
        this.jobInterviewExtMapper = jobInterviewExtMapper;
        this.gradInterviewExtMapper = gradInterviewExtMapper;
        this.audioUploadSessionMapper = audioUploadSessionMapper;
        this.audioStorageService = audioStorageService;
        this.multipartUploadServiceProvider = multipartUploadServiceProvider;
    }

    /**
     * Marks the interview as deleted, sets cleanup status to PENDING, and cancels in-flight jobs
     * within a single transaction so in-flight pipeline stages stop writing back immediately.
     * Locks the parent interview_record row FOR UPDATE first to obtain the latest audio key snapshot
     * and enforce global parent-first lock ordering (interview_record -> analysis_job).
     */
    @Transactional
    public InterviewRecord markDeletedAndCancelJobs(Long interviewId) {
        InterviewRecord record = interviewRecordMapper.selectActiveByIdForUpdate(interviewId);
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<InterviewRecord> markDeletedUpdate = Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getDeleted, true)
                .set(InterviewRecord::getCleanupStatus, CleanupStatus.PENDING)
                .set(InterviewRecord::getDeletedAt, now);
        int updated = interviewRecordMapper.update(null, markDeletedUpdate);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        LambdaUpdateWrapper<AnalysisJob> cancelJobsUpdate = Wrappers.<AnalysisJob>lambdaUpdate()
                .eq(AnalysisJob::getInterviewId, interviewId)
                .in(AnalysisJob::getStatus, List.of(JobStatus.QUEUED, JobStatus.RUNNING))
                .set(AnalysisJob::getStatus, JobStatus.CANCELLED)
                .set(AnalysisJob::getFinishedAt, now);
        analysisJobMapper.update(null, cancelJobsUpdate);

        record.setDeleted(true);
        record.setCleanupStatus(CleanupStatus.PENDING);
        record.setDeletedAt(now);
        return record;
    }

    /**
     * Physically deletes transcript segments, QA records, and OSS audio objects for a deleted
     * interview. Marks cleanup_status as COMPLETED on success or FAILED for later retry.
     */
    public boolean cleanupDeletedInterview(InterviewRecord record) {
        if (record == null || record.getId() == null) {
            return false;
        }
        Long interviewId = record.getId();
        try {
            transcriptSegmentMapper.delete(
                    Wrappers.<TranscriptSegment>lambdaQuery()
                            .eq(TranscriptSegment::getInterviewId, interviewId));
            interviewQaMapper.delete(
                    Wrappers.<InterviewQa>lambdaQuery()
                            .eq(InterviewQa::getInterviewId, interviewId));
            if (interviewSummaryMapper != null) {
                interviewSummaryMapper.delete(
                        Wrappers.<InterviewSummary>lambdaQuery()
                                .eq(InterviewSummary::getInterviewId, interviewId));
            }
            if (jobInterviewExtMapper != null) {
                jobInterviewExtMapper.delete(
                        Wrappers.<JobInterviewExt>lambdaQuery()
                                .eq(JobInterviewExt::getInterviewId, interviewId));
            }
            if (gradInterviewExtMapper != null) {
                gradInterviewExtMapper.delete(
                        Wrappers.<GradInterviewExt>lambdaQuery()
                                .eq(GradInterviewExt::getInterviewId, interviewId));
            }

            deleteOssObjectIfPresent(record.getOriginalAudioKey());
            deleteOssObjectIfPresent(record.getNormalizedAudioKey());

            boolean hasPendingCompleting = cleanupUploadSessionsForDeletedInterview(interviewId);
            if (hasPendingCompleting) {
                if (record.getCleanupStatus() != CleanupStatus.PENDING) {
                    updateCleanupStatus(interviewId, CleanupStatus.PENDING);
                }
                log.info("Deferred cleanup completion for deleted interview {} because COMPLETING upload session(s) are still pending",
                        interviewId);
                return false;
            }

            updateCleanupStatus(interviewId, CleanupStatus.COMPLETED);
            return true;
        } catch (Exception ex) {
            log.warn("Failed to cleanup deleted interview {}: {}", interviewId, ex.getMessage());
            updateCleanupStatus(interviewId, CleanupStatus.FAILED);
            return false;
        }
    }

    /**
     * Scans ALL audio_upload_session rows for a deleted interview (including ABORTED/EXPIRED/COMPLETED),
     * enforces CAS ownership before destructive OSS abort/delete, keeps session rows as retry credentials
     * until remote OSS cleanup succeeds, and defers completion when non-timed-out COMPLETING sessions exist.
     *
     * @return true if any COMPLETING/UPLOADING session could not yet be converged and requires a later retry.
     */
    private boolean cleanupUploadSessionsForDeletedInterview(Long interviewId) {
        if (audioUploadSessionMapper == null) {
            return false;
        }
        List<AudioUploadSession> sessions = audioUploadSessionMapper.findAllByInterviewId(interviewId);
        if (sessions == null || sessions.isEmpty()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        MultipartAudioUploadService uploadService = multipartUploadServiceProvider != null
                ? multipartUploadServiceProvider.getIfAvailable()
                : null;
        boolean hasPendingCompleting = false;
        for (AudioUploadSession session : sessions) {
            if (session == null || session.getId() == null) {
                continue;
            }
            if (cleanupSingleUploadSession(session, uploadService, now)) {
                hasPendingCompleting = true;
            }
        }
        return hasPendingCompleting;
    }

    private boolean cleanupSingleUploadSession(
            AudioUploadSession session,
            MultipartAudioUploadService uploadService,
            LocalDateTime now) {
        AudioUploadSession current = session;
        UploadSessionStatus status = current.getStatus();

        if (status == UploadSessionStatus.UPLOADING) {
            int cas = audioUploadSessionMapper.compareAndSetStatus(
                    current.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.ABORTED);
            if (cas == 1) {
                strictAbortAndDeleteSession(current);
                return false;
            }
            // CAS returned 0: re-read latest state immediately and handle below.
            AudioUploadSession refreshed = audioUploadSessionMapper.selectById(current.getId());
            if (refreshed == null) {
                return false;
            }
            current = refreshed;
            status = current.getStatus();
            if (status == UploadSessionStatus.UPLOADING) {
                return true;
            }
        }

        if (status == UploadSessionStatus.COMPLETING) {
            if (!isCompletingTimedOut(current, uploadService, now)) {
                return true;
            }
            if (uploadService == null) {
                return true;
            }
            uploadService.recoverStuckCompletingSession(current);
            // MUST re-read real DB status rather than relying on recoverStuckCompletingSession's boolean return.
            AudioUploadSession refreshed = audioUploadSessionMapper.selectById(current.getId());
            if (refreshed == null) {
                return false;
            }
            current = refreshed;
            status = current.getStatus();
            if (status == UploadSessionStatus.COMPLETING || status == UploadSessionStatus.UPLOADING) {
                return true;
            }
        }

        if (status == UploadSessionStatus.ABORTED || status == UploadSessionStatus.EXPIRED) {
            strictAbortAndDeleteSession(current);
            return false;
        }

        if (status == UploadSessionStatus.COMPLETED) {
            deleteOssObjectIfPresent(current.getObjectKey());
            audioUploadSessionMapper.deleteById(current.getId());
            return false;
        }

        return false;
    }

    private void strictAbortAndDeleteSession(AudioUploadSession session) {
        if (session.getObjectKey() != null && !session.getObjectKey().isBlank()
                && session.getUploadId() != null && !session.getUploadId().isBlank()) {
            strictAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
        }
        deleteOssObjectIfPresent(session.getObjectKey());
        audioUploadSessionMapper.deleteById(session.getId());
    }

    private void strictAbortMultipartUpload(String objectKey, String uploadId) {
        try {
            audioStorageService.abortMultipartUpload(objectKey, uploadId);
        } catch (OSSException ex) {
            if (!"NoSuchUpload".equals(ex.getErrorCode())) {
                throw ex;
            }
        }
    }

    private boolean isCompletingTimedOut(
            AudioUploadSession session,
            MultipartAudioUploadService uploadService,
            LocalDateTime now) {
        if (uploadService != null) {
            return uploadService.isCompletingSessionTimedOut(session, now);
        }
        LocalDateTime reference = session.getUpdatedAt() != null ? session.getUpdatedAt() : session.getCreatedAt();
        return reference != null && !reference.plus(FALLBACK_COMPLETING_TIMEOUT).isAfter(now);
    }

    /**
     * Retries cleanup for all deleted interviews whose cleanup_status is PENDING or FAILED.
     */
    public int retryPendingAndFailedCleanups() {
        LambdaQueryWrapper<InterviewRecord> query = Wrappers.<InterviewRecord>lambdaQuery()
                .eq(InterviewRecord::getDeleted, true)
                .in(InterviewRecord::getCleanupStatus, List.of(CleanupStatus.PENDING, CleanupStatus.FAILED));
        List<InterviewRecord> records = interviewRecordMapper.selectList(query);
        int succeeded = 0;
        for (InterviewRecord record : records) {
            if (cleanupDeletedInterview(record)) {
                succeeded++;
            }
        }
        return succeeded;
    }

    private void deleteOssObjectIfPresent(String objectKey) {
        if (objectKey != null && !objectKey.isBlank()) {
            audioStorageService.deleteIfExists(objectKey);
        }
    }

    private void updateCleanupStatus(Long interviewId, CleanupStatus status) {
        interviewRecordMapper.update(
                null,
                Wrappers.<InterviewRecord>lambdaUpdate()
                        .eq(InterviewRecord::getId, interviewId)
                        .eq(InterviewRecord::getDeleted, true)
                        .set(InterviewRecord::getCleanupStatus, status));
    }
}
