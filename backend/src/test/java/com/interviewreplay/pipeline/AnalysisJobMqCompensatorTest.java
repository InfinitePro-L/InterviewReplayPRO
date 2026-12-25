package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.transaction.PlatformTransactionManager;

class AnalysisJobMqCompensatorTest {

    private InMemoryPipelineStore store;
    private RocketMQTemplate rocketMQTemplate;
    private AnalysisMqProperties mqProperties;
    private RocketMqAnalysisDispatcher dispatcher;
    private AnalysisJobMqCompensator compensator;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        rocketMQTemplate = mock(RocketMQTemplate.class);
        mqProperties = new AnalysisMqProperties();
        mqProperties.setStage1Topic("test-stage1-topic");
        mqProperties.setStage2Topic("test-stage2-topic");
        mqProperties.setCompensateDelaySeconds(15);
        mqProperties.setCompensateMaxRetries(3);
        PlatformTransactionManager txManager = InMemoryPipelineStore.newTransactionManager();
        dispatcher = new RocketMqAnalysisDispatcher(store, rocketMQTemplate, mqProperties, txManager);
        compensator = new AnalysisJobMqCompensator(store, dispatcher, mqProperties, txManager);
    }

    @Test
    void scansOverduePendingJobAndMarksSentOnSuccess() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING);
        LocalDateTime now = LocalDateTime.now();
        AnalysisJob overdueJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD,
                JobStatus.QUEUED, MqSendStatus.PENDING, 0, now.minusSeconds(30));

        doAnswer(inv -> {
            SendCallback callback = inv.getArgument(2);
            SendResult result = new SendResult();
            result.setMsgId("COMP-MSG-1");
            callback.onSuccess(result);
            return null;
        }).when(rocketMQTemplate).asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));

        int processed = compensator.compensatePendingJobs(now);

        assertThat(processed).isEqualTo(1);
        AnalysisJob updated = store.findJobById(overdueJob.getId());
        assertThat(updated.getMqSendRetryCount()).isEqualTo(1);
        assertThat(updated.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);
        assertThat(updated.getMqMsgId()).isEqualTo("COMP-MSG-1");
    }

    @Test
    void ignoresFreshPendingJobsWithinDelayWindow() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING);
        LocalDateTime now = LocalDateTime.now();
        insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD,
                JobStatus.QUEUED, MqSendStatus.PENDING, 0, now.minusSeconds(5));

        int processed = compensator.compensatePendingJobs(now);

        assertThat(processed).isZero();
        verify(rocketMQTemplate, never()).asyncSend(any(), any(Message.class), any(SendCallback.class));
    }

    @Test
    void marksJobAndInterviewFailedWhenSendRetriesExhausted() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACTING);
        LocalDateTime now = LocalDateTime.now();
        AnalysisJob exhaustedJob = insertJob(record.getId(), JobType.EXTRACT_QA,
                JobStatus.QUEUED, MqSendStatus.PENDING, 3, now.minusMinutes(2));

        int processed = compensator.compensatePendingJobs(now);

        assertThat(processed).isEqualTo(1);
        verify(rocketMQTemplate, never()).asyncSend(any(), any(Message.class), any(SendCallback.class));

        AnalysisJob updated = store.findJobById(exhaustedJob.getId());
        assertThat(updated.getMqSendStatus()).isEqualTo(MqSendStatus.FAILED);
        assertThat(updated.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);

        // Subsequent scan must not re-process FAILED job.
        assertThat(compensator.compensatePendingJobs(now.plusSeconds(30))).isZero();
    }

    @Test
    void skipsTerminalJobsAndCancelsJobsOfDeletedInterviews() {
        InterviewRecord activeRecord = saveInterview(AnalysisStatus.COMPLETED);
        InterviewRecord deletedRecord = saveInterview(AnalysisStatus.TRANSCODING);
        LocalDateTime now = LocalDateTime.now();

        insertJob(activeRecord.getId(), JobType.EXTRACT_QA,
                JobStatus.SUCCEEDED, MqSendStatus.PENDING, 0, now.minusMinutes(2));
        insertJob(activeRecord.getId(), JobType.EXTRACT_QA,
                JobStatus.CANCELLED, MqSendStatus.PENDING, 0, now.minusMinutes(2));
        AnalysisJob deletedInterviewJob = insertJob(deletedRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD,
                JobStatus.QUEUED, MqSendStatus.PENDING, 0, now.minusMinutes(2));
        deletedRecord.setDeleted(true);

        int processed = compensator.compensatePendingJobs(now);

        assertThat(processed).isEqualTo(1);
        verify(rocketMQTemplate, never()).asyncSend(any(), any(Message.class), any(SendCallback.class));
        assertThat(store.findJobById(deletedInterviewJob.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void c04CompensatorPropagatesGenerationTwoAndResumeAsrPollingFlag() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCRIBING);
        LocalDateTime now = LocalDateTime.now();
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD,
                JobStatus.QUEUED, MqSendStatus.PENDING, 0, now.minusSeconds(30));
        job.setCurrentStage(JobStage.TRANSCRIBING);
        job.setExternalTaskId("asr-task-999");
        job.setDispatchGeneration(2);

        AtomicReference<AnalysisJobMessage> sentPayload = new AtomicReference<>();
        doAnswer(inv -> {
            Message<?> msg = inv.getArgument(1);
            sentPayload.set((AnalysisJobMessage) msg.getPayload());
            SendCallback callback = inv.getArgument(2);
            SendResult result = new SendResult();
            result.setMsgId("GEN2-MSG-1");
            callback.onSuccess(result);
            return null;
        }).when(rocketMQTemplate).asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));

        int processed = compensator.compensatePendingJobs(now);

        assertThat(processed).isEqualTo(1);
        assertThat(sentPayload.get()).isNotNull();
        assertThat(sentPayload.get().getDispatchGeneration()).isEqualTo(2);
        assertThat(sentPayload.get().isResumeAsrPolling()).isTrue();
        assertThat(store.findJobById(job.getId()).getMqSendStatus()).isEqualTo(MqSendStatus.SENT);
        assertThat(store.findJobById(job.getId()).getMqMsgId()).isEqualTo("GEN2-MSG-1");
    }

    @Test
    void c05CompensatorExhaustedInProofreadingMarksProofreadFailedAndRejectsRunningJobs() {
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING);
        LocalDateTime now = LocalDateTime.now();
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD,
                JobStatus.QUEUED, MqSendStatus.PENDING, 3, now.minusMinutes(2));
        job.setCurrentStage(JobStage.PROOFREADING);
        job.setDispatchGeneration(2);

        // Wrong generation or RUNNING status must be rejected by markJobMqSendFailed
        assertThat(store.markJobMqSendFailed(job.getId(), 1, "wrong gen", now)).isFalse();
        job.setStatus(JobStatus.RUNNING);
        assertThat(store.markJobMqSendFailed(job.getId(), 2, "running job", now)).isFalse();

        // Restore QUEUED and let compensator mark send exhausted -> PROOFREAD_FAILED
        job.setStatus(JobStatus.QUEUED);
        int processed = compensator.compensatePendingJobs(now);

        assertThat(processed).isEqualTo(1);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.PROOFREAD_FAILED);
    }

    private InterviewRecord saveInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("CompTestCo");
        record.setPosition("Backend");
        record.setRoundName("二面");
        record.setAnalysisStatus(status);
        record.setOriginalAudioKey("audio/comp.mp3");
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(
            Long interviewId,
            JobType type,
            JobStatus status,
            MqSendStatus mqSendStatus,
            int retryCount,
            LocalDateTime createdAt) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(status);
        job.setCurrentStage(type == JobType.EXTRACT_QA ? JobStage.EXTRACTING : JobStage.TRANSCODING);
        job.setMqSendStatus(mqSendStatus);
        job.setMqSendRetryCount(retryCount);
        job.setCreatedAt(createdAt);
        store.insertJob(job);
        return job;
    }
}
