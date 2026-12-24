package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.interviewreplay.common.AdmissionStage;
import com.interviewreplay.common.DegreeType;
import com.interviewreplay.common.GradInterviewSubtype;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("grad_interview_ext")
public class GradInterviewExt {
    @TableId(type = IdType.INPUT)
    private Long interviewId;
    private String university;
    private String school;
    private String major;
    private String researchDirection;
    private DegreeType degreeType;
    private AdmissionStage admissionStage;
    private GradInterviewSubtype interviewSubtype;
    private String mentorName;
    private String labName;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
