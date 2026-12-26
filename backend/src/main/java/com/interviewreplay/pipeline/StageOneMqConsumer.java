package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.TraceContext;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.config.PipelineMetrics;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stage 1 RocketMQ consumer (TRANSCRIBE_AND_PROOFREAD and PROOFREAD_ONLY).
 * Isolated consumer group with configurable concurrency and 60-minute consume timeout.
 */
@Component
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
@ConditionalOnProperty(prefix = "interview-replay.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
@RocketMQMessageListener(
        topic = "${analysis.mq.stage1-topic:interview-analysis-stage1-topic}",
        consumerGroup = "${analysis.mq.stage1-consumer-group:interview-stage1-consumer-group}",
        consumeTimeout = 60L,
        maxReconsumeTimes = 6)
public class StageOneMqConsumer
        implements RocketMQListener<AnalysisJobMessage>, RocketMQPushConsumerLifecycleListener {

    private static final Logger log = LoggerFactory.getLogger(StageOneMqConsumer.class);

    private final PipelineStore store;
    private final StageOneExecutor stageOneExecutor;
    private final AnalysisMqProperties mqProperties;
    private final AnalysisRecoveryProperties recoveryProperties;
    private final TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private PipelineMetrics metrics;

    public StageOneMqConsumer(
            PipelineStore store,
            StageOneExecutor stageOneExecutor,
            AnalysisMqProperties mqProperties) {
        this(store, stageOneExecutor, mqProperties, new AnalysisRecoveryProperties(), null);
    }

    public StageOneMqConsumer(
            PipelineStore store,
            StageOneExecutor stageOneExecutor,
            AnalysisMqProperties mqProperties,
            AnalysisRecoveryProperties recoveryProperties) {
        this(store, stageOneExecutor, mqProperties, recoveryProperties, null);
    }

    @Autowired
    public StageOneMqConsumer(
            PipelineStore store,
            StageOneExecutor stageOneExecutor,
            AnalysisMqProperties mqProperties,
            AnalysisRecoveryProperties recoveryProperties,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.stageOneExecutor = stageOneExecutor;
        this.mqProperties = mqProperties;
        this.recoveryProperties = recoveryProperties != null ? recoveryProperties : new AnalysisRecoveryProperties();
        this.transactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }

    @Override
    public void prepareStart(DefaultMQPushConsumer consumer) {
        consumer.setConsumeThreadMin(mqProperties.getStage1ConsumeThreadMin());
        consumer.setConsumeThreadMax(mqProperties.getStage1ConsumeThreadMax());
        consumer.setConsumeTimeout(mqProperties.getStage1ConsumeTimeoutMinutes());
        consumer.setMaxReconsumeTimes(mqProperties.getStage1MaxReconsumeTimes());
    }

    @Override
    public void onMessage(AnalysisJobMessage message) {
        if (message == null || message.getJobId() == null) {
            log.warn("StageOneMqConsumer received invalid empty message; ignoring");
            return;
        }
        String previous = TraceContext.current();
        if (message.getTraceId() != null && !message.getTraceId().isBlank()) {
            TraceContext.set(message.getTraceId());
        } else if (previous == null) {
            TraceContext.start(null);
        }
        JobType metricType = message.getJobType() != null
                ? message.getJobType() : JobType.TRANSCRIBE_AND_PROOFREAD;
        long startNanos = System.nanoTime();
        String outcome = "succeeded";
        try {
            outcome = handleMessage(message);
        } catch (RetryablePipelineException ex) {
            outcome = "retryable";
            throw ex;
        } catch (RuntimeException ex) {
            outcome = "failed";
            throw ex;
        } finally {
            if (metrics != null) {
                metrics.jobFinished(metricType, outcome, (System.nanoTime() - startNanos) / 1_000_000L);
            }
            TraceContext.restore(previous);
        }
    }

    private String handleMessage(AnalysisJobMessage message) {
        Long jobId = message.getJobId();
        JobType jobType = message.getJobType() != null ? message.getJobType() : JobType.TRANSCRIBE_AND_PROOFREAD;
        JobStage initialStage = resolveInitialStage(jobType, message.isResumeAsrPolling());

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime leaseExpireAt = recoveryProperties.isLeaseEnabled()
                ? now.plusSeconds(Math.max(1L, recoveryProperties.getLeaseDurationSeconds()))
                : null;
        int expectedGeneration = message.getDispatchGeneration() != null ? message.getDispatchGeneration() : 1;
        Integer expectedVersion = store.claimQueuedJobWithLease(
                jobId, expectedGeneration, initialStage, now, leaseExpireAt);
        if (expectedVersion == null) {
            log.info("StageOneMqConsumer skipped jobId={} (gen={}, already claimed, stale generation, or terminal)",
                    jobId, expectedGeneration);
            return "skipped";
        }

        try {
            if (message.isResumeAsrPolling()) {
                stageOneExecutor.executeResumeAsrPolling(jobId, true, expectedVersion);
            } else if (jobType == JobType.PROOFREAD_ONLY) {
                stageOneExecutor.executeProofreadOnly(jobId, true, expectedVersion);
            } else {
                stageOneExecutor.executeTranscribeAndProofread(jobId, true, expectedVersion);
            }
            return "succeeded";
        } catch (RetryablePipelineException ex) {
            boolean released = store.releaseRunningJobToQueued(jobId, expectedVersion, ex.getMessage());
            log.warn("StageOneMqConsumer retryable error on jobId={}, version={}, releasedToQueued={}: {}",
                    jobId, expectedVersion, released, ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            if (PipelineExceptionClassifier.isRetryable(ex)) {
                boolean released = store.releaseRunningJobToQueued(jobId, expectedVersion, ex.getMessage());
                log.warn("StageOneMqConsumer unexpected retryable error on jobId={}, version={}, releasedToQueued={}: {}",
                        jobId, expectedVersion, released, ex.getMessage());
                throw new RetryablePipelineException(ex.getMessage(), ex);
            }
            markNonRetryableFailure(jobId, expectedVersion, message.getInterviewId(), jobType, ex);
            return "failed";
        }
    }

    private void markNonRetryableFailure(
            Long jobId,
            Integer expectedVersion,
            Long interviewId,
            JobType jobType,
            Exception ex) {
        String reason = ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : ex.getClass().getSimpleName();
        log.warn("StageOneMqConsumer non-retryable error on jobId={}, version={}: {}", jobId, expectedVersion, reason);
        LocalDateTime now = LocalDateTime.now();
        Long effectiveInterviewId = interviewId;
        if (effectiveInterviewId == null) {
            AnalysisJob existing = store.findJobById(jobId);
            effectiveInterviewId = existing != null ? existing.getInterviewId() : null;
        }
        final Long targetInterviewId = effectiveInterviewId;
        Runnable cascade = () -> {
            if (targetInterviewId != null) {
                // Global parent-first lock order: interview_record -> analysis_job.
                InterviewRecord lockedInterview = store.lockInterviewByIdForUpdate(targetInterviewId);
                if (lockedInterview == null || Boolean.TRUE.equals(lockedInterview.getDeleted())) {
                    store.markJobCancelled(jobId, now);
                    return;
                }
            }
            boolean marked = store.markJobFailed(jobId, expectedVersion, reason, now);
            if (marked && targetInterviewId != null) {
                AnalysisJob latestJob = store.findJobById(jobId);
                AnalysisStatus failedStatus = latestJob != null
                        ? AnalysisDispatcher.resolveFailedStatus(latestJob)
                        : AnalysisDispatcher.failedStatusFor(jobType);
                store.markInterviewFailedIfLatestJob(targetInterviewId, jobId, failedStatus, reason);
            }
        };
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> cascade.run());
        } else {
            cascade.run();
        }
    }

    private static JobStage resolveInitialStage(JobType jobType, boolean resumeAsrPolling) {
        if (resumeAsrPolling) {
            return JobStage.TRANSCRIBING;
        }
        return jobType == JobType.PROOFREAD_ONLY ? JobStage.PROOFREADING : JobStage.TRANSCODING;
    }
}
