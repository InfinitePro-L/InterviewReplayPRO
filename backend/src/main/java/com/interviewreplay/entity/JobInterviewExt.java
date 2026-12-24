package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.interviewreplay.common.RecruitmentType;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("job_interview_ext")
public class JobInterviewExt {
    @TableId(type = IdType.INPUT)
    private Long interviewId;
    private String company;
    private String department;
    private String position;
    private String jobDirection;
    private String workLocation;
    private RecruitmentType recruitmentType;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
