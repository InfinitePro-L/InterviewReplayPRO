import { ApiError } from '@/api/http'
import { getMockAudioBlobUrl } from '@/api/mockAudio'
import {
  ERROR_CODES,
  type AnalysisStatus,
  type AnalysisStatusResponse,
  type AudioUrlResponse,
  type CreateInterviewPayload,
  type CreateQaPayload,
  type GenerateSummaryPayload,
  type GenerateSummaryResponse,
  type GradProfile,
  type InterviewDetail,
  type InterviewSummary,
  type InterviewType,
  type JobDispatchResponse,
  type JobProfile,
  type LatestJobInfo,
  type ListInterviewsQuery,
  type ListQasQuery,
  type PageResponse,
  type QaItem,
  type QaListResponse,
  type SmartSummaryContent,
  type SmartSummaryView,
  type TranscriptResponse,
  type TranscriptSegment,
  type UpdateInterviewPayload,
  type UpdateQaPayload,
  type UpdateSummaryPayload,
  type UpdateTranscriptPayload,
  type UpdateTranscriptResponse,
} from '@/types/interview'
import {
  getAdmissionStageLabel,
  getDegreeTypeLabel,
  getGradSubtypeLabel,
  getRecordDisplayInfo,
  getRecruitmentTypeLabel,
  getResultStatusLabel,
} from '@/utils/format'

const SUMMARY_PROMPT_VERSION = 'v2'

interface MockInterviewEntry {
  detail: InterviewDetail
  latestJob: LatestJobInfo | null
  segments: TranscriptSegment[]
  qas: QaItem[]
  smartSummary?: SmartSummaryView
}

const nowIso = () => new Date().toISOString().slice(0, 19)

let nextInterviewId = 220
let nextJobId = 500
let nextQaId = 950

function trimToNull(val?: string | null): string | null {
  if (val == null) return null
  const trimmed = val.trim()
  return trimmed.length > 0 ? trimmed : null
}

function truncate128(val: string): string {
  return val.length > 128 ? val.slice(0, 128) : val
}

function deriveMirrors(
  interviewType: InterviewType,
  jobProfile: JobProfile | null,
  gradProfile: GradProfile | null
): { company: string; position: string } {
  if (interviewType === 'TECH_JOB' && jobProfile) {
    return {
      company: truncate128(jobProfile.company),
      position: truncate128(jobProfile.position),
    }
  }
  if (interviewType === 'GRAD_RECOMMENDATION' && gradProfile) {
    const company = [gradProfile.university, gradProfile.school].filter(Boolean).join(' ')
    const position =
      gradProfile.major ||
      gradProfile.researchDirection ||
      gradProfile.mentorName ||
      gradProfile.labName ||
      '未填写'
    return {
      company: truncate128(company),
      position: truncate128(position),
    }
  }
  return { company: '未填写', position: '未填写' }
}

function createInitialEntries(): MockInterviewEntry[] {
  const mentorSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 3000,
      endMs: 16000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '同学你好，今天我和组里的王师兄一起跟你聊一下，你先简单介绍一下自己正在做的科研工作吧。',
      editSource: 'AI',
    },
    {
      seqId: 2,
      startMs: 18000,
      endMs: 48000,
      rawSpeakerId: '2',
      speakerId: '2',
      editedText: '陈老师好、师兄好，我本科主要在做大模型长上下文推理的显存优化，目前有一篇关于 KV-Cache 动态稀疏裁剪的在投工作。',
      editSource: 'AI',
    },
    {
      seqId: 3,
      startMs: 52000,
      endMs: 68000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我看了你发来的论文草稿，在 32K 上下文下按注意力权重裁剪 token，是怎么解决多轮对话里早期关键信息被误丢的？',
      editSource: 'AI',
    },
    {
      seqId: 4,
      startMs: 70000,
      endMs: 108000,
      rawSpeakerId: '2',
      speakerId: '2',
      editedText: '我们保留了注意力沉降区（Attention Sink）和最近窗口，并对历史块做低秩统计摘要；在 Needle-in-a-Haystack 测试中召回率下降控制在 1.2% 以内。',
      editSource: 'MANUAL',
    },
    {
      seqId: 5,
      startMs: 114000,
      endMs: 132000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '整体工程落地能力不错。我们组今年有两个直博名额，你个人对直博和学硕怎么考虑？下周有没有空旁听一次我们的组会？',
      editSource: 'AI',
    },
    {
      seqId: 6,
      startMs: 134000,
      endMs: 166000,
      rawSpeakerId: '2',
      speakerId: '2',
      editedText: '如果方向契合我非常愿意直博，下周三下午我有时间，可以提前读一下组里最近两篇关于分布式推理调度的论文。',
      editSource: 'AI',
    },
  ]

  const mentorQas: QaItem[] = [
    {
      id: 901,
      sortOrder: 1,
      category: '科研项目',
      question: '32K 长上下文下按注意力权重裁剪 KV-Cache，如何避免早期关键信息被误丢？',
      answerSummary: '保留 Attention Sink 与最近滑动窗口，并对历史块做低秩统计摘要；在 NIAH 评测中召回损失控制在 1.2% 以内。',
      startSeqId: 3,
      endSeqId: 4,
      startMs: 52000,
      endMs: 108000,
      userNotes: '王师兄追问非常精准，下次展示可以顺带给出 64K 下的首字延迟对比数据。',
      userReference: '论文 Section 4.2 消融表：保留率 40% 下吞吐 +1.6x，NIAH 32K 召回率 98.8%。',
      isStarred: true,
      masteryStatus: 'TODO',
      source: 'AI',
      updatedAt: '2026-05-16T21:10:00',
    },
    {
      id: 902,
      sortOrder: 2,
      category: '综合素质',
      question: '直博与学硕意向确认及下周组会旁听安排',
      answerSummary: '明确表达方向契合下愿意直博，约定下周三下午旁听组会并提前阅读组内近期两篇论文。',
      startSeqId: 5,
      endSeqId: 6,
      startMs: 114000,
      endMs: 166000,
      userNotes: '面试当晚已发感谢邮件并确认了组会会议号。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-05-16T21:15:00',
    },
  ]

  const bytedanceSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 3000,
      endMs: 11000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '你好，欢迎参加字节跳动 Java 后端一面，先简单做个自我介绍吧。',
      editSource: 'RAW',
    },
    {
      seqId: 2,
      startMs: 12000,
      endMs: 28000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '面试官你好，我目前在准备后端开发实习，主力技术栈是 Java、Spring Boot 和 MySQL，最近做了两个偏工程落地的项目。',
      editSource: 'AI',
    },
    {
      seqId: 3,
      startMs: 31000,
      endMs: 39000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '先聊一下基础吧，你了解 MySQL InnoDB 里的 MVCC 是怎么实现的吗？',
      editSource: 'AI',
    },
    {
      seqId: 4,
      startMs: 40000,
      endMs: 62000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: 'MVCC 是多版本并发控制，主要依赖每行记录里的隐藏列 trx_id 和 roll_pointer、Undo Log 版本链，以及查询时生成的 Read View。',
      editSource: 'MANUAL',
    },
    {
      seqId: 5,
      startMs: 64000,
      endMs: 73000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '那 Read View 在 RC 和 RR 两个隔离级别下的生成时机有什么区别？能彻底解决幻读吗？',
      editSource: 'AI',
    },
    {
      seqId: 6,
      startMs: 75000,
      endMs: 98000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: 'RC 是每次快照读都重新生成 Read View，RR 是事务第一次快照读时生成并复用；快照读下能避免大部分幻读，但当前读还是需要靠 Next-Key Lock 配合。',
      editSource: 'RAW',
    },
    {
      seqId: 7,
      startMs: 102000,
      endMs: 112000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '你简历里写到异步任务流水线，如果任务刚落库还没进 MQ 服务就重启了，你怎么保证不卡死？',
      editSource: 'AI',
    },
    {
      seqId: 8,
      startMs: 114000,
      endMs: 138000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我们在同一个事务里 CAS 更新场次状态并落 analysis_job，标记 mq_send_status=PENDING，事务提交后发 MQ，同时配定时补偿扫描补发。',
      editSource: 'AI',
    },
    {
      seqId: 9,
      startMs: 144000,
      endMs: 152000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '差不多就这些，最后你这边有什么想反问我的吗？',
      editSource: 'RAW',
    },
    {
      seqId: 10,
      startMs: 154000,
      endMs: 174000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '想了解一下团队目前核心业务方向、暑期实习生主要负责的模块，以及如果能进二面更侧重哪方面的考察。',
      editSource: 'RAW',
    },
  ]

  const bytedanceQas: QaItem[] = [
    {
      id: 801,
      sortOrder: 1,
      category: '自我介绍',
      question: '个人背景与核心项目简介',
      answerSummary: '介绍了 Java / Spring Boot / MySQL 主力技术栈与近期工程项目经历。',
      startSeqId: 1,
      endSeqId: 2,
      startMs: 3000,
      endMs: 28000,
      userNotes: '自我介绍控制在 1 分钟左右节奏不错，下次可以把项目亮点量化。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-12-01T15:30:00',
    },
    {
      id: 802,
      sortOrder: 2,
      category: '基础知识',
      question: 'MySQL InnoDB 的 MVCC 实现原理是什么？',
      answerSummary: '答出了隐藏列 trx_id / roll_pointer、Undo Log 版本链与 Read View 三要素。',
      startSeqId: 3,
      endSeqId: 4,
      startMs: 31000,
      endMs: 62000,
      userNotes: '主干答对了，但没有主动展开 Read View 的 4 个核心字段。',
      userReference: 'm_ids / min_trx_id / max_trx_id / creator_trx_id 可见性判断规则。',
      isStarred: true,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-12-01T15:35:00',
    },
    {
      id: 803,
      sortOrder: 3,
      category: '基础知识',
      question: 'Read View 在 RC 与 RR 下的区别，以及能否彻底解决幻读？',
      answerSummary: '区分了 RC 每次读生成与 RR 首次读复用；指出当前读仍需 Next-Key Lock 配合。',
      startSeqId: 5,
      endSeqId: 6,
      startMs: 64000,
      endMs: 98000,
      userNotes: '漏讲了“先快照读再当前读”导致同一事务内幻读的经典边界场景，需要补一下。',
      userReference: 'SELECT ... -> 另一事务 INSERT 提交 -> UPDATE 触发当前读改写 trx_id -> 再次 SELECT 可见。',
      isStarred: true,
      masteryStatus: 'TODO',
      source: 'AI',
      updatedAt: '2026-12-01T15:38:00',
    },
    {
      id: 804,
      sortOrder: 4,
      category: '项目深挖',
      question: '异步任务落库后未进 MQ 服务重启，如何避免任务卡死？',
      answerSummary: '阐述了同事务 CAS 落库 PENDING + afterCommit 投递 + 定时补偿扫描。',
      startSeqId: 7,
      endSeqId: 8,
      startMs: 102000,
      endMs: 138000,
      userNotes: '面试官对本地消息表思想与幂等消费反馈很好。',
      userReference: '',
      isStarred: true,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-12-01T15:42:00',
    },
    {
      id: 805,
      sortOrder: 5,
      category: '反问',
      question: '反问团队业务方向与实习生职责',
      answerSummary: '了解了团队核心存储业务及二面偏重场景设计与系统稳定性考察。',
      startSeqId: 9,
      endSeqId: 10,
      startMs: 144000,
      endMs: 174000,
      userNotes: '二面重点准备高并发场景设计与 MySQL 索引调优。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-12-01T15:45:00',
    },
  ]

  const gradSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 3000,
      endMs: 14000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '同学你好，请先用两分钟左右做一段英文自我介绍，重点谈谈你的研究兴趣。',
      editSource: 'AI',
    },
    {
      seqId: 2,
      startMs: 15000,
      endMs: 44000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: 'Good morning professors. My research focuses on distributed systems and LLM inference optimization, and I have worked on KV-cache compression during my undergraduate research.',
      editSource: 'AI',
    },
    {
      seqId: 3,
      startMs: 47000,
      endMs: 60000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '你在论文里提到 KV-Cache 稀疏化压缩，在长上下文推理下相比 PagedAttention 主要减少了哪部分显存开销？消融实验怎么做的？',
      editSource: 'AI',
    },
    {
      seqId: 4,
      startMs: 62000,
      endMs: 98000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: 'PagedAttention 主要消除碎片化显存浪费，我们的方案在此基础上按注意力权重动态裁剪低贡献 token；消融实验在 16K 长度上对比了吞吐提升与困惑度下降幅度。',
      editSource: 'MANUAL',
    },
    {
      seqId: 5,
      startMs: 102000,
      endMs: 114000,
      rawSpeakerId: '2',
      speakerId: '2',
      editedText: '基础专业课问一个问题：操作系统的虚拟内存里，多级页表和 TLB 是如何配合降低地址翻译开销的？',
      editSource: 'AI',
    },
    {
      seqId: 6,
      startMs: 116000,
      endMs: 142000,
      rawSpeakerId: '3',
      speakerId: '3',
      editedText: '多级页表按需分配避免大连续页表占用物理内存，TLB 缓存高频虚拟页号到物理页框的映射；TLB 命中时无需多级访存，未命中再走页表遍历并回填。',
      editSource: 'AI',
    },
  ]

  const gradQas: QaItem[] = [
    {
      id: 811,
      sortOrder: 1,
      category: '英语口试',
      question: '请用英文做自我介绍并阐述研究兴趣',
      answerSummary: '用英文介绍了本科科研经历，聚焦分布式系统与大模型推理优化（KV-Cache 压缩）。',
      startSeqId: 1,
      endSeqId: 2,
      startMs: 3000,
      endMs: 44000,
      userNotes: '语速略快，下次在系统性能指标描述上可以更从容。',
      userReference: 'Key phrase: "reduce memory footprint without degrading long-context accuracy"',
      isStarred: false,
      masteryStatus: 'ORGANIZED',
      source: 'AI',
      updatedAt: '2026-09-18T11:20:00',
    },
    {
      id: 812,
      sortOrder: 2,
      category: '科研项目',
      question: 'KV-Cache 稀疏化压缩相比 PagedAttention 减少了哪部分显存开销？消融实验如何设计？',
      answerSummary: '区分了碎片显存与 token 级语义冗余，说明在 16K 上下文上对比了吞吐与 PPL 指标。',
      startSeqId: 3,
      endSeqId: 4,
      startMs: 47000,
      endMs: 98000,
      userNotes: '评审老师追问了极端长尾任务上的精度损失，需补充 Needle-in-a-Haystack 数据。',
      userReference: '论文 Section 4.2 消融表：保留率 40% 下吞吐 +1.6x，PPL 仅上升 0.12。',
      isStarred: true,
      masteryStatus: 'TODO',
      source: 'AI',
      updatedAt: '2026-09-18T11:25:00',
    },
    {
      id: 813,
      sortOrder: 3,
      category: '专业课基础',
      question: '操作系统中多级页表与 TLB 如何配合降低地址翻译开销？',
      answerSummary: '阐述了多级页表按需分配空间优势与 TLB 命中快路径、未命中回填机制。',
      startSeqId: 5,
      endSeqId: 6,
      startMs: 102000,
      endMs: 142000,
      userNotes: '回答完整，可顺带补充进程切换时 ASID 对 TLB 刷新的优化。',
      userReference: '',
      isStarred: false,
      masteryStatus: 'MASTERED',
      source: 'AI',
      updatedAt: '2026-09-18T11:30:00',
    },
  ]

  const antSegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 4000,
      endMs: 16000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '介绍一下你在项目里怎么处理长上下文与工具调用失败的。',
      editSource: 'RAW',
    },
    {
      seqId: 2,
      startMs: 18000,
      endMs: 42000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我们做了分阶段摘要压缩，同时对工具超时和格式错误做了分类重试与安全降级。',
      editSource: 'RAW',
    },
  ]

  const zjuLegacySegments: TranscriptSegment[] = [
    {
      seqId: 1,
      startMs: 4000,
      endMs: 18000,
      rawSpeakerId: '0',
      speakerId: '0',
      editedText: '请简要介绍一下你本科阶段最有成就感的一个工程或科研项目。',
      editSource: 'AI',
    },
    {
      seqId: 2,
      startMs: 20000,
      endMs: 54000,
      rawSpeakerId: '1',
      speakerId: '1',
      editedText: '我独立设计并实现了一个面试录音结构化复盘系统，解决了大文件断点直传与异步任务崩溃自愈问题。',
      editSource: 'AI',
    },
  ]

  return [
    {
      detail: {
        id: 205,
        company: '蚂蚁集团',
        position: 'Agent 工程实习生',
        roundName: '一面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: null,
        interviewTime: '2026-12-02T16:00:00',
        resultStatus: 'PENDING',
        analysisStatus: 'PROOFREAD_FAILED',
        lastErrorMessage: 'DeepSeek 增量校对请求超时（原始逐字稿已完整落库，可断点重试或跳过校对查看）',
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 19_800_000,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 1,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '重点聊了 Agent 长上下文压缩与工具失败重试降级。',
        createdAt: '2026-12-02T17:10:00',
        updatedAt: '2026-12-02T17:15:00',
        jobProfile: {
          company: '蚂蚁集团',
          department: '数字科技事业群',
          position: 'Agent 工程实习生',
          jobDirection: 'LLM Agent',
          workLocation: '杭州',
          recruitmentType: 'DAILY_INTERN',
        },
        gradProfile: null,
      },
      latestJob: {
        id: 405,
        jobType: 'TRANSCRIBE_AND_PROOFREAD',
        status: 'FAILED',
        currentStage: 'PROOFREADING',
        errorMessage: 'DeepSeek 增量校对请求超时',
        startedAt: '2026-12-02T17:10:15',
        finishedAt: '2026-12-02T17:12:40',
      },
      segments: antSegments,
      qas: [],
    },
    {
      detail: {
        id: 201,
        company: '字节跳动',
        position: 'Java 后端开发实习生',
        roundName: '一面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: 2,
        interviewTime: '2026-12-01T14:00:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 28_450_120,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 2,
        qaSourceVersion: 2,
        transcriptStale: false,
        qaManuallyModified: true,
        qaCount: bytedanceQas.length,
        summaryNotes: '基础深挖 MySQL MVCC 与幻读边界，项目部分对本地消息补偿与启动自愈认可度很高。',
        createdAt: '2026-12-01T15:10:00',
        updatedAt: '2026-12-01T15:45:00',
        jobProfile: {
          company: '字节跳动',
          department: '基础架构 - 存储团队',
          position: 'Java 后端开发实习生',
          jobDirection: '分布式存储',
          workLocation: '北京',
          recruitmentType: 'SUMMER_INTERN',
        },
        gradProfile: null,
      },
      latestJob: {
        id: 401,
        jobType: 'EXTRACT_QA',
        status: 'SUCCEEDED',
        currentStage: 'EXTRACTING',
        errorMessage: null,
        startedAt: '2026-12-01T15:20:00',
        finishedAt: '2026-12-01T15:21:12',
      },
      segments: bytedanceSegments,
      qas: bytedanceQas,
      smartSummary: {
        interviewId: 201,
        status: 'READY',
        hasContent: true,
        content: {
          overview: '本场字节跳动基础架构暑期实习一面聚焦 MySQL MVCC 原理与异步任务可靠性设计，沟通顺畅。',
          chapters: [
            {
              id: 'b1',
              title: '自我介绍与 MySQL MVCC 深挖',
              summary: '讨论 Undo Log 版本链、Read View 与 RR 幻读边界。',
              startSeqId: 1,
              endSeqId: 6,
              startMs: 3000,
              endMs: 98000,
            },
            {
              id: 'b2',
              title: '异步任务流水线可靠性与反问',
              summary: '拆解同事务落库 PENDING 与 MQ 发送补偿机制，了解二面考察方向。',
              startSeqId: 7,
              endSeqId: 10,
              startMs: 102000,
              endMs: 174000,
            },
          ],
          topicGroups: [
            { name: '数据库', points: ['MVCC', 'Undo Log', 'Read View', 'Next-Key Lock'] },
            { name: '异步架构', points: ['事务一致性', 'MQ 发送补偿'] },
          ],
          followUps: {
            explicitItems: [
              {
                id: 'be1',
                text: '二面重点准备高并发场景设计与 MySQL 索引调优',
                startSeqId: 9,
                endSeqId: 10,
                startMs: 144000,
                endMs: 174000,
              },
            ],
            reviewClues: [
              {
                id: 'bc1',
                text: '补充同一事务内先快照读再当前读引发幻读的边界示例',
                evidence: '追问 RR 能否彻底解决幻读时未展开当前读改写 trx_id 场景',
                startSeqId: 5,
                endSeqId: 6,
                startMs: 64000,
                endMs: 98000,
              },
            ],
          },
        },
        transcriptVersion: 2,
        sourceTranscriptVersion: 2,
        summaryStale: false,
        promptVersion: SUMMARY_PROMPT_VERSION,
        manuallyModified: false,
        summaryVersion: 1,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: '2026-12-01T15:25:00',
        updatedAt: '2026-12-01T15:25:00',
      },
    },
    {
      detail: {
        id: 206,
        company: '美团',
        position: 'Java 后端研发',
        roundName: '二面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: 2,
        interviewTime: '2026-11-28T15:00:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 2640000,
        audioFileSize: 31_200_000,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 1,
        summaryNotes: '系统设计追问高并发限流与热点 Key 治理。',
        createdAt: '2026-11-28T16:10:00',
        updatedAt: '2026-11-28T16:30:00',
        jobProfile: {
          company: '美团',
          department: '到家研发平台',
          position: 'Java 后端研发',
          jobDirection: '高并发交易',
          workLocation: '北京',
          recruitmentType: 'CAMPUS',
        },
        gradProfile: null,
      },
      latestJob: null,
      segments: [],
      qas: [
        {
          id: 920,
          sortOrder: 1,
          category: '场景设计',
          question: '大促秒杀场景下 Redis 热点 Key 击穿如何兜底？',
          answerSummary: '本地多级缓存 + 互斥锁重建 + 令牌桶限流降级。',
          startSeqId: null,
          endSeqId: null,
          startMs: null,
          endMs: null,
          userNotes: '',
          userReference: '',
          isStarred: false,
          masteryStatus: 'MASTERED',
          source: 'AI',
          updatedAt: '2026-11-28T16:30:00',
        },
      ],
    },
    {
      detail: {
        id: 208,
        company: '腾讯',
        position: '后台开发实习生',
        roundName: '一面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: 2,
        interviewTime: '2026-11-22T19:00:00',
        resultStatus: 'FAILED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 3120000,
        audioFileSize: 36_400_000,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '手撕并发环形缓冲区边界条件没写全，复盘已补完。',
        createdAt: '2026-11-22T20:10:00',
        updatedAt: '2026-11-22T20:10:00',
        jobProfile: {
          company: '腾讯',
          department: 'WXG 微信技术架构部',
          position: '后台开发实习生',
          jobDirection: '基础组件',
          workLocation: '广州',
          recruitmentType: 'SUMMER_INTERN',
        },
        gradProfile: null,
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
    {
      detail: {
        id: 210,
        company: '阿里云',
        position: '研发实习生',
        roundName: 'HR 面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: 2,
        interviewTime: '2026-11-18T11:00:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 1380000,
        audioFileSize: 16_200_000,
        speakerMapping: { '0': 'HR', '1': '候选人' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '沟通了到岗时间、实习周期与转正评估标准。',
        createdAt: '2026-11-18T12:00:00',
        updatedAt: '2026-11-18T12:00:00',
        jobProfile: {
          company: '阿里云',
          department: '云原生应用平台',
          position: '研发实习生',
          jobDirection: 'Kubernetes 调度',
          workLocation: '杭州',
          recruitmentType: 'SUMMER_INTERN',
        },
        gradProfile: null,
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
    {
      detail: {
        id: 212,
        company: '快手',
        position: '后端开发实习生',
        roundName: '一面',
        interviewType: 'TECH_JOB',
        expectedSpeakerCount: null,
        interviewTime: '2026-10-30T14:30:00',
        resultStatus: 'PENDING',
        analysisStatus: 'PENDING',
        lastErrorMessage: null,
        hasAudio: false,
        audioDurationMs: null,
        audioFileSize: null,
        speakerMapping: {},
        transcriptVersion: 0,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '先建档占位，稍后在详情页把录音文件补传上去。',
        createdAt: '2026-10-30T15:00:00',
        updatedAt: '2026-10-30T15:00:00',
        jobProfile: {
          company: '快手',
          department: '推荐架构组',
          position: '后端开发实习生',
          jobDirection: '在线推理引擎',
          workLocation: '北京',
          recruitmentType: 'DAILY_INTERN',
        },
        gradProfile: null,
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
    {
      detail: {
        id: 209,
        company: '南京大学 计算机学院',
        position: '计算机科学与技术',
        roundName: '综合面试',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: 4,
        interviewTime: '2026-09-28T13:30:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 1500000,
        audioFileSize: 18_500_000,
        speakerMapping: { '0': '主考官', '1': '评审老师', '2': '考生' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '九推补录综合面，专业课抽问计算机网络与编译原理。',
        createdAt: '2026-09-28T14:30:00',
        updatedAt: '2026-09-28T14:30:00',
        jobProfile: null,
        gradProfile: {
          university: '南京大学',
          school: '计算机学院',
          major: '计算机科学与技术',
          researchDirection: '系统软件',
          degreeType: 'ACADEMIC_MASTER',
          admissionStage: 'FORMAL_ADMISSION',
          interviewSubtype: 'COLLEGE_UNIFIED',
          mentorName: null,
          labName: null,
        },
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
    {
      detail: {
        id: 204,
        company: '浙江大学 计算机学院',
        position: '软件工程',
        roundName: '综合面试',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: null,
        interviewTime: '2026-09-25T14:00:00',
        resultStatus: 'PENDING',
        analysisStatus: 'READY_FOR_EXTRACT',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 1200000,
        audioFileSize: 15_400_000,
        speakerMapping: { '0': '面试官', '1': '候选人' },
        transcriptVersion: 1,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: 'V1 存量历史推免记录无损迁移样例：阶段与面试形式保留 UNKNOWN，未擅自推断为学院面，可随时在详情页补全。',
        createdAt: '2026-09-25T15:00:00',
        updatedAt: '2026-09-25T15:00:00',
        jobProfile: null,
        gradProfile: {
          university: '浙江大学 计算机学院',
          school: null,
          major: '软件工程',
          researchDirection: null,
          degreeType: 'UNDECIDED',
          admissionStage: 'UNKNOWN',
          interviewSubtype: 'UNKNOWN',
          mentorName: null,
          labName: null,
        },
      },
      latestJob: null,
      segments: zjuLegacySegments,
      qas: [],
    },
    {
      detail: {
        id: 202,
        company: '清华大学 计算机系',
        position: '计算机科学与技术',
        roundName: '综合面试',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: null,
        interviewTime: '2026-09-18T09:30:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 26_120_000,
        speakerMapping: { '0': '主考官', '1': '评审老师A', '2': '评审老师B', '3': '考生' },
        transcriptVersion: 2,
        qaSourceVersion: 2,
        transcriptStale: false,
        qaManuallyModified: true,
        qaCount: gradQas.length,
        summaryNotes: '三位评审老师轮番提问，覆盖英文口试、科研消融实验与操作系统虚拟内存基础，整体节奏稳健。',
        createdAt: '2026-09-18T10:40:00',
        updatedAt: '2026-09-18T11:35:00',
        jobProfile: null,
        gradProfile: {
          university: '清华大学',
          school: '计算机系',
          major: '计算机科学与技术',
          researchDirection: '系统结构 / LLM 推理优化',
          degreeType: 'ACADEMIC_MASTER',
          admissionStage: 'PRE_ADMISSION',
          interviewSubtype: 'COLLEGE_UNIFIED',
          mentorName: null,
          labName: null,
        },
      },
      latestJob: {
        id: 402,
        jobType: 'EXTRACT_QA',
        status: 'SUCCEEDED',
        currentStage: 'EXTRACTING',
        errorMessage: null,
        startedAt: '2026-09-18T10:50:00',
        finishedAt: '2026-09-18T10:51:05',
      },
      segments: gradSegments,
      qas: gradQas,
      smartSummary: {
        interviewId: 202,
        status: 'READY',
        hasContent: true,
        content: {
          overview: '本场预推免学院统一综合面试围绕英语口试、科研方法对比与操作系统基础展开，三位评审老师接力追问，整体表现扎实。',
          chapters: [
            {
              id: 'c1',
              title: '英文自我介绍',
              summary: '完成英文科研背景陈述。',
              startSeqId: 1,
              endSeqId: 2,
              startMs: 3000,
              endMs: 44000,
            },
            {
              id: 'c2',
              title: 'KV-Cache 论文追问',
              summary: '对比 PagedAttention 显存收益。',
              startSeqId: 3,
              endSeqId: 4,
              startMs: 47000,
              endMs: 98000,
            },
            {
              id: 'c3',
              title: '操作系统专业课抽查',
              summary: '考察虚拟内存多级页表与 TLB。',
              startSeqId: 5,
              endSeqId: 6,
              startMs: 102000,
              endMs: 142000,
            },
          ],
          topicGroups: [
            { name: '科研与论文', points: ['KV-Cache 稀疏化', 'PagedAttention'] },
            { name: '专业课基础', points: ['多级页表', 'TLB 命中回填'] },
          ],
          followUps: { explicitItems: [], reviewClues: [] },
        },
        transcriptVersion: 2,
        sourceTranscriptVersion: 2,
        summaryStale: false,
        promptVersion: SUMMARY_PROMPT_VERSION,
        manuallyModified: false,
        summaryVersion: 1,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: '2026-09-18T11:00:00',
        updatedAt: '2026-09-18T11:00:00',
      },
    },
    {
      detail: {
        id: 213,
        company: '哈尔滨工业大学 计算学部',
        position: '软件工程',
        roundName: '机试答辩',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: 3,
        interviewTime: '2026-09-12T15:30:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 1140000,
        audioFileSize: 13_500_000,
        speakerMapping: { '0': '评审老师', '1': '考生' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '预推免机试后代码思路现场答辩（其他面试形式样例）。',
        createdAt: '2026-09-12T16:10:00',
        updatedAt: '2026-09-12T16:10:00',
        jobProfile: null,
        gradProfile: {
          university: '哈尔滨工业大学',
          school: '计算学部',
          major: '软件工程',
          researchDirection: '程序分析',
          degreeType: 'ACADEMIC_MASTER',
          admissionStage: 'PRE_ADMISSION',
          interviewSubtype: 'OTHER',
          mentorName: null,
          labName: null,
        },
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
    {
      detail: {
        id: 207,
        company: '上海交通大学 电子信息与电气工程学院',
        position: '计算机科学与技术',
        roundName: '复面',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: 2,
        interviewTime: '2026-07-08T10:30:00',
        resultStatus: 'PENDING',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 1920000,
        audioFileSize: 22_000_000,
        speakerMapping: { '0': '导师', '1': '考生' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '讨论了夏令营入营后的小课题安排与论文阅读清单。',
        createdAt: '2026-07-08T11:30:00',
        updatedAt: '2026-07-08T11:30:00',
        jobProfile: null,
        gradProfile: {
          university: '上海交通大学',
          school: '电子信息与电气工程学院',
          major: '计算机科学与技术',
          researchDirection: 'AI 编译器与算子优化',
          degreeType: 'ACADEMIC_MASTER',
          admissionStage: 'SUMMER_CAMP',
          interviewSubtype: 'MENTOR_PRIVATE',
          mentorName: '周教授',
          labName: '体系结构与编译组',
        },
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
    {
      detail: {
        id: 203,
        company: '北京大学 计算机学院',
        position: '大模型推理优化',
        roundName: '初面',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: 3,
        interviewTime: '2026-05-16T19:30:00',
        resultStatus: 'PASSED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 180000,
        audioFileSize: 24_600_000,
        speakerMapping: { '0': '陈教授', '1': '王师兄', '2': '考生' },
        transcriptVersion: 2,
        qaSourceVersion: 2,
        transcriptStale: false,
        qaManuallyModified: true,
        qaCount: mentorQas.length,
        summaryNotes: '陈教授与博三王师兄共同面试，深挖了 KV-Cache 稀疏化压缩论文细节，末尾表示欢迎报名夏令营并进入系统组。',
        createdAt: '2026-05-16T20:30:00',
        updatedAt: '2026-05-16T21:15:00',
        jobProfile: null,
        gradProfile: {
          university: '北京大学',
          school: '计算机学院',
          major: null,
          researchDirection: '大模型推理优化',
          degreeType: 'DIRECT_PHD',
          admissionStage: 'EARLY_CONTACT',
          interviewSubtype: 'MENTOR_PRIVATE',
          mentorName: '陈教授',
          labName: '系统与 AI Infra 实验室',
        },
      },
      latestJob: {
        id: 403,
        jobType: 'EXTRACT_QA',
        status: 'SUCCEEDED',
        currentStage: 'EXTRACTING',
        errorMessage: null,
        startedAt: '2026-05-16T20:40:00',
        finishedAt: '2026-05-16T20:41:20',
      },
      segments: mentorSegments,
      qas: mentorQas,
      smartSummary: {
        interviewId: 203,
        status: 'READY',
        hasContent: true,
        content: {
          overview: '本场为北京大学计算机学院陈教授课题组的提前套磁初面，由陈教授与博士生王师兄共同参与。重点深挖了候选人的 KV-Cache 稀疏化压缩论文细节，并就直博名额与下周旁听组会达成积极意向。',
          chapters: [
            {
              id: 'm1',
              title: '开场寒暄与科研背景概述',
              summary: '陈教授与王师兄开场，候选人介绍大模型推理优化科研方向。',
              startSeqId: 1,
              endSeqId: 2,
              startMs: 3000,
              endMs: 48000,
            },
            {
              id: 'm2',
              title: '论文方法深挖：长上下文信息保留',
              summary: '王师兄追问 32K 长度下避免早期信息误丢的机制与评测指标。',
              startSeqId: 3,
              endSeqId: 4,
              startMs: 52000,
              endMs: 108000,
            },
            {
              id: 'm3',
              title: '直博意向确认与组会跟进',
              summary: '陈教授告知直博名额情况，约定下周三下午旁听组会。',
              startSeqId: 5,
              endSeqId: 6,
              startMs: 114000,
              endMs: 166000,
            },
          ],
          topicGroups: [
            { name: '科研深挖', points: ['KV-Cache 稀疏化', 'Attention Sink', 'Needle-in-a-Haystack'] },
            { name: '课题组双向意向', points: ['直博名额', '组会旁听', '分布式推理调度'] },
          ],
          followUps: {
            explicitItems: [
              {
                id: 'me1',
                text: '下周三下午旁听系统组组会，提前精读组里两篇分布式推理调度论文',
                startSeqId: 5,
                endSeqId: 6,
                startMs: 114000,
                endMs: 166000,
              },
            ],
            reviewClues: [
              {
                id: 'mc1',
                text: '补充 64K 极端长度下首字延迟（TTFT）与吞吐消融对比',
                evidence: '师兄重点关注长上下文扩展后的精度与延迟折中边界',
                startSeqId: 3,
                endSeqId: 4,
                startMs: 52000,
                endMs: 108000,
              },
            ],
          },
        },
        transcriptVersion: 2,
        sourceTranscriptVersion: 2,
        summaryStale: false,
        promptVersion: SUMMARY_PROMPT_VERSION,
        manuallyModified: false,
        summaryVersion: 1,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: '2026-05-16T20:50:00',
        updatedAt: '2026-05-16T20:50:00',
      },
    },
    {
      detail: {
        id: 211,
        company: '复旦大学 计算机科学技术学院',
        position: '多模态大模型',
        roundName: '初面',
        interviewType: 'GRAD_RECOMMENDATION',
        expectedSpeakerCount: 2,
        interviewTime: '2026-05-09T20:00:00',
        resultStatus: 'FAILED',
        analysisStatus: 'COMPLETED',
        lastErrorMessage: null,
        hasAudio: true,
        audioDurationMs: 1620000,
        audioFileSize: 18_900_000,
        speakerMapping: { '0': '导师', '1': '考生' },
        transcriptVersion: 1,
        qaSourceVersion: 1,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: '组内今年偏重多模态生成方向，与当前系统研究方向契合度一般。',
        createdAt: '2026-05-09T21:00:00',
        updatedAt: '2026-05-09T21:00:00',
        jobProfile: null,
        gradProfile: {
          university: '复旦大学',
          school: '计算机科学技术学院',
          major: null,
          researchDirection: '多模态大模型',
          degreeType: 'DIRECT_PHD',
          admissionStage: 'EARLY_CONTACT',
          interviewSubtype: 'MENTOR_PRIVATE',
          mentorName: '赵老师',
          labName: '视觉与学习实验室',
        },
      },
      latestJob: null,
      segments: [],
      qas: [],
    },
  ]
}

const store: MockInterviewEntry[] = createInitialEntries()

const delay = (ms = 140) => new Promise((resolve) => setTimeout(resolve, ms))

function findEntry(id: number): MockInterviewEntry {
  const entry = store.find((item) => item.detail.id === id)
  if (!entry) {
    throw new ApiError(ERROR_CODES.NOT_FOUND, '面试档案不存在或已删除', 404)
  }
  return entry
}

function computeStale(detail: InterviewDetail): boolean {
  return detail.qaSourceVersion !== null && detail.qaSourceVersion !== detail.transcriptVersion
}

function scheduleMockQaExtraction(
  entry: MockInterviewEntry,
  inputVersion: number,
  expectedJobId: number
) {
  setTimeout(() => {
    if (
      !store.includes(entry) ||
      entry.detail.analysisStatus !== 'EXTRACTING' ||
      entry.latestJob?.id !== expectedJobId
    ) {
      return
    }
    const isGrad = entry.detail.interviewType === 'GRAD_RECOMMENDATION'
    const isMentor = isGrad && entry.detail.gradProfile?.interviewSubtype === 'MENTOR_PRIVATE'
    const generated: QaItem[] = []
    for (let i = 0; i < entry.segments.length; i += 2) {
      const qSeg = entry.segments[i]
      const aSeg = entry.segments[i + 1] || qSeg
      generated.push({
        id: nextQaId++,
        sortOrder: generated.length + 1,
        category: isMentor
          ? i === 0
            ? '科研项目'
            : '综合素质'
          : isGrad
            ? i === 0
              ? '专业课基础'
              : '科研项目'
            : i === 0
              ? '场景设计'
              : '项目深挖',
        question: qSeg.editedText.slice(0, 42) + (qSeg.editedText.length > 42 ? '…' : ''),
        answerSummary: aSeg.editedText,
        startSeqId: qSeg.seqId,
        endSeqId: aSeg.seqId,
        startMs: qSeg.startMs,
        endMs: aSeg.endMs,
        userNotes: '',
        userReference: '',
        isStarred: false,
        masteryStatus: 'TODO',
        source: 'AI',
        updatedAt: nowIso(),
      })
    }
    entry.qas = generated
    entry.detail.qaCount = generated.length
    entry.detail.qaSourceVersion = inputVersion
    entry.detail.qaManuallyModified = false
    entry.detail.transcriptStale = computeStale(entry.detail)
    entry.detail.analysisStatus = 'COMPLETED'
    entry.detail.updatedAt = nowIso()
    if (entry.latestJob) {
      entry.latestJob.status = 'SUCCEEDED'
      entry.latestJob.finishedAt = nowIso()
    }
  }, 1500)
}

export const mockApi = {
  async listInterviews(query: ListInterviewsQuery = {}): Promise<PageResponse<InterviewSummary>> {
    await delay()
    const kw = (query.keyword || '').trim().toLowerCase()
    const filtered = store
      .map((e) => e.detail)
      .filter((d) => {
        if (kw) {
          const hay = [
            d.company,
            d.position,
            d.roundName,
            d.jobProfile?.company,
            d.jobProfile?.department,
            d.jobProfile?.position,
            d.jobProfile?.jobDirection,
            d.jobProfile?.workLocation,
            d.gradProfile?.university,
            d.gradProfile?.school,
            d.gradProfile?.major,
            d.gradProfile?.researchDirection,
            d.gradProfile?.mentorName,
            d.gradProfile?.labName,
          ]
            .filter(Boolean)
            .join(' ')
            .toLowerCase()
          if (!hay.includes(kw)) return false
        }
        if (query.interviewType && d.interviewType !== query.interviewType) return false
        if (query.resultStatus && d.resultStatus !== query.resultStatus) return false
        if (query.analysisStatus && d.analysisStatus !== query.analysisStatus) return false
        if (query.recruitmentType && d.jobProfile?.recruitmentType !== query.recruitmentType) return false
        if (query.admissionStage && d.gradProfile?.admissionStage !== query.admissionStage) return false
        if (query.interviewSubtype && d.gradProfile?.interviewSubtype !== query.interviewSubtype) return false
        if (query.degreeType && d.gradProfile?.degreeType !== query.degreeType) return false
        return true
      })
      .sort((a, b) => b.interviewTime.localeCompare(a.interviewTime) || b.id - a.id)

    const page = query.page || 1
    const size = query.size || 20
    const start = (page - 1) * size
    const items: InterviewSummary[] = filtered.slice(start, start + size).map((d) => ({
      id: d.id,
      company: d.company,
      position: d.position,
      roundName: d.roundName,
      interviewType: d.interviewType,
      expectedSpeakerCount: d.expectedSpeakerCount,
      interviewTime: d.interviewTime,
      resultStatus: d.resultStatus,
      analysisStatus: d.analysisStatus,
      lastErrorMessage: d.lastErrorMessage,
      audioDurationMs: d.audioDurationMs,
      qaCount: d.qaCount,
      createdAt: d.createdAt,
      jobProfile: d.jobProfile ? structuredClone(d.jobProfile) : null,
      gradProfile: d.gradProfile ? structuredClone(d.gradProfile) : null,
    }))

    return { items, total: filtered.length, page, size }
  },

  async createInterview(payload: CreateInterviewPayload): Promise<{ id: number }> {
    await delay()
    const interviewType: InterviewType = payload.interviewType || 'TECH_JOB'
    if (interviewType === 'TECH_JOB' && payload.gradProfile) {
      throw new ApiError(ERROR_CODES.BAD_REQUEST, '求职面试不能携带 gradProfile', 400)
    }
    if (interviewType === 'GRAD_RECOMMENDATION' && payload.jobProfile) {
      throw new ApiError(ERROR_CODES.BAD_REQUEST, '推免面试不能携带 jobProfile', 400)
    }

    let jobProfile: JobProfile | null = null
    let gradProfile: GradProfile | null = null

    if (interviewType === 'TECH_JOB') {
      const company = (payload.jobProfile?.company ?? payload.company ?? '').trim()
      const position = (payload.jobProfile?.position ?? payload.position ?? '').trim()
      if (!company || !position) {
        throw new ApiError(ERROR_CODES.BAD_REQUEST, '求职面试必须填写公司名称和岗位名称', 400)
      }
      jobProfile = {
        company,
        department: trimToNull(payload.jobProfile?.department),
        position,
        jobDirection: trimToNull(payload.jobProfile?.jobDirection),
        workLocation: trimToNull(payload.jobProfile?.workLocation),
        recruitmentType: payload.jobProfile?.recruitmentType ?? 'UNKNOWN',
      }
    } else {
      const university = (payload.gradProfile?.university ?? payload.company ?? '').trim()
      if (!university) {
        throw new ApiError(ERROR_CODES.BAD_REQUEST, '推免面试必须填写院校名称', 400)
      }
      const subtype = payload.gradProfile?.interviewSubtype
      if (!subtype || subtype === 'UNKNOWN') {
        throw new ApiError(ERROR_CODES.BAD_REQUEST, '新建推免场次必须明确选择面试形式且不可为 UNKNOWN', 400)
      }
      gradProfile = {
        university,
        school: trimToNull(payload.gradProfile?.school),
        major: trimToNull(payload.gradProfile?.major ?? payload.position),
        researchDirection: trimToNull(payload.gradProfile?.researchDirection),
        degreeType: payload.gradProfile?.degreeType ?? 'UNDECIDED',
        admissionStage: payload.gradProfile?.admissionStage ?? 'UNKNOWN',
        interviewSubtype: subtype,
        mentorName: trimToNull(payload.gradProfile?.mentorName),
        labName: trimToNull(payload.gradProfile?.labName),
      }
    }

    const mirrors = deriveMirrors(interviewType, jobProfile, gradProfile)
    const id = nextInterviewId++
    const ts = nowIso()

    store.unshift({
      detail: {
        id,
        company: mirrors.company,
        position: mirrors.position,
        roundName: payload.roundName.trim(),
        interviewType,
        expectedSpeakerCount: payload.expectedSpeakerCount ?? null,
        interviewTime: payload.interviewTime,
        resultStatus: payload.resultStatus || 'PENDING',
        analysisStatus: 'PENDING',
        lastErrorMessage: null,
        hasAudio: false,
        audioDurationMs: null,
        audioFileSize: null,
        speakerMapping: {},
        transcriptVersion: 0,
        qaSourceVersion: null,
        transcriptStale: false,
        qaManuallyModified: false,
        qaCount: 0,
        summaryNotes: trimToNull(payload.summaryNotes),
        createdAt: ts,
        updatedAt: ts,
        jobProfile,
        gradProfile,
      },
      latestJob: null,
      segments: [],
      qas: [],
    })
    return { id }
  },

  async getInterview(id: number): Promise<InterviewDetail> {
    await delay(100)
    const entry = findEntry(id)
    entry.detail.transcriptStale = computeStale(entry.detail)
    return structuredClone(entry.detail)
  },

  async updateInterview(id: number, payload: UpdateInterviewPayload): Promise<InterviewDetail> {
    await delay()
    const entry = findEntry(id)
    const d = entry.detail

    if (d.interviewType === 'TECH_JOB' && payload.gradProfile) {
      throw new ApiError(ERROR_CODES.BAD_REQUEST, '求职面试不能更新 gradProfile', 400)
    }
    if (d.interviewType === 'GRAD_RECOMMENDATION' && payload.jobProfile) {
      throw new ApiError(ERROR_CODES.BAD_REQUEST, '推免面试不能更新 jobProfile', 400)
    }

    if (payload.roundName !== undefined) {
      const rn = payload.roundName.trim()
      if (!rn) throw new ApiError(ERROR_CODES.BAD_REQUEST, '轮次/环节不能为空', 400)
      d.roundName = rn
    }
    if (payload.interviewTime !== undefined) d.interviewTime = payload.interviewTime
    if (payload.resultStatus !== undefined) d.resultStatus = payload.resultStatus
    if (payload.summaryNotes !== undefined) d.summaryNotes = trimToNull(payload.summaryNotes)

    if (d.interviewType === 'TECH_JOB') {
      const cur: JobProfile = d.jobProfile ?? {
        company: d.company,
        position: d.position,
        recruitmentType: 'UNKNOWN',
      }
      if (payload.jobProfile) {
        const jp = payload.jobProfile
        if (jp.company !== undefined) {
          const c = jp.company.trim()
          if (!c) throw new ApiError(ERROR_CODES.BAD_REQUEST, '公司名称不能为空', 400)
          cur.company = c
        }
        if (jp.position !== undefined) {
          const p = jp.position.trim()
          if (!p) throw new ApiError(ERROR_CODES.BAD_REQUEST, '岗位名称不能为空', 400)
          cur.position = p
        }
        if (jp.department !== undefined) cur.department = trimToNull(jp.department)
        if (jp.jobDirection !== undefined) cur.jobDirection = trimToNull(jp.jobDirection)
        if (jp.workLocation !== undefined) cur.workLocation = trimToNull(jp.workLocation)
        if (jp.recruitmentType !== undefined && jp.recruitmentType !== null) {
          cur.recruitmentType = jp.recruitmentType
        }
      } else {
        if (payload.company !== undefined && payload.company.trim()) cur.company = payload.company.trim()
        if (payload.position !== undefined && payload.position.trim()) cur.position = payload.position.trim()
      }
      d.jobProfile = cur
    } else {
      const cur: GradProfile = d.gradProfile ?? {
        university: d.company,
        major: d.position,
        degreeType: 'UNDECIDED',
        admissionStage: 'UNKNOWN',
        interviewSubtype: 'UNKNOWN',
      }
      if (payload.gradProfile) {
        const gp = payload.gradProfile
        if (gp.university !== undefined) {
          const u = gp.university.trim()
          if (!u) throw new ApiError(ERROR_CODES.BAD_REQUEST, '院校名称不能为空', 400)
          cur.university = u
        }
        if (gp.school !== undefined) cur.school = trimToNull(gp.school)
        if (gp.major !== undefined) cur.major = trimToNull(gp.major)
        if (gp.researchDirection !== undefined) cur.researchDirection = trimToNull(gp.researchDirection)
        if (gp.degreeType !== undefined && gp.degreeType !== null) cur.degreeType = gp.degreeType
        if (gp.admissionStage !== undefined && gp.admissionStage !== null) {
          cur.admissionStage = gp.admissionStage
        }
        if (gp.interviewSubtype !== undefined && gp.interviewSubtype !== null) {
          if (gp.interviewSubtype === 'UNKNOWN' && cur.interviewSubtype !== 'UNKNOWN') {
            throw new ApiError(ERROR_CODES.BAD_REQUEST, '已明确形式的推免记录不可回退为 UNKNOWN', 400)
          }
          cur.interviewSubtype = gp.interviewSubtype
        }
        if (gp.mentorName !== undefined) cur.mentorName = trimToNull(gp.mentorName)
        if (gp.labName !== undefined) cur.labName = trimToNull(gp.labName)
      } else {
        if (payload.company !== undefined && payload.company.trim()) cur.university = payload.company.trim()
        if (payload.position !== undefined) cur.major = trimToNull(payload.position)
      }
      d.gradProfile = cur
    }

    const mirrors = deriveMirrors(d.interviewType, d.jobProfile, d.gradProfile)
    d.company = mirrors.company
    d.position = mirrors.position
    d.updatedAt = nowIso()
    d.transcriptStale = computeStale(d)
    return structuredClone(d)
  },

  async deleteInterview(id: number): Promise<{ deleted: true }> {
    await delay()
    const idx = store.findIndex((e) => e.detail.id === id)
    if (idx === -1) throw new ApiError(ERROR_CODES.NOT_FOUND, '面试档案不存在', 404)
    store.splice(idx, 1)
    return { deleted: true }
  },

  async uploadAudio(
    id: number,
    file: File,
    onProgress?: (progress: { loaded: number; total: number; percent: number }) => void
  ): Promise<JobDispatchResponse> {
    const total = Math.max(file.size, 1)
    if (onProgress) {
      for (const percent of [20, 55, 85, 100]) {
        onProgress({
          loaded: Math.round((total * percent) / 100),
          total,
          percent,
        })
        await delay(90)
      }
    } else {
      await delay(250)
    }
    const entry = findEntry(id)
    const jobId = nextJobId++
    entry.detail.hasAudio = true
    entry.detail.audioFileSize = file.size
    entry.detail.audioDurationMs = 180000
    entry.detail.analysisStatus = 'TRANSCODING'
    entry.detail.lastErrorMessage = null
    entry.detail.updatedAt = nowIso()
    entry.latestJob = {
      id: jobId,
      jobType: 'TRANSCRIBE_AND_PROOFREAD',
      status: 'RUNNING',
      currentStage: 'TRANSCODING',
      errorMessage: null,
      startedAt: nowIso(),
      finishedAt: null,
    }

    setTimeout(() => {
      if (!store.includes(entry)) return
      entry.detail.analysisStatus = 'TRANSCRIBING'
      if (entry.latestJob) entry.latestJob.currentStage = 'TRANSCRIBING'
    }, 900)
    setTimeout(() => {
      if (!store.includes(entry)) return
      entry.detail.analysisStatus = 'PROOFREADING'
      if (entry.latestJob) entry.latestJob.currentStage = 'PROOFREADING'
    }, 1800)
    setTimeout(() => {
      if (!store.includes(entry)) return
      entry.detail.analysisStatus = 'READY_FOR_EXTRACT'
      entry.detail.transcriptVersion = Math.max(1, entry.detail.transcriptVersion + 1)
      const isGrad = entry.detail.interviewType === 'GRAD_RECOMMENDATION'
      const isMentor = isGrad && entry.detail.gradProfile?.interviewSubtype === 'MENTOR_PRIVATE'
      entry.detail.speakerMapping = isMentor
        ? { '0': '导师', '1': '考生' }
        : isGrad
          ? { '0': '主考官', '1': '考生' }
          : { '0': '面试官', '1': '候选人' }
      entry.detail.updatedAt = nowIso()
      if (entry.segments.length === 0) {
        entry.segments = [
          {
            seqId: 1,
            startMs: 2000,
            endMs: 12000,
            rawSpeakerId: '0',
            speakerId: '0',
            editedText: isMentor
              ? '请先简单介绍一下你本科期间做过的核心科研项目以及你在其中负责的部分。'
              : '请介绍一下你在高并发或异步任务处理方面印象最深的一次排查经历。',
            editSource: 'AI',
          },
          {
            seqId: 2,
            startMs: 14000,
            endMs: 42000,
            rawSpeakerId: '1',
            speakerId: '1',
            editedText: isMentor
              ? '我主要负责大模型长上下文推理显存优化方向，独立设计了动态 KV-Cache 稀疏裁剪策略并完成了 32K 上下文消融实验。'
              : '在 InterviewReplay 里我们遇到了任务落库与消息派发之间的重启空档，后来改成同事务建任务、afterCommit 投递加定时补偿自愈。',
            editSource: 'AI',
          },
        ]
      }
      if (entry.latestJob) {
        entry.latestJob.status = 'SUCCEEDED'
        entry.latestJob.finishedAt = nowIso()
      }
    }, 2800)

    return { jobId, analysisStatus: 'TRANSCODING' }
  },

  async getAudioUrl(id: number): Promise<AudioUrlResponse> {
    await delay(80)
    findEntry(id)
    const expiresAt = new Date(Date.now() + 30 * 60 * 1000).toISOString()
    return {
      url: getMockAudioBlobUrl(),
      expiresAt,
    }
  },

  async getAnalysisStatus(id: number): Promise<AnalysisStatusResponse> {
    await delay(80)
    const entry = findEntry(id)
    const stale = computeStale(entry.detail)
    entry.detail.transcriptStale = stale
    return {
      interviewId: entry.detail.id,
      analysisStatus: entry.detail.analysisStatus,
      lastErrorMessage: entry.detail.lastErrorMessage,
      qaCount: entry.detail.qaCount,
      transcriptVersion: entry.detail.transcriptVersion,
      qaSourceVersion: entry.detail.qaSourceVersion,
      transcriptStale: stale,
      latestJob: entry.latestJob ? structuredClone(entry.latestJob) : null,
    }
  },

  async retryJob(id: number): Promise<JobDispatchResponse> {
    await delay()
    const entry = findEntry(id)
    const status = entry.detail.analysisStatus
    const jobId = nextJobId++

    let nextStatus: AnalysisStatus
    if (status === 'TRANSCRIBE_FAILED') {
      nextStatus = 'TRANSCODING'
    } else if (status === 'PROOFREAD_FAILED') {
      nextStatus = 'PROOFREADING'
    } else if (status === 'EXTRACT_FAILED') {
      if (entry.detail.qaManuallyModified) {
        throw new ApiError(
          ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED,
          '当前面试已有人工复盘记录，重新提取将覆盖现有问答列表，请确认后重试。',
          409
        )
      }
      nextStatus = 'EXTRACTING'
    } else {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '当前状态不可重试', 409)
    }

    const inputVersion = entry.detail.transcriptVersion
    entry.detail.analysisStatus = nextStatus
    entry.detail.lastErrorMessage = null
    entry.latestJob = {
      id: jobId,
      jobType:
        nextStatus === 'EXTRACTING'
          ? 'EXTRACT_QA'
          : nextStatus === 'PROOFREADING'
            ? 'PROOFREAD_ONLY'
            : 'TRANSCRIBE_AND_PROOFREAD',
      status: 'RUNNING',
      currentStage: nextStatus,
      errorMessage: null,
      startedAt: nowIso(),
      finishedAt: null,
    }

    if (nextStatus === 'EXTRACTING') {
      scheduleMockQaExtraction(entry, inputVersion, jobId)
    } else {
      setTimeout(() => {
        if (!store.includes(entry) || entry.latestJob?.id !== jobId) return
        entry.detail.analysisStatus = 'READY_FOR_EXTRACT'
        entry.detail.updatedAt = nowIso()
        if (entry.latestJob) {
          entry.latestJob.status = 'SUCCEEDED'
          entry.latestJob.finishedAt = nowIso()
        }
      }, 1500)
    }

    return { jobId, analysisStatus: nextStatus }
  },

  async skipProofread(id: number): Promise<{ analysisStatus: 'READY_FOR_EXTRACT' }> {
    await delay()
    const entry = findEntry(id)
    if (entry.detail.analysisStatus !== 'PROOFREAD_FAILED') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '仅校对失败状态支持跳过校对', 409)
    }
    entry.detail.analysisStatus = 'READY_FOR_EXTRACT'
    entry.detail.lastErrorMessage = null
    entry.detail.updatedAt = nowIso()
    return { analysisStatus: 'READY_FOR_EXTRACT' }
  },

  async extractQa(id: number, confirmedOverwrite: boolean): Promise<JobDispatchResponse> {
    await delay()
    const entry = findEntry(id)
    if (
      entry.detail.analysisStatus !== 'READY_FOR_EXTRACT' &&
      entry.detail.analysisStatus !== 'COMPLETED' &&
      entry.detail.analysisStatus !== 'EXTRACT_FAILED'
    ) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '当前状态不允许提取问答', 409)
    }
    if (entry.detail.qaManuallyModified && !confirmedOverwrite) {
      throw new ApiError(
        ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED,
        '当前面试已有人工复盘记录，重新提取将覆盖现有问答列表，请确认后重试。',
        409
      )
    }
    const jobId = nextJobId++
    const inputVersion = entry.detail.transcriptVersion
    entry.detail.analysisStatus = 'EXTRACTING'
    entry.detail.lastErrorMessage = null
    entry.latestJob = {
      id: jobId,
      jobType: 'EXTRACT_QA',
      status: 'RUNNING',
      currentStage: 'EXTRACTING',
      errorMessage: null,
      startedAt: nowIso(),
      finishedAt: null,
    }

    scheduleMockQaExtraction(entry, inputVersion, jobId)

    return { jobId, analysisStatus: 'EXTRACTING' }
  },

  async getTranscript(id: number): Promise<TranscriptResponse> {
    await delay(100)
    const entry = findEntry(id)
    const stale = computeStale(entry.detail)
    entry.detail.transcriptStale = stale
    return {
      speakerMapping: structuredClone(entry.detail.speakerMapping),
      transcriptVersion: entry.detail.transcriptVersion,
      qaSourceVersion: entry.detail.qaSourceVersion,
      transcriptStale: stale,
      segments: structuredClone(entry.segments),
    }
  },

  async updateTranscript(
    id: number,
    payload: UpdateTranscriptPayload
  ): Promise<UpdateTranscriptResponse> {
    await delay()
    const entry = findEntry(id)
    let changed = false
    let updatedCount = 0

    if (payload.speakerMapping) {
      const before = JSON.stringify(entry.detail.speakerMapping)
      const after = JSON.stringify(payload.speakerMapping)
      if (before !== after) {
        entry.detail.speakerMapping = structuredClone(payload.speakerMapping)
        changed = true
      }
    }

    if (payload.updates && payload.updates.length > 0) {
      for (const u of payload.updates) {
        const seg = entry.segments.find((s) => s.seqId === u.seqId)
        if (!seg) continue
        let segChanged = false
        if (u.speakerId !== undefined && u.speakerId !== seg.speakerId) {
          seg.speakerId = u.speakerId
          segChanged = true
        }
        if (u.editedText !== undefined && u.editedText !== seg.editedText) {
          seg.editedText = u.editedText
          segChanged = true
        }
        if (u.status !== undefined && u.status !== (seg.status || 'ACTIVE')) {
          seg.status = u.status
          seg.mergedIntoSeqId = u.status === 'MERGED' ? (u.mergedIntoSeqId ?? null) : null
          segChanged = true
        } else if (u.mergedIntoSeqId !== undefined && u.mergedIntoSeqId !== (seg.mergedIntoSeqId ?? null)) {
          seg.mergedIntoSeqId = u.mergedIntoSeqId
          segChanged = true
        }
        if (segChanged) {
          seg.editSource = 'MANUAL'
          changed = true
          updatedCount++
        }
      }
    }

    if (changed) {
      entry.detail.transcriptVersion += 1
      entry.detail.updatedAt = nowIso()
    }
    const stale = computeStale(entry.detail)
    entry.detail.transcriptStale = stale
    return {
      transcriptVersion: entry.detail.transcriptVersion,
      qaSourceVersion: entry.detail.qaSourceVersion,
      transcriptStale: stale,
      updatedCount,
    }
  },

  async listQas(id: number, query: ListQasQuery = {}): Promise<QaListResponse> {
    await delay(90)
    const entry = findEntry(id)
    const filtered = entry.qas
      .filter((q) => {
        if (query.category && q.category !== query.category) return false
        if (query.starredOnly && !q.isStarred) return false
        if (query.masteryStatus && q.masteryStatus !== query.masteryStatus) return false
        return true
      })
      .sort((a, b) => a.sortOrder - b.sortOrder)

    return {
      items: structuredClone(filtered),
      qaCount: entry.detail.qaCount,
      qaManuallyModified: entry.detail.qaManuallyModified,
    }
  },

  async createQa(id: number, payload: CreateQaPayload): Promise<QaItem> {
    await delay()
    const entry = findEntry(id)
    if (entry.detail.analysisStatus === 'EXTRACTING') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '问答正在提取中，暂不支持编辑', 409)
    }
    const startSeg = payload.startSeqId
      ? entry.segments.find((s) => s.seqId === payload.startSeqId)
      : undefined
    const endSeg = payload.endSeqId
      ? entry.segments.find((s) => s.seqId === payload.endSeqId)
      : undefined

    const item: QaItem = {
      id: nextQaId++,
      sortOrder: entry.qas.length + 1,
      category: payload.category,
      question: payload.question,
      answerSummary: payload.answerSummary || '',
      startSeqId: payload.startSeqId ?? null,
      endSeqId: payload.endSeqId ?? null,
      startMs: startSeg?.startMs ?? null,
      endMs: endSeg?.endMs ?? null,
      userNotes: payload.userNotes || '',
      userReference: payload.userReference || '',
      isStarred: payload.isStarred ?? false,
      masteryStatus: payload.masteryStatus || 'TODO',
      source: 'MANUAL',
      updatedAt: nowIso(),
    }
    entry.qas.push(item)
    entry.detail.qaCount = entry.qas.length
    entry.detail.qaManuallyModified = true
    entry.detail.updatedAt = nowIso()
    return structuredClone(item)
  },

  async updateQa(id: number, qaId: number, payload: UpdateQaPayload): Promise<QaItem> {
    await delay(100)
    const entry = findEntry(id)
    if (entry.detail.analysisStatus === 'EXTRACTING') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '问答正在提取中，暂不支持编辑', 409)
    }
    const item = entry.qas.find((q) => q.id === qaId)
    if (!item) throw new ApiError(ERROR_CODES.NOT_FOUND, '问答记录不存在', 404)
    Object.assign(item, payload, { updatedAt: nowIso() })
    entry.detail.qaManuallyModified = true
    entry.detail.updatedAt = nowIso()
    return structuredClone(item)
  },

  async deleteQa(id: number, qaId: number): Promise<{ deleted: true; qaCount: number }> {
    await delay()
    const entry = findEntry(id)
    if (entry.detail.analysisStatus === 'EXTRACTING') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '问答正在提取中，暂不支持编辑', 409)
    }
    const idx = entry.qas.findIndex((q) => q.id === qaId)
    if (idx === -1) throw new ApiError(ERROR_CODES.NOT_FOUND, '问答记录不存在', 404)
    entry.qas.splice(idx, 1)
    entry.detail.qaCount = entry.qas.length
    entry.detail.qaManuallyModified = true
    entry.detail.updatedAt = nowIso()
    return { deleted: true, qaCount: entry.detail.qaCount }
  },

  async exportMarkdown(id: number): Promise<void> {
    await delay(120)
    const entry = findEntry(id)
    const d = entry.detail
    const isGrad = d.interviewType === 'GRAD_RECOMMENDATION'
    const subtype = d.gradProfile?.interviewSubtype ?? null
    const info = getRecordDisplayInfo(d)
    const resultLabel = getResultStatusLabel(d.resultStatus, d.interviewType, subtype)

    const lines: string[] = [
      `# ${info.headerTitle}${info.headerSub ? ` - ${info.headerSub}` : ''}（${isGrad ? '推免复盘' : '面试复盘'}）`,
      '',
    ]

    if (!isGrad && d.jobProfile) {
      const j = d.jobProfile
      lines.push(`- **公司**：${j.company}`)
      if (j.department) lines.push(`- **部门 / 团队**：${j.department}`)
      lines.push(`- **岗位**：${j.position}`)
      if (j.jobDirection) lines.push(`- **岗位方向**：${j.jobDirection}`)
      if (j.workLocation) lines.push(`- **工作地点**：${j.workLocation}`)
      if (j.recruitmentType && j.recruitmentType !== 'UNKNOWN') {
        lines.push(`- **招聘类型**：${getRecruitmentTypeLabel(j.recruitmentType)}`)
      }
      lines.push(`- **轮次**：${d.roundName}`)
      lines.push(`- **面试时间**：${d.interviewTime.replace('T', ' ')}`)
      lines.push(`- **面试结果**：${resultLabel}`)
    } else if (d.gradProfile) {
      const g = d.gradProfile
      lines.push(`- **院校**：${g.university}`)
      if (g.school) lines.push(`- **学院 / 院系**：${g.school}`)
      if (g.interviewSubtype && g.interviewSubtype !== 'UNKNOWN') {
        lines.push(`- **面试形式**：${getGradSubtypeLabel(g.interviewSubtype)}`)
      }
      if (g.admissionStage && g.admissionStage !== 'UNKNOWN') {
        lines.push(`- **推免阶段**：${getAdmissionStageLabel(g.admissionStage)}`)
      }
      if (g.degreeType && g.degreeType !== 'UNDECIDED') {
        lines.push(`- **学位类型**：${getDegreeTypeLabel(g.degreeType)}`)
      }
      if (g.major) lines.push(`- **专业**：${g.major}`)
      if (g.researchDirection) lines.push(`- **研究方向**：${g.researchDirection}`)
      if (g.mentorName) lines.push(`- **导师**：${g.mentorName}`)
      if (g.labName) lines.push(`- **实验室 / 课题组**：${g.labName}`)
      lines.push(`- **面试环节**：${d.roundName}`)
      lines.push(`- **复试时间**：${d.interviewTime.replace('T', ' ')}`)
      lines.push(`- **复试结果**：${resultLabel}`)
    }

    lines.push(
      `- **问答总数**：${d.qaCount}`,
      '',
      isGrad ? '## 整场复试总结' : '## 整场面试总结',
      d.summaryNotes || '（暂无）',
      '',
      '## 结构化问答复盘',
      ''
    )

    for (const qa of entry.qas) {
      lines.push(`### Q${qa.sortOrder}. ${qa.isStarred ? '★ ' : ''}[${qa.category}] ${qa.question}`)
      lines.push(`- **掌握状态**：${qa.masteryStatus}`)
      if (qa.answerSummary) lines.push(`- **原始回答要点**：${qa.answerSummary}`)
      if (qa.userNotes) lines.push(`- **个人复盘笔记**：${qa.userNotes}`)
      if (qa.userReference) {
        lines.push(`- **${isGrad ? '参考资料 / 补充要点' : '补充参考 / 代码'}**：`)
        lines.push('```text')
        lines.push(qa.userReference)
        lines.push('```')
      }
      lines.push('')
    }

    const blob = new Blob([lines.join('\n')], { type: 'text/markdown; charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = info.exportFilename
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  },

  async getSummary(id: number): Promise<SmartSummaryView> {
    await delay(90)
    const entry = findEntry(id)
    const d = entry.detail
    if (!entry.smartSummary) {
      return {
        interviewId: d.id,
        status: 'NOT_GENERATED',
        hasContent: false,
        content: null,
        transcriptVersion: d.transcriptVersion,
        sourceTranscriptVersion: null,
        summaryStale: false,
        promptVersion: null,
        manuallyModified: false,
        summaryVersion: 0,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: null,
        updatedAt: null,
      }
    }
    const s = entry.smartSummary
    const stale =
      s.content !== null &&
      s.sourceTranscriptVersion !== null &&
      s.sourceTranscriptVersion !== d.transcriptVersion
    return structuredClone({
      ...s,
      transcriptVersion: d.transcriptVersion,
      summaryStale: stale,
    })
  },

  async generateSummary(
    id: number,
    payload: GenerateSummaryPayload = {}
  ): Promise<GenerateSummaryResponse> {
    await delay(140)
    const entry = findEntry(id)
    const d = entry.detail
    const allowed: AnalysisStatus[] = [
      'READY_FOR_EXTRACT',
      'EXTRACTING',
      'EXTRACT_FAILED',
      'COMPLETED',
    ]
    if (d.transcriptVersion < 1 || !allowed.includes(d.analysisStatus)) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '逐字稿尚未就绪，暂不能生成智能摘要', 409)
    }

    const existing = entry.smartSummary
    if (existing && existing.status === 'GENERATING' && existing.activeJobId !== null) {
      return {
        jobId: existing.activeJobId,
        status: 'GENERATING',
        reused: false,
        alreadyRunning: true,
        summary: null,
      }
    }

    if (
      !payload.forceRegenerate &&
      existing &&
      existing.content !== null &&
      existing.sourceTranscriptVersion === d.transcriptVersion &&
      existing.promptVersion === SUMMARY_PROMPT_VERSION
    ) {
      return {
        jobId: null,
        status: 'READY',
        reused: true,
        alreadyRunning: false,
        summary: structuredClone(existing),
      }
    }

    if (existing && existing.manuallyModified) {
      if (!payload.confirmedOverwrite) {
        throw new ApiError(
          ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED,
          '请确认覆盖已人工修改的智能摘要',
          409
        )
      }
      if (payload.expectedSummaryVersion !== existing.summaryVersion) {
        throw new ApiError(
          ERROR_CODES.CONFLICT_STATE,
          '摘要内容已更新，请刷新查看最新版本后再确认覆盖',
          409
        )
      }
    }

    const jobId = nextJobId++
    const baseVersion = existing?.summaryVersion ?? 0
    entry.smartSummary = {
      interviewId: d.id,
      status: 'GENERATING',
      hasContent: existing?.hasContent ?? false,
      content: existing?.content ?? null,
      transcriptVersion: d.transcriptVersion,
      sourceTranscriptVersion: existing?.sourceTranscriptVersion ?? null,
      summaryStale: existing?.summaryStale ?? false,
      promptVersion: existing?.promptVersion ?? null,
      manuallyModified: existing?.manuallyModified ?? false,
      summaryVersion: baseVersion,
      activeJobId: jobId,
      lastErrorMessage: null,
      generatedAt: existing?.generatedAt ?? null,
      updatedAt: nowIso(),
    }

    const isGrad = d.interviewType === 'GRAD_RECOMMENDATION'
    const isMentor = isGrad && d.gradProfile?.interviewSubtype === 'MENTOR_PRIVATE'
    const firstSeq = entry.segments[0]?.seqId ?? 1
    const midSeq = entry.segments[Math.floor(entry.segments.length / 2)]?.seqId ?? firstSeq
    const lastSeq = entry.segments[entry.segments.length - 1]?.seqId ?? midSeq
    const firstMs = entry.segments[0]?.startMs ?? 0
    const midMs = entry.segments[Math.floor(entry.segments.length / 2)]?.startMs ?? 60000
    const lastEndMs = entry.segments[entry.segments.length - 1]?.endMs ?? 180000

    setTimeout(() => {
      if (!entry.smartSummary || entry.smartSummary.activeJobId !== jobId) return
      const demoContent: SmartSummaryContent = isMentor
        ? {
            overview: `本场导师/课题组单独面试围绕候选人的本科科研项目、核心方法创新与实验细节展开深入交流，双方就课题组研究方向匹配度与后续跟进安排达成共识。`,
            chapters: [
              {
                id: 'ch-1',
                title: '科研背景与论文方法深挖',
                summary: '围绕核心科研工作展开方法动机、实验对比与工程实现追问。',
                startSeqId: firstSeq,
                endSeqId: midSeq,
                startMs: firstMs,
                endMs: midMs,
              },
              {
                id: 'ch-2',
                title: '课题组方向交流与后续跟进',
                summary: '沟通招生名额、学位意向以及组会旁听或材料补充安排。',
                startSeqId: Math.min(midSeq + 1, lastSeq),
                endSeqId: lastSeq,
                startMs: midMs,
                endMs: lastEndMs,
              },
            ],
            topicGroups: [
              { name: '科研深挖', points: ['方法创新点', '消融实验', '工程落地'] },
              { name: '课题组意向', points: ['研究方向契合度', '名额与组会跟进'] },
            ],
            followUps: {
              explicitItems: [
                {
                  id: 'exp-1',
                  text: '按约定跟进导师邮件并提前阅读课题组近期代表论文',
                  startSeqId: lastSeq,
                  endSeqId: lastSeq,
                  startMs: midMs,
                  endMs: lastEndMs,
                },
              ],
              reviewClues: [],
            },
          }
        : isGrad
          ? {
              overview: `本场推免复试围绕考生的科研经历、专业课基础与英语口试展开，多位评审老师就论文方法与核心专业概念进行了接力追问，末尾确认了后续材料提交与导师沟通安排。`,
              chapters: [
                {
                  id: 'ch-1',
                  title: '英文自我介绍与科研项目汇报',
                  summary: '完成英语口试与核心科研论文背景阐述。',
                  startSeqId: firstSeq,
                  endSeqId: midSeq,
                  startMs: firstMs,
                  endMs: midMs,
                },
                {
                  id: 'ch-2',
                  title: '专业课基础追问与师生交流',
                  summary: '交叉考察专业核心概念并沟通后续复试安排。',
                  startSeqId: Math.min(midSeq + 1, lastSeq),
                  endSeqId: lastSeq,
                  startMs: midMs,
                  endMs: lastEndMs,
                },
              ],
              topicGroups: [
                { name: '科研与论文', points: ['实验基线对比', '核心创新点', '消融实验'] },
                { name: '专业课基础', points: ['操作系统', '计算机网络', '数据结构'] },
              ],
              followUps: {
                explicitItems: [
                  {
                    id: 'exp-1',
                    text: '按时向教务老师补发成绩单与论文全文',
                    startSeqId: lastSeq,
                    endSeqId: lastSeq,
                    startMs: midMs,
                    endMs: lastEndMs,
                  },
                ],
                reviewClues: [],
              },
            }
          : {
              overview: `本场面试围绕候选人的核心项目、Java 后端基础及系统架构设计展开，重点考察了并发编程、MySQL、Redis 与异步任务可靠性设计，末尾双方就岗位职责与实习安排进行了交流。`,
              chapters: [
                {
                  id: 'ch-1',
                  title: '自我介绍与项目背景',
                  summary: '介绍教育背景、技术栈与核心个人项目架构。',
                  startSeqId: firstSeq,
                  endSeqId: midSeq,
                  startMs: firstMs,
                  endMs: midMs,
                },
                {
                  id: 'ch-2',
                  title: '技术深挖与岗位交流',
                  summary: '结合项目交叉考察并发、数据库、消息可靠性与团队业务方向。',
                  startSeqId: Math.min(midSeq + 1, lastSeq),
                  endSeqId: lastSeq,
                  startMs: midMs,
                  endMs: lastEndMs,
                },
              ],
              topicGroups: [
                { name: 'Java 基础与并发', points: ['线程池', '锁机制', '并发安全'] },
                { name: '数据库与消息队列', points: ['事务隔离', '间隙锁', '消费幂等'] },
              ],
              followUps: {
                explicitItems: [
                  {
                    id: 'exp-1',
                    text: '确认实习到岗时间及可实习时长',
                    startSeqId: lastSeq,
                    endSeqId: lastSeq,
                    startMs: midMs,
                    endMs: lastEndMs,
                  },
                ],
                reviewClues: [
                  {
                    id: 'clue-1',
                    text: '进一步梳理 MySQL 间隙锁死锁触发条件与加锁顺序',
                    evidence: '追问 RR 隔离级别下交叉插入死锁顺序时回答不够完整',
                    startSeqId: midSeq,
                    endSeqId: midSeq,
                    startMs: midMs,
                    endMs: midMs + 15000,
                  },
                ],
              },
            }

      const ts = nowIso()
      entry.smartSummary = {
        interviewId: d.id,
        status: 'READY',
        hasContent: true,
        content: demoContent,
        transcriptVersion: d.transcriptVersion,
        sourceTranscriptVersion: d.transcriptVersion,
        summaryStale: false,
        promptVersion: SUMMARY_PROMPT_VERSION,
        manuallyModified: false,
        summaryVersion: baseVersion + 1,
        activeJobId: null,
        lastErrorMessage: null,
        generatedAt: ts,
        updatedAt: ts,
      }
    }, 900)

    return {
      jobId,
      status: 'GENERATING',
      reused: false,
      alreadyRunning: false,
      summary: null,
    }
  },

  async updateSummary(id: number, payload: UpdateSummaryPayload): Promise<SmartSummaryView> {
    await delay(100)
    const entry = findEntry(id)
    const s = entry.smartSummary
    if (!s || !s.content) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '尚未生成智能摘要，无法编辑', 409)
    }
    if (s.status === 'GENERATING') {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '智能摘要生成中，暂不支持编辑', 409)
    }
    if (payload.expectedSummaryVersion !== s.summaryVersion) {
      throw new ApiError(ERROR_CODES.CONFLICT_STATE, '摘要版本已过期，请刷新后重试', 409)
    }

    const next = structuredClone(s.content)
    if (payload.overview !== undefined) {
      next.overview = payload.overview.trim()
    }
    if (payload.chapters && payload.chapters.length > 0) {
      for (const edit of payload.chapters) {
        const target = next.chapters.find((c) => c.id === edit.id)
        if (target) {
          target.title = edit.title.trim()
          target.summary = edit.summary.trim()
        }
      }
    }
    if (payload.deletedFollowUpIds && payload.deletedFollowUpIds.length > 0) {
      const del = new Set(payload.deletedFollowUpIds)
      next.followUps.explicitItems = next.followUps.explicitItems.filter((i) => !del.has(i.id))
      next.followUps.reviewClues = next.followUps.reviewClues.filter((i) => !del.has(i.id))
    }

    s.content = next
    s.manuallyModified = true
    s.summaryVersion += 1
    s.updatedAt = nowIso()
    return structuredClone(s)
  },
}
