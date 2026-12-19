package com.interviewreplay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.AdmissionStage;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.DegreeType;
import com.interviewreplay.common.GradInterviewSubtype;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.RecruitmentType;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.InterviewRecord;
import org.apache.ibatis.annotations.Param;

public interface InterviewRecordMapper extends BaseMapper<InterviewRecord> {
    IPage<InterviewRecord> selectInterviewPage(
            IPage<InterviewRecord> page,
            @Param("userId") Long userId,
            @Param("keyword") String keyword,
            @Param("interviewType") InterviewType interviewType,
            @Param("resultStatus") ResultStatus resultStatus,
            @Param("analysisStatus") AnalysisStatus analysisStatus,
            @Param("recruitmentType") RecruitmentType recruitmentType,
            @Param("admissionStage") AdmissionStage admissionStage,
            @Param("interviewSubtype") GradInterviewSubtype interviewSubtype,
            @Param("degreeType") DegreeType degreeType);

    /**
     * Locking read (SELECT ... FOR UPDATE) on an active interview_record row.
     * Must be invoked inside an active transaction to serialize concurrent writes and dispatch.
     */
    default InterviewRecord selectActiveByIdForUpdate(Long id) {
        return selectOne(Wrappers.<InterviewRecord>lambdaQuery()
                .eq(InterviewRecord::getId, id)
                .eq(InterviewRecord::getDeleted, false)
                .last("FOR UPDATE"));
    }
}
