package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AdmissionStage;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.DegreeType;
import com.interviewreplay.common.GradInterviewSubtype;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.RecruitmentType;
import com.interviewreplay.common.ResultStatus;
import jakarta.validation.constraints.Positive;

public record InterviewQuery(
        String keyword,
        InterviewType interviewType,
        ResultStatus resultStatus,
        AnalysisStatus analysisStatus,
        RecruitmentType recruitmentType,
        AdmissionStage admissionStage,
        GradInterviewSubtype interviewSubtype,
        DegreeType degreeType,
        @Positive Integer page,
        @Positive Integer size) {

    public static final int MAX_PAGE_SIZE = 100;

    public InterviewQuery {
        page = page == null ? 1 : page;
        size = size == null ? 20 : Math.min(size, MAX_PAGE_SIZE);
    }

    public InterviewQuery(
            String keyword,
            ResultStatus resultStatus,
            AnalysisStatus analysisStatus,
            Integer page,
            Integer size) {
        this(keyword, null, resultStatus, analysisStatus, null, null, null, null, page, size);
    }

    public InterviewQuery(
            String keyword,
            InterviewType interviewType,
            ResultStatus resultStatus,
            AnalysisStatus analysisStatus,
            Integer page,
            Integer size) {
        this(keyword, interviewType, resultStatus, analysisStatus, null, null, null, null, page, size);
    }
}
