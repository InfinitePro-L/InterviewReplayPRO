package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
import com.interviewreplay.entity.GradInterviewExt;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.JobInterviewExt;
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
import com.interviewreplay.mapper.GradInterviewExtMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.security.UserContext;
import com.interviewreplay.mapper.JobInterviewExtMapper;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InterviewService {
    public static final long DEFAULT_USER_ID = 1L;
    private static final int MIRROR_MAX_LEN = 128;

    private final InterviewRecordMapper interviewRecordMapper;
    private final JobInterviewExtMapper jobInterviewExtMapper;
    private final GradInterviewExtMapper gradInterviewExtMapper;
    private final InterviewCleanupService interviewCleanupService;

    public InterviewService(
            InterviewRecordMapper interviewRecordMapper,
            InterviewCleanupService interviewCleanupService) {
        this(interviewRecordMapper, null, null, interviewCleanupService);
    }

    @Autowired
    public InterviewService(
            InterviewRecordMapper interviewRecordMapper,
            JobInterviewExtMapper jobInterviewExtMapper,
            GradInterviewExtMapper gradInterviewExtMapper,
            InterviewCleanupService interviewCleanupService) {
        this.interviewRecordMapper = interviewRecordMapper;
        this.jobInterviewExtMapper = jobInterviewExtMapper;
        this.gradInterviewExtMapper = gradInterviewExtMapper;
        this.interviewCleanupService = interviewCleanupService;
    }

    public PageResult<InterviewSummary> listInterviews(InterviewQuery query) {
        InterviewQuery effective = query == null ? new InterviewQuery(null, null, null, 1, 20) : query;
        String trimmedKeyword = trimToNull(effective.keyword());

        IPage<InterviewRecord> page = interviewRecordMapper.selectInterviewPage(
                new Page<>(effective.page(), effective.size()),
                UserContext.currentUserId(),
                trimmedKeyword,
                effective.interviewType(),
                effective.resultStatus(),
                effective.analysisStatus(),
                effective.recruitmentType(),
                effective.admissionStage(),
                effective.interviewSubtype(),
                effective.degreeType());

        List<InterviewRecord> records = page == null || page.getRecords() == null
                ? List.of() : page.getRecords();
        Map<Long, JobInterviewExt> jobExtMap = loadJobExtMap(records);
        Map<Long, GradInterviewExt> gradExtMap = loadGradExtMap(records);

        List<InterviewSummary> items = records.stream()
                .map(r -> toSummary(r, jobExtMap.get(r.getId()), gradExtMap.get(r.getId())))
                .toList();
        long total = page == null ? 0L : page.getTotal();
        return new PageResult<>(items, total, effective.page(), effective.size());
    }

    @Transactional
    public InterviewCreated createInterview(CreateInterviewRequest request) {
        InterviewType type = InterviewType.orDefault(request.interviewType());
        if (type == InterviewType.TECH_JOB && request.gradProfile() != null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "求职面试不允许携带推免扩展信息");
        }
        if (type == InterviewType.GRAD_RECOMMENDATION && request.jobProfile() != null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "推免面试不允许携带求职扩展信息");
        }

        String roundName = requireNonBlank(request.roundName());
        JobInterviewExt jobExt = null;
        GradInterviewExt gradExt = null;
        String mirrorCompany;
        String mirrorPosition;

        if (type == InterviewType.TECH_JOB) {
            JobProfileDto jp = request.jobProfile();
            String company = requireNonBlank(jp != null ? jp.company() : request.company());
            String position = requireNonBlank(jp != null ? jp.position() : request.position());
            jobExt = new JobInterviewExt();
            jobExt.setCompany(company);
            jobExt.setDepartment(jp != null ? trimToNull(jp.department()) : null);
            jobExt.setPosition(position);
            jobExt.setJobDirection(jp != null ? trimToNull(jp.jobDirection()) : null);
            jobExt.setWorkLocation(jp != null ? trimToNull(jp.workLocation()) : null);
            jobExt.setRecruitmentType(jp != null ? RecruitmentType.orDefault(jp.recruitmentType()) : RecruitmentType.UNKNOWN);
            mirrorCompany = truncate(company, MIRROR_MAX_LEN);
            mirrorPosition = truncate(position, MIRROR_MAX_LEN);
        } else {
            GradProfileDto gp = request.gradProfile();
            String university;
            String school = null;
            String major = null;
            String researchDirection = null;
            DegreeType degreeType = DegreeType.UNDECIDED;
            AdmissionStage admissionStage = AdmissionStage.UNKNOWN;
            GradInterviewSubtype subtype;
            String mentorName = null;
            String labName = null;

            if (gp != null) {
                university = requireNonBlank(gp.university());
                school = trimToNull(gp.school());
                major = trimToNull(gp.major());
                researchDirection = trimToNull(gp.researchDirection());
                degreeType = DegreeType.orDefault(gp.degreeType());
                admissionStage = AdmissionStage.orDefault(gp.admissionStage());
                if (gp.interviewSubtype() == null || gp.interviewSubtype() == GradInterviewSubtype.UNKNOWN) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "新建推免面试必须指定有效的面试形式");
                }
                subtype = gp.interviewSubtype();
                mentorName = trimToNull(gp.mentorName());
                labName = trimToNull(gp.labName());
            } else {
                // Transitional fallback for legacy flat callers
                university = requireNonBlank(request.company());
                major = trimToNull(request.position());
                subtype = GradInterviewSubtype.COLLEGE_UNIFIED;
            }

            gradExt = new GradInterviewExt();
            gradExt.setUniversity(university);
            gradExt.setSchool(school);
            gradExt.setMajor(major);
            gradExt.setResearchDirection(researchDirection);
            gradExt.setDegreeType(degreeType);
            gradExt.setAdmissionStage(admissionStage);
            gradExt.setInterviewSubtype(subtype);
            gradExt.setMentorName(mentorName);
            gradExt.setLabName(labName);

            mirrorCompany = buildGradMirrorCompany(gradExt);
            mirrorPosition = buildGradMirrorPosition(gradExt);
        }

        InterviewRecord record = new InterviewRecord();
        record.setUserId(UserContext.currentUserId());
        record.setCompany(mirrorCompany);
        record.setPosition(mirrorPosition);
        record.setRoundName(roundName);
        record.setInterviewType(type);
        record.setExpectedSpeakerCount(request.expectedSpeakerCount());
        record.setInterviewTime(request.interviewTime());
        record.setResultStatus(request.resultStatus() != null ? request.resultStatus() : ResultStatus.PENDING);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        record.setTranscriptVersion(0);
        record.setQaManuallyModified(false);
        record.setQaCount(0);
        record.setSummaryNotes(trimToNull(request.summaryNotes()));
        record.setDeleted(false);
        record.setCleanupStatus(CleanupStatus.NONE);

        interviewRecordMapper.insert(record);

        if (jobExt != null && jobInterviewExtMapper != null) {
            jobExt.setInterviewId(record.getId());
            jobInterviewExtMapper.insert(jobExt);
        }
        if (gradExt != null && gradInterviewExtMapper != null) {
            gradExt.setInterviewId(record.getId());
            gradInterviewExtMapper.insert(gradExt);
        }

        return new InterviewCreated(record.getId());
    }

    public InterviewDetail getInterviewDetail(Long id) {
        InterviewRecord record = requireActiveInterview(id);
        InterviewType type = InterviewType.orDefault(record.getInterviewType());
        JobInterviewExt jobExt = type == InterviewType.TECH_JOB ? findJobExt(id) : null;
        GradInterviewExt gradExt = type == InterviewType.GRAD_RECOMMENDATION ? findGradExt(id) : null;
        return toDetail(record, jobExt, gradExt);
    }

    @Transactional
    public InterviewDetail updateInterview(Long id, UpdateInterviewRequest request) {
        InterviewRecord existing = requireActiveInterview(id);
        InterviewType type = InterviewType.orDefault(existing.getInterviewType());

        if (type == InterviewType.TECH_JOB && request.gradProfile() != null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "求职面试不允许修改推免扩展信息");
        }
        if (type == InterviewType.GRAD_RECOMMENDATION && request.jobProfile() != null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "推免面试不允许修改求职扩展信息");
        }

        LambdaUpdateWrapper<InterviewRecord> update = Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, id)
                .eq(InterviewRecord::getDeleted, false);

        boolean hasMainUpdate = false;
        JobInterviewExt jobExt = null;
        GradInterviewExt gradExt = null;

        if (type == InterviewType.TECH_JOB) {
            jobExt = findJobExt(id);
            boolean extExists = jobExt != null;
            if (jobExt == null) {
                jobExt = fallbackJobExt(existing);
            }
            boolean extChanged = false;
            JobProfileDto jp = request.jobProfile();
            if (jp != null) {
                if (jp.company() != null) {
                    jobExt.setCompany(requireNonBlank(jp.company()));
                    extChanged = true;
                }
                if (jp.department() != null) {
                    jobExt.setDepartment(trimToNull(jp.department()));
                    extChanged = true;
                }
                if (jp.position() != null) {
                    jobExt.setPosition(requireNonBlank(jp.position()));
                    extChanged = true;
                }
                if (jp.jobDirection() != null) {
                    jobExt.setJobDirection(trimToNull(jp.jobDirection()));
                    extChanged = true;
                }
                if (jp.workLocation() != null) {
                    jobExt.setWorkLocation(trimToNull(jp.workLocation()));
                    extChanged = true;
                }
                if (jp.recruitmentType() != null) {
                    jobExt.setRecruitmentType(jp.recruitmentType());
                    extChanged = true;
                }
            } else {
                if (request.company() != null) {
                    jobExt.setCompany(requireNonBlank(request.company()));
                    extChanged = true;
                }
                if (request.position() != null) {
                    jobExt.setPosition(requireNonBlank(request.position()));
                    extChanged = true;
                }
            }
            if (extChanged) {
                String mirrorCompany = truncate(jobExt.getCompany(), MIRROR_MAX_LEN);
                String mirrorPosition = truncate(jobExt.getPosition(), MIRROR_MAX_LEN);
                update.set(InterviewRecord::getCompany, mirrorCompany)
                        .set(InterviewRecord::getPosition, mirrorPosition);
                existing.setCompany(mirrorCompany);
                existing.setPosition(mirrorPosition);
                hasMainUpdate = true;
                upsertJobExt(jobExt, extExists);
            }
        } else {
            gradExt = findGradExt(id);
            boolean extExists = gradExt != null;
            if (gradExt == null) {
                gradExt = fallbackGradExt(existing);
            }
            boolean extChanged = false;
            GradProfileDto gp = request.gradProfile();
            if (gp != null) {
                if (gp.university() != null) {
                    gradExt.setUniversity(requireNonBlank(gp.university()));
                    extChanged = true;
                }
                if (gp.school() != null) {
                    gradExt.setSchool(trimToNull(gp.school()));
                    extChanged = true;
                }
                if (gp.major() != null) {
                    gradExt.setMajor(trimToNull(gp.major()));
                    extChanged = true;
                }
                if (gp.researchDirection() != null) {
                    gradExt.setResearchDirection(trimToNull(gp.researchDirection()));
                    extChanged = true;
                }
                if (gp.degreeType() != null) {
                    gradExt.setDegreeType(gp.degreeType());
                    extChanged = true;
                }
                if (gp.admissionStage() != null) {
                    gradExt.setAdmissionStage(gp.admissionStage());
                    extChanged = true;
                }
                if (gp.interviewSubtype() != null) {
                    if (gp.interviewSubtype() == GradInterviewSubtype.UNKNOWN
                            && gradExt.getInterviewSubtype() != GradInterviewSubtype.UNKNOWN) {
                        throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "已分类的推免记录不允许改回未知形式");
                    }
                    gradExt.setInterviewSubtype(gp.interviewSubtype());
                    extChanged = true;
                }
                if (gp.mentorName() != null) {
                    gradExt.setMentorName(trimToNull(gp.mentorName()));
                    extChanged = true;
                }
                if (gp.labName() != null) {
                    gradExt.setLabName(trimToNull(gp.labName()));
                    extChanged = true;
                }
            } else {
                if (request.company() != null) {
                    gradExt.setUniversity(requireNonBlank(request.company()));
                    extChanged = true;
                }
                if (request.position() != null) {
                    gradExt.setMajor(trimToNull(request.position()));
                    extChanged = true;
                }
            }
            if (extChanged) {
                String mirrorCompany = buildGradMirrorCompany(gradExt);
                String mirrorPosition = buildGradMirrorPosition(gradExt);
                update.set(InterviewRecord::getCompany, mirrorCompany)
                        .set(InterviewRecord::getPosition, mirrorPosition);
                existing.setCompany(mirrorCompany);
                existing.setPosition(mirrorPosition);
                hasMainUpdate = true;
                upsertGradExt(gradExt, extExists);
            }
        }

        if (request.roundName() != null) {
            String roundName = requireNonBlank(request.roundName());
            update.set(InterviewRecord::getRoundName, roundName);
            existing.setRoundName(roundName);
            hasMainUpdate = true;
        }
        if (request.interviewTime() != null) {
            update.set(InterviewRecord::getInterviewTime, request.interviewTime());
            existing.setInterviewTime(request.interviewTime());
            hasMainUpdate = true;
        }
        if (request.resultStatus() != null) {
            update.set(InterviewRecord::getResultStatus, request.resultStatus());
            existing.setResultStatus(request.resultStatus());
            hasMainUpdate = true;
        }
        if (request.summaryNotes() != null) {
            String notes = trimToNull(request.summaryNotes());
            update.set(InterviewRecord::getSummaryNotes, notes);
            existing.setSummaryNotes(notes);
            hasMainUpdate = true;
        }

        if (hasMainUpdate) {
            int updated = interviewRecordMapper.update(null, update);
            if (updated == 0) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
        }
        return toDetail(existing, jobExt, gradExt);
    }

    public InterviewDeleted deleteInterview(Long id) {
        InterviewRecord deletedRecord = interviewCleanupService.markDeletedAndCancelJobs(id);
        interviewCleanupService.cleanupDeletedInterview(deletedRecord);
        return new InterviewDeleted(true);
    }

    public InterviewRecord requireActiveInterview(Long id) {
        InterviewRecord record = interviewRecordMapper.selectOne(
                Wrappers.<InterviewRecord>lambdaQuery()
                        .eq(InterviewRecord::getId, id)
                        .eq(InterviewRecord::getDeleted, false));
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        Long ownerId = record.getUserId();
        Long ctxUser = UserContext.get();
        if (ctxUser != null && ownerId != null && !ownerId.equals(ctxUser)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return record;
    }

    public JobInterviewExt findJobExt(Long interviewId) {
        if (jobInterviewExtMapper == null || interviewId == null) {
            return null;
        }
        return jobInterviewExtMapper.selectById(interviewId);
    }

    public GradInterviewExt findGradExt(Long interviewId) {
        if (gradInterviewExtMapper == null || interviewId == null) {
            return null;
        }
        return gradInterviewExtMapper.selectById(interviewId);
    }

    public static boolean isTranscriptStale(Integer transcriptVersion, Integer qaSourceVersion) {
        int currentVersion = transcriptVersion == null ? 0 : transcriptVersion;
        return qaSourceVersion != null && !Objects.equals(qaSourceVersion, currentVersion);
    }

    public static Map<String, String> normalizeSpeakerMapping(Map<String, String> mapping) {
        return mapping == null ? Collections.emptyMap() : mapping;
    }

    private void upsertJobExt(JobInterviewExt ext, boolean exists) {
        if (jobInterviewExtMapper == null) {
            return;
        }
        if (exists) {
            jobInterviewExtMapper.update(
                    null,
                    Wrappers.<JobInterviewExt>lambdaUpdate()
                            .eq(JobInterviewExt::getInterviewId, ext.getInterviewId())
                            .set(JobInterviewExt::getCompany, ext.getCompany())
                            .set(JobInterviewExt::getDepartment, ext.getDepartment())
                            .set(JobInterviewExt::getPosition, ext.getPosition())
                            .set(JobInterviewExt::getJobDirection, ext.getJobDirection())
                            .set(JobInterviewExt::getWorkLocation, ext.getWorkLocation())
                            .set(JobInterviewExt::getRecruitmentType, RecruitmentType.orDefault(ext.getRecruitmentType())));
        } else {
            jobInterviewExtMapper.insert(ext);
        }
    }

    private void upsertGradExt(GradInterviewExt ext, boolean exists) {
        if (gradInterviewExtMapper == null) {
            return;
        }
        if (exists) {
            gradInterviewExtMapper.update(
                    null,
                    Wrappers.<GradInterviewExt>lambdaUpdate()
                            .eq(GradInterviewExt::getInterviewId, ext.getInterviewId())
                            .set(GradInterviewExt::getUniversity, ext.getUniversity())
                            .set(GradInterviewExt::getSchool, ext.getSchool())
                            .set(GradInterviewExt::getMajor, ext.getMajor())
                            .set(GradInterviewExt::getResearchDirection, ext.getResearchDirection())
                            .set(GradInterviewExt::getDegreeType, DegreeType.orDefault(ext.getDegreeType()))
                            .set(GradInterviewExt::getAdmissionStage, AdmissionStage.orDefault(ext.getAdmissionStage()))
                            .set(GradInterviewExt::getInterviewSubtype, GradInterviewSubtype.orDefault(ext.getInterviewSubtype()))
                            .set(GradInterviewExt::getMentorName, ext.getMentorName())
                            .set(GradInterviewExt::getLabName, ext.getLabName()));
        } else {
            gradInterviewExtMapper.insert(ext);
        }
    }

    private Map<Long, JobInterviewExt> loadJobExtMap(List<InterviewRecord> records) {
        if (jobInterviewExtMapper == null || records.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> ids = records.stream()
                .filter(r -> InterviewType.orDefault(r.getInterviewType()) == InterviewType.TECH_JOB)
                .map(InterviewRecord::getId)
                .filter(Objects::nonNull)
                .toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        List<JobInterviewExt> exts = jobInterviewExtMapper.selectBatchIds(ids);
        if (exts == null || exts.isEmpty()) {
            return Collections.emptyMap();
        }
        return exts.stream().collect(Collectors.toMap(JobInterviewExt::getInterviewId, Function.identity(), (a, b) -> a, HashMap::new));
    }

    private Map<Long, GradInterviewExt> loadGradExtMap(List<InterviewRecord> records) {
        if (gradInterviewExtMapper == null || records.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> ids = records.stream()
                .filter(r -> InterviewType.orDefault(r.getInterviewType()) == InterviewType.GRAD_RECOMMENDATION)
                .map(InterviewRecord::getId)
                .filter(Objects::nonNull)
                .toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        List<GradInterviewExt> exts = gradInterviewExtMapper.selectBatchIds(ids);
        if (exts == null || exts.isEmpty()) {
            return Collections.emptyMap();
        }
        return exts.stream().collect(Collectors.toMap(GradInterviewExt::getInterviewId, Function.identity(), (a, b) -> a, HashMap::new));
    }

    private InterviewSummary toSummary(InterviewRecord record, JobInterviewExt jobExt, GradInterviewExt gradExt) {
        InterviewType type = InterviewType.orDefault(record.getInterviewType());
        JobProfileDto jobProfile = type == InterviewType.TECH_JOB ? toJobProfileDto(record, jobExt) : null;
        GradProfileDto gradProfile = type == InterviewType.GRAD_RECOMMENDATION ? toGradProfileDto(record, gradExt) : null;
        return new InterviewSummary(
                record.getId(),
                record.getCompany(),
                record.getPosition(),
                record.getRoundName(),
                type,
                record.getExpectedSpeakerCount(),
                record.getInterviewTime(),
                record.getResultStatus(),
                record.getAnalysisStatus(),
                record.getLastErrorMessage(),
                record.getAudioDurationMs(),
                record.getQaCount() == null ? 0 : record.getQaCount(),
                record.getCreatedAt(),
                jobProfile,
                gradProfile);
    }

    private InterviewDetail toDetail(InterviewRecord record, JobInterviewExt jobExt, GradInterviewExt gradExt) {
        InterviewType type = InterviewType.orDefault(record.getInterviewType());
        int transcriptVersion = record.getTranscriptVersion() == null ? 0 : record.getTranscriptVersion();
        Integer qaSourceVersion = record.getQaSourceVersion();
        boolean hasAudio = hasText(record.getOriginalAudioKey()) || hasText(record.getNormalizedAudioKey());
        JobProfileDto jobProfile = type == InterviewType.TECH_JOB ? toJobProfileDto(record, jobExt) : null;
        GradProfileDto gradProfile = type == InterviewType.GRAD_RECOMMENDATION ? toGradProfileDto(record, gradExt) : null;
        return new InterviewDetail(
                record.getId(),
                record.getCompany(),
                record.getPosition(),
                record.getRoundName(),
                type,
                record.getExpectedSpeakerCount(),
                record.getInterviewTime(),
                record.getResultStatus(),
                record.getAnalysisStatus(),
                record.getLastErrorMessage(),
                hasAudio,
                record.getAudioDurationMs(),
                record.getAudioFileSize(),
                normalizeSpeakerMapping(record.getSpeakerMappingJson()),
                transcriptVersion,
                qaSourceVersion,
                isTranscriptStale(transcriptVersion, qaSourceVersion),
                Boolean.TRUE.equals(record.getQaManuallyModified()),
                record.getQaCount() == null ? 0 : record.getQaCount(),
                record.getSummaryNotes(),
                record.getCreatedAt(),
                record.getUpdatedAt(),
                jobProfile,
                gradProfile);
    }

    private JobProfileDto toJobProfileDto(InterviewRecord record, JobInterviewExt ext) {
        JobInterviewExt effective = ext != null ? ext : fallbackJobExt(record);
        return new JobProfileDto(
                effective.getCompany(),
                effective.getDepartment(),
                effective.getPosition(),
                effective.getJobDirection(),
                effective.getWorkLocation(),
                RecruitmentType.orDefault(effective.getRecruitmentType()));
    }

    private GradProfileDto toGradProfileDto(InterviewRecord record, GradInterviewExt ext) {
        GradInterviewExt effective = ext != null ? ext : fallbackGradExt(record);
        return new GradProfileDto(
                effective.getUniversity(),
                effective.getSchool(),
                effective.getMajor(),
                effective.getResearchDirection(),
                DegreeType.orDefault(effective.getDegreeType()),
                AdmissionStage.orDefault(effective.getAdmissionStage()),
                GradInterviewSubtype.orDefault(effective.getInterviewSubtype()),
                effective.getMentorName(),
                effective.getLabName());
    }

    private JobInterviewExt fallbackJobExt(InterviewRecord record) {
        JobInterviewExt ext = new JobInterviewExt();
        ext.setInterviewId(record.getId());
        ext.setCompany(record.getCompany());
        ext.setPosition(record.getPosition());
        ext.setRecruitmentType(RecruitmentType.UNKNOWN);
        return ext;
    }

    private GradInterviewExt fallbackGradExt(InterviewRecord record) {
        GradInterviewExt ext = new GradInterviewExt();
        ext.setInterviewId(record.getId());
        ext.setUniversity(record.getCompany());
        ext.setMajor(trimToNull(record.getPosition()));
        ext.setDegreeType(DegreeType.UNDECIDED);
        ext.setAdmissionStage(AdmissionStage.UNKNOWN);
        ext.setInterviewSubtype(GradInterviewSubtype.UNKNOWN);
        return ext;
    }

    private String buildGradMirrorCompany(GradInterviewExt ext) {
        String combined = hasText(ext.getSchool())
                ? ext.getUniversity() + " " + ext.getSchool()
                : ext.getUniversity();
        return truncate(combined, MIRROR_MAX_LEN);
    }

    private String buildGradMirrorPosition(GradInterviewExt ext) {
        String candidate = firstNonBlank(
                ext.getMajor(),
                ext.getResearchDirection(),
                ext.getMentorName(),
                ext.getLabName(),
                "未填写");
        return truncate(candidate, MIRROR_MAX_LEN);
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (hasText(v)) {
                return v.trim();
            }
        }
        return "未填写";
    }

    private String requireNonBlank(String value) {
        if (value == null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        return trimmed;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
