package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.interviewreplay.common.AdmissionStage;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.CleanupStatus;
import com.interviewreplay.common.DegreeType;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.GradInterviewSubtype;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.RecruitmentType;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.GradInterviewExt;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.JobInterviewExt;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.CreateInterviewRequest;
import com.interviewreplay.entity.dto.GradProfileDto;
import com.interviewreplay.entity.dto.InterviewCreated;
import com.interviewreplay.entity.dto.InterviewDeleted;
import com.interviewreplay.entity.dto.InterviewDetail;
import com.interviewreplay.entity.dto.InterviewQuery;
import com.interviewreplay.entity.dto.InterviewSummary;
import com.interviewreplay.entity.dto.JobProfileDto;
import com.interviewreplay.entity.dto.PageResult;
import com.interviewreplay.entity.dto.UpdateInterviewRequest;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.GradInterviewExtMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.JobInterviewExtMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class InterviewServiceAndCleanupTest {
    @Mock
    private InterviewRecordMapper interviewRecordMapper;
    @Mock
    private AnalysisJobMapper analysisJobMapper;
    @Mock
    private TranscriptSegmentMapper transcriptSegmentMapper;
    @Mock
    private InterviewQaMapper interviewQaMapper;
    @Mock
    private JobInterviewExtMapper jobInterviewExtMapper;
    @Mock
    private GradInterviewExtMapper gradInterviewExtMapper;
    @Mock
    private AudioStorageService audioStorageService;

    private InterviewCleanupService cleanupService;
    private InterviewService interviewService;

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
        TableInfoHelper.initTableInfo(assistant, TranscriptSegment.class);
        TableInfoHelper.initTableInfo(assistant, InterviewQa.class);
        TableInfoHelper.initTableInfo(assistant, JobInterviewExt.class);
        TableInfoHelper.initTableInfo(assistant, GradInterviewExt.class);
    }

    @BeforeEach
    void setUp() {
        cleanupService = new InterviewCleanupService(
                interviewRecordMapper,
                analysisJobMapper,
                transcriptSegmentMapper,
                interviewQaMapper,
                null,
                jobInterviewExtMapper,
                gradInterviewExtMapper,
                audioStorageService);
        interviewService = new InterviewService(
                interviewRecordMapper,
                jobInterviewExtMapper,
                gradInterviewExtMapper,
                cleanupService);
    }

    @Test
    void createInterviewSetsMvpDefaults() {
        doAnswer(invocation -> {
            InterviewRecord r = invocation.getArgument(0);
            r.setId(101L);
            return 1;
        }).when(interviewRecordMapper).insert(any(InterviewRecord.class));

        LocalDateTime time = LocalDateTime.of(2026, 12, 2, 19, 0);
        InterviewCreated created = interviewService.createInterview(
                new CreateInterviewRequest(" 字节跳动 ", " 后端开发 ", " 一面 ", time, null));

        assertThat(created.id()).isEqualTo(101L);
        ArgumentCaptor<InterviewRecord> captor = ArgumentCaptor.forClass(InterviewRecord.class);
        verify(interviewRecordMapper).insert(captor.capture());
        InterviewRecord saved = captor.getValue();
        assertThat(saved.getUserId()).isEqualTo(1L);
        assertThat(saved.getCompany()).isEqualTo("字节跳动");
        assertThat(saved.getPosition()).isEqualTo("后端开发");
        assertThat(saved.getRoundName()).isEqualTo("一面");
        assertThat(saved.getInterviewType()).isEqualTo(InterviewType.TECH_JOB);
        assertThat(saved.getExpectedSpeakerCount()).isNull();
        assertThat(saved.getResultStatus()).isEqualTo(ResultStatus.PENDING);
        assertThat(saved.getAnalysisStatus()).isEqualTo(AnalysisStatus.PENDING);
        assertThat(saved.getTranscriptVersion()).isEqualTo(0);
        assertThat(saved.getQaManuallyModified()).isFalse();
        assertThat(saved.getQaCount()).isEqualTo(0);
        assertThat(saved.getDeleted()).isFalse();
        assertThat(saved.getCleanupStatus()).isEqualTo(CleanupStatus.NONE);
    }

    @Test
    void createInterviewPersistsGradSceneAndExplicitSpeakerCount() {
        doAnswer(invocation -> {
            InterviewRecord r = invocation.getArgument(0);
            r.setId(102L);
            return 1;
        }).when(interviewRecordMapper).insert(any(InterviewRecord.class));

        LocalDateTime time = LocalDateTime.of(2026, 9, 15, 9, 30);
        InterviewCreated created = interviewService.createInterview(
                new CreateInterviewRequest(
                        " 清华大学 计算机系 ",
                        " 计算机学硕 / 系统结构 ",
                        " 预推免综合面 ",
                        time,
                        ResultStatus.PENDING,
                        InterviewType.GRAD_RECOMMENDATION,
                        6));

        assertThat(created.id()).isEqualTo(102L);
        ArgumentCaptor<InterviewRecord> captor = ArgumentCaptor.forClass(InterviewRecord.class);
        verify(interviewRecordMapper).insert(captor.capture());
        InterviewRecord saved = captor.getValue();
        assertThat(saved.getInterviewType()).isEqualTo(InterviewType.GRAD_RECOMMENDATION);
        assertThat(saved.getExpectedSpeakerCount()).isEqualTo(6);
    }

    @Test
    void listInterviewsReturnsPagedSummaries() {
        InterviewRecord record = sampleRecord(10L);
        Page<InterviewRecord> pageResult = new Page<>(1, 20);
        pageResult.setTotal(1);
        pageResult.setRecords(List.of(record));
        when(interviewRecordMapper.selectInterviewPage(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(pageResult);

        PageResult<InterviewSummary> result = interviewService.listInterviews(
                new InterviewQuery("阿里", ResultStatus.PENDING, AnalysisStatus.COMPLETED, 1, 20));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(20);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).company()).isEqualTo("阿里巴巴");
        assertThat(result.items().get(0).jobProfile()).isNotNull();
    }

    @Test
    void createInterviewEnforcesCrossSceneAndSubtypeRulesAndWritesExtTable() {
        LocalDateTime time = LocalDateTime.of(2026, 5, 16, 19, 30);

        // TECH_JOB cannot carry gradProfile
        assertThatThrownBy(() -> interviewService.createInterview(new CreateInterviewRequest(
                null, null, "一面", time, ResultStatus.PENDING, InterviewType.TECH_JOB, null, null, null,
                new GradProfileDto("北大", null, null, null, DegreeType.DIRECT_PHD, AdmissionStage.EARLY_CONTACT,
                        GradInterviewSubtype.MENTOR_PRIVATE, "陈教授", "系统组"))))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        // GRAD_RECOMMENDATION rejects UNKNOWN subtype on create
        assertThatThrownBy(() -> interviewService.createInterview(new CreateInterviewRequest(
                null, null, "初面", time, ResultStatus.PENDING, InterviewType.GRAD_RECOMMENDATION, null, null, null,
                new GradProfileDto("北大", "计算机学院", null, null, DegreeType.DIRECT_PHD, AdmissionStage.EARLY_CONTACT,
                        GradInterviewSubtype.UNKNOWN, "陈教授", "系统组"))))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        // Valid mentor grad interview persists grad_interview_ext & mirrors company/position
        doAnswer(inv -> {
            InterviewRecord r = inv.getArgument(0);
            r.setId(203L);
            return 1;
        }).when(interviewRecordMapper).insert(any(InterviewRecord.class));

        InterviewCreated created = interviewService.createInterview(new CreateInterviewRequest(
                null, null, "初面", time, ResultStatus.PASSED, InterviewType.GRAD_RECOMMENDATION, 3, " 导师与师兄共同面试 ", null,
                new GradProfileDto(" 北京大学 ", " 计算机学院 ", "   ", " 大模型推理优化 ",
                        DegreeType.DIRECT_PHD, AdmissionStage.EARLY_CONTACT, GradInterviewSubtype.MENTOR_PRIVATE,
                        " 陈教授 ", " 系统组 ")));

        assertThat(created.id()).isEqualTo(203L);
        ArgumentCaptor<GradInterviewExt> extCaptor = ArgumentCaptor.forClass(GradInterviewExt.class);
        verify(gradInterviewExtMapper).insert(extCaptor.capture());
        GradInterviewExt ext = extCaptor.getValue();
        assertThat(ext.getInterviewId()).isEqualTo(203L);
        assertThat(ext.getUniversity()).isEqualTo("北京大学");
        assertThat(ext.getMajor()).isNull();
        assertThat(ext.getInterviewSubtype()).isEqualTo(GradInterviewSubtype.MENTOR_PRIVATE);
        assertThat(ext.getMentorName()).isEqualTo("陈教授");
    }

    @Test
    void updateInterviewClearsOptionalFieldsWithEmptyStringAndUpdatesHistoricalSubtype() {
        InterviewRecord record = sampleRecord(30L);
        record.setInterviewType(InterviewType.GRAD_RECOMMENDATION);
        GradInterviewExt existingExt = new GradInterviewExt();
        existingExt.setInterviewId(30L);
        existingExt.setUniversity("浙江大学");
        existingExt.setSchool("计算机学院");
        existingExt.setMajor("软件工程");
        existingExt.setInterviewSubtype(GradInterviewSubtype.UNKNOWN);
        existingExt.setAdmissionStage(AdmissionStage.UNKNOWN);
        existingExt.setDegreeType(DegreeType.UNDECIDED);

        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(record);
        when(gradInterviewExtMapper.selectById(30L)).thenReturn(existingExt);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        InterviewDetail updated = interviewService.updateInterview(30L, new UpdateInterviewRequest(
                null, null, null, null, null, null, null,
                new GradProfileDto(null, "", null, "系统优化", DegreeType.ACADEMIC_MASTER,
                        AdmissionStage.FORMAL_ADMISSION, GradInterviewSubtype.COLLEGE_UNIFIED, null, null)));

        assertThat(updated.gradProfile().school()).isNull();
        assertThat(updated.gradProfile().interviewSubtype()).isEqualTo(GradInterviewSubtype.COLLEGE_UNIFIED);
        assertThat(updated.gradProfile().admissionStage()).isEqualTo(AdmissionStage.FORMAL_ADMISSION);
        verify(gradInterviewExtMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void getInterviewDetailComputesTranscriptStaleAndHasAudio() {
        InterviewRecord record = sampleRecord(11L);
        record.setOriginalAudioKey("interviews/11/original/abc.mp3");
        record.setTranscriptVersion(3);
        record.setQaSourceVersion(2);
        record.setQaManuallyModified(true);
        record.setSpeakerMappingJson(Map.of("0", "面试官", "1", "候选人"));
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(record);

        InterviewDetail detail = interviewService.getInterviewDetail(11L);

        assertThat(detail.hasAudio()).isTrue();
        assertThat(detail.transcriptVersion()).isEqualTo(3);
        assertThat(detail.qaSourceVersion()).isEqualTo(2);
        assertThat(detail.transcriptStale()).isTrue();
        assertThat(detail.qaManuallyModified()).isTrue();
        assertThat(detail.speakerMapping()).containsEntry("0", "面试官");
    }

    @Test
    void getInterviewDetailThrowsNotFoundWhenMissing() {
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        assertThatThrownBy(() -> interviewService.getInterviewDetail(999L))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void updateInterviewRejectsBlankCompanyAndUpdatesSummaryNotes() {
        InterviewRecord record = sampleRecord(12L);
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(record);

        assertThatThrownBy(() -> interviewService.updateInterview(
                12L, new UpdateInterviewRequest("   ", null, null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        InterviewDetail updated = interviewService.updateInterview(
                12L, new UpdateInterviewRequest(null, null, null, null, ResultStatus.PASSED, "复盘总结内容"));

        assertThat(updated.resultStatus()).isEqualTo(ResultStatus.PASSED);
        assertThat(updated.summaryNotes()).isEqualTo("复盘总结内容");
    }

    @Test
    void deleteInterviewMarksDeletedCancelsJobsAndCleansSegmentsQasAndOss() {
        InterviewRecord record = sampleRecord(20L);
        record.setOriginalAudioKey("interviews/20/original/raw.m4a");
        record.setNormalizedAudioKey("interviews/20/normalized/norm.mp3");
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        InterviewDeleted result = interviewService.deleteInterview(20L);

        assertThat(result.deleted()).isTrue();
        verify(analysisJobMapper).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(transcriptSegmentMapper).delete(any(LambdaQueryWrapper.class));
        verify(interviewQaMapper).delete(any(LambdaQueryWrapper.class));
        verify(jobInterviewExtMapper).delete(any(LambdaQueryWrapper.class));
        verify(gradInterviewExtMapper).delete(any(LambdaQueryWrapper.class));
        verify(audioStorageService).deleteIfExists("interviews/20/original/raw.m4a");
        verify(audioStorageService).deleteIfExists("interviews/20/normalized/norm.mp3");
        verify(interviewRecordMapper, times(2)).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void deleteInterviewMarksCleanupFailedOnOssErrorAndSupportsRetry() {
        InterviewRecord record = sampleRecord(21L);
        record.setOriginalAudioKey("interviews/21/original/raw.mp3");
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        doThrow(new RuntimeException("OSS timeout"))
                .doNothing()
                .when(audioStorageService).deleteIfExists("interviews/21/original/raw.mp3");

        InterviewDeleted result = interviewService.deleteInterview(21L);
        assertThat(result.deleted()).isTrue();

        record.setDeleted(true);
        record.setCleanupStatus(CleanupStatus.FAILED);
        when(interviewRecordMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(record));

        int retried = cleanupService.retryPendingAndFailedCleanups();
        assertThat(retried).isEqualTo(1);
        verify(audioStorageService, times(2)).deleteIfExists("interviews/21/original/raw.mp3");
    }

    @Test
    void deleteMissingInterviewThrowsNotFoundWithoutCleanup() {
        when(interviewRecordMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        assertThatThrownBy(() -> interviewService.deleteInterview(404L))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
        verify(audioStorageService, never()).deleteIfExists(any());
    }

    private InterviewRecord sampleRecord(Long id) {
        InterviewRecord record = new InterviewRecord();
        record.setId(id);
        record.setUserId(1L);
        record.setCompany("阿里巴巴");
        record.setPosition("Java 工程师");
        record.setRoundName("二面");
        record.setInterviewTime(LocalDateTime.of(2026, 12, 2, 15, 0));
        record.setResultStatus(ResultStatus.PENDING);
        record.setAnalysisStatus(AnalysisStatus.COMPLETED);
        record.setTranscriptVersion(1);
        record.setQaSourceVersion(1);
        record.setQaManuallyModified(false);
        record.setQaCount(5);
        record.setDeleted(false);
        record.setCleanupStatus(CleanupStatus.NONE);
        return record;
    }
}
