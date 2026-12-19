package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.multipart.MultipartFile;

@ExtendWith(MockitoExtension.class)
class AudioServiceTest {
    @Mock
    private InterviewService interviewService;
    @Mock
    private InterviewRecordMapper interviewRecordMapper;
    @Mock
    private AudioStorageService audioStorageService;
    @Mock
    private AnalysisDispatcher analysisDispatcher;
    @Mock
    private AnalysisJobMapper analysisJobMapper;
    @Mock
    private AudioUploadSessionMapper sessionMapper;

    private OssProperties ossProperties;
    private AudioService audioService;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
    }

    @BeforeEach
    void setUp() {
        ossProperties = new OssProperties();
        ossProperties.setSignedUrlTtl(Duration.ofMinutes(30));
        PlatformTransactionManager txManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };
        audioService = new AudioService(
                interviewService,
                interviewRecordMapper,
                audioStorageService,
                analysisDispatcher,
                ossProperties,
                analysisJobMapper,
                sessionMapper,
                txManager);
    }

    @Test
    void uploadAudioValidatesExtensionAndSizeLimit() {
        MockMultipartFile emptyFile = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[0]);
        assertThatThrownBy(() -> audioService.uploadAudio(1L, emptyFile))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        MockMultipartFile badExt = new MockMultipartFile("file", "notes.txt", "text/plain", "hello".getBytes());
        assertThatThrownBy(() -> audioService.uploadAudio(1L, badExt))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        MultipartFile oversized = mock(MultipartFile.class);
        when(oversized.isEmpty()).thenReturn(false);
        when(oversized.getSize()).thenReturn(AudioService.MAX_AUDIO_FILE_SIZE + 1);
        assertThatThrownBy(() -> audioService.uploadAudio(1L, oversized))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        verify(audioStorageService, never()).upload(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void uploadAudioUploadsToOssAndDispatchesJob() {
        InterviewRecord record = new InterviewRecord();
        record.setId(7L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(7L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(7L)).thenReturn(55L);

        MockMultipartFile file = new MockMultipartFile("file", "Interview.M4A", "audio/mp4", new byte[] {1, 2, 3, 4});
        JobAccepted accepted = audioService.uploadAudio(7L, file);

        assertThat(accepted.jobId()).isEqualTo(55L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(audioStorageService).upload(keyCaptor.capture(), any(InputStream.class), eq(4L), eq("audio/mp4"));
        assertThat(keyCaptor.getValue()).startsWith("interviews/7/original/").endsWith(".m4a");
        verify(analysisDispatcher).dispatchTranscribeAndProofread(7L);
    }

    @Test
    void uploadAudioRejectsNonPendingInterviewWithConflict() {
        InterviewRecord record = new InterviewRecord();
        record.setId(8L);
        record.setAnalysisStatus(AnalysisStatus.TRANSCRIBING);
        when(interviewService.requireActiveInterview(8L)).thenReturn(record);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2});
        assertThatThrownBy(() -> audioService.uploadAudio(8L, file))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void uploadAudioCleansUpOssObjectWhenConcurrentUpdateFails() {
        InterviewRecord record = new InterviewRecord();
        record.setId(9L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(9L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(0);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2});
        assertThatThrownBy(() -> audioService.uploadAudio(9L, file))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService).deleteIfExists(anyString());
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(anyLong());
    }

    @Test
    @SuppressWarnings("unchecked")
    void uploadAudioRequiresNullOriginalAudioKeyAndClearsAudioMd5ToPreventMismatch() {
        InterviewRecord record = new InterviewRecord();
        record.setId(11L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(11L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(11L)).thenReturn(66L);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        audioService.uploadAudio(11L, file);

        ArgumentCaptor<LambdaUpdateWrapper<InterviewRecord>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(interviewRecordMapper).update(isNull(), captor.capture());
        LambdaUpdateWrapper<InterviewRecord> wrapper = captor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("original_audio_key IS NULL");
        assertThat(wrapper.getSqlSet()).contains("audio_md5=");
        String md5ParamKey = extractParamKeyForColumn(wrapper.getSqlSet(), "audio_md5");
        assertThat(wrapper.getParamNameValuePairs()).containsKey(md5ParamKey);
        assertThat(wrapper.getParamNameValuePairs().get(md5ParamKey)).isNull();
    }

    @Test
    void uploadAudioDeletesObjectWhenStorageUploadThrowsRuntimeException() {
        InterviewRecord record = new InterviewRecord();
        record.setId(13L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(13L)).thenReturn(record);
        org.mockito.Mockito.doThrow(new RuntimeException("OSS put timeout"))
                .when(audioStorageService).upload(anyString(), any(), anyLong(), anyString());

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        assertThatThrownBy(() -> audioService.uploadAudio(13L, file))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("OSS put timeout");

        verify(audioStorageService).deleteIfExists(anyString());
        verify(interviewRecordMapper, never()).update(any(), any());
    }

    @Test
    void uploadAudioStaysConservativeWhenLockedProbeStillPendingAndDeletesOnlyWhenRuledOut() {
        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class)))
                .thenThrow(new RuntimeException("DB connection dropped"));

        // Case 1 (B2): Locked row is STILL PENDING + originalAudioKey IS NULL -> original UPDATE may still commit!
        // MUST NOT delete the OSS object (would risk dangling reference).
        InterviewRecord pendingRecord = new InterviewRecord();
        pendingRecord.setId(14L);
        pendingRecord.setDeleted(false);
        pendingRecord.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(14L)).thenReturn(pendingRecord);
        when(sessionMapper.lockInterviewRecordForUpdate(14L)).thenReturn(pendingRecord);

        assertThatThrownBy(() -> audioService.uploadAudio(14L, file))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("DB connection dropped");
        ArgumentCaptor<String> uploadedKey1 = ArgumentCaptor.forClass(String.class);
        verify(audioStorageService).upload(uploadedKey1.capture(), any(), anyLong(), anyString());
        verify(audioStorageService, never()).deleteIfExists(uploadedKey1.getValue());

        // Case 2: Locked row already bound THIS key (lost commit ack) -> MUST NOT delete.
        InterviewRecord record2 = new InterviewRecord();
        record2.setId(15L);
        record2.setDeleted(false);
        record2.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(15L)).thenReturn(record2);
        ArgumentCaptor<String> uploadedKey2 = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.doNothing().when(audioStorageService)
                .upload(uploadedKey2.capture(), any(), anyLong(), anyString());
        when(sessionMapper.lockInterviewRecordForUpdate(15L)).thenAnswer(inv -> {
            InterviewRecord committed = new InterviewRecord();
            committed.setId(15L);
            committed.setDeleted(false);
            committed.setAnalysisStatus(AnalysisStatus.PENDING);
            committed.setOriginalAudioKey(uploadedKey2.getValue());
            return committed;
        });

        assertThatThrownBy(() -> audioService.uploadAudio(15L, file))
                .isInstanceOf(RuntimeException.class);
        verify(audioStorageService, never()).deleteIfExists(uploadedKey2.getValue());

        // Case 3: Locked row is deleted or bound to a DIFFERENT key -> original UPDATE can NEVER succeed -> safe to delete!
        InterviewRecord record3 = new InterviewRecord();
        record3.setId(17L);
        record3.setDeleted(false);
        record3.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(17L)).thenReturn(record3);
        ArgumentCaptor<String> uploadedKey3 = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.doNothing().when(audioStorageService)
                .upload(uploadedKey3.capture(), any(), anyLong(), anyString());
        InterviewRecord boundToOther = new InterviewRecord();
        boundToOther.setId(17L);
        boundToOther.setDeleted(false);
        boundToOther.setAnalysisStatus(AnalysisStatus.PENDING);
        boundToOther.setOriginalAudioKey("interviews/17/original/other-winner.mp3");
        when(sessionMapper.lockInterviewRecordForUpdate(17L)).thenReturn(boundToOther);

        assertThatThrownBy(() -> audioService.uploadAudio(17L, file))
                .isInstanceOf(RuntimeException.class);
        verify(audioStorageService).deleteIfExists(uploadedKey3.getValue());
    }

    @Test
    void uploadAudioReturnsValidJobIdWhenRecoveryConcurrentlyDispatchedAndRejectsWhenJobMissing() {
        InterviewRecord record = new InterviewRecord();
        record.setId(16L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(16L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(16L))
                .thenThrow(new BusinessException(ErrorCode.INVALID_STATE, "already dispatched"));

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.doNothing().when(audioStorageService)
                .upload(keyCaptor.capture(), any(), anyLong(), anyString());
        when(interviewRecordMapper.selectById(16L)).thenAnswer(inv -> {
            InterviewRecord dispatched = new InterviewRecord();
            dispatched.setId(16L);
            dispatched.setDeleted(false);
            dispatched.setOriginalAudioKey(keyCaptor.getValue());
            dispatched.setAnalysisStatus(AnalysisStatus.TRANSCODING);
            return dispatched;
        });

        // Case 1 (B4): Confirmed existing job -> return non-null jobId
        AnalysisJob existingJob = new AnalysisJob();
        existingJob.setId(888L);
        when(analysisJobMapper.selectOne(any())).thenReturn(existingJob);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        JobAccepted accepted = audioService.uploadAudio(16L, file);
        assertThat(accepted.jobId()).isEqualTo(888L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);

        // Case 2 (B4): No job found -> MUST NOT return JobAccepted(null, ...); propagate INVALID_STATE
        when(analysisJobMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> audioService.uploadAudio(16L, file))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    private static String extractParamKeyForColumn(String sqlSet, String column) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile(column + "=\\#\\{ew\\.paramNameValuePairs\\.([^}]+)\\}")
                .matcher(sqlSet);
        assertThat(matcher.find()).as("expected %s binding in %s", column, sqlSet).isTrue();
        return matcher.group(1);
    }

    @Test
    void uploadAudioRejectsPendingInterviewThatAlreadyHasOriginalAudioKey() {
        InterviewRecord record = new InterviewRecord();
        record.setId(12L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        record.setOriginalAudioKey("interviews/12/original/existing.mp3");
        when(interviewService.requireActiveInterview(12L)).thenReturn(record);

        MockMultipartFile file = new MockMultipartFile("file", "b.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        assertThatThrownBy(() -> audioService.uploadAudio(12L, file))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService, never()).upload(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void getAudioUrlPrefersNormalizedKeyAndFallsBackToOriginal() {
        InterviewRecord record = new InterviewRecord();
        record.setId(10L);
        record.setOriginalAudioKey("interviews/10/original/raw.m4a");
        record.setNormalizedAudioKey("interviews/10/normalized/mono.mp3");
        when(interviewService.requireActiveInterview(10L)).thenReturn(record);
        PresignedUrlResult expected = new PresignedUrlResult(
                "https://oss.example/mono.mp3", OffsetDateTime.parse("2026-12-02T20:00:00+08:00"));
        when(audioStorageService.generatePresignedUrl("interviews/10/normalized/mono.mp3", Duration.ofMinutes(30)))
                .thenReturn(expected);

        PresignedUrlResult result = audioService.getAudioUrl(10L);
        assertThat(result).isEqualTo(expected);

        record.setNormalizedAudioKey(null);
        when(audioStorageService.generatePresignedUrl("interviews/10/original/raw.m4a", Duration.ofMinutes(30)))
                .thenReturn(expected);
        assertThat(audioService.getAudioUrl(10L)).isEqualTo(expected);

        record.setOriginalAudioKey(null);
        assertThatThrownBy(() -> audioService.getAudioUrl(10L))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }
}
