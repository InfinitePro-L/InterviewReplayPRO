<template>
  <div class="flex min-h-0 flex-1 flex-col overflow-hidden">
    <div class="flex-1 overflow-y-auto p-6 space-y-5">
      <!-- Generating Notice -->
      <div
        v-if="isGenerating"
        class="rounded-[12px] bg-[#F4F6FD] border border-[#D4DCFA] px-4 py-2.5 text-xs text-[#2A3791] flex items-center gap-2"
      >
        <span class="w-2 h-2 rounded-full bg-[#3849B8] animate-pulse shrink-0"></span>
        <span>
          {{
            summary?.hasContent
              ? '正在重新生成智能摘要，旧摘要当前为只读预览态（失败时将完整保留旧内容）'
              : '正在基于逐字稿生成智能摘要，可自由切换查看逐字稿或问答复盘...'
          }}
        </span>
      </div>

      <!-- Independent Summary Stale Banner -->
      <div
        v-if="!isGenerating && summary?.hasContent && summary.summaryStale"
        class="rounded-[12px] bg-[#FCF6EC] border border-[#F0D9B5] px-4 py-2.5 flex flex-wrap items-center justify-between gap-2 text-xs text-[#8F530F]"
      >
        <span>
          逐字稿已更新至 v{{ summary.transcriptVersion }}，当前摘要基于 v{{ summary.sourceTranscriptVersion }} 生成，建议按需刷新。
        </span>
        <button
          v-if="canGenerate"
          type="button"
          :disabled="generating"
          class="rounded-[7px] bg-white border border-[#E5C18A] px-2.5 py-1 text-[11px] font-semibold text-[#9A570E] hover:bg-[#FEF8EE] cursor-pointer disabled:opacity-60"
          @click="emit('generate', { forceRegenerate: true, isRetry: false })"
        >
          重新生成摘要
        </button>
      </div>

      <!-- Failure Notice -->
      <div
        v-if="summary?.status === 'FAILED'"
        class="rounded-[12px] bg-[#FDF4F3] border border-[#F0CFCB] px-4 py-2.5 flex flex-wrap items-center justify-between gap-2 text-xs text-[#9E2E2E]"
      >
        <span class="min-w-0 flex-1">
          智能摘要生成失败：{{ summary.lastErrorMessage || '请稍后重试' }}
        </span>
        <button
          v-if="canGenerate"
          type="button"
          :disabled="generating"
          class="rounded-[7px] bg-[#BC3A3A] text-white px-2.5 py-1 text-[11px] font-semibold hover:bg-[#A63131] cursor-pointer disabled:opacity-60"
          @click="emit('generate', { forceRegenerate: true, isRetry: true })"
        >
          重试生成
        </button>
      </div>

      <!-- First-time Generating Skeleton -->
      <div v-if="isGenerating && !summary?.hasContent" class="recessed-well p-6">
        <el-skeleton :rows="6" animated />
      </div>

      <!-- Empty State -->
      <div
        v-else-if="!summary?.hasContent"
        class="recessed-well p-10 text-center space-y-3 max-w-md mx-auto mt-4"
      >
        <div class="text-sm font-semibold text-[#191C24]">
          {{ canGenerate ? '尚未生成智能摘要' : '逐字稿尚未就绪' }}
        </div>
        <p class="m-0 text-xs leading-relaxed text-[#5E6370]">
          {{
            canGenerate
              ? '一键生成整场概览、章节时间线、核心议题与后续跟进线索，与结构化问答独立解耦。'
              : '完成录音转写与 AI 预校对后，即可独立触发智能摘要生成。'
          }}
        </p>
        <button
          v-if="canGenerate"
          type="button"
          :disabled="generating"
          class="btn-tactile-accent px-4 py-2 text-xs font-semibold cursor-pointer disabled:opacity-60"
          @click="emit('generate', { forceRegenerate: false, isRetry: false })"
        >
          {{ generating ? '提交中...' : '生成智能摘要' }}
        </button>
      </div>

      <!-- Summary Content -->
      <template v-else-if="content">
        <!-- Top Meta Row -->
        <div
          v-if="!summary.summaryStale"
          class="flex flex-wrap items-center justify-between gap-2 text-xs"
        >
          <div class="flex flex-wrap items-center gap-2 text-[#868B97]">
            <span>
              {{ sceneLabel }} · 基于逐字稿 v{{ summary.sourceTranscriptVersion ?? summary.transcriptVersion }} 生成
            </span>
            <span
              v-if="summary.manuallyModified"
              class="rounded-[6px] bg-[#FCF6EC] border border-[#F0D9B5] px-1.5 py-0.5 text-[10.5px] font-medium text-[#9A570E]"
            >
              已人工修订
            </span>
          </div>
          <button
            v-if="canGenerate"
            type="button"
            :disabled="generating || isGenerating"
            class="btn-tactile-ghost px-2.5 py-1 text-[11.5px] font-medium text-[#3849B8] cursor-pointer disabled:opacity-50"
            @click="emit('generate', { forceRegenerate: true, isRetry: false })"
          >
            重新生成摘要
          </button>
        </div>

        <!-- Overview -->
        <section class="recessed-well p-5 space-y-2.5">
          <div class="flex items-center justify-between gap-2">
            <div class="text-xs font-bold text-[#3849B8]">整场概览</div>
            <button
              v-if="!editingOverview"
              type="button"
              :disabled="isReadOnly"
              class="text-[11px] font-medium text-[#5E6370] hover:text-[#3849B8] cursor-pointer disabled:opacity-40"
              @click="startEditOverview"
            >
              编辑
            </button>
          </div>

          <div v-if="editingOverview" class="space-y-2">
            <textarea
              v-model="overviewDraft"
              rows="4"
              maxlength="1000"
              class="bench-input !text-[13px]"
            />
            <div class="flex justify-end gap-2">
              <button
                type="button"
                class="btn-tactile-ghost px-3 py-1 text-[11px] cursor-pointer"
                @click="editingOverview = false"
              >
                取消
              </button>
              <button
                type="button"
                :disabled="saving"
                class="btn-tactile-accent px-3 py-1 text-[11px] font-semibold cursor-pointer"
                @click="saveOverview"
              >
                保存概览
              </button>
            </div>
          </div>
          <p v-else class="m-0 text-[13.5px] leading-[1.78] text-[#282C36] whitespace-pre-wrap">
            {{ content.overview }}
          </p>
        </section>

        <!-- Topic Groups -->
        <section v-if="content.topicGroups.length > 0" class="space-y-2.5">
          <div class="text-xs font-bold text-[#191C24]">核心议题</div>
          <div class="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <div
              v-for="(g, idx) in content.topicGroups"
              :key="`${g.name}-${idx}`"
              class="recessed-well p-3.5 space-y-2"
            >
              <div class="text-xs font-semibold text-[#343844]">{{ g.name }}</div>
              <div class="flex flex-wrap gap-1.5">
                <span
                  v-for="(pt, pIdx) in g.points"
                  :key="`${pt}-${pIdx}`"
                  class="rounded-[6px] bg-white border border-[#E5E2DA] px-2 py-0.5 text-[11px] text-[#4F5461]"
                >
                  {{ pt }}
                </span>
              </div>
            </div>
          </div>
        </section>

        <!-- Chapter Timeline -->
        <section v-if="content.chapters.length > 0" class="space-y-3">
          <div class="flex items-baseline gap-2">
            <span class="text-xs font-bold text-[#191C24]">章节时间线</span>
            <span class="text-[11px] text-[#868B97]">点击时间戳回听原声并定位逐字稿</span>
          </div>
          <div class="relative pl-5 space-y-3">
            <div class="absolute left-[6px] top-2 bottom-2 w-px border-l border-dashed border-[#CFCBC0]"></div>
            <div v-for="ch in content.chapters" :key="ch.id" class="relative">
              <span class="absolute -left-[19px] top-3 w-2.5 h-2.5 rounded-full bg-white border-2 border-[#D44A2E]"></span>
              <div class="recessed-well p-3.5 space-y-1.5 hover:!border-[#CFCBC0] transition">
                <div class="flex items-center justify-between gap-2">
                  <button
                    type="button"
                    class="mono text-[11px] font-semibold text-[#C53F24] hover:underline cursor-pointer"
                    @click="
                      emit('jump-anchor', {
                        startMs: ch.startMs,
                        startSeqId: ch.startSeqId,
                        endSeqId: ch.endSeqId,
                      })
                    "
                  >
                    ▶ {{ formatRange(ch.startMs, ch.endMs) }}
                  </button>
                  <button
                    v-if="editingChapterId !== ch.id"
                    type="button"
                    :disabled="isReadOnly"
                    class="text-[11px] text-[#868B97] hover:text-[#3849B8] cursor-pointer disabled:opacity-40"
                    @click="startEditChapter(ch)"
                  >
                    编辑
                  </button>
                </div>

                <div v-if="editingChapterId === ch.id" class="space-y-2 pt-1">
                  <input
                    v-model="chapterDraft.title"
                    maxlength="128"
                    class="bench-input !h-8 !text-xs"
                    placeholder="章节标题"
                  />
                  <textarea
                    v-model="chapterDraft.summary"
                    rows="2"
                    maxlength="500"
                    class="bench-input !text-xs"
                    placeholder="章节简介"
                  />
                  <div class="flex justify-end gap-2">
                    <button
                      type="button"
                      class="btn-tactile-ghost px-2.5 py-1 text-[11px] cursor-pointer"
                      @click="editingChapterId = null"
                    >
                      取消
                    </button>
                    <button
                      type="button"
                      :disabled="saving"
                      class="btn-tactile-accent px-2.5 py-1 text-[11px] font-semibold cursor-pointer"
                      @click="saveChapter(ch.id)"
                    >
                      保存章节
                    </button>
                  </div>
                </div>
                <template v-else>
                  <div class="text-sm font-bold text-[#191C24]">{{ ch.title }}</div>
                  <p class="m-0 text-xs text-[#5E6370] leading-relaxed">{{ ch.summary }}</p>
                </template>
              </div>
            </div>
          </div>
        </section>

        <!-- Follow-ups & Review Clues -->
        <section
          v-if="
            content.followUps.explicitItems.length > 0 ||
            content.followUps.reviewClues.length > 0
          "
          class="space-y-2.5"
        >
          <div class="text-xs font-bold text-[#191C24]">后续跟进与复习线索</div>
          <div class="space-y-2">
            <div
              v-for="item in content.followUps.explicitItems"
              :key="item.id"
              class="recessed-well p-3.5 flex items-start justify-between gap-3 text-xs"
            >
              <div class="text-[#191C24] leading-relaxed min-w-0 flex-1">
                <span class="font-semibold text-[#1B7A6E] mr-1.5">明确待办</span>
                <span>{{ item.text }}</span>
              </div>
              <div class="flex items-center gap-2 shrink-0">
                <button
                  v-if="item.startSeqId !== null"
                  type="button"
                  class="mono text-[11px] font-medium text-[#C53F24] hover:underline cursor-pointer"
                  @click="
                    emit('jump-anchor', {
                      startMs: item.startMs,
                      startSeqId: item.startSeqId,
                      endSeqId: item.endSeqId ?? item.startSeqId,
                    })
                  "
                >
                  ▶ {{ formatMs(item.startMs) }}
                </button>
                <button
                  type="button"
                  :disabled="isReadOnly || saving"
                  title="删除此条"
                  class="text-[#9A9EA8] hover:text-[#BC3A3A] cursor-pointer disabled:opacity-40"
                  @click="deleteFollowUp(item.id)"
                >
                  ×
                </button>
              </div>
            </div>

            <div
              v-for="clue in content.followUps.reviewClues"
              :key="clue.id"
              class="recessed-well p-3.5 flex items-start justify-between gap-3 text-xs"
            >
              <div class="space-y-0.5 min-w-0 flex-1">
                <div class="text-[#191C24] leading-relaxed">
                  <span class="font-semibold text-[#B55E22] mr-1.5">复盘线索</span>
                  <span>{{ clue.text }}</span>
                </div>
                <div v-if="clue.evidence" class="text-[#7D828F]">依据：{{ clue.evidence }}</div>
              </div>
              <div class="flex items-center gap-2 shrink-0">
                <button
                  v-if="clue.startSeqId !== null"
                  type="button"
                  class="mono text-[11px] font-medium text-[#C53F24] hover:underline cursor-pointer"
                  @click="
                    emit('jump-anchor', {
                      startMs: clue.startMs,
                      startSeqId: clue.startSeqId,
                      endSeqId: clue.endSeqId ?? clue.startSeqId,
                    })
                  "
                >
                  ▶ {{ formatMs(clue.startMs) }}
                </button>
                <button
                  type="button"
                  :disabled="isReadOnly || saving"
                  title="删除此条"
                  class="text-[#9A9EA8] hover:text-[#BC3A3A] cursor-pointer disabled:opacity-40"
                  @click="deleteFollowUp(clue.id)"
                >
                  ×
                </button>
              </div>
            </div>
          </div>
        </section>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import type {
  SmartSummaryView,
  SummaryChapter,
  UpdateSummaryPayload,
} from '@/types/interview'
import { formatMs } from '@/utils/format'

const props = defineProps<{
  summary: SmartSummaryView | null
  sceneLabel: string
  canGenerate: boolean
  generating: boolean
  saving: boolean
}>()

const emit = defineEmits<{
  (e: 'generate', options: { forceRegenerate: boolean; isRetry: boolean }): void
  (e: 'update', payload: UpdateSummaryPayload): void
  (
    e: 'jump-anchor',
    anchor: { startMs: number | null; startSeqId: number; endSeqId: number }
  ): void
}>()

const content = computed(() => props.summary?.content ?? null)
const isGenerating = computed(() => props.summary?.status === 'GENERATING')
const isReadOnly = computed(() => isGenerating.value || !props.summary?.hasContent)

const editingOverview = ref(false)
const overviewDraft = ref('')

const editingChapterId = ref<string | null>(null)
const chapterDraft = reactive({
  title: '',
  summary: '',
})

watch(isGenerating, (val) => {
  if (val) {
    editingOverview.value = false
    editingChapterId.value = null
  }
})

function formatRange(startMs: number | null, endMs: number | null): string {
  if (startMs === null) return ''
  if (endMs !== null && endMs >= startMs) {
    return `${formatMs(startMs)} – ${formatMs(endMs)}`
  }
  return formatMs(startMs)
}

function startEditOverview() {
  if (!content.value || isReadOnly.value) return
  overviewDraft.value = content.value.overview
  editingOverview.value = true
}

function saveOverview() {
  if (!props.summary) return
  const trimmed = overviewDraft.value.trim()
  if (!trimmed) {
    ElMessage.warning('面试总结不能为空')
    return
  }
  emit('update', {
    expectedSummaryVersion: props.summary.summaryVersion,
    overview: trimmed,
  })
  editingOverview.value = false
}

function startEditChapter(ch: SummaryChapter) {
  if (isReadOnly.value) return
  editingChapterId.value = ch.id
  chapterDraft.title = ch.title
  chapterDraft.summary = ch.summary
}

function saveChapter(chapterId: string) {
  if (!props.summary) return
  const title = chapterDraft.title.trim()
  const summary = chapterDraft.summary.trim()
  if (!title || !summary) {
    ElMessage.warning('章节标题和简介不能为空')
    return
  }
  emit('update', {
    expectedSummaryVersion: props.summary.summaryVersion,
    chapters: [{ id: chapterId, title, summary }],
  })
  editingChapterId.value = null
}

function deleteFollowUp(id: string) {
  if (!props.summary || isReadOnly.value) return
  emit('update', {
    expectedSummaryVersion: props.summary.summaryVersion,
    deletedFollowUpIds: [id],
  })
}
</script>
