import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/http'
import QaCard from '@/components/QaCard.vue'
import InterviewDetailView from '@/views/InterviewDetailView.vue'
import { ERROR_CODES, type InterviewDetail, type QaItem } from '@/types/interview'

const apiMocks = vi.hoisted(() => ({
  getInterview: vi.fn(),
  getAnalysisStatus: vi.fn(),
  getTranscript: vi.fn(),
  listQas: vi.fn(),
  getSummary: vi.fn(),
  retryJob: vi.fn(),
  extractQa: vi.fn(),
  createQa: vi.fn(),
  updateQa: vi.fn(),
  deleteQa: vi.fn(),
  deleteInterview: vi.fn(),
  generateSummary: vi.fn(),
  updateSummary: vi.fn(),
  updateTranscript: vi.fn(),
  skipProofread: vi.fn(),
  exportMarkdown: vi.fn(),
  updateInterview: vi.fn(),
  uploadAudio: vi.fn(),
  getAudioUrl: vi.fn(),
}))

const routeState = vi.hoisted(() => ({
  query: {} as Record<string, string>,
}))

const routerMocks = vi.hoisted(() => ({
  replace: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api/interviews', () => ({
  interviewApi: apiMocks,
  isDemoMode: () => false,
}))

vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => routerMocks,
  onBeforeRouteLeave: () => {},
}))

vi.mock('element-plus/es/components/message/index', () => ({
  ElMessage: {
    success: vi.fn(),
    warning: vi.fn(),
    error: vi.fn(),
  },
}))

function makeDetail(id: number, overrides: Partial<InterviewDetail> = {}): InterviewDetail {
  return {
    id,
    interviewType: 'TECH_JOB',
    expectedSpeakerCount: 2,
    speakerMapping: {},
    company: `公司-${id}`,
    position: '后端开发',
    roundName: '一面',
    interviewTime: '2026-12-20T10:00:00',
    resultStatus: 'PENDING',
    analysisStatus: 'EXTRACT_FAILED',
    hasAudio: true,
    audioDurationMs: 60_000,
    audioFileSize: 1024,
    transcriptVersion: 2,
    qaSourceVersion: 1,
    transcriptStale: true,
    qaCount: 1,
    qaManuallyModified: true,
    summaryNotes: '',
    lastErrorMessage: '提取失败',
    createdAt: '2026-12-20T10:00:00',
    updatedAt: '2026-12-20T10:00:00',
    jobProfile: {
      company: `公司-${id}`,
      department: null,
      position: '后端开发',
      jobDirection: null,
      workLocation: null,
      recruitmentType: 'CAMPUS',
    },
    gradProfile: null,
    ...overrides,
  }
}

function makeQa(id = 1): QaItem {
  return {
    id,
    sortOrder: 1,
    category: '项目深挖',
    question: '如何设计高并发缓存？',
    answerSummary: '互斥锁 + 逻辑过期',
    startSeqId: 1,
    endSeqId: 2,
    startMs: 0,
    endMs: 5000,
    userNotes: '原笔记',
    userReference: '',
    isStarred: false,
    masteryStatus: 'TODO',
    source: 'AI',
    updatedAt: '2026-12-20T10:00:00',
  }
}

describe('QA readonly lock and cross-archive overwrite guard (C-10)', () => {
  beforeEach(() => {
    routeState.query = {}
    routerMocks.replace.mockReset()
    routerMocks.push.mockReset()
    Object.values(apiMocks).forEach((fn) => fn.mockReset())

    apiMocks.getInterview.mockImplementation(async (id: number) => makeDetail(id))
    apiMocks.getAnalysisStatus.mockImplementation(async (id: number) => ({
      interviewId: id,
      analysisStatus: 'EXTRACT_FAILED',
      lastErrorMessage: '提取失败',
      qaCount: 1,
      transcriptVersion: 2,
      qaSourceVersion: 1,
      transcriptStale: true,
      latestJob: null,
    }))
    apiMocks.getTranscript.mockResolvedValue({
      speakerMapping: {},
      transcriptVersion: 2,
      qaSourceVersion: 1,
      transcriptStale: true,
      segments: [],
    })
    apiMocks.listQas.mockResolvedValue({
      items: [makeQa(1)],
      qaCount: 1,
      qaManuallyModified: true,
    })
    apiMocks.getSummary.mockResolvedValue({
      interviewId: 1,
      status: 'NOT_GENERATED',
      hasContent: false,
      content: null,
      transcriptVersion: 2,
      sourceTranscriptVersion: null,
      summaryStale: false,
      promptVersion: null,
      manuallyModified: false,
      summaryVersion: 0,
      activeJobId: null,
      lastErrorMessage: null,
      generatedAt: null,
      updatedAt: null,
    })
  })

  it('closes archive A overwrite confirm modal on switching to archive B and never calls extractQa(B, true)', async () => {
    apiMocks.retryJob.mockRejectedValueOnce(
      new ApiError(ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED, '需要确认覆盖', 409)
    )

    const wrapper = mount(InterviewDetailView, {
      props: { id: 100 },
      global: {
        stubs: {
          Teleport: true,
          ElSkeleton: true,
          AudioPlayerBar: true,
          TranscriptPane: {
            name: 'TranscriptPane',
            template: '<button data-test="trigger-retry" @click="$emit(\'retry\')">断点重试</button>',
          },
          SmartSummaryPane: true,
          QaFormDialog: true,
        },
      },
    })
    await flushPromises()

    // Trigger retry on archive 100 -> 40902 opens overwrite confirm modal
    const retryBtn = wrapper.find('[data-test="trigger-retry"]')
    expect(retryBtn.exists()).toBe(true)
    await retryBtn.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('重新提取结构化问答？')
    expect(apiMocks.extractQa).not.toHaveBeenCalled()

    // Switch reused component from archive 100 -> archive 200
    await wrapper.setProps({ id: 200 })
    await flushPromises()

    // Modal from archive 100 MUST be closed and archive 200 must never receive extractQa(200, true)
    expect(wrapper.text()).not.toContain('确认覆盖并重新提取')
    expect(apiMocks.extractQa).not.toHaveBeenCalled()

    wrapper.unmount()
  })

  it('opens overwrite modal on ?confirmOverwriteQa=1 without auto-submitting and preserves ?demo query', async () => {
    routeState.query = { confirmOverwriteQa: '1', demo: '1' }

    const wrapper = mount(InterviewDetailView, {
      props: { id: 100 },
      global: {
        stubs: {
          Teleport: true,
          ElSkeleton: true,
          AudioPlayerBar: true,
          TranscriptPane: true,
          SmartSummaryPane: true,
          QaFormDialog: true,
        },
      },
    })
    await flushPromises()

    expect(routerMocks.replace).toHaveBeenCalledWith({ query: { demo: '1' } })
    expect(wrapper.text()).toContain('重新提取结构化问答？')
    expect(apiMocks.extractQa).not.toHaveBeenCalled()

    wrapper.unmount()
  })

  it('preserves inline note draft in QaCard when save-notes callback reports failure and disables actions when readonly', async () => {
    const qa = makeQa(5)
    const wrapper = mount(QaCard, {
      props: { qa, readonly: false },
    })

    // Enter inline editing
    const editNotesBtn = wrapper.findAll('button').find((b) => b.text().includes('编辑笔记'))
    await editNotesBtn!.trigger('click')

    const textareas = wrapper.findAll('textarea')
    await textareas[0].setValue('未保存的新复盘草稿')

    const saveBtn = wrapper.findAll('button').find((b) => b.text().includes('保存笔记'))
    await saveBtn!.trigger('click')

    const emitted = wrapper.emitted('save-notes')
    expect(emitted).toHaveLength(1)
    const done = emitted![0][2] as (succeeded: boolean) => void
    done(false)
    await flushPromises()

    // Editor stays open with user's draft preserved on failure
    expect((wrapper.findAll('textarea')[0].element as HTMLTextAreaElement).value).toBe(
      '未保存的新复盘草稿'
    )

    // When readonly turns true during EXTRACTING, write actions are disabled
    await wrapper.setProps({ readonly: true })
    const deleteBtn = wrapper.findAll('button').find((b) => b.text() === '删除')
    expect((deleteBtn!.element as HTMLButtonElement).disabled).toBe(true)

    wrapper.unmount()
  })
})
