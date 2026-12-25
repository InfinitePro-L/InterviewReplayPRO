package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class RocketMqAnalysisDispatcherTest {

    private InMemoryPipelineStore store;
    private RocketMQTemplate rocketMQTemplate;
    private AnalysisMqProperties mqProperties;
    private PlatformTransactionManager txManager;
    private RocketMqAnalysisDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        rocketMQTemplate = mock(RocketMQTemplate.class);
        mqProperties = new AnalysisMqProperties();
        mqProperties.setStage1Topic("test-stage1-topic");
        mqProperties.setStage2Topic("test-stage2-topic");
        txManager = InMemoryPipelineStore.newTransactionManager();
        dispatcher = new RocketMqAnalysisDispatcher(store, rocketMQTemplate, mqProperties, txManager);
    }

    @Test
    void dispatchesOutsideTransactionAndMarksSentOnCallbackSuccess() {
        InterviewRecord record = saveInterview(AnalysisStatus.PENDING, "audio/raw.mp3");
        AtomicBoolean txActiveDuringSend = new AtomicBoolean(true);

        doAnswer(inv -> {
            txActiveDuringSend.set(TransactionSynchronizationManager.isActualTransactionActive());
            SendCallback callback = inv.getArgument(2);
            SendResult result = new SendResult();
            result.setMsgId("RMQ-MSG-1001");
            callback.onSuccess(result);
            return null;
        }).when(rocketMQTemplate).asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));

        Long jobId = dispatcher.dispatchTranscribeAndProofread(record.getId());

        assertThat(txActiveDuringSend.get()).isFalse();
        AnalysisJob job = store.findJobById(jobId);
        assertThat(job.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(job.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);
        assertThat(job.getMqMsgId()).isEqualTo("RMQ-MSG-1001");
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
    }

    @Test
    void rejectsInvocationInsideOuterActiveTransaction() {
        InterviewRecord record = saveInterview(AnalysisStatus.PENDING, "audio/raw.mp3");
        TransactionTemplate outerTx = new TransactionTemplate(txManager);

        assertThatThrownBy(() -> outerTx.executeWithoutResult(status ->
                dispatcher.dispatchTranscribeAndProofread(record.getId())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outside an active transaction");
    }

    @Test
    void keepsJobQueuedAndPendingWhenAsyncCallbackFails() {
        InterviewRecord record = saveInterview(AnalysisStatus.PENDING, "audio/raw.mp3");

        doAnswer(inv -> {
            SendCallback callback = inv.getArgument(2);
            callback.onException(new RuntimeException("broker timeout"));
            return null;
        }).when(rocketMQTemplate).asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));

        Long jobId = dispatcher.dispatchTranscribeAndProofread(record.getId());

        AnalysisJob job = store.findJobById(jobId);
        assertThat(job.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(job.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
        assertThat(job.getMqMsgId()).isNull();
    }

    @Test
    void keepsJobQueuedAndPendingWhenAsyncSendThrowsSynchronously() {
        InterviewRecord record = saveInterview(AnalysisStatus.PENDING, "audio/raw.mp3");

        doThrow(new RuntimeException("namesrv unreachable"))
                .when(rocketMQTemplate).asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));

        Long jobId = dispatcher.dispatchTranscribeAndProofread(record.getId());

        AnalysisJob job = store.findJobById(jobId);
        assertThat(job.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(job.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
    }

    @Test
    void routesJobTypesToCorrectTopics() {
        InterviewRecord transcribeRecord = saveInterview(AnalysisStatus.PENDING, "audio/raw.mp3");
        InterviewRecord proofreadRecord = saveInterview(AnalysisStatus.READY_FOR_EXTRACT, "audio/raw.mp3");
        InterviewRecord extractRecord = saveInterview(AnalysisStatus.READY_FOR_EXTRACT, "audio/raw.mp3");

        dispatcher.dispatchTranscribeAndProofread(transcribeRecord.getId());
        dispatcher.dispatchProofreadOnly(proofreadRecord.getId());
        dispatcher.dispatchExtractQa(extractRecord.getId(), true);

        verify(rocketMQTemplate, times(2))
                .asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));
        assertThat(dispatcher.resolveTopic(JobType.TRANSCRIBE_AND_PROOFREAD)).isEqualTo("test-stage1-topic");
        assertThat(dispatcher.resolveTopic(JobType.PROOFREAD_ONLY)).isEqualTo("test-stage1-topic");
        assertThat(dispatcher.resolveTopic(JobType.EXTRACT_QA)).isEqualTo("test-stage2-topic");
        verify(rocketMQTemplate, times(1))
                .asyncSend(eq("test-stage2-topic"), any(Message.class), any(SendCallback.class));
    }

    @Test
    void dispatchRetryInExtractFailedRequiresOverwriteConfirmationWhenQaManuallyModified() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACT_FAILED, "audio/raw.mp3");
        record.setQaManuallyModified(true);
        store.saveInterview(record);

        assertThatThrownBy(() -> dispatcher.dispatchRetry(record.getId()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);

        assertThat(store.getLockActiveInterviewCalls()).isGreaterThan(0);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);
        verify(rocketMQTemplate, never()).asyncSend(any(String.class), any(Message.class), any(SendCallback.class));

        // After user explicitly confirms overwrite, extract-qa succeeds from EXTRACT_FAILED.
        Long confirmedJobId = dispatcher.dispatchExtractQa(record.getId(), true);
        assertThat(confirmedJobId).isNotNull();
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACTING);
        verify(rocketMQTemplate, times(1))
                .asyncSend(eq("test-stage2-topic"), any(Message.class), any(SendCallback.class));
    }

    @Test
    void dispatchRetryInExtractFailedSucceedsWhenQaNotManuallyModified() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACT_FAILED, "audio/raw.mp3");
        record.setQaManuallyModified(false);
        store.saveInterview(record);

        Long jobId = dispatcher.dispatchRetry(record.getId());

        assertThat(jobId).isNotNull();
        assertThat(store.getLockActiveInterviewCalls()).isGreaterThan(0);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACTING);
        verify(rocketMQTemplate, times(1))
                .asyncSend(eq("test-stage2-topic"), any(Message.class), any(SendCallback.class));
    }

    @Test
    void c02LateGenerationOneCallbackDoesNotMarkGenerationTwoPendingAsSent() {
        InterviewRecord record = saveInterview(AnalysisStatus.PENDING, "audio/raw.mp3");
        AtomicReference<SendCallback> capturedGen1Callback = new AtomicReference<>();
        AtomicReference<AnalysisJobMessage> capturedPayload = new AtomicReference<>();

        doAnswer(inv -> {
            Message<?> msg = inv.getArgument(1);
            capturedPayload.set((AnalysisJobMessage) msg.getPayload());
            capturedGen1Callback.set(inv.getArgument(2));
            return null;
        }).when(rocketMQTemplate).asyncSend(eq("test-stage1-topic"), any(Message.class), any(SendCallback.class));

        Long jobId = dispatcher.dispatchTranscribeAndProofread(record.getId());
        assertThat(capturedPayload.get().getDispatchGeneration()).isEqualTo(1);
        assertThat(store.findJobById(jobId).getDispatchGeneration()).isEqualTo(1);

        // Job claimed in gen-1, crashes, and LeaseReaper reclaims to gen-2 with mq_send_status=PENDING.
        LocalDateTime t0 = LocalDateTime.now();
        Integer v1 = store.claimQueuedJobWithLease(jobId, 1, null, t0, t0.plusSeconds(5));
        assertThat(v1).isEqualTo(1);
        assertThat(store.reclaimExpiredRunningJob(jobId, v1, 1, t0.plusSeconds(10), t0.plusSeconds(10))).isTrue();
        assertThat(store.findJobById(jobId).getDispatchGeneration()).isEqualTo(2);
        assertThat(store.findJobById(jobId).getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);

        // Delayed gen-1 asyncSend onSuccess arrives AFTER gen-2 reclaim -> must NOT overwrite gen-2 PENDING!
        SendResult lateGen1Result = new SendResult();
        lateGen1Result.setMsgId("LATE-GEN1-MSG");
        capturedGen1Callback.get().onSuccess(lateGen1Result);

        AnalysisJob afterLateCallback = store.findJobById(jobId);
        assertThat(afterLateCallback.getDispatchGeneration()).isEqualTo(2);
        assertThat(afterLateCallback.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
        assertThat(afterLateCallback.getMqMsgId()).isNull();
    }

    private InterviewRecord saveInterview(AnalysisStatus status, String audioKey) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("TestCo");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        record.setOriginalAudioKey(audioKey);
        record.setTranscriptVersion(2);
        return store.saveInterview(record);
    }
}
