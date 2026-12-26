package com.interviewreplay.pipeline;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobType;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.service.InterviewCleanupService;
import com.interviewreplay.service.MultipartAudioUploadService;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Startup recovery runner.
 * - In thread-pool mode: scans QUEUED / RUNNING jobs left behind by a previous process shutdown,
 *   resuming ASR polling when external_task_id is present or marking interrupted jobs FAILED.
 * - In rocketmq mode: NEVER touches healthy QUEUED jobs in the broker or unexpired RUNNING jobs;
 *   delegates expired zombie RUNNING jobs to AnalysisJobLeaseReaper so rolling restarts and
 *   multi-instance deployments stay safe.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "interview-replay.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AnalysisRecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AnalysisRecoveryRunner.class);
    static final String RESTART_INTERRUPTED_MESSAGE = "服务重启中断，请点击重试";
    static final int PENDING_AUDIO_SCAN_BATCH_LIMIT = 100;
    static final int PENDING_AUDIO_SCAN_MAX_RECORDS = 1000;

    private final PipelineStore store;
    private final AnalysisDispatcher dispatcher;
    private final TransactionTemplate transactionTemplate;
    private final ObjectProvider<InterviewCleanupService> cleanupServiceProvider;
    private final ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider;
    private final ObjectProvider<AnalysisJobLeaseReaper> leaseReaperProvider;
    private final ObjectProvider<InterviewRecordMapper> interviewRecordMapperProvider;
    private final String dispatcherMode;
    private final Duration pendingAudioGracePeriod;

    public AnalysisRecoveryRunner(
            PipelineStore store,
            AnalysisDispatcher dispatcher,
            PlatformTransactionManager transactionManager) {
        this(store, dispatcher, transactionManager, null, null, null, null, "thread-pool", 30L);
    }

    public AnalysisRecoveryRunner(
            PipelineStore store,
            AnalysisDispatcher dispatcher,
            PlatformTransactionManager transactionManager,
            ObjectProvider<InterviewCleanupService> cleanupServiceProvider,
            ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider) {
        this(store, dispatcher, transactionManager, cleanupServiceProvider, multipartUploadServiceProvider,
                null, null, "thread-pool", 30L);
    }

    public AnalysisRecoveryRunner(
            PipelineStore store,
            AnalysisDispatcher dispatcher,
            PlatformTransactionManager transactionManager,
            ObjectProvider<InterviewCleanupService> cleanupServiceProvider,
            ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider,
            ObjectProvider<AnalysisJobLeaseReaper> leaseReaperProvider,
            String dispatcherMode) {
        this(store, dispatcher, transactionManager, cleanupServiceProvider, multipartUploadServiceProvider,
                leaseReaperProvider, null, dispatcherMode, 30L);
    }

    @Autowired
    public AnalysisRecoveryRunner(
            PipelineStore store,
            AnalysisDispatcher dispatcher,
            PlatformTransactionManager transactionManager,
            ObjectProvider<InterviewCleanupService> cleanupServiceProvider,
            ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider,
            ObjectProvider<AnalysisJobLeaseReaper> leaseReaperProvider,
            ObjectProvider<InterviewRecordMapper> interviewRecordMapperProvider,
            @Value("${analysis.dispatcher.mode:thread-pool}") String dispatcherMode,
            @Value("${analysis.recovery.pending-audio-grace-seconds:30}") long pendingAudioGraceSeconds) {
        this.store = store;
        this.dispatcher = dispatcher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.cleanupServiceProvider = cleanupServiceProvider;
        this.multipartUploadServiceProvider = multipartUploadServiceProvider;
        this.leaseReaperProvider = leaseReaperProvider;
        this.interviewRecordMapperProvider = interviewRecordMapperProvider;
        this.dispatcherMode = dispatcherMode != null ? dispatcherMode : "thread-pool";
        this.pendingAudioGracePeriod = Duration.ofSeconds(Math.max(0L, pendingAudioGraceSeconds));
    }

    @Override
    public void run(ApplicationArguments args) {
        recoverIncompleteJobs();
        recoverStuckUploadSessions();
        recoverPendingInterviewsWithAudio();
        retryPendingCleanups();
    }

    public int recoverPendingInterviewsWithAudio() {
        return recoverPendingInterviewsWithAudio(pendingAudioGracePeriod);
    }

    public int recoverPendingInterviewsWithAudio(Duration gracePeriod) {
        if (interviewRecordMapperProvider == null) {
            return 0;
        }
        InterviewRecordMapper recordMapper = interviewRecordMapperProvider.getIfAvailable();
        if (recordMapper == null) {
            return 0;
        }
        LocalDateTime cutoff = (gracePeriod != null && !gracePeriod.isNegative() && !gracePeriod.isZero())
                ? LocalDateTime.now().minus(gracePeriod)
                : null;

        long lastSeenId = 0L;
        int scanned = 0;
        int dispatched = 0;

        while (scanned < PENDING_AUDIO_SCAN_MAX_RECORDS) {
            int remaining = PENDING_AUDIO_SCAN_MAX_RECORDS - scanned;
            int batchLimit = Math.min(PENDING_AUDIO_SCAN_BATCH_LIMIT, remaining);
            LambdaQueryWrapper<InterviewRecord> query = Wrappers.<InterviewRecord>lambdaQuery()
                    .eq(InterviewRecord::getDeleted, false)
                    .eq(InterviewRecord::getAnalysisStatus, AnalysisStatus.PENDING)
                    .isNotNull(InterviewRecord::getOriginalAudioKey)
                    .ne(InterviewRecord::getOriginalAudioKey, "")
                    .gt(InterviewRecord::getId, lastSeenId)
                    .notExists("SELECT 1 FROM analysis_job j WHERE j.interview_id = interview_record.id")
                    .orderByAsc(InterviewRecord::getId)
                    .last("LIMIT " + batchLimit);
            if (cutoff != null) {
                query.le(InterviewRecord::getUpdatedAt, cutoff);
            }
            List<InterviewRecord> batch = recordMapper.selectList(query);
            if (batch == null || batch.isEmpty()) {
                break;
            }

            long previousLastSeenId = lastSeenId;
            for (InterviewRecord record : batch) {
                if (record == null || record.getId() == null) {
                    continue;
                }
                Long interviewId = record.getId();
                if (interviewId > lastSeenId) {
                    lastSeenId = interviewId;
                }
                scanned++;
                try {
                    // F7: Re-verify current status is strictly PENDING and no analysis_job was ever created,
                    // preventing automatic retry of a job that already transitioned to TRANSCRIBE_FAILED.
                    InterviewRecord latest = recordMapper.selectById(interviewId);
                    if (latest == null
                            || Boolean.TRUE.equals(latest.getDeleted())
                            || latest.getAnalysisStatus() != AnalysisStatus.PENDING
                            || latest.getOriginalAudioKey() == null
                            || latest.getOriginalAudioKey().isBlank()) {
                        log.info("Skipped PENDING+hasAudio recovery for interviewId={}: no longer eligible", interviewId);
                        continue;
                    }
                    if (store != null && store.findLatestJob(interviewId) != null) {
                        log.info("Skipped PENDING+hasAudio recovery for interviewId={}: existing analysis_job found",
                                interviewId);
                        continue;
                    }
                    dispatcher.dispatchTranscribeAndProofreadIfPending(interviewId);
                    dispatched++;
                    log.info("Recovered stuck PENDING interview {} with bound audio key by dispatching StageOne",
                            interviewId);
                } catch (BusinessException ex) {
                    if (ex.getErrorCode() == ErrorCode.INVALID_STATE) {
                        log.info("Skipped PENDING+hasAudio recovery for interviewId={}: already transitioned",
                                interviewId);
                    } else {
                        log.warn("Failed to recover PENDING+hasAudio interview {}: {}", interviewId, ex.getMessage());
                    }
                } catch (Exception ex) {
                    log.warn("Failed to recover PENDING+hasAudio interview {}: {}", interviewId, ex.getMessage());
                }
            }

            if (batch.size() < batchLimit || lastSeenId <= previousLastSeenId) {
                break;
            }
        }
        return dispatched;
    }

    public void recoverStuckUploadSessions() {
        if (multipartUploadServiceProvider == null) {
            return;
        }
        MultipartAudioUploadService uploadService = multipartUploadServiceProvider.getIfAvailable();
        if (uploadService == null) {
            return;
        }
        try {
            int recovered = uploadService.recoverStuckCompletingSessions();
            if (recovered > 0) {
                log.info("Startup recovery handled {} stuck COMPLETING upload session(s)", recovered);
            }
        } catch (Exception ex) {
            log.warn("Startup stuck upload session recovery failed: {}", ex.getMessage());
        }
    }

    public void retryPendingCleanups() {
        if (cleanupServiceProvider == null) {
            return;
        }
        InterviewCleanupService cleanupService = cleanupServiceProvider.getIfAvailable();
        if (cleanupService == null) {
            return;
        }
        try {
            int cleaned = cleanupService.retryPendingAndFailedCleanups();
            if (cleaned > 0) {
                log.info("Startup recovery completed {} pending/failed interview cleanup(s)", cleaned);
            }
        } catch (Exception ex) {
            log.warn("Startup cleanup compensation failed: {}", ex.getMessage());
        }
    }

    public void recoverIncompleteJobs() {
        if ("rocketmq".equalsIgnoreCase(dispatcherMode)) {
            AnalysisJobLeaseReaper leaseReaper = leaseReaperProvider != null ? leaseReaperProvider.getIfAvailable() : null;
            if (leaseReaper != null) {
                int reaped = leaseReaper.reapExpiredJobs();
                log.info("Startup recovery (rocketmq mode) skipped QUEUED/healthy RUNNING jobs and delegated "
                        + "expired zombie jobs to LeaseReaper (handled={})", reaped);
            } else {
                log.info("Startup recovery (rocketmq mode) skipped QUEUED jobs; no LeaseReaper bean available");
            }
            return;
        }

        List<AnalysisJob> incompleteJobs = store.findIncompleteJobs();
        if (incompleteJobs == null || incompleteJobs.isEmpty()) {
            return;
        }
        log.info("Startup recovery found {} incomplete analysis job(s)", incompleteJobs.size());

        for (AnalysisJob job : incompleteJobs) {
            try {
                recoverSingleJob(job);
            } catch (Exception ex) {
                log.error("Failed to recover jobId={}: {}", job.getId(), ex.getMessage(), ex);
            }
        }
    }

    private void recoverSingleJob(AnalysisJob job) {
        Long jobId = job.getId();
        Long interviewId = job.getInterviewId();
        InterviewRecord record = store.findInterviewById(interviewId);

        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            transactionTemplate.executeWithoutResult(status ->
                    store.markJobCancelled(jobId, LocalDateTime.now()));
            log.info("Recovery cancelled orphan/deleted jobId={} for interviewId={}", jobId, interviewId);
            return;
        }

        if (job.getCurrentStage() == JobStage.TRANSCRIBING
                && job.getExternalTaskId() != null
                && !job.getExternalTaskId().isBlank()) {
            transactionTemplate.executeWithoutResult(status ->
                    store.updateInterviewStatusIfNotDeleted(interviewId, AnalysisStatus.TRANSCRIBING, null, true));
            log.info("Recovery resuming ASR polling for jobId={}, interviewId={}, externalTaskId={}",
                    jobId, interviewId, job.getExternalTaskId());
            dispatcher.resumeAsrPolling(jobId, interviewId);
            return;
        }

        if (job.getJobType() == JobType.GENERATE_SUMMARY) {
            transactionTemplate.executeWithoutResult(status -> {
                // Global parent-first lock order: interview_record -> analysis_job -> interview_summary.
                InterviewRecord lockedInterview = store.lockInterviewByIdForUpdate(interviewId);
                if (lockedInterview == null || Boolean.TRUE.equals(lockedInterview.getDeleted())) {
                    store.markJobCancelled(jobId, LocalDateTime.now());
                    return;
                }
                if (store.markJobFailed(jobId, RESTART_INTERRUPTED_MESSAGE, LocalDateTime.now())) {
                    store.markSummaryFailedIfActiveJob(interviewId, jobId, RESTART_INTERRUPTED_MESSAGE);
                }
            });
            log.info("Recovery marked interrupted summary jobId={} as FAILED for interviewId={}", jobId, interviewId);
            return;
        }

        AnalysisStatus failedStatus = AnalysisDispatcher.resolveFailedStatus(job);
        transactionTemplate.executeWithoutResult(status -> {
            // Global parent-first lock order: interview_record -> analysis_job.
            InterviewRecord lockedInterview = store.lockInterviewByIdForUpdate(interviewId);
            if (lockedInterview == null || Boolean.TRUE.equals(lockedInterview.getDeleted())) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            if (store.markJobFailed(jobId, RESTART_INTERRUPTED_MESSAGE, LocalDateTime.now())) {
                store.updateInterviewStatusIfNotDeleted(interviewId, failedStatus, RESTART_INTERRUPTED_MESSAGE, false);
            }
        });
        log.info("Recovery marked interrupted jobId={} as FAILED and interviewId={} as {}",
                jobId, interviewId, failedStatus);
    }
}
