package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Periodically scans RUNNING jobs whose lease_expire_at has expired (zombie tasks left behind by
 * consumer crashes, OOM, or process kills), reclaims them via strict MySQL CAS on
 * (status='RUNNING' AND execution_version=? AND lease_expire_at < cutoff), increments
 * execution_version and recovery_count, sets QUEUED + mq_send_status=PENDING, and re-dispatches
 * to RocketMQ (reusing AnalysisJobMqCompensator if asyncSend fails).
 * Once recovery_count reaches maxRecoveryAttempts, marks the job FAILED and updates the latest
 * interview record so tasks never loop infinitely.
 */
@Component
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "interview-replay.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AnalysisJobLeaseReaper {

    private static final Logger log = LoggerFactory.getLogger(AnalysisJobLeaseReaper.class);
    static final String RECOVERY_EXHAUSTED_MESSAGE = "任务多次异常中断自动恢复失败，请手动点击重试";

    private final PipelineStore store;
    private final RocketMqAnalysisDispatcher dispatcher;
    private final AnalysisRecoveryProperties recoveryProperties;
    private final TransactionTemplate transactionTemplate;

    public AnalysisJobLeaseReaper(
            PipelineStore store,
            RocketMqAnalysisDispatcher dispatcher,
            AnalysisRecoveryProperties recoveryProperties,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.dispatcher = dispatcher;
        this.recoveryProperties = recoveryProperties != null ? recoveryProperties : new AnalysisRecoveryProperties();
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${analysis.recovery.reaper-interval-ms:60000}")
    public void scheduledReapExpiredJobs() {
        reapExpiredJobs(LocalDateTime.now());
    }

    public int reapExpiredJobs() {
        return reapExpiredJobs(LocalDateTime.now());
    }

    public int reapExpiredJobs(LocalDateTime now) {
        if (!recoveryProperties.isLeaseEnabled()) {
            return 0;
        }
        LocalDateTime cutoff = now != null ? now : LocalDateTime.now();
        List<AnalysisJob> expiredJobs = store.findExpiredRunningJobs(
                cutoff, Math.max(1, recoveryProperties.getReaperBatchSize()));
        if (expiredJobs == null || expiredJobs.isEmpty()) {
            return 0;
        }

        int handled = 0;
        int maxAttempts = Math.max(1, recoveryProperties.getMaxRecoveryAttempts());
        for (AnalysisJob job : expiredJobs) {
            if (job == null || job.getId() == null || job.getStatus() != JobStatus.RUNNING) {
                continue;
            }
            Long jobId = job.getId();
            Long interviewId = job.getInterviewId();
            int expectedVersion = job.getExecutionVersion() != null ? job.getExecutionVersion() : 0;
            int expectedGeneration = job.getDispatchGeneration() != null ? job.getDispatchGeneration() : 1;
            int recoveryCount = job.getRecoveryCount() != null ? job.getRecoveryCount() : 0;

            try {
                if (store.isInterviewDeleted(interviewId)) {
                    if (store.markJobCancelled(jobId, cutoff)) {
                        log.info("LeaseReaper cancelled expired jobId={} for deleted interviewId={}", jobId, interviewId);
                        handled++;
                    }
                    continue;
                }

                if (recoveryCount >= maxAttempts) {
                    PipelineStateMachine.assertTransition(JobStatus.RUNNING, JobStatus.FAILED);
                    boolean isSummaryJob = job.getJobType() == JobType.GENERATE_SUMMARY;
                    AnalysisStatus[] resolvedStatusHolder = new AnalysisStatus[1];
                    boolean marked = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                        // Global parent-first lock order: interview_record -> analysis_job / interview_summary.
                        InterviewRecord lockedInterview = store.lockInterviewByIdForUpdate(interviewId);
                        if (lockedInterview == null || Boolean.TRUE.equals(lockedInterview.getDeleted())) {
                            store.markJobCancelled(jobId, cutoff);
                            return false;
                        }
                        boolean ok = store.markExpiredJobRecoveryExhausted(
                                jobId, expectedVersion, cutoff, RECOVERY_EXHAUSTED_MESSAGE, cutoff);
                        if (!ok) {
                            return false;
                        }
                        if (isSummaryJob) {
                            store.markSummaryFailedIfActiveJob(interviewId, jobId, RECOVERY_EXHAUSTED_MESSAGE);
                        } else {
                            AnalysisJob latestJob = store.findJobById(jobId);
                            AnalysisStatus failedStatus = AnalysisDispatcher.resolveFailedStatus(
                                    latestJob != null ? latestJob : job);
                            resolvedStatusHolder[0] = failedStatus;
                            store.markInterviewFailedIfLatestJob(
                                    interviewId, jobId, failedStatus, RECOVERY_EXHAUSTED_MESSAGE);
                        }
                        return true;
                    }));
                    if (marked) {
                        log.error("ALERT: LeaseReaper marked recovery-exhausted jobId={}, interviewId={}, "
                                        + "jobType={}, recoveryCount={}/{} as FAILED ({})",
                                jobId, interviewId, job.getJobType(), recoveryCount, maxAttempts,
                                isSummaryJob ? "SUMMARY_FAILED" : resolvedStatusHolder[0]);
                        handled++;
                    }
                    continue;
                }

                PipelineStateMachine.assertTransition(JobStatus.RUNNING, JobStatus.QUEUED);
                boolean reclaimed = store.reclaimExpiredRunningJob(
                        jobId, expectedVersion, expectedGeneration, cutoff, cutoff);
                if (!reclaimed) {
                    continue;
                }

                int nextGeneration = expectedGeneration + 1;
                boolean resumeAsrPolling = AnalysisDispatcher.shouldResumeAsrPolling(job);
                log.warn("LeaseReaper reclaimed expired zombie jobId={}, interviewId={}, oldVersion={}, "
                                + "oldGen={}, newGen={}, recoveryAttempt={}/{}, resumeAsrPolling={}",
                        jobId, interviewId, expectedVersion, expectedGeneration, nextGeneration,
                        recoveryCount + 1, maxAttempts, resumeAsrPolling);
                dispatcher.sendAsync(jobId, interviewId, job.getJobType(), resumeAsrPolling, nextGeneration);
                handled++;
            } catch (Exception ex) {
                log.error("LeaseReaper failed while handling expired jobId={}: {}", jobId, ex.getMessage(), ex);
            }
        }
        return handled;
    }
}
