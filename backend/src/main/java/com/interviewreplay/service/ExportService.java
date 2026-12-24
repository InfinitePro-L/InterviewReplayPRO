package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.AdmissionStage;
import com.interviewreplay.common.DegreeType;
import com.interviewreplay.common.GradInterviewSubtype;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.RecruitmentType;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.GradInterviewExt;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.JobInterviewExt;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class ExportService {
    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final InterviewService interviewService;
    private final InterviewQaMapper interviewQaMapper;
    private final InterviewSummaryMapper interviewSummaryMapper;

    public ExportService(InterviewService interviewService, InterviewQaMapper interviewQaMapper) {
        this(interviewService, interviewQaMapper, null);
    }

    @Autowired
    public ExportService(
            InterviewService interviewService,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper) {
        this.interviewService = interviewService;
        this.interviewQaMapper = interviewQaMapper;
        this.interviewSummaryMapper = interviewSummaryMapper;
    }

    public record MarkdownExport(String filename, String content) {
    }

    public MarkdownExport exportMarkdown(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        List<InterviewQa> qas = interviewQaMapper.selectList(
                Wrappers.<InterviewQa>lambdaQuery()
                        .eq(InterviewQa::getInterviewId, interviewId)
                        .orderByAsc(InterviewQa::getSortOrder)
                        .orderByAsc(InterviewQa::getId));
        InterviewSummary summary = interviewSummaryMapper == null
                ? null
                : interviewSummaryMapper.selectOne(
                        Wrappers.<InterviewSummary>lambdaQuery()
                                .eq(InterviewSummary::getInterviewId, interviewId));

        InterviewType type = InterviewType.orDefault(record.getInterviewType());
        JobInterviewExt jobExt = type == InterviewType.TECH_JOB ? interviewService.findJobExt(interviewId) : null;
        GradInterviewExt gradExt = type == InterviewType.GRAD_RECOMMENDATION ? interviewService.findGradExt(interviewId) : null;

        String filename = buildFilename(record, jobExt, gradExt);
        String content = renderMarkdown(record, jobExt, gradExt, qas, summary);
        return new MarkdownExport(filename, content);
    }

    private String buildFilename(InterviewRecord record, JobInterviewExt jobExt, GradInterviewExt gradExt) {
        boolean isGrad = InterviewType.orDefault(record.getInterviewType()) == InterviewType.GRAD_RECOMMENDATION;
        if (!isGrad) {
            String company = jobExt != null && hasText(jobExt.getCompany()) ? jobExt.getCompany() : record.getCompany();
            String position = jobExt != null && hasText(jobExt.getPosition()) ? jobExt.getPosition() : record.getPosition();
            return String.join("-",
                    sanitizeSegment(company),
                    sanitizeSegment(position),
                    sanitizeSegment(record.getRoundName()),
                    "面试复盘") + ".md";
        }
        if (gradExt == null) {
            return String.join("-",
                    sanitizeSegment(record.getCompany()),
                    sanitizeSegment(record.getPosition()),
                    sanitizeSegment(record.getRoundName()),
                    "推免复盘") + ".md";
        }
        String uniPart = hasText(gradExt.getSchool())
                ? sanitizeSegment(gradExt.getUniversity()) + "_" + sanitizeSegment(gradExt.getSchool())
                : sanitizeSegment(gradExt.getUniversity());
        boolean isMentor = gradExt.getInterviewSubtype() == GradInterviewSubtype.MENTOR_PRIVATE;
        String midPart = isMentor
                ? firstNonBlank(gradExt.getMentorName(), gradExt.getLabName(), gradExt.getResearchDirection(), gradExt.getMajor(), "导师面")
                : firstNonBlank(gradExt.getMajor(), gradExt.getResearchDirection(), "综合面试");
        return String.join("-",
                uniPart,
                sanitizeSegment(midPart),
                sanitizeSegment(record.getRoundName()),
                "推免复盘") + ".md";
    }

    private String sanitizeSegment(String value) {
        if (value == null || value.isBlank()) {
            return "未命名";
        }
        return value.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    private String renderMarkdown(
            InterviewRecord record,
            JobInterviewExt jobExt,
            GradInterviewExt gradExt,
            List<InterviewQa> qas,
            InterviewSummary summary) {
        boolean isGrad = InterviewType.orDefault(record.getInterviewType()) == InterviewType.GRAD_RECOMMENDATION;
        boolean isMentor = isGrad && gradExt != null && gradExt.getInterviewSubtype() == GradInterviewSubtype.MENTOR_PRIVATE;
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        if (isGrad) {
            String institution = gradExt != null
                    ? (hasText(gradExt.getSchool()) ? gradExt.getUniversity() + " " + gradExt.getSchool() : gradExt.getUniversity())
                    : record.getCompany();
            String majorOrDir = gradExt != null
                    ? firstNonBlank(gradExt.getMajor(), gradExt.getResearchDirection(), gradExt.getMentorName(), gradExt.getLabName(), record.getPosition())
                    : record.getPosition();
            sb.append("scene: ").append(yamlScalar(InterviewType.GRAD_RECOMMENDATION.label())).append('\n');
            if (gradExt != null && gradExt.getInterviewSubtype() != null && gradExt.getInterviewSubtype() != GradInterviewSubtype.UNKNOWN) {
                sb.append("interview_subtype: ").append(yamlScalar(gradExt.getInterviewSubtype().label())).append('\n');
            }
            sb.append("institution: ").append(yamlScalar(institution)).append('\n');
            if (gradExt != null && hasText(gradExt.getUniversity())) {
                sb.append("university: ").append(yamlScalar(gradExt.getUniversity())).append('\n');
            }
            if (gradExt != null && hasText(gradExt.getSchool())) {
                sb.append("school: ").append(yamlScalar(gradExt.getSchool())).append('\n');
            }
            if (gradExt != null && hasText(gradExt.getMajor())) {
                sb.append("major: ").append(yamlScalar(gradExt.getMajor())).append('\n');
            } else if (gradExt == null) {
                sb.append("major: ").append(yamlScalar(majorOrDir)).append('\n');
            }
            if (gradExt != null && hasText(gradExt.getResearchDirection())) {
                sb.append("research_direction: ").append(yamlScalar(gradExt.getResearchDirection())).append('\n');
            }
            if (gradExt != null && gradExt.getDegreeType() != null && gradExt.getDegreeType() != DegreeType.UNDECIDED) {
                sb.append("degree_type: ").append(yamlScalar(gradExt.getDegreeType().label())).append('\n');
            }
            if (gradExt != null && gradExt.getAdmissionStage() != null && gradExt.getAdmissionStage() != AdmissionStage.UNKNOWN) {
                sb.append("admission_stage: ").append(yamlScalar(gradExt.getAdmissionStage().label())).append('\n');
            }
            if (gradExt != null && hasText(gradExt.getMentorName())) {
                sb.append("mentor: ").append(yamlScalar(gradExt.getMentorName())).append('\n');
            }
            if (gradExt != null && hasText(gradExt.getLabName())) {
                sb.append("lab: ").append(yamlScalar(gradExt.getLabName())).append('\n');
            }
            sb.append("round: ").append(yamlScalar(record.getRoundName())).append('\n');
        } else {
            String company = jobExt != null && hasText(jobExt.getCompany()) ? jobExt.getCompany() : record.getCompany();
            String position = jobExt != null && hasText(jobExt.getPosition()) ? jobExt.getPosition() : record.getPosition();
            sb.append("company: ").append(yamlScalar(company)).append('\n');
            if (jobExt != null && hasText(jobExt.getDepartment())) {
                sb.append("department: ").append(yamlScalar(jobExt.getDepartment())).append('\n');
            }
            sb.append("position: ").append(yamlScalar(position)).append('\n');
            if (jobExt != null && hasText(jobExt.getJobDirection())) {
                sb.append("job_direction: ").append(yamlScalar(jobExt.getJobDirection())).append('\n');
            }
            if (jobExt != null && hasText(jobExt.getWorkLocation())) {
                sb.append("work_location: ").append(yamlScalar(jobExt.getWorkLocation())).append('\n');
            }
            if (jobExt != null && jobExt.getRecruitmentType() != null && jobExt.getRecruitmentType() != RecruitmentType.UNKNOWN) {
                sb.append("recruitment_type: ").append(yamlScalar(jobExt.getRecruitmentType().label())).append('\n');
            }
            sb.append("round: ").append(yamlScalar(record.getRoundName())).append('\n');
        }
        if (record.getInterviewTime() != null) {
            sb.append("interview_time: ").append(yamlScalar(record.getInterviewTime().format(DATE_TIME_FORMATTER))).append('\n');
        }
        sb.append("result: ").append(formatResultStatus(record.getResultStatus(), isGrad, isMentor)).append('\n');
        sb.append("qa_count: ").append(qas.size()).append('\n');
        sb.append("tags:\n");
        sb.append("  - ").append(isGrad ? "推免复盘" : "面试复盘").append('\n');
        sb.append("---\n\n");

        String titleLeft;
        String titleRight;
        if (isGrad && gradExt != null) {
            titleLeft = hasText(gradExt.getSchool())
                    ? gradExt.getUniversity() + " " + gradExt.getSchool()
                    : gradExt.getUniversity();
            titleRight = isMentor
                    ? firstNonBlank(gradExt.getMentorName(), gradExt.getLabName(), gradExt.getResearchDirection(), gradExt.getMajor(), "导师面")
                    : firstNonBlank(gradExt.getMajor(), gradExt.getResearchDirection(), "推免综合面试");
        } else if (!isGrad && jobExt != null) {
            titleLeft = hasText(jobExt.getCompany()) ? jobExt.getCompany() : record.getCompany();
            titleRight = hasText(jobExt.getPosition()) ? jobExt.getPosition() : record.getPosition();
        } else {
            titleLeft = record.getCompany();
            titleRight = record.getPosition();
        }

        sb.append("# ")
                .append(titleLeft)
                .append(" - ")
                .append(titleRight)
                .append("（")
                .append(record.getRoundName())
                .append(isGrad ? "）推免复盘\n\n" : "）面试复盘\n\n");

        sb.append("## 基本信息\n\n");
        if (isGrad) {
            if (gradExt != null) {
                sb.append("- **院校**：").append(gradExt.getUniversity()).append('\n');
                if (hasText(gradExt.getSchool())) {
                    sb.append("- **学院/院系**：").append(gradExt.getSchool()).append('\n');
                }
                if (gradExt.getInterviewSubtype() != null && gradExt.getInterviewSubtype() != GradInterviewSubtype.UNKNOWN) {
                    sb.append("- **面试形式**：").append(gradExt.getInterviewSubtype().label()).append('\n');
                }
                if (gradExt.getAdmissionStage() != null && gradExt.getAdmissionStage() != AdmissionStage.UNKNOWN) {
                    sb.append("- **推免阶段**：").append(gradExt.getAdmissionStage().label()).append('\n');
                }
                if (hasText(gradExt.getMentorName())) {
                    sb.append("- **导师姓名**：").append(gradExt.getMentorName()).append('\n');
                }
                if (hasText(gradExt.getLabName())) {
                    sb.append("- **实验室/课题组**：").append(gradExt.getLabName()).append('\n');
                }
                if (hasText(gradExt.getMajor())) {
                    sb.append("- **专业名称**：").append(gradExt.getMajor()).append('\n');
                }
                if (hasText(gradExt.getResearchDirection())) {
                    sb.append("- **研究方向**：").append(gradExt.getResearchDirection()).append('\n');
                }
                if (gradExt.getDegreeType() != null && gradExt.getDegreeType() != DegreeType.UNDECIDED) {
                    sb.append("- **学位类型**：").append(gradExt.getDegreeType().label()).append('\n');
                }
            } else {
                sb.append("- **院校/院系**：").append(record.getCompany()).append('\n');
                sb.append("- **专业/方向**：").append(record.getPosition()).append('\n');
            }
            sb.append("- **面试环节**：").append(record.getRoundName()).append('\n');
            if (record.getInterviewTime() != null) {
                sb.append("- **复试时间**：").append(record.getInterviewTime().format(DATE_TIME_FORMATTER)).append('\n');
            }
            sb.append("- **复试结果**：").append(formatResultStatus(record.getResultStatus(), true, isMentor)).append('\n');
        } else {
            String company = jobExt != null && hasText(jobExt.getCompany()) ? jobExt.getCompany() : record.getCompany();
            String position = jobExt != null && hasText(jobExt.getPosition()) ? jobExt.getPosition() : record.getPosition();
            sb.append("- **公司**：").append(company).append('\n');
            if (jobExt != null && hasText(jobExt.getDepartment())) {
                sb.append("- **部门/团队**：").append(jobExt.getDepartment()).append('\n');
            }
            sb.append("- **岗位**：").append(position).append('\n');
            if (jobExt != null && hasText(jobExt.getJobDirection())) {
                sb.append("- **岗位方向**：").append(jobExt.getJobDirection()).append('\n');
            }
            if (jobExt != null && jobExt.getRecruitmentType() != null && jobExt.getRecruitmentType() != RecruitmentType.UNKNOWN) {
                sb.append("- **招聘类型**：").append(jobExt.getRecruitmentType().label()).append('\n');
            }
            if (jobExt != null && hasText(jobExt.getWorkLocation())) {
                sb.append("- **工作地点**：").append(jobExt.getWorkLocation()).append('\n');
            }
            sb.append("- **轮次**：").append(record.getRoundName()).append('\n');
            if (record.getInterviewTime() != null) {
                sb.append("- **面试时间**：").append(record.getInterviewTime().format(DATE_TIME_FORMATTER)).append('\n');
            }
            sb.append("- **面试结果**：").append(formatResultStatus(record.getResultStatus(), false, false)).append('\n');
        }
        if (record.getAudioDurationMs() != null && record.getAudioDurationMs() > 0) {
            sb.append("- **录音时长**：").append(formatDuration(record.getAudioDurationMs())).append('\n');
        }
        sb.append("- **问答总数**：").append(qas.size()).append("\n\n");

        if (summary != null && summary.getContentJson() != null) {
            renderSmartSummarySection(sb, summary.getContentJson());
        }

        if (record.getSummaryNotes() != null && !record.getSummaryNotes().isBlank()) {
            sb.append(isGrad ? "## 整场复试总结\n\n" : "## 整场面试总结\n\n");
            sb.append(record.getSummaryNotes().trim()).append("\n\n");
        }

        sb.append("## 结构化问答复盘\n\n");
        if (qas.isEmpty()) {
            sb.append("> 暂无结构化问答记录。\n");
            return sb.toString();
        }

        int index = 1;
        for (InterviewQa qa : qas) {
            sb.append("### ")
                    .append(index++)
                    .append(". ")
                    .append(Boolean.TRUE.equals(qa.getIsStarred()) ? "⭐ " : "")
                    .append(qa.getQuestion())
                    .append("\n\n");

            sb.append("- **分类**：").append(qa.getCategory() != null ? qa.getCategory().label() : "其他").append('\n');
            sb.append("- **掌握状态**：").append(formatMasteryStatus(qa.getMasteryStatus())).append('\n');
            if (qa.getStartMs() != null) {
                sb.append("- **原声定位**：").append(formatTimeRange(qa.getStartMs(), qa.getEndMs())).append('\n');
            }
            sb.append('\n');

            if (qa.getAnswerSummary() != null && !qa.getAnswerSummary().isBlank()) {
                sb.append("**原始回答要点**\n\n");
                sb.append(qa.getAnswerSummary().trim()).append("\n\n");
            }
            if (qa.getUserNotes() != null && !qa.getUserNotes().isBlank()) {
                sb.append("**个人复盘笔记**\n\n");
                sb.append(qa.getUserNotes().trim()).append("\n\n");
            }
            if (qa.getUserReference() != null && !qa.getUserReference().isBlank()) {
                sb.append(isGrad ? "**参考资料 / 补充要点**\n\n" : "**参考回答 / 代码补充**\n\n");
                sb.append(qa.getUserReference().trim()).append("\n\n");
            }
        }
        return sb.toString();
    }

    private void renderSmartSummarySection(StringBuilder sb, SummaryContent content) {
        sb.append("## 智能摘要\n\n");
        if (content.overview() != null && !content.overview().isBlank()) {
            sb.append("### 面试总结\n\n");
            sb.append(content.overview().trim()).append("\n\n");
        }
        if (content.chapters() != null && !content.chapters().isEmpty()) {
            sb.append("### 章节摘要\n\n");
            for (SummaryContent.Chapter ch : content.chapters()) {
                sb.append("- ");
                if (ch.startMs() != null) {
                    sb.append("**").append(formatTimeRange(ch.startMs(), ch.endMs())).append("｜")
                            .append(ch.title()).append("**：");
                } else {
                    sb.append("**").append(ch.title()).append("**：");
                }
                sb.append(ch.summary()).append('\n');
            }
            sb.append('\n');
        }
        if (content.topicGroups() != null && !content.topicGroups().isEmpty()) {
            sb.append("### 核心考察内容\n\n");
            for (SummaryContent.TopicGroup group : content.topicGroups()) {
                if (group.name() == null || group.points() == null || group.points().isEmpty()) {
                    continue;
                }
                sb.append("- **").append(group.name()).append("**：")
                        .append(String.join("、", group.points())).append('\n');
            }
            sb.append('\n');
        }
        if (content.followUps() != null) {
            List<SummaryContent.ExplicitItem> explicitItems = content.followUps().explicitItems() != null
                    ? content.followUps().explicitItems() : List.of();
            List<SummaryContent.ReviewClue> reviewClues = content.followUps().reviewClues() != null
                    ? content.followUps().reviewClues() : List.of();
            if (!explicitItems.isEmpty() || !reviewClues.isEmpty()) {
                sb.append("### 后续关注事项\n\n");
                if (!explicitItems.isEmpty()) {
                    sb.append("**面试中明确提及**\n\n");
                    for (SummaryContent.ExplicitItem item : explicitItems) {
                        sb.append("- ").append(item.text());
                        if (item.startMs() != null) {
                            sb.append("（").append(formatTimeRange(item.startMs(), item.endMs())).append("）");
                        }
                        sb.append('\n');
                    }
                    sb.append('\n');
                }
                if (!reviewClues.isEmpty()) {
                    sb.append("**复习线索**\n\n");
                    for (SummaryContent.ReviewClue clue : reviewClues) {
                        sb.append("- ").append(clue.text());
                        if (clue.startMs() != null) {
                            sb.append("（").append(formatTimeRange(clue.startMs(), clue.endMs())).append("）");
                        }
                        if (clue.evidence() != null && !clue.evidence().isBlank()) {
                            sb.append(" — 依据：").append(clue.evidence());
                        }
                        sb.append('\n');
                    }
                    sb.append('\n');
                }
            }
        }
    }

    private String formatResultStatus(ResultStatus status, boolean isGrad, boolean isMentor) {
        if (isMentor) {
            if (status == null || status == ResultStatus.PENDING) {
                return "待跟进";
            }
            return status == ResultStatus.PASSED ? "获得积极意向" : "未通过";
        }
        if (status == null) {
            return "进行中";
        }
        if (isGrad) {
            return switch (status) {
                case PENDING -> "进行中";
                case PASSED -> "已通过（优营/拟录取）";
                case FAILED -> "未通过";
            };
        }
        return switch (status) {
            case PENDING -> "进行中";
            case PASSED -> "已通过";
            case FAILED -> "未通过";
        };
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (hasText(v)) {
                return v.trim();
            }
        }
        return "未命名";
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String formatMasteryStatus(MasteryStatus status) {
        if (status == null) {
            return "待复盘";
        }
        return switch (status) {
            case TODO -> "待复盘";
            case ORGANIZED -> "已整理";
            case MASTERED -> "已掌握";
        };
    }

    private String formatTimeRange(Long startMs, Long endMs) {
        if (endMs != null && endMs >= startMs) {
            return formatDuration(startMs) + " - " + formatDuration(endMs);
        }
        return formatDuration(startMs);
    }

    private String formatDuration(long ms) {
        long totalSeconds = Math.max(0L, ms / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return String.format("%02d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%02d:%02d", minutes, seconds);
    }

    private String yamlScalar(String value) {
        if (value == null) {
            return "\"\"";
        }
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + escaped + "\"";
    }
}
