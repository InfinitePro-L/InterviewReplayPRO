package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.ResultStatus;
import java.time.LocalDateTime;
import java.util.Map;

public record InterviewDetail(
        Long id,
        String company,
        String position,
        String roundName,
        InterviewType interviewType,
        Integer expectedSpeakerCount,
        LocalDateTime interviewTime,
        ResultStatus resultStatus,
        AnalysisStatus analysisStatus,
        String lastErrorMessage,
        boolean hasAudio,
        Long audioDurationMs,
        Long audioFileSize,
        Map<String, String> speakerMapping,
        int transcriptVersion,
        Integer qaSourceVersion,
        boolean transcriptStale,
        boolean qaManuallyModified,
        int qaCount,
        String summaryNotes,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        JobProfileDto jobProfile,
        GradProfileDto gradProfile) {

    public InterviewDetail(
            Long id,
            String company,
            String position,
            String roundName,
            InterviewType interviewType,
            Integer expectedSpeakerCount,
            LocalDateTime interviewTime,
            ResultStatus resultStatus,
            AnalysisStatus analysisStatus,
            String lastErrorMessage,
            boolean hasAudio,
            Long audioDurationMs,
            Long audioFileSize,
            Map<String, String> speakerMapping,
            int transcriptVersion,
            Integer qaSourceVersion,
            boolean transcriptStale,
            boolean qaManuallyModified,
            int qaCount,
            String summaryNotes,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
        this(id, company, position, roundName, interviewType, expectedSpeakerCount, interviewTime,
                resultStatus, analysisStatus, lastErrorMessage, hasAudio, audioDurationMs, audioFileSize,
                speakerMapping, transcriptVersion, qaSourceVersion, transcriptStale, qaManuallyModified,
                qaCount, summaryNotes, createdAt, updatedAt, null, null);
    }
}
