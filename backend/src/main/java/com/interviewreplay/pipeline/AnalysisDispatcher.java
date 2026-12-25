package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobType;
import com.interviewreplay.entity.AnalysisJob;

public interface AnalysisDispatcher {
    Long dispatchTranscribeAndProofread(Long interviewId);

    /**
     * Strictly dispatches Stage 1 only when the interview is still in {@link AnalysisStatus#PENDING},
     * preventing automatic recovery from retrying a TRANSCRIBE_FAILED interview.
     */
    default Long dispatchTranscribeAndProofreadIfPending(Long interviewId) {
        return dispatchTranscribeAndProofread(interviewId);
    }

    Long dispatchProofreadOnly(Long interviewId);

    Long dispatchExtractQa(Long interviewId, boolean confirmedOverwrite);

    Long dispatchRetry(Long interviewId);

    default void resumeAsrPolling(Long jobId, Long interviewId) {
        // Implemented by dispatchers that support startup ASR polling resumption.
    }

    default void dispatchSummaryJob(Long jobId, Long interviewId) {
        throw new UnsupportedOperationException("dispatchSummaryJob not implemented");
    }

    static AnalysisStatus failedStatusFor(JobType jobType) {
        return switch (jobType) {
            case TRANSCRIBE_AND_PROOFREAD -> AnalysisStatus.TRANSCRIBE_FAILED;
            case PROOFREAD_ONLY -> AnalysisStatus.PROOFREAD_FAILED;
            case EXTRACT_QA -> AnalysisStatus.EXTRACT_FAILED;
            case GENERATE_SUMMARY -> throw new IllegalStateException(
                    "GENERATE_SUMMARY does not map to InterviewRecord.analysisStatus");
        };
    }

    static AnalysisStatus resolveFailedStatus(AnalysisJob job) {
        if (job == null) {
            return AnalysisStatus.TRANSCRIBE_FAILED;
        }
        if (job.getCurrentStage() != null) {
            return switch (job.getCurrentStage()) {
                case TRANSCODING, TRANSCRIBING -> AnalysisStatus.TRANSCRIBE_FAILED;
                case PROOFREADING -> AnalysisStatus.PROOFREAD_FAILED;
                case EXTRACTING -> AnalysisStatus.EXTRACT_FAILED;
                case SUMMARIZING -> throw new IllegalStateException(
                        "SUMMARIZING does not map to InterviewRecord.analysisStatus");
            };
        }
        if (job.getJobType() != null) {
            return failedStatusFor(job.getJobType());
        }
        return AnalysisStatus.TRANSCRIBE_FAILED;
    }

    static boolean shouldResumeAsrPolling(AnalysisJob job) {
        return job != null
                && job.getJobType() == JobType.TRANSCRIBE_AND_PROOFREAD
                && job.getCurrentStage() == JobStage.TRANSCRIBING
                && job.getExternalTaskId() != null
                && !job.getExternalTaskId().isBlank();
    }
}
