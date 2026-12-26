package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dead-letter queue handler for Stage 1 and Stage 2 RocketMQ consumer groups.
 * Transitions exhausted non-terminal jobs to FAILED and updates interview_record
 * ONLY when the dead-lettered jobId is still the latest job for that interview
 * and the interview is still in an active in-progress state.
 */
@Component
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "interview-replay.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AnalysisDlqConsumer {

    private static final Logger log = LoggerFactory.getLogger(AnalysisDlqConsumer.class);
    static final String DLQ_EXHAUSTED_MESSAGE = "任务多次重试后仍失败（进入死信队列），请稍后点击重试";

    private final PipelineStore store;
    private final TransactionTemplate transactionTemplate;

    public AnalysisDlqConsumer(PipelineStore store, PlatformTransactionManager transactionManager) {
        this.store = store;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public void handleDeadLetter(AnalysisJobMessage message) {
        if (message == null || message.getJobId() == null) {
            log.warn("AnalysisDlqConsumer received invalid empty dead-letter message; ignoring");
            return;
        }
        Long jobId = message.getJobId();
        AnalysisJob job = store.findJobById(jobId);
        if (job == null) {
            log.warn("AnalysisDlqConsumer ignored unknown jobId={}", jobId);
            return;
        }
        Long interviewId = job.getInterviewId();
        JobType fallbackJobType = job.getJobType() != null ? job.getJobType() : message.getJobType();
        Integer msgGeneration = message.getDispatchGeneration();
        LocalDateTime now = LocalDateTime.now();

        transactionTemplate.executeWithoutResult(status -> {
            // Global parent-first lock order: interview_record -> analysis_job / interview_summary.
            InterviewRecord lockedInterview = store.lockInterviewByIdForUpdate(interviewId);
            if (lockedInterview == null || Boolean.TRUE.equals(lockedInterview.getDeleted())) {
                store.markJobCancelled(jobId, now);
                log.info("DLQ cancelled jobId={} because interviewId={} is deleted", jobId, interviewId);
                return;
            }
            if (msgGeneration == null) {
                boolean promoted = store.promoteLegacyQueuedJobForRedelivery(jobId, now);
                if (promoted) {
                    log.warn("DLQ promoted legacy null-generation jobId={}, interviewId={} from gen=1 (SENT) "
                            + "to gen=2 (PENDING) for compensator redelivery", jobId, interviewId);
                } else {
                    log.info("DLQ ignored legacy null-generation message for jobId={}, interviewId={} "
                            + "(already running, promoted, pending, or terminal)", jobId, interviewId);
                }
                return;
            }

            boolean markedJobFailed = store.markQueuedJobFailedByGeneration(
                    jobId, msgGeneration, DLQ_EXHAUSTED_MESSAGE, now);
            if (!markedJobFailed) {
                log.info("DLQ ignored stale or non-queued message for jobId={}, interviewId={}, msgGen={}",
                        jobId, interviewId, msgGeneration);
                return;
            }

            AnalysisJob latestJob = store.findJobById(jobId);
            JobType effectiveJobType = (latestJob != null && latestJob.getJobType() != null)
                    ? latestJob.getJobType()
                    : fallbackJobType;
            if (effectiveJobType == JobType.GENERATE_SUMMARY) {
                boolean updatedSummary = store.markSummaryFailedIfActiveJob(
                        interviewId, jobId, DLQ_EXHAUSTED_MESSAGE);
                log.error("ALERT: DLQ handled summary jobId={}, interviewId={}, msgGen={}, updatedSummary={}",
                        jobId, interviewId, msgGeneration, updatedSummary);
            } else {
                AnalysisStatus failedStatus = latestJob != null
                        ? AnalysisDispatcher.resolveFailedStatus(latestJob)
                        : (effectiveJobType != null
                                ? AnalysisDispatcher.failedStatusFor(effectiveJobType)
                                : AnalysisStatus.TRANSCRIBE_FAILED);
                boolean updatedInterview = store.markInterviewFailedIfLatestJob(
                        interviewId, jobId, failedStatus, DLQ_EXHAUSTED_MESSAGE);
                log.error("ALERT: DLQ handled jobId={}, interviewId={}, msgGen={}, failedStatus={}, updatedInterview={}",
                        jobId, interviewId, msgGeneration, failedStatus, updatedInterview);
            }
        });
    }

    @Component
    @ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "interview-replay.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
    @RocketMQMessageListener(
            topic = "%DLQ%${analysis.mq.stage1-consumer-group:interview-stage1-consumer-group}",
            consumerGroup = "${analysis.mq.stage1-consumer-group:interview-stage1-consumer-group}-dlq-handler")
    public static class StageOneDlqListener implements RocketMQListener<AnalysisJobMessage> {

        private final AnalysisDlqConsumer delegate;

        public StageOneDlqListener(AnalysisDlqConsumer delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onMessage(AnalysisJobMessage message) {
            delegate.handleDeadLetter(message);
        }
    }

    @Component
    @ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "interview-replay.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
    @RocketMQMessageListener(
            topic = "%DLQ%${analysis.mq.stage2-consumer-group:interview-stage2-consumer-group}",
            consumerGroup = "${analysis.mq.stage2-consumer-group:interview-stage2-consumer-group}-dlq-handler")
    public static class StageTwoDlqListener implements RocketMQListener<AnalysisJobMessage> {

        private final AnalysisDlqConsumer delegate;

        public StageTwoDlqListener(AnalysisDlqConsumer delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onMessage(AnalysisJobMessage message) {
            delegate.handleDeadLetter(message);
        }
    }
}
