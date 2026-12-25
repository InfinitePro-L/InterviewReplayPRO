package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.config.SchedulingConfig;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.service.InterviewCleanupService;
import com.interviewreplay.service.InterviewService;
import com.interviewreplay.service.MultipartAudioUploadService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

class PipelineMaintenanceSchedulerTest {

    @Test
    @SuppressWarnings("unchecked")
    void runMaintenanceExecutesAllFourStepsAndIsolatesExceptions() {
        InterviewCleanupService cleanupService = mock(InterviewCleanupService.class);
        MultipartAudioUploadService uploadService = mock(MultipartAudioUploadService.class);
        AnalysisRecoveryRunner recoveryRunner = mock(AnalysisRecoveryRunner.class);

        when(cleanupService.retryPendingAndFailedCleanups()).thenThrow(new RuntimeException("cleanup boom"));
        when(uploadService.recoverStuckCompletingSessions()).thenReturn(2);
        when(uploadService.cleanupExpiredUploadingSessions()).thenThrow(new RuntimeException("expire boom"));
        when(recoveryRunner.recoverPendingInterviewsWithAudio()).thenReturn(1);

        ObjectProvider<InterviewCleanupService> cleanupProvider = mock(ObjectProvider.class);
        ObjectProvider<MultipartAudioUploadService> uploadProvider = mock(ObjectProvider.class);
        ObjectProvider<AnalysisRecoveryRunner> runnerProvider = mock(ObjectProvider.class);
        when(cleanupProvider.getIfAvailable()).thenReturn(cleanupService);
        when(uploadProvider.getIfAvailable()).thenReturn(uploadService);
        when(runnerProvider.getIfAvailable()).thenReturn(recoveryRunner);

        PipelineMaintenanceScheduler scheduler = new PipelineMaintenanceScheduler(
                cleanupProvider, uploadProvider, runnerProvider);
        scheduler.runMaintenance();

        verify(cleanupService, times(1)).retryPendingAndFailedCleanups();
        verify(uploadService, times(1)).recoverStuckCompletingSessions();
        verify(uploadService, times(1)).cleanupExpiredUploadingSessions();
        verify(recoveryRunner, times(1)).recoverPendingInterviewsWithAudio();
    }

    @Test
    void maintenanceScheduleHas60sInitialDelay() throws NoSuchMethodException {
        Scheduled scheduled = PipelineMaintenanceScheduler.class
                .getMethod("runMaintenance")
                .getAnnotation(Scheduled.class);
        assertThat(scheduled).isNotNull();
        assertThat(scheduled.initialDelayString()).isEqualTo("${analysis.maintenance.initial-delay-ms:60000}");
        assertThat(scheduled.fixedDelayString()).isEqualTo("${analysis.maintenance.interval-ms:300000}");
    }

    @Test
    void schedulingConfigRespectsEnabledProperty() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(SchedulingConfig.class);

        runner.run(ctx -> assertThat(ctx).hasSingleBean(TaskScheduler.class));
        runner.withPropertyValues("analysis.scheduling.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(TaskScheduler.class));
    }

    @Test
    void cleanupExpiredUploadingSessionsClaimsCasAndAbortsOss() {
        AudioUploadSessionMapper sessionMapper = mock(AudioUploadSessionMapper.class);
        AudioStorageService storageService = mock(AudioStorageService.class);
        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);

        AudioUploadSession claimed = new AudioUploadSession();
        claimed.setId(1L);
        claimed.setInterviewId(10L);
        claimed.setUploadId("up-exp-1");
        claimed.setObjectKey("interviews/10/original/exp1.mp3");
        claimed.setStatus(UploadSessionStatus.UPLOADING);
        claimed.setExpiresAt(LocalDateTime.now().minusMinutes(5));

        AudioUploadSession lostRace = new AudioUploadSession();
        lostRace.setId(2L);
        lostRace.setInterviewId(11L);
        lostRace.setUploadId("up-exp-2");
        lostRace.setObjectKey("interviews/11/original/exp2.mp3");
        lostRace.setStatus(UploadSessionStatus.UPLOADING);
        lostRace.setExpiresAt(LocalDateTime.now().minusMinutes(5));

        when(sessionMapper.findExpiredUploadingSessions(100)).thenReturn(List.of(claimed, lostRace));
        when(sessionMapper.expireUploadingSessionIfExpired("up-exp-1")).thenReturn(1);
        when(sessionMapper.expireUploadingSessionIfExpired("up-exp-2")).thenReturn(0);
        when(storageService.doesObjectExist("interviews/10/original/exp1.mp3")).thenReturn(false);

        MultipartAudioUploadService service = new MultipartAudioUploadService(
                mock(InterviewService.class),
                recordMapper,
                mock(AnalysisJobMapper.class),
                sessionMapper,
                storageService,
                mock(AnalysisDispatcher.class),
                new OssProperties(),
                mock(PlatformTransactionManager.class));

        int cleaned = service.cleanupExpiredUploadingSessions();

        assertThat(cleaned).isEqualTo(1);
        verify(storageService, times(1)).abortMultipartUpload("interviews/10/original/exp1.mp3", "up-exp-1");
        verify(storageService, never()).abortMultipartUpload("interviews/11/original/exp2.mp3", "up-exp-2");
    }

    @Test
    void dispatchTranscribeAndProofreadIfPendingRejectsTranscribeFailed() {
        InMemoryPipelineStore store = new InMemoryPipelineStore();
        InterviewRecord failed = new InterviewRecord();
        failed.setCompany("TestCo");
        failed.setAnalysisStatus(AnalysisStatus.TRANSCRIBE_FAILED);
        failed.setOriginalAudioKey("interviews/1/original/a.mp3");
        failed.setDeleted(false);
        store.saveInterview(failed);

        ThreadPoolAnalysisDispatcher dispatcher = new ThreadPoolAnalysisDispatcher(
                store,
                Runnable::run,
                mock(StageOneExecutor.class),
                mock(StageTwoExecutor.class),
                mock(SummaryExecutor.class),
                InMemoryPipelineStore.newTransactionManager());

        assertThatThrownBy(() -> dispatcher.dispatchTranscribeAndProofreadIfPending(failed.getId()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }
}
