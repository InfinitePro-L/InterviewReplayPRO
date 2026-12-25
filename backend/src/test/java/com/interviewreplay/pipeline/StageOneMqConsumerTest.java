package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.media.FfmpegAudioPreprocessor;
import com.interviewreplay.integration.media.MediaProcessingException;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

class StageOneMqConsumerTest {

    private InMemoryPipelineStore store;
    private AudioStorageService storageService;
    private AudioPreprocessor preprocessor;
    private AsrClient asrClient;
    private LlmClient llmClient;
    private StageOneExecutor executor;
    private AnalysisMqProperties mqProperties;
    private StageOneMqConsumer consumer;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        storageService = mock(AudioStorageService.class);
        preprocessor = mock(AudioPreprocessor.class);
        asrClient = mock(AsrClient.class);
        llmClient = mock(LlmClient.class);
        OssProperties ossProperties = new OssProperties();
        PlatformTransactionManager txManager = InMemoryPipelineStore.newTransactionManager();
        executor = new StageOneExecutor(
                store, storageService, preprocessor, asrClient, llmClient, ossProperties, txManager);
        executor.setAsrPollingConfig(0L, 5);

        mqProperties = new AnalysisMqProperties();
        mqProperties.setStage1ConsumeThreadMin(2);
        mqProperties.setStage1ConsumeThreadMax(4);
        mqProperties.setStage1ConsumeTimeoutMinutes(60L);
        mqProperties.setMaxReconsumeTimes(3);
        mqProperties.setStage1MaxReconsumeTimes(6);
        consumer = new StageOneMqConsumer(store, executor, mqProperties);
    }

    @Test
    void prepareStartAppliesTimeoutAndConcurrencySettings() {
        DefaultMQPushConsumer pushConsumer = mock(DefaultMQPushConsumer.class);
        consumer.prepareStart(pushConsumer);

        verify(pushConsumer).setConsumeThreadMin(2);
        verify(pushConsumer).setConsumeThreadMax(4);
        verify(pushConsumer).setConsumeTimeout(60L);
        verify(pushConsumer).setMaxReconsumeTimes(6);
    }

    @Test
    void claimsQueuedJobExecutesAndSucceeds() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        stubSuccessfulStageOne();

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void skipsDuplicateOrTerminalDeliveryWithoutRunningExecutor() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob runningJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.RUNNING);
        AnalysisJob doneJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.SUCCEEDED);

        consumer.onMessage(new AnalysisJobMessage(runningJob.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));
        consumer.onMessage(new AnalysisJobMessage(doneJob.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        verify(storageService, never()).downloadToTempFile(anyString(), anyString());
        assertThat(store.findJobById(runningJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(doneJob.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void retryableErrorRollsBackToQueuedThenRecoversOnRetry() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        Path downloaded = Files.createTempFile("stage1-dl-", ".mp3");
        Path normalized = Files.createTempFile("stage1-norm-", ".mp3");
        Files.writeString(normalized, "audio");

        when(storageService.downloadToTempFile(anyString(), anyString()))
                .thenThrow(new RuntimeException("OSS download failed", new SocketTimeoutException("OSS read timed out")))
                .thenReturn(downloaded);
        when(preprocessor.normalizeToMono16kMp3(any())).thenReturn(new AudioProcessResult(normalized, 12000L, 16000, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-1");
        when(asrClient.queryTask("asr-task-1")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "你好")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 10, 5));

        AnalysisJobMessage msg = new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        // First attempt throws RetryablePipelineException and MUST roll back job status to QUEUED.
        assertThatThrownBy(() -> consumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);

        // Second attempt re-claims QUEUED -> RUNNING and succeeds.
        consumer.onMessage(msg);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void nonRetryableErrorMarksFailedAndAcksWithoutThrowing() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
    }

    @Test
    void corruptedMp3WithRealFfmpegFailsImmediatelyWithoutMqRetry(@TempDir Path tempDir) throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/corrupted.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        Path corruptedFile = Files.writeString(tempDir.resolve("corrupted.mp3"), "this is not valid mp3 audio");
        when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(corruptedFile);

        StageOneExecutor realMediaExecutor = new StageOneExecutor(
                store,
                storageService,
                new FfmpegAudioPreprocessor(new ObjectMapper()),
                asrClient,
                llmClient,
                new OssProperties(),
                InMemoryPipelineStore.newTransactionManager());
        realMediaExecutor.setAsrPollingConfig(0L, 5);
        StageOneMqConsumer realMediaConsumer = new StageOneMqConsumer(store, realMediaExecutor, mqProperties);

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        // Must NOT throw RetryablePipelineException (0 MQ retries); fails deterministically on first attempt.
        // Even if the same message is redelivered 7 times, it must never re-download or invoke downstream APIs.
        for (int i = 0; i < 7; i++) {
            realMediaConsumer.onMessage(msg);
        }

        verify(storageService, times(1)).downloadToTempFile(anyString(), anyString());
        verify(storageService, never()).upload(anyString(), any(), anyLong(), anyString());
        verify(asrClient, never()).submitTask(anyString());
        verify(llmClient, never()).proofreadTranscript(any());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findJobById(job.getId()).getErrorMessage()).contains("音频文件损坏或格式不受支持");
        assertThat(store.findJobById(job.getId()).getErrorMessage()).doesNotContain(tempDir.toString());
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        assertThat(store.findInterviewById(record.getId()).getLastErrorMessage()).doesNotContain(tempDir.toString());
        assertThat(Files.exists(corruptedFile)).isFalse();
    }

    @Test
    void videoOnlyFileWithRealFfmpegFailsImmediatelyWithoutMqRetry(@TempDir Path tempDir) throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/video-only.mov");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        Path videoOnly = tempDir.resolve("video-only.mov");
        Process generator = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=64x64:d=1",
                "-c:v", "mpeg4", videoOnly.toString()).inheritIO().start();
        assertThat(generator.waitFor()).isZero();
        when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(videoOnly);

        StageOneExecutor realMediaExecutor = new StageOneExecutor(
                store,
                storageService,
                new FfmpegAudioPreprocessor(new ObjectMapper()),
                asrClient,
                llmClient,
                new OssProperties(),
                InMemoryPipelineStore.newTransactionManager());
        realMediaExecutor.setAsrPollingConfig(0L, 5);
        StageOneMqConsumer realMediaConsumer = new StageOneMqConsumer(store, realMediaExecutor, mqProperties);

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
        realMediaConsumer.onMessage(msg);
        realMediaConsumer.onMessage(msg);

        verify(storageService, times(1)).downloadToTempFile(anyString(), anyString());
        verify(storageService, never()).upload(anyString(), any(), anyLong(), anyString());
        verify(asrClient, never()).submitTask(anyString());
        verify(llmClient, never()).proofreadTranscript(any());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        assertThat(store.findJobById(job.getId()).getErrorMessage()).contains("缺少有效音频流");
        assertThat(Files.exists(videoOnly)).isFalse();
    }

    @Test
    void mediaTimeoutAndProcessKilledFailImmediatelyWithoutMqRetry() throws Exception {
        for (MediaProcessingException ex : List.of(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.TIMEOUT, "ffmpeg", null, "ffmpeg 执行超时"),
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.PROCESS_KILLED, "ffmpeg", 137, "ffmpeg 进程被系统强杀（退出码 137）"))) {
            InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/heavy.wav");
            AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
            Path downloaded = Files.createTempFile("stage1-media-nonretry-", ".wav");
            when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(downloaded);
            when(preprocessor.normalizeToMono16kMp3(downloaded)).thenThrow(ex);

            AnalysisJobMessage msg = new AnalysisJobMessage(
                    job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
            consumer.onMessage(msg);
            consumer.onMessage(msg);

            assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
            assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                    .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
            assertThat(Files.exists(downloaded)).isFalse();
        }
        verify(asrClient, never()).submitTask(anyString());
        verify(llmClient, never()).proofreadTranscript(any());
    }

    @Test
    void interruptedMediaExit255RollsBackToQueuedThenRecovers() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        Path firstDownload = Files.createTempFile("stage1-sigterm-1-", ".mp3");
        Path secondDownload = Files.createTempFile("stage1-sigterm-2-", ".mp3");
        Path normalized = Files.createTempFile("stage1-sigterm-norm-", ".mp3");
        Files.writeString(normalized, "audio");

        when(storageService.downloadToTempFile(anyString(), anyString()))
                .thenReturn(firstDownload)
                .thenReturn(secondDownload);
        when(preprocessor.normalizeToMono16kMp3(any()))
                .thenThrow(new MediaProcessingException(
                        MediaProcessingException.FailureKind.INTERRUPTED,
                        "ffmpeg",
                        255,
                        "ffmpeg 进程收到终止信号（退出码 255）"))
                .thenReturn(new AudioProcessResult(normalized, 12000L, 1, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-sigterm");
        when(asrClient.queryTask("asr-task-sigterm")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "你好")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 10, 5));

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        assertThatThrownBy(() -> consumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(Files.exists(firstDownload)).isFalse();

        consumer.onMessage(msg);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void transientMediaIoErrorRollsBackToQueuedThenRecovers() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        Path firstDownload = Files.createTempFile("stage1-media-io-1-", ".mp3");
        Path secondDownload = Files.createTempFile("stage1-media-io-2-", ".mp3");
        Path normalized = Files.createTempFile("stage1-media-io-norm-", ".mp3");
        Files.writeString(normalized, "audio");

        when(storageService.downloadToTempFile(anyString(), anyString()))
                .thenReturn(firstDownload)
                .thenReturn(secondDownload);
        when(preprocessor.normalizeToMono16kMp3(any()))
                .thenThrow(new MediaProcessingException(
                        MediaProcessingException.FailureKind.TRANSIENT_IO,
                        "ffmpeg",
                        null,
                        "临时磁盘 I/O 繁忙",
                        new IOException("I/O error")))
                .thenReturn(new AudioProcessResult(normalized, 12000L, 1, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-media-io");
        when(asrClient.queryTask("asr-task-media-io")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "你好")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 10, 5));

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        assertThatThrownBy(() -> consumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);

        consumer.onMessage(msg);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void nonRetryableFailureWhenAnotherWorkerAlreadySucceededDoesNotOverwriteTerminalStateAndRollsBackTx() throws Exception {
        InMemoryPipelineStore spyStore = spy(store);
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/corrupt.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        Path downloaded = Files.createTempFile("stage1-mark-fail-", ".mp3");

        when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(downloaded);
        when(preprocessor.normalizeToMono16kMp3(downloaded)).thenThrow(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.INVALID_MEDIA, "ffprobe", 1, "音频损坏"));
        // Simulate another worker completing the job right inside the failure transaction before CAS runs.
        when(spyStore.markJobFailed(anyLong(), any(), anyString(), any())).thenAnswer(inv -> {
            store.findJobById(job.getId()).setStatus(JobStatus.SUCCEEDED);
            store.findInterviewById(record.getId()).setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
            return false;
        });

        AtomicBoolean rolledBack = new AtomicBoolean(false);
        PlatformTransactionManager trackingTxManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                rolledBack.set(true);
            }
        };

        StageOneExecutor spyExecutor = new StageOneExecutor(
                spyStore, storageService, preprocessor, asrClient, llmClient,
                new OssProperties(), trackingTxManager);
        StageOneMqConsumer spyConsumer = new StageOneMqConsumer(spyStore, spyExecutor, mqProperties);

        spyConsumer.onMessage(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(rolledBack.get()).isTrue();
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(Files.exists(downloaded)).isFalse();
    }

    @Test
    void markJobFailedTransientDbExceptionReleasesJobToQueuedAndThrowsRetryableInsteadOfSilentAck() throws Exception {
        InMemoryPipelineStore spyStore = spy(store);
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/corrupt.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        Path downloaded1 = Files.createTempFile("stage1-db-err-1-", ".mp3");
        Path downloaded2 = Files.createTempFile("stage1-db-err-2-", ".mp3");

        when(storageService.downloadToTempFile(anyString(), anyString()))
                .thenReturn(downloaded1)
                .thenReturn(downloaded2);
        when(preprocessor.normalizeToMono16kMp3(any())).thenThrow(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.INVALID_MEDIA, "ffprobe", 1, "音频文件损坏或格式不受支持"));
        when(spyStore.markJobFailed(anyLong(), any(), anyString(), any()))
                .thenThrow(new TransientDataAccessResourceException("db connection blip"))
                .thenCallRealMethod();

        StageOneExecutor spyExecutor = new StageOneExecutor(
                spyStore, storageService, preprocessor, asrClient, llmClient,
                new OssProperties(), InMemoryPipelineStore.newTransactionManager());
        StageOneMqConsumer spyConsumer = new StageOneMqConsumer(spyStore, spyExecutor, mqProperties);

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        // First attempt hits transient DB blip while persisting FAILED -> releases to QUEUED & throws Retryable (no silent ACK).
        assertThatThrownBy(() -> spyConsumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(Files.exists(downloaded1)).isFalse();

        // Redelivery after DB recovers persists terminal FAILED cleanly.
        spyConsumer.onMessage(msg);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        assertThat(Files.exists(downloaded2)).isFalse();
    }

    @Test
    void releaseRunningJobToQueuedExceptionPropagatesWithoutSilentAck() throws Exception {
        InMemoryPipelineStore spyStore = spy(store);
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        Path downloaded = Files.createTempFile("stage1-release-throw-", ".mp3");

        when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(downloaded);
        when(preprocessor.normalizeToMono16kMp3(downloaded)).thenThrow(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.INTERRUPTED, "ffmpeg", 255, "终止信号"));
        when(spyStore.releaseRunningJobToQueued(anyLong(), any(), anyString()))
                .thenThrow(new TransientDataAccessResourceException("release failed"));

        StageOneExecutor spyExecutor = new StageOneExecutor(
                spyStore, storageService, preprocessor, asrClient, llmClient,
                new OssProperties(), InMemoryPipelineStore.newTransactionManager());
        StageOneMqConsumer spyConsumer = new StageOneMqConsumer(spyStore, spyExecutor, mqProperties);

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        assertThatThrownBy(() -> spyConsumer.onMessage(msg))
                .isInstanceOf(TransientDataAccessResourceException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(Files.exists(downloaded)).isFalse();

        // While still RUNNING (before lease reaper reclaims), duplicate redelivery must not re-download.
        spyConsumer.onMessage(msg);
        verify(storageService, times(1)).downloadToTempFile(anyString(), anyString());
    }

    @Test
    void simulatedProcessRestartSkipsFailedCorruptJobAndRecoversInterruptedQueuedJob(@TempDir Path tempDir) throws Exception {
        // Case A: terminal FAILED corrupt job must NOT re-download after consumer restart.
        InterviewRecord corruptRecord = saveInterview(AnalysisStatus.TRANSCODING, "audio/corrupt-restart.mp3");
        AnalysisJob corruptJob = insertJob(corruptRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        Path corruptFile = Files.writeString(tempDir.resolve("corrupt-restart.mp3"), "bad");
        when(storageService.downloadToTempFile("audio/corrupt-restart.mp3", ".mp3")).thenReturn(corruptFile);

        StageOneExecutor preRestartRealExecutor = new StageOneExecutor(
                store, storageService, new FfmpegAudioPreprocessor(new ObjectMapper()),
                asrClient, llmClient, new OssProperties(), InMemoryPipelineStore.newTransactionManager());
        StageOneMqConsumer preRestartRealConsumer = new StageOneMqConsumer(store, preRestartRealExecutor, mqProperties);

        AnalysisJobMessage corruptMsg = new AnalysisJobMessage(
                corruptJob.getId(), corruptRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
        preRestartRealConsumer.onMessage(corruptMsg);
        assertThat(store.findJobById(corruptJob.getId()).getStatus()).isEqualTo(JobStatus.FAILED);

        // Simulate restart with fresh executor & consumer instances against the same persistent store.
        StageOneExecutor postRestartRealExecutor = new StageOneExecutor(
                store, storageService, new FfmpegAudioPreprocessor(new ObjectMapper()),
                asrClient, llmClient, new OssProperties(), InMemoryPipelineStore.newTransactionManager());
        StageOneMqConsumer postRestartRealConsumer = new StageOneMqConsumer(store, postRestartRealExecutor, mqProperties);
        postRestartRealConsumer.onMessage(corruptMsg);
        verify(storageService, times(1)).downloadToTempFile("audio/corrupt-restart.mp3", ".mp3");

        // Case B: job interrupted by SIGTERM(255) before restart is re-claimed and completed by restarted consumer.
        InterviewRecord healthyRecord = saveInterview(AnalysisStatus.TRANSCODING, "audio/healthy-restart.mp3");
        AnalysisJob healthyJob = insertJob(healthyRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        Path dl1 = Files.createTempFile("stage1-restart-1-", ".mp3");
        Path dl2 = Files.createTempFile("stage1-restart-2-", ".mp3");
        Path normalized = Files.createTempFile("stage1-restart-norm-", ".mp3");
        Files.writeString(normalized, "audio");

        when(storageService.downloadToTempFile("audio/healthy-restart.mp3", ".mp3"))
                .thenReturn(dl1)
                .thenReturn(dl2);
        when(preprocessor.normalizeToMono16kMp3(dl1)).thenThrow(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.INTERRUPTED, "ffmpeg", 255, "ffmpeg 进程收到终止信号（退出码 255）"));
        when(preprocessor.normalizeToMono16kMp3(dl2)).thenReturn(new AudioProcessResult(normalized, 12000L, 1, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-restart");
        when(asrClient.queryTask("asr-task-restart")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "你好")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 10, 5));

        AnalysisJobMessage healthyMsg = new AnalysisJobMessage(
                healthyJob.getId(), healthyRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
        assertThatThrownBy(() -> consumer.onMessage(healthyMsg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(healthyJob.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);

        StageOneExecutor restartedExecutor = new StageOneExecutor(
                store, storageService, preprocessor, asrClient, llmClient,
                new OssProperties(), InMemoryPipelineStore.newTransactionManager());
        restartedExecutor.setAsrPollingConfig(0L, 5);
        StageOneMqConsumer restartedConsumer = new StageOneMqConsumer(store, restartedExecutor, mqProperties);

        restartedConsumer.onMessage(healthyMsg);
        assertThat(store.findJobById(healthyJob.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(healthyRecord.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void c04LegacyNullGenerationMessageNeverClaimsGenerationTwoJob() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/gen2.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        job.setDispatchGeneration(2);
        stubSuccessfulStageOne();

        // Legacy V2 message (dispatchGeneration == null -> normalized to 1) must NOT claim gen-2 job.
        consumer.onMessage(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        verify(storageService, never()).downloadToTempFile(anyString(), anyString());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);

        // Gen-2 message claims and completes cleanly.
        consumer.onMessage(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 2));
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void c05ProofreadingRetryPreservesStageAndStartedAtAndEventuallySetsProofreadFailed() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING, "audio/proof.mp3");
        record.setNormalizedAudioKey("interviews/1/normalized/proof.mp3");
        record.setTranscriptVersion(1);
        com.interviewreplay.entity.TranscriptSegment seg = new com.interviewreplay.entity.TranscriptSegment();
        seg.setSeqId(1);
        seg.setStartMs(0L);
        seg.setEndMs(1000L);
        seg.setRawSpeakerId("0");
        seg.setSpeakerId("0");
        seg.setRawText("hello");
        seg.setEditedText("hello");
        seg.setEditSource(com.interviewreplay.common.EditSource.RAW);
        seg.setStatus(com.interviewreplay.common.SegmentStatus.ACTIVE);
        store.seedSegments(record.getId(), List.of(seg));

        LocalDateTime originalStartedAt = LocalDateTime.of(2026, 12, 10, 9, 0, 0);
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        job.setCurrentStage(JobStage.PROOFREADING);
        job.setStartedAt(originalStartedAt);
        job.setMqSendStatus(MqSendStatus.PENDING);

        when(llmClient.proofreadTranscript(any()))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("503 retryable"))
                .thenThrow(new IllegalStateException("fatal proofread parse error"));

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 1);

        // Attempt 1: retryable error releases to QUEUED; stage PROOFREADING, startedAt preserved, mqSendStatus=SENT.
        assertThatThrownBy(() -> consumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        AnalysisJob afterAttempt1 = store.findJobById(job.getId());
        assertThat(afterAttempt1.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(afterAttempt1.getCurrentStage()).isEqualTo(JobStage.PROOFREADING);
        assertThat(afterAttempt1.getStartedAt()).isEqualTo(originalStartedAt);
        assertThat(afterAttempt1.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);

        // Attempt 2: re-claimed without regressing stage -> non-retryable failure sets PROOFREAD_FAILED!
        consumer.onMessage(msg);
        AnalysisJob afterAttempt2 = store.findJobById(job.getId());
        assertThat(afterAttempt2.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(afterAttempt2.getCurrentStage()).isEqualTo(JobStage.PROOFREADING);
        assertThat(afterAttempt2.getStartedAt()).isEqualTo(originalStartedAt);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.PROOFREAD_FAILED);
    }

    @Test
    void markNonRetryableFailureLocksParentInsideTransactionAtomically() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        StageOneExecutor failingExecutor = mock(StageOneExecutor.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("fatal consumer error"))
                .when(failingExecutor).executeTranscribeAndProofread(job.getId(), true, 1);

        AtomicBoolean txCommitted = new AtomicBoolean(false);
        PlatformTransactionManager trackingTx = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                txCommitted.set(true);
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };

        StageOneMqConsumer txConsumer = new StageOneMqConsumer(
                store, failingExecutor, mqProperties, new com.interviewreplay.config.AnalysisRecoveryProperties(), trackingTx);
        long locksBefore = store.getLockInterviewByIdCalls();

        txConsumer.onMessage(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));

        assertThat(txCommitted.get()).isTrue();
        assertThat(store.getLockInterviewByIdCalls()).isGreaterThan(locksBefore);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
    }

    private void stubSuccessfulStageOne() throws IOException {
        Path downloaded = Files.createTempFile("stage1-ok-dl-", ".mp3");
        Path normalized = Files.createTempFile("stage1-ok-norm-", ".mp3");
        Files.writeString(normalized, "audio");
        when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(downloaded);
        when(preprocessor.normalizeToMono16kMp3(any())).thenReturn(new AudioProcessResult(normalized, 15000L, 16000, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-ok");
        when(asrClient.queryTask("asr-task-ok")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "请做一下自我介绍")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 20, 10));
    }

    private InterviewRecord saveInterview(AnalysisStatus status, String audioKey) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("Stage1Co");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        record.setOriginalAudioKey(audioKey);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(Long interviewId, JobType type, JobStatus status) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(status);
        job.setCurrentStage(JobStage.TRANSCODING);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }
}
