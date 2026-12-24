-- V2: Multi-scene domain model (Plan C: interview_record + job_interview_ext + grad_interview_ext)
-- Idempotent DDL & lossless historical data backfill (never infer UNKNOWN as COLLEGE_UNIFIED or OTHER)

-- 1. 求职场景扩展表（唯一事实源，与 interview_record 严格 1:1）
CREATE TABLE IF NOT EXISTS job_interview_ext (
    interview_id      BIGINT       PRIMARY KEY COMMENT '关联 interview_record.id（1:1）',
    company           VARCHAR(128) NOT NULL COMMENT '公司名称',
    department        VARCHAR(128) NULL     COMMENT '部门 / 团队（自由文本，选填）',
    position          VARCHAR(128) NOT NULL COMMENT '岗位名称',
    job_direction     VARCHAR(64)  NULL     COMMENT '岗位方向（选填）',
    work_location     VARCHAR(64)  NULL     COMMENT '工作地点（选填）',
    recruitment_type  VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN'
                      COMMENT 'DAILY_INTERN / SUMMER_INTERN / CAMPUS / SOCIAL / OTHER / UNKNOWN',
    created_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_job_recruitment_type (recruitment_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='求职面试场景扩展表';

-- 2. 推免场景扩展表（唯一事实源，与 interview_record 严格 1:1）
CREATE TABLE IF NOT EXISTS grad_interview_ext (
    interview_id        BIGINT       PRIMARY KEY COMMENT '关联 interview_record.id（1:1）',
    university          VARCHAR(128) NOT NULL COMMENT '院校名称',
    school              VARCHAR(128) NULL     COMMENT '学院 / 院系（选填）',
    major               VARCHAR(128) NULL     COMMENT '专业名称（选填）',
    research_direction  VARCHAR(128) NULL     COMMENT '研究方向（选填）',
    degree_type         VARCHAR(32)  NOT NULL DEFAULT 'UNDECIDED'
                        COMMENT 'ACADEMIC_MASTER / PROFESSIONAL_MASTER / DIRECT_PHD / UNDECIDED',
    admission_stage     VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN'
                        COMMENT 'EARLY_CONTACT / SUMMER_CAMP / PRE_ADMISSION / FORMAL_ADMISSION(九推) / OTHER / UNKNOWN',
    interview_subtype   VARCHAR(32)  NOT NULL DEFAULT 'UNKNOWN'
                        COMMENT 'COLLEGE_UNIFIED / MENTOR_PRIVATE / OTHER / UNKNOWN(仅历史数据)',
    mentor_name         VARCHAR(64)  NULL     COMMENT '导师姓名（选填）',
    lab_name            VARCHAR(128) NULL     COMMENT '实验室 / 课题组（选填）',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_grad_stage_subtype (admission_stage, interview_subtype),
    INDEX idx_grad_degree (degree_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='推免面试场景扩展表';

-- 3. 幂等无损回填存量求职记录：recruitment_type 统一置为 UNKNOWN（未确定），不误标为 OTHER
INSERT IGNORE INTO job_interview_ext (
    interview_id, company, position, recruitment_type, created_at, updated_at
)
SELECT id, company, position, 'UNKNOWN', created_at, updated_at
FROM interview_record
WHERE (interview_type IS NULL OR interview_type = 'TECH_JOB')
  AND deleted = 0;

-- 4. 幂等无损回填存量推免记录：整值无损迁移 company -> university、position -> major；
--    未知分类全部置为 UNDECIDED / UNKNOWN，严禁默认归类为学院统一面试
INSERT IGNORE INTO grad_interview_ext (
    interview_id, university, major, degree_type, admission_stage, interview_subtype, created_at, updated_at
)
SELECT id, company, NULLIF(TRIM(position), ''), 'UNDECIDED', 'UNKNOWN', 'UNKNOWN', created_at, updated_at
FROM interview_record
WHERE interview_type = 'GRAD_RECOMMENDATION'
  AND deleted = 0;
