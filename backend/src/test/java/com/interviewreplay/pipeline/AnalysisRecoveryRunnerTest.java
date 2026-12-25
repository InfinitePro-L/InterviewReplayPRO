package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.mapper.InterviewRecordMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.DefaultApplicationArguments;

class AnalysisRecoveryRunnerTest {

    private InMemoryPipelineStore store;
    private RocketMqAnalysisDispatcher mqDispatcher;
    private AnalysisJobLeaseReaper leaseReaper;

    @BeforeAll
    static void initTableInfo() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
    }

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        mqDispatcher = mock(RocketMqAnalysisDispatcher.class);
        AnalysisRecoveryProperties props = new AnalysisRecoveryProperties();
        props.setLeaseEnabled(true);
        props.setMaxRecoveryAttempts(3);
        leaseReaper = new AnalysisJobLeaseReaper(
                store, mqDispatcher, props, InMemoryPipelineStore.newTransactionManager());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rocketMqModeProtectsQueuedAndHealthyRunningJobsAndDelegatesExpiredJobsToLeaseReaper() {
        InterviewRecord queuedRec = saveInterview(AnalysisStatus.TRANSCODING);
        InterviewRecord healthyRunningRec = saveInterview(AnalysisStatus.TRANSCRIBING);
        InterviewRecord expiredRunningRec = saveInterview(AnalysisStatus.PROOFREADING);

        LocalDateTime now = LocalDateTime.now();
        AnalysisJob queuedJob = insertJob(queuedRec.getId(), JobStatus.QUEUED, JobStage.TRANSCODING, null, 0);
        AnalysisJob healthyJob = insertJob(
                healthyRunningRec.getId(), JobStatus.RUNNING, JobStage.TRANSCRIBING, now.plusMinutes(4), 1);
        AnalysisJob expiredJob = insertJob(
                expiredRunningRec.getId(), JobStatus.RUNNING, JobStage.PROOFREADING, now.minusMinutes(1), 1);

        ObjectProvider<AnalysisJobLeaseReaper> reaperProvider = mock(ObjectProvider.class);
        when(reaperProvider.getIfAvailable()).thenReturn(leaseReaper);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                mqDispatcher,
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                reaperProvider,
                "rocketmq");

        runner.recoverIncompleteJobs();

        // QUEUED and healthy RUNNING jobs MUST remain untouched!
        assertThat(store.findJobById(queuedJob.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(store.findInterviewById(queuedRec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCODING);

        assertThat(store.findJobById(healthyJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(healthyJob.getId()).getExecutionVersion()).isEqualTo(1);

        // Expired zombie RUNNING job MUST be reclaimed and re-dispatched by LeaseReaper!
        AnalysisJob reclaimed = store.findJobById(expiredJob.getId());
        assertThat(reclaimed.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(reclaimed.getExecutionVersion()).isEqualTo(2);
        assertThat(reclaimed.getDispatchGeneration()).isEqualTo(2);
        assertThat(reclaimed.getRecoveryCount()).isEqualTo(1);
        verify(mqDispatcher, times(1))
                .sendAsync(expiredJob.getId(), expiredRunningRec.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 2);
    }

    @Test
    void threadPoolModeRetainsLegacyRestartRecoveryBehavior() {
        InterviewRecord queuedRec = saveInterview(AnalysisStatus.TRANSCODING);
        AnalysisJob queuedJob = insertJob(queuedRec.getId(), JobStatus.QUEUED, JobStage.TRANSCODING, null, 0);

        AnalysisDispatcher poolDispatcher = mock(AnalysisDispatcher.class);
        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store, poolDispatcher, InMemoryPipelineStore.newTransactionManager());

        runner.recoverIncompleteJobs();

        assertThat(store.findJobById(queuedJob.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(queuedRec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        verify(mqDispatcher, never()).sendAsync(any(), any(), any(), anyBoolean(), anyInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void startupRecoveryDispatchesPendingInterviewsThatAlreadyHaveOriginalAudioKey() {
        InterviewRecord stuckPending = saveInterview(AnalysisStatus.PENDING);
        stuckPending.setOriginalAudioKey("interviews/" + stuckPending.getId() + "/original/stuck.mp3");
        stuckPending.setUpdatedAt(LocalDateTime.now().minusMinutes(1));

        InterviewRecord concurrentlyDispatched = saveInterview(AnalysisStatus.PENDING);
        concurrentlyDispatched.setOriginalAudioKey("interviews/" + concurrentlyDispatched.getId() + "/original/raced.mp3");
        concurrentlyDispatched.setUpdatedAt(LocalDateTime.now().minusMinutes(1));

        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);
        when(recordMapper.selectList(any())).thenReturn(List.of(concurrentlyDispatched, stuckPending));
        when(recordMapper.selectById(concurrentlyDispatched.getId())).thenReturn(concurrentlyDispatched);
        when(recordMapper.selectById(stuckPending.getId())).thenReturn(stuckPending);
        ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
        when(recordMapperProvider.getIfAvailable()).thenReturn(recordMapper);

        AnalysisDispatcher poolDispatcher = mock(AnalysisDispatcher.class);
        when(poolDispatcher.dispatchTranscribeAndProofreadIfPending(concurrentlyDispatched.getId()))
                .thenThrow(new BusinessException(ErrorCode.INVALID_STATE, "already dispatched"));
        when(poolDispatcher.dispatchTranscribeAndProofreadIfPending(stuckPending.getId())).thenReturn(999L);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                poolDispatcher,
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                null,
                recordMapperProvider,
                "rocketmq",
                30L);

        runner.run(new DefaultApplicationArguments());

        verify(poolDispatcher, times(1)).dispatchTranscribeAndProofreadIfPending(concurrentlyDispatched.getId());
        verify(poolDispatcher, times(1)).dispatchTranscribeAndProofreadIfPending(stuckPending.getId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void periodicPendingAudioRecoveryAppliesGracePeriodAndIsolatesSingleItemFailure() {
        InterviewRecord failing = saveInterview(AnalysisStatus.PENDING);
        failing.setOriginalAudioKey("interviews/" + failing.getId() + "/original/fail.mp3");
        InterviewRecord healthy = saveInterview(AnalysisStatus.PENDING);
        healthy.setOriginalAudioKey("interviews/" + healthy.getId() + "/original/ok.mp3");

        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);
        when(recordMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(failing, healthy));
        when(recordMapper.selectById(failing.getId())).thenReturn(failing);
        when(recordMapper.selectById(healthy.getId())).thenReturn(healthy);
        ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
        when(recordMapperProvider.getIfAvailable()).thenReturn(recordMapper);

        AnalysisDispatcher poolDispatcher = mock(AnalysisDispatcher.class);
        when(poolDispatcher.dispatchTranscribeAndProofreadIfPending(failing.getId()))
                .thenThrow(new RuntimeException("transient db error"));
        when(poolDispatcher.dispatchTranscribeAndProofreadIfPending(healthy.getId())).thenReturn(1001L);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                poolDispatcher,
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                null,
                recordMapperProvider,
                "rocketmq",
                30L);

        int dispatched = runner.recoverPendingInterviewsWithAudio();

        assertThat(dispatched).isEqualTo(1);
        ArgumentCaptor<LambdaQueryWrapper<InterviewRecord>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(recordMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("deleted =")
                .contains("analysis_status =")
                .contains("original_audio_key IS NOT NULL")
                .contains("NOT EXISTS (SELECT 1 FROM analysis_job j WHERE j.interview_id = interview_record.id)")
                .contains("id >")
                .contains("updated_at <=")
                .contains("LIMIT 100");
    }

    @Test
    @SuppressWarnings("unchecked")
    void pendingAudioRecoveryUsesKeysetPaginationSo101stRecordIsNeverStarvedByFailingFirst100() {
        List<InterviewRecord> firstBatch = new java.util.ArrayList<>();
        for (long id = 1; id <= 100; id++) {
            InterviewRecord r = new InterviewRecord();
            r.setId(id);
            r.setDeleted(false);
            r.setAnalysisStatus(AnalysisStatus.PENDING);
            r.setOriginalAudioKey("interviews/" + id + "/original/skip.mp3");
            firstBatch.add(r);
        }
        InterviewRecord record101 = new InterviewRecord();
        record101.setId(101L);
        record101.setDeleted(false);
        record101.setAnalysisStatus(AnalysisStatus.PENDING);
        record101.setOriginalAudioKey("interviews/101/original/eligible.mp3");

        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);
        when(recordMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(firstBatch, List.of(record101));
        for (InterviewRecord r : firstBatch) {
            when(recordMapper.selectById(r.getId())).thenReturn(r);
        }
        when(recordMapper.selectById(101L)).thenReturn(record101);
        ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
        when(recordMapperProvider.getIfAvailable()).thenReturn(recordMapper);

        AnalysisDispatcher poolDispatcher = mock(AnalysisDispatcher.class);
        for (long id = 1; id <= 100; id++) {
            when(poolDispatcher.dispatchTranscribeAndProofreadIfPending(id))
                    .thenThrow(new RuntimeException("persistent error on id " + id));
        }
        when(poolDispatcher.dispatchTranscribeAndProofreadIfPending(101L)).thenReturn(9101L);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                poolDispatcher,
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                null,
                recordMapperProvider,
                "rocketmq",
                30L);

        int dispatched = runner.recoverPendingInterviewsWithAudio();

        assertThat(dispatched).isEqualTo(1);
        verify(poolDispatcher, times(1)).dispatchTranscribeAndProofreadIfPending(101L);
        ArgumentCaptor<LambdaQueryWrapper<InterviewRecord>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(recordMapper, times(2)).selectList(captor.capture());
        LambdaQueryWrapper<InterviewRecord> secondBatchQuery = captor.getAllValues().get(1);
        assertThat(secondBatchQuery.getSqlSegment()).contains("id >");
        assertThat(secondBatchQuery.getParamNameValuePairs().values()).contains(100L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void startupRunAppliesConfiguredGracePeriodWhileZeroGraceExplicitlyOmitsCutoff() {
        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);
        when(recordMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
        when(recordMapperProvider.getIfAvailable()).thenReturn(recordMapper);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                mock(AnalysisDispatcher.class),
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                null,
                recordMapperProvider,
                "rocketmq",
                30L);

        runner.run(new DefaultApplicationArguments());
        runner.recoverPendingInterviewsWithAudio(java.time.Duration.ZERO);

        ArgumentCaptor<LambdaQueryWrapper<InterviewRecord>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(recordMapper, times(2)).selectList(captor.capture());
        assertThat(captor.getAllValues().get(0).getSqlSegment()).contains("updated_at <=");
        assertThat(captor.getAllValues().get(1).getSqlSegment()).doesNotContain("updated_at <=");
    }

    @Test
    @SuppressWarnings("unchecked")
    void pendingAudioRecoveryNeverAutoRetriesFailedInterviewOrInterviewWithExistingJob() {
        InterviewRecord alreadyFailed = saveInterview(AnalysisStatus.TRANSCRIBE_FAILED);
        alreadyFailed.setOriginalAudioKey("interviews/" + alreadyFailed.getId() + "/original/failed.mp3");

        InterviewRecord hasHistoricalJob = saveInterview(AnalysisStatus.PENDING);
        hasHistoricalJob.setOriginalAudioKey("interviews/" + hasHistoricalJob.getId() + "/original/with-job.mp3");
        insertJob(hasHistoricalJob.getId(), JobStatus.FAILED, JobStage.TRANSCODING, null, 1);

        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);
        when(recordMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(alreadyFailed, hasHistoricalJob));
        when(recordMapper.selectById(alreadyFailed.getId())).thenReturn(alreadyFailed);
        when(recordMapper.selectById(hasHistoricalJob.getId())).thenReturn(hasHistoricalJob);
        ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
        when(recordMapperProvider.getIfAvailable()).thenReturn(recordMapper);

        AnalysisDispatcher poolDispatcher = mock(AnalysisDispatcher.class);
        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                poolDispatcher,
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                null,
                recordMapperProvider,
                "rocketmq",
                30L);

        int dispatched = runner.recoverPendingInterviewsWithAudio();

        assertThat(dispatched).isZero();
        verify(poolDispatcher, never()).dispatchTranscribeAndProofread(any());
    }

    private InterviewRecord saveInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("RunnerCo");
        record.setPosition("Java");
        record.setRoundName("二面");
        record.setAnalysisStatus(status);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(
            Long interviewId,
            JobStatus status,
            JobStage stage,
            LocalDateTime leaseExpireAt,
            int version) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(status);
        job.setCurrentStage(stage);
        job.setLeaseExpireAt(leaseExpireAt);
        job.setExecutionVersion(version);
        job.setRecoveryCount(0);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        store.insertJob(job);
        return job;
    }
}
