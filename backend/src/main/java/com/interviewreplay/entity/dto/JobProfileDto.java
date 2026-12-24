package com.interviewreplay.entity.dto;

import com.interviewreplay.common.RecruitmentType;
import jakarta.validation.constraints.Size;

public record JobProfileDto(
        @Size(max = 128) String company,
        @Size(max = 128) String department,
        @Size(max = 128) String position,
        @Size(max = 64) String jobDirection,
        @Size(max = 64) String workLocation,
        RecruitmentType recruitmentType) {
}
