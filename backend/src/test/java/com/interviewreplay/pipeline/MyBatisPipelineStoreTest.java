package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MyBatisPipelineStoreTest {

    private InterviewRecordMapper interviewRecordMapper;
    private AnalysisJobMapper analysisJobMapper;
    private TranscriptSegmentMapper transcriptSegmentMapper;
    private MyBatisPipelineStore store;

    @BeforeAll
    static void initLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, TranscriptSegment.class);
    }

    @BeforeEach
    void setUp() {
        interviewRecordMapper = mock(InterviewRecordMapper.class);
        analysisJobMapper = mock(AnalysisJobMapper.class);
        transcriptSegmentMapper = mock(TranscriptSegmentMapper.class);
        store = new MyBatisPipelineStore(
                interviewRecordMapper,
                analysisJobMapper,
                transcriptSegmentMapper,
                mock(InterviewQaMapper.class));
    }

    @Test
    void claimQueuedJobReturnsTrueOnlyWhenSingleRowUpdated() {
        AnalysisJob queued = new AnalysisJob();
        queued.setId(10L);
        queued.setStatus(JobStatus.QUEUED);
        queued.setExecutionVersion(0);
        queued.setDispatchGeneration(1);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(queued);
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0);

        assertThat(store.claimQueuedJob(10L, JobStage.TRANSCODING, LocalDateTime.now())).isTrue();
        assertThat(store.claimQueuedJob(10L, JobStage.TRANSCODING, LocalDateTime.now())).isFalse();
    }

    @Test
    void releaseRunningJobToQueuedReturnsTrueOnlyWhenSingleRowUpdated() {
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0);

        assertThat(store.releaseRunningJobToQueued(10L, "transient network timeout")).isTrue();
        assertThat(store.releaseRunningJobToQueued(10L, "already released or terminal")).isFalse();
    }

    @Test
    void mqSendStatusTransitionsAndPendingQueryDelegateToMapper() {
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        assertThat(store.markJobMqSent(11L, "msg-001", LocalDateTime.now())).isTrue();
        assertThat(store.recordJobMqSendAttempt(12L, LocalDateTime.now())).isTrue();
        assertThat(store.markJobMqSendFailed(13L, "send exhausted", LocalDateTime.now())).isTrue();

        AnalysisJob pendingJob = new AnalysisJob();
        pendingJob.setId(14L);
        pendingJob.setInterviewId(2L);
        pendingJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        pendingJob.setStatus(JobStatus.QUEUED);
        pendingJob.setMqSendStatus(MqSendStatus.PENDING);
        when(analysisJobMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(pendingJob));

        List<AnalysisJob> results = store.findPendingMqJobsCreatedBefore(LocalDateTime.now(), 20);
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getId()).isEqualTo(14L);
    }

    @Test
    void markInterviewFailedIfLatestJobSkipsStaleJob() {
        AnalysisJob newerJob = new AnalysisJob();
        newerJob.setId(200L);
        newerJob.setInterviewId(5L);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(newerJob);

        boolean updated = store.markInterviewFailedIfLatestJob(
                5L, 100L, AnalysisStatus.TRANSCRIBE_FAILED, "old dlq error");

        assertThat(updated).isFalse();
        verify(interviewRecordMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void markInterviewFailedIfLatestJobUpdatesWhenJobMatchesLatest() {
        AnalysisJob latestJob = new AnalysisJob();
        latestJob.setId(200L);
        latestJob.setInterviewId(5L);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(latestJob);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        boolean updated = store.markInterviewFailedIfLatestJob(
                5L, 200L, AnalysisStatus.EXTRACT_FAILED, "dlq exhausted");

        assertThat(updated).isTrue();
    }

    @Test
    void findLatestReusableSourceReturnsNullWhenFingerprintInvalid() {
        assertThat(store.findLatestReusableSource(null, "abc", 100L, 2L)).isNull();
        assertThat(store.findLatestReusableSource(1L, " ", 100L, 2L)).isNull();
        assertThat(store.findLatestReusableSource(1L, "abc", 0L, 2L)).isNull();
        verify(interviewRecordMapper, never()).selectOne(any(LambdaQueryWrapper.class));
    }

    @Test
    void findLatestReusableSourceDelegatesToMapperWhenFingerprintValid() {
        InterviewRecord source = new InterviewRecord();
        source.setId(10L);
        source.setNormalizedAudioKey("interviews/10/normalized/a.mp3");
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(source);

        InterviewRecord found = store.findLatestReusableSource(1L, "d41d8cd98f00b204e9800998ecf8427e", 1024L, 11L);

        assertThat(found).isSameAs(source);
    }

    @Test
    void saveReusedTranscriptAndCompleteInsertsSegmentsAndMarksJobSucceeded() {
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        AnalysisJob job = new AnalysisJob();
        job.setId(50L);
        job.setStatus(JobStatus.RUNNING);
        when(analysisJobMapper.selectById(50L)).thenReturn(job);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        TranscriptSegment seg = new TranscriptSegment();
        seg.setInterviewId(20L);
        seg.setSeqId(1);
        boolean ok = store.saveReusedTranscriptAndCompleteIfNotDeleted(
                20L, 50L, "interviews/20/normalized/copy.mp3", 120_000L, List.of(seg), LocalDateTime.now());

        assertThat(ok).isTrue();
        verify(transcriptSegmentMapper).insert(seg);
    }

    @Test
    void saveReusedRawTranscriptForProofreadReturnsFalseWhenInterviewDeleted() {
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(0);

        boolean ok = store.saveReusedRawTranscriptForProofreadIfNotDeleted(
                20L, 50L, "interviews/20/normalized/copy.mp3", 120_000L, List.of());

        assertThat(ok).isFalse();
        verify(transcriptSegmentMapper, never()).insert(any(TranscriptSegment.class));
    }

    @Test
    void claimQueuedJobWithLeaseReturnsIncrementedExecutionVersionOrNull() {
        AnalysisJob queued = new AnalysisJob();
        queued.setId(30L);
        queued.setStatus(JobStatus.QUEUED);
        queued.setExecutionVersion(1);
        queued.setDispatchGeneration(2);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(queued);
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0);

        // Wrong generation is rejected before update
        assertThat(store.claimQueuedJobWithLease(
                30L, 1, JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5))).isNull();
        verify(analysisJobMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));

        // Matching generation returns oldVersion + 1 atomically and uses COALESCE + mq_send_status=SENT
        Integer version = store.claimQueuedJobWithLease(
                30L, 2, JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));
        assertThat(version).isEqualTo(2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<AnalysisJob>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(analysisJobMapper).update(isNull(), captor.capture());
        String setSql = captor.getValue().getSqlSet();
        assertThat(setSql).contains("COALESCE(current_stage");
        assertThat(setSql).contains("COALESCE(started_at");
        assertThat(setSql).contains("mq_send_status");
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(MqSendStatus.SENT);

        // CAS failure returns null
        Integer secondClaim = store.claimQueuedJobWithLease(
                30L, 2, JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));
        assertThat(secondClaim).isNull();
    }

    @Test
    void markJobRunningConvergesMqSendStatusAndPreservesStageAndStartedAtViaCoalesce() {
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        assertThat(store.markJobRunning(77L, JobStage.TRANSCODING, LocalDateTime.now())).isTrue();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<AnalysisJob>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(analysisJobMapper).update(isNull(), captor.capture());
        String setSql = captor.getValue().getSqlSet();
        assertThat(setSql).contains("COALESCE(current_stage");
        assertThat(setSql).contains("COALESCE(started_at");
        assertThat(setSql).contains("mq_send_status");
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(MqSendStatus.SENT);
    }

    @Test
    void dlqGenerationFailAndLegacyPromoteDelegateToStrictCasUpdates() {
        LocalDateTime now = LocalDateTime.now();
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 1);

        assertThat(store.markQueuedJobFailedByGeneration(88L, 2, "dlq", now)).isTrue();
        assertThat(store.promoteLegacyQueuedJobForRedelivery(89L, now)).isTrue();
    }

    @Test
    void leaseRenewalReclaimAndExhaustedDelegateToCasUpdates() {
        LocalDateTime now = LocalDateTime.now();
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0, 1, 1);

        assertThat(store.renewJobLease(40L, 1, now.plusMinutes(5))).isTrue();
        assertThat(store.renewJobLease(40L, 1, now.plusMinutes(5))).isFalse();
        assertThat(store.reclaimExpiredRunningJob(40L, 1, now, now)).isTrue();
        assertThat(store.markExpiredJobRecoveryExhausted(41L, 2, now, "exhausted", now)).isTrue();
    }

    @Test
    void findExpiredRunningJobsDelegatesToMapper() {
        AnalysisJob expired = new AnalysisJob();
        expired.setId(42L);
        expired.setStatus(JobStatus.RUNNING);
        when(analysisJobMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(expired));

        List<AnalysisJob> results = store.findExpiredRunningJobs(LocalDateTime.now(), 20);
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getId()).isEqualTo(42L);
    }

    @Test
    void lockActiveInterviewForUpdateUsesSelectForUpdateQuery() {
        InterviewRecord expected = new InterviewRecord();
        expected.setId(55L);
        when(interviewRecordMapper.selectActiveByIdForUpdate(55L)).thenCallRealMethod();
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(expected);

        InterviewRecord locked = store.lockActiveInterviewForUpdate(55L);

        assertThat(locked).isSameAs(expected);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<InterviewRecord>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(interviewRecordMapper).selectOne(captor.capture());
        assertThat(captor.getValue().getCustomSqlSegment()).contains("FOR UPDATE");
    }

    @Test
    void lockInterviewByIdForUpdateLocksParentWithoutDeletedFilter() {
        InterviewRecord deleted = new InterviewRecord();
        deleted.setId(56L);
        deleted.setDeleted(true);
        when(interviewRecordMapper.selectByIdForUpdate(56L)).thenCallRealMethod();
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(deleted);

        InterviewRecord locked = store.lockInterviewByIdForUpdate(56L);

        assertThat(locked).isSameAs(deleted);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<InterviewRecord>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(interviewRecordMapper).selectOne(captor.capture());
        assertThat(captor.getValue().getCustomSqlSegment()).contains("FOR UPDATE");
        assertThat(captor.getValue().getSqlSegment()).doesNotContain("deleted");
    }

    @Test
    void atomicallyReplaceQasRejectsWhenInterviewStatusIsNotExtracting() {
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(0);

        boolean ok = store.atomicallyReplaceQasIfNotDeleted(
                20L, 60L, 1, 2, List.of(), 100, 50, LocalDateTime.now());

        assertThat(ok).isFalse();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<InterviewRecord>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(interviewRecordMapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("analysis_status");
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains(AnalysisStatus.EXTRACTING);
        verify(analysisJobMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));
    }
}
