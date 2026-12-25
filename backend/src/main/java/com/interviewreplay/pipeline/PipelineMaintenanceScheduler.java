package com.interviewreplay.pipeline;

import com.interviewreplay.service.InterviewCleanupService;
import com.interviewreplay.service.MultipartAudioUploadService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodic low-frequency maintenance scheduler with a 60s initial delay to avoid overlapping
 * with {@link AnalysisRecoveryRunner} startup recovery.
 */
@Component
public class PipelineMaintenanceScheduler {

    private static final Logger log = LoggerFactory.getLogger(PipelineMaintenanceScheduler.class);

    private final ObjectProvider<InterviewCleanupService> cleanupServiceProvider;
    private final ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider;
    private final ObjectProvider<AnalysisRecoveryRunner> recoveryRunnerProvider;

    public PipelineMaintenanceScheduler(
            ObjectProvider<InterviewCleanupService> cleanupServiceProvider,
            ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider,
            ObjectProvider<AnalysisRecoveryRunner> recoveryRunnerProvider) {
        this.cleanupServiceProvider = cleanupServiceProvider;
        this.multipartUploadServiceProvider = multipartUploadServiceProvider;
        this.recoveryRunnerProvider = recoveryRunnerProvider;
    }

    @Scheduled(
            initialDelayString = "${analysis.maintenance.initial-delay-ms:60000}",
            fixedDelayString = "${analysis.maintenance.interval-ms:300000}")
    public void runMaintenance() {
        runStep("retryPendingAndFailedCleanups", () -> {
            InterviewCleanupService cleanupService = cleanupServiceProvider != null
                    ? cleanupServiceProvider.getIfAvailable()
                    : null;
            if (cleanupService != null) {
                int cleaned = cleanupService.retryPendingAndFailedCleanups();
                if (cleaned > 0) {
                    log.info("Maintenance completed {} pending/failed interview cleanup(s)", cleaned);
                }
            }
        });

        runStep("recoverStuckCompletingSessions", () -> {
            MultipartAudioUploadService uploadService = multipartUploadServiceProvider != null
                    ? multipartUploadServiceProvider.getIfAvailable()
                    : null;
            if (uploadService != null) {
                int recovered = uploadService.recoverStuckCompletingSessions();
                if (recovered > 0) {
                    log.info("Maintenance recovered {} stuck COMPLETING upload session(s)", recovered);
                }
            }
        });

        runStep("cleanupExpiredUploadingSessions", () -> {
            MultipartAudioUploadService uploadService = multipartUploadServiceProvider != null
                    ? multipartUploadServiceProvider.getIfAvailable()
                    : null;
            if (uploadService != null) {
                int expired = uploadService.cleanupExpiredUploadingSessions();
                if (expired > 0) {
                    log.info("Maintenance cleaned {} expired UPLOADING upload session(s)", expired);
                }
            }
        });

        runStep("recoverPendingInterviewsWithAudio", () -> {
            AnalysisRecoveryRunner recoveryRunner = recoveryRunnerProvider != null
                    ? recoveryRunnerProvider.getIfAvailable()
                    : null;
            if (recoveryRunner != null) {
                int dispatched = recoveryRunner.recoverPendingInterviewsWithAudio();
                if (dispatched > 0) {
                    log.info("Maintenance recovered {} stuck PENDING interview(s) with bound audio", dispatched);
                }
            }
        });
    }

    private void runStep(String stepName, Runnable action) {
        try {
            action.run();
        } catch (Exception ex) {
            log.warn("Maintenance step '{}' failed: {}", stepName, ex.getMessage());
        }
    }
}
