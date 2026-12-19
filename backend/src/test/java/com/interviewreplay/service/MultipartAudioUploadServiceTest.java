package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aliyun.oss.OSSException;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.MultipartInitRequest;
import com.interviewreplay.entity.dto.MultipartInitResponse;
import com.interviewreplay.entity.dto.SignPartsRequest;
import com.interviewreplay.entity.dto.SignPartsResponse;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.integration.storage.UploadedPartInfo;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class MultipartAudioUploadServiceTest {
    private static final String VALID_MD5 = "d41d8cd98f00b204e9800998ecf8427e";
    private static final int PART_SIZE = 5 * 1024 * 1024;

    private InterviewService interviewService;
    private InterviewRecordMapper interviewRecordMapper;
    private AnalysisJobMapper analysisJobMapper;
    private AudioUploadSessionMapper sessionMapper;
    private AudioStorageService audioStorageService;
    private AnalysisDispatcher analysisDispatcher;
    private OssProperties ossProperties;
    private AtomicInteger rollbackCount;
    private MultipartAudioUploadService service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
    }

    @BeforeEach
    void setUp() {
        interviewService = mock(InterviewService.class);
        interviewRecordMapper = mock(InterviewRecordMapper.class);
        analysisJobMapper = mock(AnalysisJobMapper.class);
        sessionMapper = mock(AudioUploadSessionMapper.class);
        audioStorageService = mock(AudioStorageService.class);
        analysisDispatcher = mock(AnalysisDispatcher.class);
        ossProperties = new OssProperties();
        ossProperties.setPartSize(PART_SIZE);
        ossProperties.setMaxMultipartFileSize(2L * 1024 * 1024 * 1024);
        ossProperties.setPartSignedUrlTtl(Duration.ofMinutes(15));
        ossProperties.setSessionTtl(Duration.ofHours(24));
        ossProperties.setCompletingTimeout(Duration.ofMinutes(2));

        rollbackCount = new AtomicInteger();
        PlatformTransactionManager txManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
                if (status.isRollbackOnly()) {
                    rollbackCount.incrementAndGet();
                }
            }

            @Override
            public void rollback(TransactionStatus status) {
                rollbackCount.incrementAndGet();
            }
        };

        service = new MultipartAudioUploadService(
                interviewService,
                interviewRecordMapper,
                analysisJobMapper,
                sessionMapper,
                audioStorageService,
                analysisDispatcher,
                ossProperties,
                txManager);
    }

    @Test
    void fullFlowInitSignPartsCompleteAndDispatchStageOne() {
        long fileSize = PART_SIZE + 1024L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(null);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-100");
        when(sessionMapper.insert(any(AudioUploadSession.class))).thenReturn(1);

        MultipartInitResponse initResp = service.init(
                12L, new MultipartInitRequest("round1.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(initResp.uploadId()).isEqualTo("up-100");
        assertThat(initResp.partSize()).isEqualTo(PART_SIZE);
        assertThat(initResp.totalParts()).isEqualTo(2);
        assertThat(initResp.resumed()).isFalse();
        assertThat(initResp.uploadedParts()).isEmpty();

        AudioUploadSession session = uploadingSession(12L, "up-100", initResp.objectKey(), fileSize, 2);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-100")).thenReturn(session);
        OffsetDateTime expires = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(15);
        when(audioStorageService.generatePresignedPartUploadUrl(
                eq(session.getObjectKey()), eq("up-100"), anyInt(), eq(Duration.ofMinutes(15))))
                .thenAnswer(inv -> new PresignedUrlResult(
                        "https://oss.example/part-" + inv.getArgument(2), expires));

        SignPartsResponse signResp = service.signParts(12L, "up-100", new SignPartsRequest(List.of(1, 2, 1)));
        assertThat(signResp.urls()).hasSize(2);
        assertThat(signResp.urls().get(0).partNumber()).isEqualTo(1);
        assertThat(signResp.urls().get(1).partNumber()).isEqualTo(2);

        List<UploadedPartInfo> uploaded = List.of(
                new UploadedPartInfo(1, PART_SIZE, "etag-1"),
                new UploadedPartInfo(2, 1024L, "etag-2"));
        when(sessionMapper.claimUploadingForCompleting("up-100")).thenReturn(1);
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-100")).thenReturn(uploaded);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-100"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(108L);

        JobAccepted accepted = service.complete(12L, "up-100");
        assertThat(accepted.jobId()).isEqualTo(108L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
        verify(audioStorageService).completeMultipartUpload(session.getObjectKey(), "up-100", uploaded);
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void initResumesExistingSessionAndReturnsUploadedPartsFromOss() {
        long fileSize = PART_SIZE * 2L + 500L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession existing = uploadingSession(12L, "up-existing", "interviews/12/original/a.mp3", fileSize, 3);
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(existing);
        List<UploadedPartInfo> ossParts = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(existing.getObjectKey(), "up-existing")).thenReturn(ossParts);

        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("a.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(resp.resumed()).isTrue();
        assertThat(resp.uploadId()).isEqualTo("up-existing");
        assertThat(resp.uploadedParts()).containsExactlyElementsOf(ossParts);
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());
    }

    @Test
    void initHandlesConcurrentDuplicateKeyByAbortingExtraUploadAndReturningWinner() {
        long fileSize = PART_SIZE * 2L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession winner = uploadingSession(12L, "up-winner", "interviews/12/original/w.mp3", fileSize, 2);
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(null, winner);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-loser");
        when(sessionMapper.insert(any(AudioUploadSession.class)))
                .thenThrow(new DuplicateKeyException("uk_active_interview"));
        when(audioStorageService.listUploadedParts(winner.getObjectKey(), "up-winner")).thenReturn(List.of());

        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("w.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(resp.uploadId()).isEqualTo("up-winner");
        assertThat(resp.resumed()).isTrue();
        verify(audioStorageService).abortMultipartUpload(anyString(), eq("up-loser"));
    }

    @Test
    void completeIsIdempotentWhenAlreadyCompletedAndRejectsInFlightCompleting() {
        InterviewRecord transcoding = pendingInterview(12L);
        transcoding.setAnalysisStatus(AnalysisStatus.TRANSCODING);
        when(interviewService.requireActiveInterview(12L)).thenReturn(transcoding);

        AudioUploadSession completed = uploadingSession(12L, "up-done", "interviews/12/original/a.mp3", PART_SIZE, 1);
        completed.setStatus(UploadSessionStatus.COMPLETED);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-done")).thenReturn(completed);
        when(sessionMapper.claimUploadingForCompleting("up-done")).thenReturn(0);
        AnalysisJob job = new AnalysisJob();
        job.setId(205L);
        when(analysisJobMapper.selectOne(any())).thenReturn(job);

        JobAccepted idempotent = service.complete(12L, "up-done");
        assertThat(idempotent.jobId()).isEqualTo(205L);
        assertThat(idempotent.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
        verify(audioStorageService, never()).completeMultipartUpload(anyString(), anyString(), any());

        AudioUploadSession inFlight = uploadingSession(12L, "up-busy", "interviews/12/original/b.mp3", PART_SIZE, 1);
        inFlight.setStatus(UploadSessionStatus.COMPLETING);
        inFlight.setUpdatedAt(LocalDateTime.now().minusSeconds(10));
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-busy")).thenReturn(inFlight);
        when(sessionMapper.claimUploadingForCompleting("up-busy")).thenReturn(0);

        assertThatThrownBy(() -> service.complete(12L, "up-busy"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void recoversTimedOutCompletingSessionWhenObjectExistsAndWhenMissing() {
        AudioUploadSession stuckExists = uploadingSession(12L, "up-stuck-1", "interviews/12/original/s1.mp3", PART_SIZE, 1);
        stuckExists.setStatus(UploadSessionStatus.COMPLETING);
        stuckExists.setUpdatedAt(LocalDateTime.now().minusMinutes(5));

        InterviewRecord pending = pendingInterview(12L);
        when(audioStorageService.doesObjectExist(stuckExists.getObjectKey())).thenReturn(true);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pending);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-stuck-1"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(301L);

        boolean compensated = service.recoverStuckCompletingSession(stuckExists);
        assertThat(compensated).isTrue();
        verify(sessionMapper).markCompleted(eq("up-stuck-1"), any(LocalDateTime.class));
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);

        AudioUploadSession stuckMissing = uploadingSession(13L, "up-stuck-2", "interviews/13/original/s2.mp3", PART_SIZE, 1);
        stuckMissing.setStatus(UploadSessionStatus.COMPLETING);
        stuckMissing.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        when(audioStorageService.doesObjectExist(stuckMissing.getObjectKey())).thenReturn(false);
        when(interviewRecordMapper.selectById(13L)).thenReturn(pendingInterview(13L));
        when(audioStorageService.listUploadedParts(stuckMissing.getObjectKey(), "up-stuck-2")).thenReturn(List.of());
        when(sessionMapper.compareAndSetCompletingIfTimedOut(
                "up-stuck-2", UploadSessionStatus.UPLOADING, 120L))
                .thenReturn(1);

        boolean rolledBack = service.recoverStuckCompletingSession(stuckMissing);
        assertThat(rolledBack).isFalse();
        verify(sessionMapper).compareAndSetCompletingIfTimedOut(
                "up-stuck-2", UploadSessionStatus.UPLOADING, 120L);
    }

    @Test
    void completeRejectsMissingOrWrongSizedPartsAndRollsBackToUploadingWithoutAbortingOss() {
        long fileSize = PART_SIZE + 2048L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-miss", "interviews/12/original/m.mp3", fileSize, 2);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-miss")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-miss")).thenReturn(1);
        when(sessionMapper.compareAndSetCompletingIfNotTimedOut(
                "up-miss", UploadSessionStatus.UPLOADING, 120L))
                .thenReturn(1);
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-miss"))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));

        assertThatThrownBy(() -> service.complete(12L, "up-miss"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("缺失分片: [2]")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        verify(sessionMapper).compareAndSetCompletingIfNotTimedOut(
                "up-miss", UploadSessionStatus.UPLOADING, 120L);
        verify(audioStorageService, never()).abortMultipartUpload(anyString(), anyString());
        verify(audioStorageService, never()).completeMultipartUpload(anyString(), anyString(), any());
    }

    @Test
    void completeConvergesWhenCompleteThrowsTimeoutButObjectAlreadyExistsInOss() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-timeout-ok", "interviews/12/original/ok.mp3", fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-timeout-ok")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-timeout-ok")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-timeout-ok")).thenReturn(uploaded);
        org.mockito.Mockito.doThrow(new RuntimeException("SocketTimeoutException during complete"))
                .when(audioStorageService).completeMultipartUpload(session.getObjectKey(), "up-timeout-ok", uploaded);
        when(audioStorageService.doesObjectExist(session.getObjectKey())).thenReturn(true);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-timeout-ok"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(701L);

        JobAccepted accepted = service.complete(12L, "up-timeout-ok");

        assertThat(accepted.jobId()).isEqualTo(701L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
        verify(sessionMapper, never()).compareAndSetStatus(
                "up-timeout-ok", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
        verify(sessionMapper).markCompleted(eq("up-timeout-ok"), any(LocalDateTime.class));
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void completeKeepsCompletingWhenCompleteThrowsUncertainErrorAndObjectNotYetConfirmed() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-timeout-wait", "interviews/12/original/wait.mp3", fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-timeout-wait")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-timeout-wait")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-timeout-wait")).thenReturn(uploaded);
        org.mockito.Mockito.doThrow(new RuntimeException("504 Gateway Timeout"))
                .when(audioStorageService).completeMultipartUpload(session.getObjectKey(), "up-timeout-wait", uploaded);
        when(audioStorageService.doesObjectExist(session.getObjectKey())).thenReturn(false);

        assertThatThrownBy(() -> service.complete(12L, "up-timeout-wait"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("504 Gateway Timeout");

        verify(sessionMapper, never()).compareAndSetStatus(
                "up-timeout-wait", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
        verify(sessionMapper, never()).compareAndSetCompletingIfNotTimedOut(
                "up-timeout-wait", UploadSessionStatus.UPLOADING, 120L);
        verify(audioStorageService, never()).deleteIfExists(anyString());
    }

    @Test
    void initRecoversTimedOutCompletingSessionWhenOssUploadGoneAndStartsFreshSession() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession stuck = uploadingSession(12L, "up-stuck-dead", "interviews/12/original/dead.mp3", fileSize, 1);
        stuck.setStatus(UploadSessionStatus.COMPLETING);
        stuck.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(stuck, (AudioUploadSession) null);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(pendingInterview(12L));
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.doesObjectExist(stuck.getObjectKey())).thenReturn(false);
        when(audioStorageService.listUploadedParts(stuck.getObjectKey(), "up-stuck-dead"))
                .thenThrow(new OSSException("no upload", "NoSuchUpload", "req-1", "host", null, null, null));
        when(sessionMapper.compareAndSetCompletingIfTimedOut(
                "up-stuck-dead", UploadSessionStatus.EXPIRED, 120L))
                .thenReturn(1);
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-fresh-1");
        when(sessionMapper.insert(any(AudioUploadSession.class))).thenReturn(1);

        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("fresh.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(resp.uploadId()).isEqualTo("up-fresh-1");
        assertThat(resp.resumed()).isFalse();
        verify(sessionMapper).compareAndSetCompletingIfTimedOut(
                "up-stuck-dead", UploadSessionStatus.EXPIRED, 120L);
    }

    @Test
    void completeRejectsAndDoesNotDispatchWhenMarkCompletedReturnsZero() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-lost-mark", "interviews/12/original/lost.mp3", fileSize, 1);
        AudioUploadSession abortedSession = uploadingSession(12L, "up-lost-mark", "interviews/12/original/lost.mp3", fileSize, 1);
        abortedSession.setStatus(UploadSessionStatus.ABORTED);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-lost-mark")).thenReturn(session, abortedSession);
        when(sessionMapper.claimUploadingForCompleting("up-lost-mark")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-lost-mark")).thenReturn(uploaded);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-lost-mark"), any(LocalDateTime.class))).thenReturn(0);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));

        assertThatThrownBy(() -> service.complete(12L, "up-lost-mark"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        assertThat(rollbackCount.get()).isEqualTo(1);
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(12L);
        verify(audioStorageService).deleteIfExists(session.getObjectKey());
    }

    @Test
    void completeDoesNotDeleteObjectWhenConcurrentRecoveryAlreadyBoundSameObject() {
        long fileSize = PART_SIZE;
        InterviewRecord pending = pendingInterview(12L);
        InterviewRecord alreadyBound = pendingInterview(12L);
        alreadyBound.setOriginalAudioKey("interviews/12/original/shared.mp3");
        alreadyBound.setAnalysisStatus(AnalysisStatus.TRANSCODING);
        when(interviewService.requireActiveInterview(12L)).thenReturn(pending, alreadyBound);

        AudioUploadSession session = uploadingSession(12L, "up-race", "interviews/12/original/shared.mp3", fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-race")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-race")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-race")).thenReturn(uploaded);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(0);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(alreadyBound);
        when(sessionMapper.markCompleted(eq("up-race"), any(LocalDateTime.class))).thenReturn(0);
        AudioUploadSession completedSession = uploadingSession(12L, "up-race", "interviews/12/original/shared.mp3", fileSize, 1);
        completedSession.setStatus(UploadSessionStatus.COMPLETED);
        when(sessionMapper.findByInterviewIdAndUploadIdForUpdate(12L, "up-race")).thenReturn(completedSession);
        AnalysisJob job = new AnalysisJob();
        job.setId(888L);
        when(analysisJobMapper.selectOne(any())).thenReturn(job);

        JobAccepted accepted = service.complete(12L, "up-race");

        assertThat(accepted.jobId()).isEqualTo(888L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
        verify(audioStorageService, never()).deleteIfExists(session.getObjectKey());
    }

    @Test
    void recoverStuckCompletingDeletesOrphanObjectAndAbortsWhenInterviewDeleted() {
        AudioUploadSession stuck = uploadingSession(12L, "up-deleted", "interviews/12/original/orphan.mp3", PART_SIZE, 1);
        stuck.setStatus(UploadSessionStatus.COMPLETING);
        stuck.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        InterviewRecord deleted = pendingInterview(12L);
        deleted.setDeleted(true);

        when(audioStorageService.doesObjectExist(stuck.getObjectKey())).thenReturn(true);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(0);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(deleted);
        when(sessionMapper.compareAndSetStatus("up-deleted", UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED))
                .thenReturn(1);

        boolean recovered = service.recoverStuckCompletingSession(stuck);

        assertThat(recovered).isFalse();
        verify(sessionMapper, never()).markCompleted(eq("up-deleted"), any(LocalDateTime.class));
        verify(sessionMapper).compareAndSetStatus("up-deleted", UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED);
        verify(audioStorageService).deleteIfExists(stuck.getObjectKey());
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void initAndSignPartsDoNotAbortOssWhenCasFailsAgainstConcurrentComplete() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));

        AudioUploadSession expiredUploading = uploadingSession(12L, "up-exp-race", "interviews/12/original/r.mp3", fileSize, 1);
        expiredUploading.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        AudioUploadSession nowCompleting = uploadingSession(12L, "up-exp-race", "interviews/12/original/r.mp3", fileSize, 1);
        nowCompleting.setStatus(UploadSessionStatus.COMPLETING);
        nowCompleting.setUpdatedAt(LocalDateTime.now());

        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(expiredUploading, nowCompleting);
        when(sessionMapper.compareAndSetStatus("up-exp-race", UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED))
                .thenReturn(0);

        assertThatThrownBy(() -> service.init(
                12L, new MultipartInitRequest("r.mp3", fileSize, VALID_MD5, "audio/mpeg")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("合并")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService, never()).abortMultipartUpload(anyString(), anyString());
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());

        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-exp-race")).thenReturn(expiredUploading, nowCompleting);
        assertThatThrownBy(() -> service.signParts(12L, "up-exp-race", new SignPartsRequest(List.of(1))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("合并")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(sessionMapper, times(3)).findByInterviewIdAndUploadId(12L, "up-exp-race");

        AudioUploadSession nowCompleted = uploadingSession(12L, "up-exp-race", "interviews/12/original/r.mp3", fileSize, 1);
        nowCompleted.setStatus(UploadSessionStatus.COMPLETED);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-exp-race")).thenReturn(expiredUploading, nowCompleted);
        assertThatThrownBy(() -> service.signParts(12L, "up-exp-race", new SignPartsRequest(List.of(1))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已完成")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        AudioUploadSession nowExpired = uploadingSession(12L, "up-exp-race", "interviews/12/original/r.mp3", fileSize, 1);
        nowExpired.setStatus(UploadSessionStatus.EXPIRED);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-exp-race")).thenReturn(expiredUploading, nowExpired);
        assertThatThrownBy(() -> service.signParts(12L, "up-exp-race", new SignPartsRequest(List.of(1))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已过期")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService, never()).abortMultipartUpload(anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void completeBindingConditionRequiresOriginalAudioKeyIsNull() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-cond", "interviews/12/original/c.mp3", fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-cond")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-cond")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-cond")).thenReturn(uploaded);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-cond"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(901L);

        service.complete(12L, "up-cond");

        ArgumentCaptor<LambdaUpdateWrapper<InterviewRecord>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(interviewRecordMapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("original_audio_key IS NULL");
    }

    @Test
    void completeKeepsCompletingWhenBothCompleteAndProbeFail() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-double-err", "interviews/12/original/d.mp3", fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-double-err")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-double-err")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-double-err")).thenReturn(uploaded);
        org.mockito.Mockito.doThrow(new RuntimeException("network reset"))
                .when(audioStorageService).completeMultipartUpload(session.getObjectKey(), "up-double-err", uploaded);
        when(audioStorageService.doesObjectExist(session.getObjectKey()))
                .thenThrow(new RuntimeException("probe timeout"));

        assertThatThrownBy(() -> service.complete(12L, "up-double-err"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("network reset");

        verify(sessionMapper, never()).compareAndSetStatus(
                "up-double-err", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
    }

    @Test
    void initRecoversTimedOutCompletingSessionWhenObjectExistsAndRejectsDuplicateUpload() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession stuck = uploadingSession(12L, "up-stuck-done", "interviews/12/original/done.mp3", fileSize, 1);
        stuck.setStatus(UploadSessionStatus.COMPLETING);
        stuck.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(stuck);
        when(audioStorageService.doesObjectExist(stuck.getObjectKey())).thenReturn(true);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-stuck-done"), any(LocalDateTime.class))).thenReturn(1);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(777L);

        assertThatThrownBy(() -> service.init(
                12L, new MultipartInitRequest("done.mp3", fileSize, VALID_MD5, "audio/mpeg")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已完成合并")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());
    }

    @Test
    void initRecoversTimedOutCompletingSessionAndResumesSameFileWhenOssPartsStillAlive() {
        long fileSize = PART_SIZE * 2L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession stuck = uploadingSession(12L, "up-stuck-resume", "interviews/12/original/res.mp3", fileSize, 2);
        stuck.setStatus(UploadSessionStatus.COMPLETING);
        stuck.setUpdatedAt(LocalDateTime.now().minusMinutes(5));

        AudioUploadSession rolledBack = uploadingSession(12L, "up-stuck-resume", "interviews/12/original/res.mp3", fileSize, 2);
        rolledBack.setStatus(UploadSessionStatus.UPLOADING);

        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(stuck, rolledBack);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.doesObjectExist(stuck.getObjectKey())).thenReturn(false);
        List<UploadedPartInfo> parts = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(stuck.getObjectKey(), "up-stuck-resume")).thenReturn(parts);
        when(sessionMapper.compareAndSetCompletingIfTimedOut(
                "up-stuck-resume", UploadSessionStatus.UPLOADING, 120L))
                .thenReturn(1);

        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("res.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(resp.resumed()).isTrue();
        assertThat(resp.uploadId()).isEqualTo("up-stuck-resume");
        assertThat(resp.uploadedParts()).containsExactlyElementsOf(parts);
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());
    }

    @Test
    void initFileSwitchDoesNotAbortOssWhenCasFailsAgainstConcurrentComplete() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession oldUploading = uploadingSession(12L, "up-switch", "interviews/12/original/old.mp3", fileSize, 1);
        AudioUploadSession nowCompleting = uploadingSession(12L, "up-switch", "interviews/12/original/old.mp3", fileSize, 1);
        nowCompleting.setStatus(UploadSessionStatus.COMPLETING);
        nowCompleting.setUpdatedAt(LocalDateTime.now());

        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(oldUploading, nowCompleting);
        when(sessionMapper.compareAndSetStatus("up-switch", UploadSessionStatus.UPLOADING, UploadSessionStatus.ABORTED))
                .thenReturn(0);

        String otherMd5 = "00000000000000000000000000000001";
        assertThatThrownBy(() -> service.init(
                12L, new MultipartInitRequest("new.mp3", fileSize, otherMd5, "audio/mpeg")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("合并")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService, never()).abortMultipartUpload(anyString(), anyString());
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());
    }

    @Test
    void completeDeletesUnboundObjectWhenAnotherUploadAlreadyBoundDifferentKey() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-loser-bind", "interviews/12/original/loser.mp3", fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-loser-bind")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-loser-bind")).thenReturn(1);
        List<UploadedPartInfo> uploaded = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-loser-bind")).thenReturn(uploaded);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(0);

        InterviewRecord boundByOther = pendingInterview(12L);
        boundByOther.setOriginalAudioKey("interviews/12/original/winner-from-audio-service.mp3");
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(boundByOther);
        when(sessionMapper.compareAndSetStatus("up-loser-bind", UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED))
                .thenReturn(1);

        assertThatThrownBy(() -> service.complete(12L, "up-loser-bind"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService).deleteIfExists("interviews/12/original/loser.mp3");
        verify(sessionMapper).compareAndSetStatus("up-loser-bind", UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED);
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void recoverStuckCompletingDoubleChecksObjectExistenceAfterNoSuchUploadForLateOssMerge() {
        AudioUploadSession stuck = uploadingSession(12L, "up-late-merge", "interviews/12/original/late.mp3", PART_SIZE, 1);
        stuck.setStatus(UploadSessionStatus.COMPLETING);
        stuck.setUpdatedAt(LocalDateTime.now().minusMinutes(5));

        when(audioStorageService.doesObjectExist(stuck.getObjectKey())).thenReturn(false, true);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.listUploadedParts(stuck.getObjectKey(), "up-late-merge"))
                .thenThrow(new OSSException("no upload", "NoSuchUpload", "req-2", "host", null, null, null));
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-late-merge"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(909L);

        boolean recovered = service.recoverStuckCompletingSession(stuck);

        assertThat(recovered).isTrue();
        verify(sessionMapper).markCompleted(eq("up-late-merge"), any(LocalDateTime.class));
        verify(sessionMapper, never()).compareAndSetStatus(
                "up-late-merge", UploadSessionStatus.COMPLETING, UploadSessionStatus.EXPIRED);
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void initRecoversLateMergedObjectOnNoSuchUploadInsteadOfExpiringOrphan() {
        long fileSize = PART_SIZE;
        String key = "interviews/12/original/late-init.mp3";
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession active = uploadingSession(12L, "up-late-init", key, fileSize, 1);
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(active);
        when(audioStorageService.listUploadedParts(key, "up-late-init"))
                .thenThrow(new OSSException("no upload", "NoSuchUpload", "req-f1", "host", null, null, null));
        when(audioStorageService.doesObjectExist(key)).thenReturn(true);
        when(sessionMapper.compareAndSetStatus("up-late-init", UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING))
                .thenReturn(1);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-late-init"), any(LocalDateTime.class))).thenReturn(1);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(910L);

        assertThatThrownBy(() -> service.init(
                12L, new MultipartInitRequest("late.mp3", fileSize, VALID_MD5, "audio/mpeg")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已完成合并")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(sessionMapper, never()).compareAndSetStatus(
                "up-late-init", UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED);
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());
    }

    @Test
    void initFileSwitchDeletesLateMergedObjectWhenAbortReceivesNoSuchUpload() {
        long fileSize = PART_SIZE;
        String oldKey = "interviews/12/original/old-late.mp3";
        Set<String> fakeOssObjects = ConcurrentHashMap.newKeySet();
        fakeOssObjects.add(oldKey);

        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession oldSession = uploadingSession(12L, "up-old-late", oldKey, fileSize, 1);
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(oldSession);
        when(sessionMapper.compareAndSetStatus("up-old-late", UploadSessionStatus.UPLOADING, UploadSessionStatus.ABORTED))
                .thenReturn(1);
        when(audioStorageService.doesObjectExist(oldKey)).thenAnswer(inv -> fakeOssObjects.contains(oldKey));
        doAnswer(inv -> {
            fakeOssObjects.remove(inv.getArgument(0));
            return null;
        }).when(audioStorageService).deleteIfExists(oldKey);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-new-file");
        when(sessionMapper.insert(any(AudioUploadSession.class))).thenReturn(1);

        String newMd5 = "11111111111111111111111111111111";
        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("new.mp3", fileSize, newMd5, "audio/mpeg"));

        assertThat(resp.uploadId()).isEqualTo("up-new-file");
        assertThat(fakeOssObjects).doesNotContain(oldKey);
        verify(audioStorageService).deleteIfExists(oldKey);
    }

    @Test
    void recoverStuckCompletingRejectsUnexpiredSnapshotAndRespectsCutoffCasAgainstAba() {
        AudioUploadSession freshCompleting = uploadingSession(12L, "up-fresh-c", "interviews/12/original/f.mp3", PART_SIZE, 1);
        freshCompleting.setStatus(UploadSessionStatus.COMPLETING);
        freshCompleting.setUpdatedAt(LocalDateTime.now().minusSeconds(10));

        assertThat(service.recoverStuckCompletingSession(freshCompleting)).isFalse();
        verify(audioStorageService, never()).doesObjectExist(anyString());

        AudioUploadSession staleSnapshot = uploadingSession(12L, "up-aba", "interviews/12/original/aba.mp3", PART_SIZE, 1);
        staleSnapshot.setStatus(UploadSessionStatus.COMPLETING);
        staleSnapshot.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        when(audioStorageService.doesObjectExist(staleSnapshot.getObjectKey())).thenReturn(false);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.listUploadedParts(staleSnapshot.getObjectKey(), "up-aba")).thenReturn(List.of());
        when(sessionMapper.compareAndSetCompletingIfTimedOut(
                "up-aba", UploadSessionStatus.UPLOADING, 120L))
                .thenReturn(0);

        when(sessionMapper.findStuckCompletingSessions(any(LocalDateTime.class))).thenReturn(List.of(staleSnapshot));
        int handled = service.recoverStuckCompletingSessions();
        assertThat(handled).isZero();
        verify(sessionMapper, never()).compareAndSetStatus(
                "up-aba", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
    }

    @Test
    void recoverStuckCompletingDeletedInterviewRequiresTimedOutCasBeforeAbortAndCleansLateMergedObject() {
        String key = "interviews/12/original/del-late.mp3";
        AudioUploadSession stuck = uploadingSession(12L, "up-del-late", key, PART_SIZE, 1);
        stuck.setStatus(UploadSessionStatus.COMPLETING);
        stuck.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        InterviewRecord deleted = pendingInterview(12L);
        deleted.setDeleted(true);

        // First HEAD=false, CAS COMPLETING->ABORTED succeeds, then late merge appears before delete check
        when(audioStorageService.doesObjectExist(key)).thenReturn(false, true);
        when(interviewRecordMapper.selectById(12L)).thenReturn(deleted);
        when(sessionMapper.compareAndSetCompletingIfTimedOut(
                "up-del-late", UploadSessionStatus.ABORTED, 120L))
                .thenReturn(1);

        boolean completed = service.recoverStuckCompletingSession(stuck);
        assertThat(completed).isFalse();
        verify(sessionMapper).compareAndSetCompletingIfTimedOut(
                "up-del-late", UploadSessionStatus.ABORTED, 120L);
        verify(audioStorageService).abortMultipartUpload(key, "up-del-late");
        verify(audioStorageService).deleteIfExists(key);

        // B1: If CAS fails (another worker/attempt already changed status/updated_at), MUST NOT call abort or delete!
        String key2 = "interviews/13/original/del-cas0.mp3";
        AudioUploadSession stuck2 = uploadingSession(13L, "up-del-cas0", key2, PART_SIZE, 1);
        stuck2.setStatus(UploadSessionStatus.COMPLETING);
        stuck2.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        InterviewRecord deleted2 = pendingInterview(13L);
        deleted2.setDeleted(true);
        when(audioStorageService.doesObjectExist(key2)).thenReturn(false);
        when(interviewRecordMapper.selectById(13L)).thenReturn(deleted2);
        when(sessionMapper.compareAndSetCompletingIfTimedOut(
                "up-del-cas0", UploadSessionStatus.ABORTED, 120L))
                .thenReturn(0);

        assertThat(service.recoverStuckCompletingSession(stuck2)).isFalse();
        verify(audioStorageService, never()).abortMultipartUpload(key2, "up-del-cas0");
        verify(audioStorageService, never()).deleteIfExists(key2);
    }

    @Test
    void initAbortsOssUploadWhenLockedInterviewDeletedBeforeSessionInsert() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(null);
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-orphan-prevented");

        InterviewRecord deletedAtLock = pendingInterview(12L);
        deletedAtLock.setDeleted(true);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(deletedAtLock);

        assertThatThrownBy(() -> service.init(
                12L, new MultipartInitRequest("race.mp3", fileSize, VALID_MD5, "audio/mpeg")))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);

        verify(sessionMapper, never()).insert(any(AudioUploadSession.class));
        verify(audioStorageService).abortMultipartUpload(anyString(), eq("up-orphan-prevented"));
    }

    @Test
    void completeRejectsInconsistentSameObjectSessionWithoutDeletingBoundOssObject() {
        long fileSize = PART_SIZE;
        String key = "interviews/12/original/bound-inconsistent.mp3";
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-inconsistent", key, fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-inconsistent")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-inconsistent")).thenReturn(1);
        when(audioStorageService.listUploadedParts(key, "up-inconsistent"))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(0);

        InterviewRecord alreadyBound = pendingInterview(12L);
        alreadyBound.setOriginalAudioKey(key);
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(alreadyBound);
        when(sessionMapper.markCompleted(eq("up-inconsistent"), any(LocalDateTime.class))).thenReturn(0);

        AudioUploadSession corruptedSession = uploadingSession(12L, "up-inconsistent", key, fileSize, 1);
        corruptedSession.setStatus(UploadSessionStatus.ABORTED);
        when(sessionMapper.findByInterviewIdAndUploadIdForUpdate(12L, "up-inconsistent")).thenReturn(corruptedSession);

        assertThatThrownBy(() -> service.complete(12L, "up-inconsistent"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService, never()).deleteIfExists(key);
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void completeReturnsIdempotentAcceptedWhenRecoveryConcurrentlyDispatchedBoundObject() {
        long fileSize = PART_SIZE;
        String key = "interviews/12/original/dispatch-race.mp3";
        InterviewRecord pending = pendingInterview(12L);
        InterviewRecord transcoding = pendingInterview(12L);
        transcoding.setOriginalAudioKey(key);
        transcoding.setAnalysisStatus(AnalysisStatus.TRANSCODING);

        when(interviewService.requireActiveInterview(12L)).thenReturn(pending, transcoding);
        AudioUploadSession session = uploadingSession(12L, "up-disp-race", key, fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-disp-race")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-disp-race")).thenReturn(1);
        when(audioStorageService.listUploadedParts(key, "up-disp-race"))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-disp-race"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L))
                .thenThrow(new BusinessException(ErrorCode.INVALID_STATE, "already dispatched"));
        when(interviewRecordMapper.selectById(12L)).thenReturn(transcoding);
        AnalysisJob job = new AnalysisJob();
        job.setId(955L);
        when(analysisJobMapper.selectOne(any())).thenReturn(job);

        JobAccepted accepted = service.complete(12L, "up-disp-race");

        assertThat(accepted.jobId()).isEqualTo(955L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
    }

    @Test
    void completeAbortsSessionInsteadOfRollingBackToUploadingWhenAnotherAudioAlreadyBound() {
        long fileSize = PART_SIZE;
        String key = "interviews/12/original/stale-session.mp3";
        InterviewRecord alreadyBoundOther = pendingInterview(12L);
        alreadyBoundOther.setOriginalAudioKey("interviews/12/original/legacy-winner.mp3");
        when(interviewService.requireActiveInterview(12L)).thenReturn(alreadyBoundOther);

        AudioUploadSession session = uploadingSession(12L, "up-stale-bound", key, fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-stale-bound")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-stale-bound")).thenReturn(1);
        when(sessionMapper.compareAndSetCompletingIfNotTimedOut(
                "up-stale-bound", UploadSessionStatus.ABORTED, 120L))
                .thenReturn(1);
        when(audioStorageService.doesObjectExist(key)).thenReturn(false);

        assertThatThrownBy(() -> service.complete(12L, "up-stale-bound"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService).abortMultipartUpload(key, "up-stale-bound");
        verify(sessionMapper).compareAndSetCompletingIfNotTimedOut(
                "up-stale-bound", UploadSessionStatus.ABORTED, 120L);
        verify(sessionMapper, never()).compareAndSetStatus("up-stale-bound", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
    }

    @Test
    void staleCompleteExceedingOwnerWindowNeverRollsBackFreshCompletingAttempt() {
        long fileSize = PART_SIZE;
        String key = "interviews/12/original/b1-stale.mp3";
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-b1-stale", key, fileSize, 1);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-b1-stale")).thenReturn(session);
        when(sessionMapper.claimUploadingForCompleting("up-b1-stale")).thenReturn(1);

        // Simulate C1 claiming at t=0, then listUploadedParts blocking for 125 seconds (> 120s completingTimeout)
        java.util.concurrent.atomic.AtomicLong fakeNanos = new java.util.concurrent.atomic.AtomicLong(1_000_000L);
        service.setNanoTimeSupplier(fakeNanos::get);
        when(audioStorageService.listUploadedParts(key, "up-b1-stale")).thenAnswer(inv -> {
            fakeNanos.addAndGet(Duration.ofSeconds(125).toNanos());
            throw new RuntimeException("slow network error after ownership expired");
        });

        assertThatThrownBy(() -> service.complete(12L, "up-b1-stale"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("slow network error");

        verify(sessionMapper, never()).compareAndSetStatus(
                eq("up-b1-stale"), eq(UploadSessionStatus.COMPLETING), any());
        verify(sessionMapper, never()).compareAndSetCompletingIfNotTimedOut(
                eq("up-b1-stale"), any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void expiredRecoveryNeverCallsOssAbortWhenTimedOutExpireCasFailsAgainstFreshC2() {
        String key = "interviews/12/original/b1-exp-r1.mp3";
        AudioUploadSession staleSnapshot = uploadingSession(12L, "up-b1-exp", key, PART_SIZE, 1);
        staleSnapshot.setStatus(UploadSessionStatus.COMPLETING);
        staleSnapshot.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        staleSnapshot.setExpiresAt(LocalDateTime.now().minusSeconds(1));

        when(audioStorageService.doesObjectExist(key)).thenReturn(false);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pendingInterview(12L));
        when(audioStorageService.listUploadedParts(key, "up-b1-exp")).thenReturn(List.of());
        when(sessionMapper.expireTimedOutCompletingSession("up-b1-exp", 120L)).thenReturn(0);

        assertThat(service.recoverStuckCompletingSession(staleSnapshot)).isFalse();
        verify(audioStorageService, never()).abortMultipartUpload(key, "up-b1-exp");
        verify(audioStorageService, never()).deleteIfExists(key);
    }

    @Test
    void initDoesNotBlindlyAbortOssWhenDbInsertThrowsAmbiguousErrorAndInterviewStillPending() {
        long fileSize = PART_SIZE;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(null);
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-ambig-1");
        when(sessionMapper.lockInterviewRecordForUpdate(12L)).thenReturn(pendingInterview(12L));
        when(sessionMapper.insert(any(AudioUploadSession.class)))
                .thenThrow(new RuntimeException("connection reset after commit"));

        assertThatThrownBy(() -> service.init(
                12L, new MultipartInitRequest("ambig.mp3", fileSize, VALID_MD5, "audio/mpeg")))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("connection reset");

        // Still PENDING+NULL and no competing session: MUST NOT blindly abort potentially committed upload
        verify(audioStorageService, never()).abortMultipartUpload(anyString(), eq("up-ambig-1"));
    }

    @Test
    void completeRejectsExpiredUploadingSessionAndAbortsItInsteadOfMerging() {
        long fileSize = PART_SIZE;
        String key = "interviews/12/original/p2-1-exp.mp3";
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession expiredSession = uploadingSession(12L, "up-expired-c", key, fileSize, 1);
        expiredSession.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-expired-c")).thenReturn(expiredSession);
        when(sessionMapper.claimUploadingForCompleting("up-expired-c")).thenReturn(0);
        when(sessionMapper.compareAndSetStatus("up-expired-c", UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED))
                .thenReturn(1);
        when(audioStorageService.doesObjectExist(key)).thenReturn(false);

        assertThatThrownBy(() -> service.complete(12L, "up-expired-c"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已过期")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService).abortMultipartUpload(key, "up-expired-c");
        verify(audioStorageService, never()).completeMultipartUpload(anyString(), anyString(), any());
    }

    @Test
    void completeIdempotentPathRejectsNullJobIdInsteadOfReturningInvalidContract() {
        InterviewRecord transcoding = pendingInterview(12L);
        transcoding.setAnalysisStatus(AnalysisStatus.TRANSCODING);
        when(interviewService.requireActiveInterview(12L)).thenReturn(transcoding);

        AudioUploadSession completed = uploadingSession(12L, "up-no-job", "interviews/12/original/nj.mp3", PART_SIZE, 1);
        completed.setStatus(UploadSessionStatus.COMPLETED);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-no-job")).thenReturn(completed);
        when(sessionMapper.claimUploadingForCompleting("up-no-job")).thenReturn(0);
        when(analysisJobMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.complete(12L, "up-no-job"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    private InterviewRecord pendingInterview(Long id) {
        InterviewRecord record = new InterviewRecord();
        record.setId(id);
        record.setUserId(1L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        record.setDeleted(false);
        return record;
    }

    private AudioUploadSession uploadingSession(
            Long interviewId, String uploadId, String objectKey, long fileSize, int totalParts) {
        AudioUploadSession session = new AudioUploadSession();
        session.setId(1L);
        session.setUserId(1L);
        session.setInterviewId(interviewId);
        session.setFileName("audio.mp3");
        session.setContentType("audio/mpeg");
        session.setFileMd5(VALID_MD5);
        session.setFileSize(fileSize);
        session.setPartSize(PART_SIZE);
        session.setTotalParts(totalParts);
        session.setObjectKey(objectKey);
        session.setUploadId(uploadId);
        session.setStatus(UploadSessionStatus.UPLOADING);
        session.setExpiresAt(LocalDateTime.now().plusHours(24));
        session.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        session.setUpdatedAt(LocalDateTime.now().minusMinutes(1));
        return session;
    }
}
