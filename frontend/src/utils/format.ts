import {
  QA_CATEGORIES_BY_TYPE,
  type AdmissionStage,
  type AnalysisStatus,
  type CreateScenePreset,
  type DegreeType,
  type GradInterviewSubtype,
  type GradProfile,
  type InterviewType,
  type JobProfile,
  type MasteryStatus,
  type QaCategory,
  type RecruitmentType,
  type ResultStatus,
} from '@/types/interview'

export const ALLOWED_AUDIO_EXTENSIONS = ['.mp3', '.m4a', '.wav', '.aac', '.flac', '.ogg']
export const MAX_AUDIO_SIZE_BYTES = 2 * 1024 * 1024 * 1024

export function validateAudioFile(file: File): string | null {
  const lower = file.name.toLowerCase()
  const extOk = ALLOWED_AUDIO_EXTENSIONS.some((ext) => lower.endsWith(ext))
  if (!extOk) {
    return `不支持的音频格式，仅支持 ${ALLOWED_AUDIO_EXTENSIONS.join(' / ')}`
  }
  if (file.size > MAX_AUDIO_SIZE_BYTES) {
    return '录音文件不能超过 2GB'
  }
  return null
}

export function formatMs(ms: number | null | undefined): string {
  if (ms == null || Number.isNaN(ms) || ms < 0) return '00:00'
  const totalSeconds = Math.floor(ms / 1000)
  const hours = Math.floor(totalSeconds / 3600)
  const minutes = Math.floor((totalSeconds % 3600) / 60)
  const seconds = totalSeconds % 60
  const mm = String(minutes).padStart(2, '0')
  const ss = String(seconds).padStart(2, '0')
  return hours > 0 ? `${hours}:${mm}:${ss}` : `${mm}:${ss}`
}

export function formatDurationLabel(ms: number | null | undefined): string {
  if (ms == null || ms <= 0) return '未上传录音'
  const mins = Math.max(1, Math.round(ms / 60000))
  return `${mins} 分钟`
}

export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  return iso.replace('T', ' ').slice(0, 16)
}

export function isRunningStatus(status: AnalysisStatus): boolean {
  return (
    status === 'TRANSCODING' ||
    status === 'TRANSCRIBING' ||
    status === 'PROOFREADING' ||
    status === 'EXTRACTING'
  )
}

export function isFailedStatus(status: AnalysisStatus): boolean {
  return (
    status === 'TRANSCRIBE_FAILED' ||
    status === 'PROOFREAD_FAILED' ||
    status === 'EXTRACT_FAILED'
  )
}

export const ANALYSIS_STATUS_META: Record<
  AnalysisStatus,
  {
    label: string
    tagType: 'info' | 'warning' | 'success' | 'danger' | 'primary'
    dot: string
    fg: string
    pulse?: boolean
  }
> = {
  PENDING: { label: '待上传录音', tagType: 'info', dot: '#9CA1AD', fg: '#6E7380' },
  TRANSCODING: { label: '转码中', tagType: 'primary', dot: '#3849B8', fg: '#3849B8', pulse: true },
  TRANSCRIBING: { label: '转写中', tagType: 'primary', dot: '#3849B8', fg: '#3849B8', pulse: true },
  TRANSCRIBE_FAILED: { label: '转写失败', tagType: 'danger', dot: '#BC3A3A', fg: '#A33030' },
  PROOFREADING: { label: 'AI 校对中', tagType: 'primary', dot: '#3849B8', fg: '#3849B8', pulse: true },
  PROOFREAD_FAILED: { label: '校对失败', tagType: 'danger', dot: '#BC3A3A', fg: '#A33030' },
  READY_FOR_EXTRACT: { label: '待提取问答', tagType: 'warning', dot: '#B86B14', fg: '#9A570E' },
  EXTRACTING: { label: '提取问答中', tagType: 'primary', dot: '#3849B8', fg: '#3849B8', pulse: true },
  EXTRACT_FAILED: { label: '提取失败', tagType: 'danger', dot: '#BC3A3A', fg: '#A33030' },
  COMPLETED: { label: '已完成', tagType: 'success', dot: '#1F7A5C', fg: '#1F7A5C' },
}

export const RESULT_STATUS_META: Record<
  ResultStatus,
  { label: string; tagType: 'info' | 'success' | 'danger' }
> = {
  PENDING: { label: '等待结果', tagType: 'info' },
  PASSED: { label: '通过', tagType: 'success' },
  FAILED: { label: '未通过', tagType: 'danger' },
}

export const MASTERY_STATUS_META: Record<
  MasteryStatus,
  {
    label: string
    next: MasteryStatus
    colorClass: string
    tagType: 'danger' | 'warning' | 'success'
    dot: string
    bg: string
    fg: string
    bd: string
  }
> = {
  TODO: {
    label: '待复盘',
    next: 'ORGANIZED',
    colorClass: 'text-amber-700',
    tagType: 'danger',
    dot: '#B86B14',
    bg: 'rgba(184, 107, 20, 0.10)',
    fg: '#9A570E',
    bd: 'rgba(184, 107, 20, 0.26)',
  },
  ORGANIZED: {
    label: '已整理',
    next: 'MASTERED',
    colorClass: 'text-indigo-700',
    tagType: 'warning',
    dot: '#3849B8',
    bg: 'rgba(56, 73, 184, 0.08)',
    fg: '#3849B8',
    bd: 'rgba(56, 73, 184, 0.24)',
  },
  MASTERED: {
    label: '已掌握',
    next: 'TODO',
    colorClass: 'text-emerald-700',
    tagType: 'success',
    dot: '#1F7A5C',
    bg: 'rgba(31, 122, 92, 0.10)',
    fg: '#1F7A5C',
    bd: 'rgba(31, 122, 92, 0.25)',
  },
}

// ===================== Multi-Scene Enum Options =====================

export const RECRUITMENT_TYPE_OPTIONS: Array<{ value: RecruitmentType; label: string }> = [
  { value: 'UNKNOWN', label: '未确定' },
  { value: 'DAILY_INTERN', label: '日常实习' },
  { value: 'SUMMER_INTERN', label: '暑期实习' },
  { value: 'CAMPUS', label: '校招' },
  { value: 'SOCIAL', label: '社招' },
  { value: 'OTHER', label: '其他' },
]

export const DEGREE_TYPE_OPTIONS: Array<{ value: DegreeType; label: string }> = [
  { value: 'UNDECIDED', label: '未确定' },
  { value: 'ACADEMIC_MASTER', label: '学硕' },
  { value: 'PROFESSIONAL_MASTER', label: '专硕' },
  { value: 'DIRECT_PHD', label: '直博' },
]

export const ADMISSION_STAGE_OPTIONS: Array<{ value: AdmissionStage; label: string }> = [
  { value: 'UNKNOWN', label: '未确定' },
  { value: 'EARLY_CONTACT', label: '提前套磁' },
  { value: 'SUMMER_CAMP', label: '夏令营' },
  { value: 'PRE_ADMISSION', label: '预推免' },
  { value: 'FORMAL_ADMISSION', label: '九推' },
  { value: 'OTHER', label: '其他' },
]

export const GRAD_SUBTYPE_OPTIONS: Array<{ value: GradInterviewSubtype; label: string }> = [
  { value: 'COLLEGE_UNIFIED', label: '学院统一面试' },
  { value: 'MENTOR_PRIVATE', label: '导师单独面试' },
  { value: 'OTHER', label: '其他形式' },
  { value: 'UNKNOWN', label: '历史未知' },
]

export function getRecruitmentTypeLabel(v?: RecruitmentType | null): string {
  return RECRUITMENT_TYPE_OPTIONS.find((o) => o.value === v)?.label ?? '未确定'
}

export function getDegreeTypeLabel(v?: DegreeType | null): string {
  return DEGREE_TYPE_OPTIONS.find((o) => o.value === v)?.label ?? '未确定'
}

export function getAdmissionStageLabel(v?: AdmissionStage | null): string {
  return ADMISSION_STAGE_OPTIONS.find((o) => o.value === v)?.label ?? '未确定'
}

export function getGradSubtypeLabel(v?: GradInterviewSubtype | null): string {
  return GRAD_SUBTYPE_OPTIONS.find((o) => o.value === v)?.label ?? '历史未知'
}

// ===================== 3-Scene Presets =====================

export interface ScenePresetMeta {
  key: CreateScenePreset
  title: string
  shortLabel: string
  interviewType: InterviewType
  gradSubtype: GradInterviewSubtype | null
  defaultRound: string
  quickRounds: string[]
  speakerRoles: string[]
  resultLabels: Record<ResultStatus, string>
  accentColor: string
  badgeStyle: { background: string; color: string; borderColor: string }
}

export const SCENE_PRESETS: Record<CreateScenePreset, ScenePresetMeta> = {
  JOB: {
    key: 'JOB',
    title: '求职面试',
    shortLabel: '求职',
    interviewType: 'TECH_JOB',
    gradSubtype: null,
    defaultRound: '一面',
    quickRounds: ['一面', '二面', '三面', 'HR 面'],
    speakerRoles: ['面试官', '候选人'],
    resultLabels: { PENDING: '等待结果', PASSED: '通过', FAILED: '未通过' },
    accentColor: '#3849B8',
    badgeStyle: { background: '#EEF1FC', color: '#3849B8', borderColor: '#D4DCFA' },
  },
  COLLEGE: {
    key: 'COLLEGE',
    title: '学院面试',
    shortLabel: '学院面',
    interviewType: 'GRAD_RECOMMENDATION',
    gradSubtype: 'COLLEGE_UNIFIED',
    defaultRound: '综合面试',
    quickRounds: [],
    speakerRoles: ['主考官', '评审老师', '考生'],
    resultLabels: { PENDING: '等待结果', PASSED: '通过（优营/拟录取）', FAILED: '未通过' },
    accentColor: '#1B7A6E',
    badgeStyle: { background: '#EAF6F4', color: '#1B7A6E', borderColor: '#C1E5DF' },
  },
  MENTOR: {
    key: 'MENTOR',
    title: '导师面试',
    shortLabel: '导师面',
    interviewType: 'GRAD_RECOMMENDATION',
    gradSubtype: 'MENTOR_PRIVATE',
    defaultRound: '初面',
    quickRounds: ['初面', '复面'],
    speakerRoles: ['导师', '师兄/师姐', '考生'],
    resultLabels: { PENDING: '待跟进', PASSED: '获得积极意向', FAILED: '未通过' },
    accentColor: '#B55E22',
    badgeStyle: { background: '#FCF2EA', color: '#B55E22', borderColor: '#F0D2BB' },
  },
}

export function resolveScenePresetKey(
  interviewType?: InterviewType | null,
  gradSubtype?: GradInterviewSubtype | null
): CreateScenePreset {
  if (interviewType === 'GRAD_RECOMMENDATION') {
    return gradSubtype === 'MENTOR_PRIVATE' ? 'MENTOR' : 'COLLEGE'
  }
  return 'JOB'
}

export function getScenePreset(
  interviewType?: InterviewType | null,
  gradSubtype?: GradInterviewSubtype | null
): ScenePresetMeta {
  return SCENE_PRESETS[resolveScenePresetKey(interviewType, gradSubtype)]
}

export function getResultStatusLabel(
  status: ResultStatus,
  interviewType?: InterviewType | null,
  gradSubtype?: GradInterviewSubtype | null
): string {
  const preset = getScenePreset(interviewType, gradSubtype)
  return preset.resultLabels[status] || RESULT_STATUS_META[status]?.label || status
}

export function getSpeakerQuickRoles(
  interviewType?: InterviewType | null,
  gradSubtype?: GradInterviewSubtype | null
): string[] {
  return getScenePreset(interviewType, gradSubtype).speakerRoles
}

export interface RecordDisplayInfo {
  preset: ScenePresetMeta
  sceneBadgeLabel: string
  stripAccent: string
  badgeStyle: { background: string; color: string; borderColor: string }
  mainTitle: string
  subTitle: string
  primaryPills: string[]
  extraMeta: string[]
  headerTitle: string
  headerSub: string
  compactLabel: string
  exportFilename: string
}

export interface DisplayRecordLike {
  id?: number
  interviewType: InterviewType
  company?: string | null
  position?: string | null
  roundName: string
  analysisStatus?: AnalysisStatus
  jobProfile?: JobProfile | null
  gradProfile?: GradProfile | null
}

function sanitizeFilenamePart(s: string): string {
  return s.replace(/[\\/:*?"<>|\s]+/g, '_').replace(/^_+|_+$/g, '')
}

export function getRecordDisplayInfo(rec: DisplayRecordLike): RecordDisplayInfo {
  const isJob = rec.interviewType === 'TECH_JOB'
  const subtype = !isJob ? rec.gradProfile?.interviewSubtype ?? 'UNKNOWN' : null
  const isMentor = !isJob && subtype === 'MENTOR_PRIVATE'
  const isUnknownSub = !isJob && subtype === 'UNKNOWN'
  const preset = getScenePreset(rec.interviewType, subtype)

  let sceneBadgeLabel = preset.shortLabel
  let stripAccent = preset.accentColor
  let badgeStyle = { ...preset.badgeStyle }

  if (!isJob) {
    if (isUnknownSub) {
      sceneBadgeLabel = '推免 · 历史'
      stripAccent = '#868B97'
      badgeStyle = { background: '#F2F3F5', color: '#5E6370', borderColor: '#DFE1E6' }
    } else if (subtype === 'OTHER') {
      sceneBadgeLabel = '推免 · 其他'
    }
  }
  if (rec.analysisStatus && isFailedStatus(rec.analysisStatus)) {
    stripAccent = '#BC3A3A'
  }

  let mainTitle = rec.company || ''
  let subTitle = rec.position || ''
  const primaryPills: string[] = []
  const extraMeta: string[] = []
  let headerTitle = mainTitle
  let headerSub = [subTitle, rec.roundName].filter(Boolean).join(' · ')
  let compactLabel = ''
  let exportFilename = ''

  if (isJob) {
    const j = rec.jobProfile
    const company = j?.company || rec.company || '未命名公司'
    const position = j?.position || rec.position || ''
    mainTitle = company
    subTitle = [position, j?.department].filter(Boolean).join(' · ')
    if (j?.recruitmentType && j.recruitmentType !== 'UNKNOWN') {
      primaryPills.push(getRecruitmentTypeLabel(j.recruitmentType))
    }
    if (rec.roundName) primaryPills.push(rec.roundName)
    if (j?.workLocation) extraMeta.push(j.workLocation)
    if (j?.jobDirection) extraMeta.push(j.jobDirection)
    headerTitle = company
    headerSub = [position, rec.roundName].filter(Boolean).join(' · ')
    compactLabel = `${company}${position ? ` · ${position}` : ''}（${rec.roundName}）`
    exportFilename = `${sanitizeFilenamePart(company)}-${sanitizeFilenamePart(position || '岗位')}-${sanitizeFilenamePart(rec.roundName)}-面试复盘.md`
  } else {
    const g = rec.gradProfile
    const uni = g?.university || rec.company || '未命名院校'
    const school = g?.school || ''
    mainTitle = [uni, school].filter(Boolean).join(' ')
    const uniFile = school ? `${sanitizeFilenamePart(uni)}_${sanitizeFilenamePart(school)}` : sanitizeFilenamePart(uni)

    if (isMentor) {
      const mentorSub = [g?.mentorName, g?.labName].filter(Boolean).join(' · ')
      subTitle = mentorSub || g?.researchDirection || '导师单独面试'
      if (g?.admissionStage && g.admissionStage !== 'UNKNOWN') {
        primaryPills.push(getAdmissionStageLabel(g.admissionStage))
      }
      if (rec.roundName) primaryPills.push(rec.roundName)
      if (g?.degreeType && g.degreeType !== 'UNDECIDED') {
        extraMeta.push(getDegreeTypeLabel(g.degreeType))
      }
      if (g?.researchDirection) extraMeta.push(g.researchDirection)
      headerTitle = mainTitle
      headerSub = [g?.mentorName || g?.labName || g?.researchDirection, rec.roundName].filter(Boolean).join(' · ')
      const mid = g?.mentorName || g?.labName || rec.roundName
      compactLabel = `${mainTitle}${mid ? ` · ${mid}` : ''}`
      exportFilename = `${uniFile}-${sanitizeFilenamePart(g?.mentorName || g?.labName || '导师面')}-${sanitizeFilenamePart(rec.roundName)}-推免复盘.md`
    } else {
      const majorOrDir = [g?.major, g?.researchDirection].filter(Boolean).join(' / ')
      const fallbackPos = rec.position && rec.position !== '未填写' ? rec.position : ''
      subTitle = majorOrDir || fallbackPos || '推免综合面试'
      if (g?.admissionStage && g.admissionStage !== 'UNKNOWN') {
        primaryPills.push(getAdmissionStageLabel(g.admissionStage))
      }
      const hideDefaultRound = subtype === 'COLLEGE_UNIFIED' && rec.roundName === '综合面试'
      if (!hideDefaultRound && rec.roundName) primaryPills.push(rec.roundName)
      if (g?.degreeType && g.degreeType !== 'UNDECIDED') {
        extraMeta.push(getDegreeTypeLabel(g.degreeType))
      }
      if (g?.mentorName || g?.labName) {
        extraMeta.push(`意向：${[g?.mentorName, g?.labName].filter(Boolean).join(' ')}`)
      }
      headerTitle = mainTitle
      headerSub = [g?.major || g?.researchDirection || fallbackPos, hideDefaultRound ? null : rec.roundName]
        .filter(Boolean)
        .join(' · ')
      const mid = g?.major || g?.researchDirection || rec.roundName
      compactLabel = `${mainTitle}${mid ? ` · ${mid}` : ''}`
      exportFilename = `${uniFile}-${sanitizeFilenamePart(g?.major || g?.researchDirection || '推免')}-${sanitizeFilenamePart(rec.roundName)}-推免复盘.md`
    }
  }

  return {
    preset,
    sceneBadgeLabel,
    stripAccent,
    badgeStyle,
    mainTitle,
    subTitle,
    primaryPills,
    extraMeta,
    headerTitle,
    headerSub,
    compactLabel,
    exportFilename,
  }
}

// ===================== Backward-Compatible Scene Meta =====================

export interface InterviewSceneMeta {
  type: InterviewType
  label: string
  shortLabel: string
  badgeClass: string
  companyLabel: string
  companyPlaceholder: string
  positionLabel: string
  positionPlaceholder: string
  roundLabel: string
  roundPlaceholder: string
  defaultRoundName: string
  timeLabel: string
  resultLabel: string
  passedResultLabel: string
  summaryLabel: string
  summaryPlaceholder: string
  referenceLabel: string
  referencePlaceholder: string
  speakerQuickRoles: string[]
  speakerPlaceholder: string
  defaultQaCategory: QaCategory
  categories: QaCategory[]
  exportSuffix: string
}

export const INTERVIEW_SCENE_META: Record<InterviewType, InterviewSceneMeta> = {
  TECH_JOB: {
    type: 'TECH_JOB',
    label: '求职面试',
    shortLabel: '求职',
    badgeClass: 'bg-[#EEF1FC] text-[#3849B8] border-[#D4DCFA]',
    companyLabel: '公司名称',
    companyPlaceholder: '例如：字节跳动',
    positionLabel: '投递岗位',
    positionPlaceholder: '例如：Java 后端开发实习生',
    roundLabel: '面试轮次',
    roundPlaceholder: '如：一面 / 二面 / 三面 / HR 面',
    defaultRoundName: '一面',
    timeLabel: '面试时间',
    resultLabel: '面试结果',
    passedResultLabel: '通过',
    summaryLabel: '整场面试总结与反问情报',
    summaryPlaceholder: '记录整体体感、反问环节获取的团队与业务情报、下轮准备重点...',
    referenceLabel: '补充题干 / 代码片段 / 参考思路',
    referencePlaceholder: '可选：贴入算法题干、SQL 或参考答案要点',
    speakerQuickRoles: ['面试官', '候选人'],
    speakerPlaceholder: '如：面试官 / 候选人',
    defaultQaCategory: '基础知识',
    categories: QA_CATEGORIES_BY_TYPE.TECH_JOB,
    exportSuffix: '面试复盘',
  },
  GRAD_RECOMMENDATION: {
    type: 'GRAD_RECOMMENDATION',
    label: '推免面试',
    shortLabel: '推免',
    badgeClass: 'bg-[#EAF6F4] text-[#1B7A6E] border-[#C1E5DF]',
    companyLabel: '目标院校 / 院系',
    companyPlaceholder: '例如：清华大学 计算机系',
    positionLabel: '报考专业 / 研究方向',
    positionPlaceholder: '例如：计算机科学与技术 / 系统结构',
    roundLabel: '面试环节',
    roundPlaceholder: '如：综合面试 / 初面 / 英语口试',
    defaultRoundName: '综合面试',
    timeLabel: '复试时间',
    resultLabel: '复试结果',
    passedResultLabel: '通过（优营/拟录取）',
    summaryLabel: '整场复试总结与导师情报',
    summaryPlaceholder: '记录整体表现体感、老师关注的研究方向、英语/专业课薄弱点、导师意向与后续联系跟进...',
    referenceLabel: '补充参考资料 / 英文表达 / 论文要点',
    referencePlaceholder: '可选：贴入英文表达润色、专业课推导要点或论文核心结论',
    speakerQuickRoles: ['主考官', '评审老师', '考生'],
    speakerPlaceholder: '如：主考官 / 评审老师 / 考生',
    defaultQaCategory: '专业课基础',
    categories: QA_CATEGORIES_BY_TYPE.GRAD_RECOMMENDATION,
    exportSuffix: '推免复盘',
  },
}

export function getSceneMeta(
  type?: InterviewType | null,
  gradSubtype?: GradInterviewSubtype | null
): InterviewSceneMeta {
  const base = INTERVIEW_SCENE_META[type === 'GRAD_RECOMMENDATION' ? 'GRAD_RECOMMENDATION' : 'TECH_JOB']
  if (type === 'GRAD_RECOMMENDATION' && gradSubtype === 'MENTOR_PRIVATE') {
    return {
      ...base,
      label: '导师面试',
      shortLabel: '导师面',
      badgeClass: 'bg-[#FCF2EA] text-[#B55E22] border-[#F0D2BB]',
      defaultRoundName: '初面',
      passedResultLabel: '获得积极意向',
      speakerQuickRoles: ['导师', '师兄/师姐', '考生'],
      speakerPlaceholder: '如：导师 / 师兄/师姐 / 考生',
      defaultQaCategory: '科研项目',
    }
  }
  return base
}

export function formatSpeakerCount(count: number | null | undefined): string {
  return count == null ? '自动识别' : `${count} 人`
}

export const CATEGORY_STYLE: Record<QaCategory, string> = {
  自我介绍: 'bg-slate-100 text-slate-700 border-slate-200',
  项目深挖: 'bg-indigo-50 text-indigo-700 border-indigo-200',
  基础知识: 'bg-sky-50 text-sky-700 border-sky-200',
  场景设计: 'bg-violet-50 text-violet-700 border-violet-200',
  编程算法: 'bg-amber-50 text-amber-800 border-amber-200',
  英语口试: 'bg-cyan-50 text-cyan-700 border-cyan-200',
  科研项目: 'bg-indigo-50 text-indigo-700 border-indigo-200',
  专业课基础: 'bg-sky-50 text-sky-700 border-sky-200',
  综合素质: 'bg-fuchsia-50 text-fuchsia-700 border-fuchsia-200',
  反问: 'bg-emerald-50 text-emerald-700 border-emerald-200',
  其他: 'bg-gray-100 text-gray-600 border-gray-200',
}

export function resolveSpeakerName(
  speakerId: string,
  mapping: Record<string, string> | undefined
): string {
  if (mapping && mapping[speakerId]) {
    return mapping[speakerId]
  }
  return `说话人 ${speakerId}`
}

export function isInterviewerName(name: string | null | undefined): boolean {
  return /面试官|老师|考官|教授|导师|师兄|师姐|HR/i.test(name || '')
}
