package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AdmissionStage;
import com.interviewreplay.common.DegreeType;
import com.interviewreplay.common.GradInterviewSubtype;
import jakarta.validation.constraints.Size;

public record GradProfileDto(
        @Size(max = 128) String university,
        @Size(max = 128) String school,
        @Size(max = 128) String major,
        @Size(max = 128) String researchDirection,
        DegreeType degreeType,
        AdmissionStage admissionStage,
        GradInterviewSubtype interviewSubtype,
        @Size(max = 64) String mentorName,
        @Size(max = 128) String labName) {
}
