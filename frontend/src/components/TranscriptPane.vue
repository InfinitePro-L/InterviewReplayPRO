<template>
  <section class="bench-card flex h-full flex-col overflow-hidden">
    <!-- Top Header -->
    <div class="shrink-0 px-5 py-3.5 border-b border-[#EFECE4] bg-[#FAF9F6] flex flex-wrap items-center justify-between gap-2">
      <div class="flex items-baseline gap-2">
        <span class="text-xs font-bold text-[#191C24]">逐字稿</span>
        <span class="mono text-[11px] text-[#868B97]">
          {{ activeSegments.length }} 句 · v{{ transcriptVersion }}
        </span>
      </div>

      <div class="flex items-center gap-2">
        <template v-if="!editMode">
          <div class="flex items-center gap-1">
            <div class="relative">
              <span class="absolute left-2.5 top-1/2 -translate-y-1/2 text-[#9A9EA8] pointer-events-none">
                <svg class="w-3 h-3" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
                  <circle cx="11" cy="11" r="7" />
                  <path stroke-linecap="round" d="M20 20l-3.5-3.5" />
                </svg>
              </span>
              <input
                v-model="searchKeyword"
                type="text"
                placeholder="搜索..."
                class="w-28 focus:w-40 transition-all h-7 rounded-[8px] bg-white border border-[#E5E2DA] pl-7 pr-2 text-xs text-[#191C24] placeholder-[#A2A6B0] focus:outline-none focus:border-[#3849B8]"
              />
            </div>
            <template v-if="searchMatches.length > 0">
              <span class="mono text-[11px] text-[#868B97] pl-1">
                {{ activeMatchIdx + 1 }}/{{ searchMatches.length }}
              </span>
              <button
                type="button"
                class="w-5 h-5 rounded hover:bg-[#EFECE5] text-xs text-[#5E6370] cursor-pointer"
                @click="jumpMatch(-1)"
              >
                ↑
              </button>
              <button
                type="button"
                class="w-5 h-5 rounded hover:bg-[#EFECE5] text-xs text-[#5E6370] cursor-pointer"
                @click="jumpMatch(1)"
              >
                ↓
              </button>
            </template>
          </div>
          <button
            type="button"
            :disabled="segments.length === 0 || disabledEdit"
            class="btn-tactile-ghost disabled:opacity-50 px-2.5 py-1 text-[11px] font-medium cursor-pointer"
            @click="enterEditMode"
          >
            编辑精校
          </button>
        </template>

        <template v-else>
          <button
            v-if="undoStack.length > 0"
            type="button"
            class="btn-tactile-ghost px-2.5 py-1 text-[11px] font-medium cursor-pointer"
            @click="undoLastAction"
          >
            撤销 ({{ undoStack.length }})
          </button>
          <button
            type="button"
            :disabled="saving"
            class="btn-tactile-ghost px-2.5 py-1 text-[11px] font-medium cursor-pointer"
            @click="cancelEditMode"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="saving"
            class="btn-tactile-accent px-3 py-1 text-[11px] font-semibold cursor-pointer disabled:opacity-60"
            @click="confirmSave"
          >
            {{ saving ? '保存中...' : '确认保存' }}
          </button>
        </template>
      </div>
    </div>

    <!-- Failure Banner -->
    <div
      v-if="isFailed && lastErrorMessage && !editMode"
      class="shrink-0 bg-[#FDF4F3] border-b border-[#F0CFCB] px-5 py-2.5 flex flex-wrap items-center justify-between gap-2 text-[11.5px] text-[#9E2E2E]"
    >
      <span class="min-w-0 flex-1 leading-snug">{{ lastErrorMessage }}</span>
      <div class="flex items-center gap-1.5 shrink-0">
        <button
          type="button"
          :disabled="actionLoading"
          class="rounded-[7px] bg-[#BC3A3A] hover:bg-[#A63131] text-white px-2.5 py-1 text-[11px] font-semibold cursor-pointer disabled:opacity-60"
          @click="$emit('retry')"
        >
          断点重试
        </button>
        <button
          v-if="isProofreadFailed"
          type="button"
          :disabled="actionLoading"
          class="rounded-[7px] bg-white border border-[#E6C1BC] px-2.5 py-1 text-[11px] text-[#9E2E2E] hover:bg-[#FFF9F8] cursor-pointer"
          @click="$emit('skip-proofread')"
        >
          跳过校对
        </button>
      </div>
    </div>

    <!-- Stale Banner (QA version outdated) -->
    <div
      v-if="transcriptStale && !editMode"
      class="shrink-0 bg-[#FCF6EC] border-b border-[#F0D9B5] px-5 py-2 flex flex-wrap items-center justify-between gap-2 text-[11.5px] text-[#8F530F]"
    >
      <span>逐字稿已更新（v{{ transcriptVersion }}），右侧问答基于 v{{ qaSourceVersion }}</span>
      <button
        type="button"
        class="rounded-[7px] bg-white border border-[#E5C18A] px-2.5 py-0.5 text-[11px] font-semibold text-[#9A570E] hover:bg-[#FEF8EE] cursor-pointer"
        @click="$emit('request-reextract')"
      >
        重新提取问答
      </button>
    </div>

    <!-- Edit Mode: Speaker Mapping & Hidden Toggle -->
    <div
      v-if="editMode"
      class="shrink-0 bg-[#F4F6FD] border-b border-[#DCE2F9] px-5 py-3 space-y-2 text-xs"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <span class="font-semibold text-[#2A3791]">说话人映射 & 逐句精校</span>
        <div class="flex items-center gap-3 text-[11px] text-[#4C58A6]">
          <span>已改 {{ dirtySeqCount }} 句 · 底层保留原稿</span>
          <label
            v-if="draftHiddenCount > 0"
            class="inline-flex items-center gap-1 cursor-pointer select-none font-medium"
          >
            <input v-model="showHiddenInEdit" type="checkbox" class="accent-[#3849B8] cursor-pointer" />
            <span>已删/合并 ({{ draftHiddenCount }})</span>
          </label>
        </div>
      </div>

      <div class="flex flex-wrap gap-2">
        <div
          v-for="spk in distinctSpeakerIds"
          :key="spk"
          class="inline-flex items-center gap-1.5 rounded-[8px] bg-white border border-[#D4DCFA] px-2 py-1"
        >
          <span class="mono text-[11px] text-[#868B97]">#{{ spk }}</span>
          <input
            v-model="draftMapping[spk]"
            type="text"
            placeholder="角色名"
            class="w-16 text-xs font-medium text-[#191C24] focus:outline-none bg-transparent"
          />
          <div class="flex items-center gap-1 pl-1 border-l border-[#EFECE4]">
            <button
              v-for="role in sceneMeta.speakerQuickRoles"
              :key="role"
              type="button"
              class="rounded px-1.5 py-0.5 text-[10px] bg-[#F3F1EB] text-[#5E6370] hover:bg-[#EEF1FC] hover:text-[#3849B8] transition cursor-pointer"
              @click="draftMapping[spk] = role"
            >
              {{ role }}
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- Segment List -->
    <div ref="scrollContainerRef" class="flex-1 overflow-y-auto px-4 py-4 space-y-2">
      <!-- Empty State -->
      <div v-if="activeSegments.length === 0 && !editMode" class="py-14 px-4 text-center space-y-3">
        <div class="text-xs text-[#868B97]">
          {{
            !hasAudio
              ? '本场尚未上传录音，补传后自动转码、转写并 AI 校对。'
              : isFailed
                ? '当前阶段解析失败，请查看上方提示重试。'
                : disabledEdit
                  ? '录音解析中，完成后逐字稿将自动展示在此处。'
                  : '暂无逐字稿句子。'
          }}
        </div>
        <button
          v-if="!hasAudio"
          type="button"
          class="btn-tactile-accent inline-flex items-center gap-1.5 px-3.5 py-1.5 text-xs font-semibold cursor-pointer"
          @click="$emit('request-upload-audio')"
        >
          <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" d="M12 16V4m0 0l-4 4m4-4l4 4M4 16v2a2 2 0 002 2h12a2 2 0 002-2v-2" />
          </svg>
          <span>补传面试录音</span>
        </button>
      </div>

      <!-- Read Mode (Quiet click-to-seek) -->
      <template v-else-if="!editMode">
        <div
          v-for="seg in activeSegments"
          :key="seg.seqId"
          :ref="(el) => setRowRef(seg.seqId, el as HTMLElement | null)"
          class="group rounded-[12px] border px-3.5 py-2.5 cursor-pointer transition"
          :class="getSegmentRowClass(seg)"
          style="content-visibility: auto; contain-intrinsic-size: 74px"
          @click="$emit('seek', seg.startMs)"
        >
          <div class="flex items-start gap-3">
            <span
              class="shrink-0 w-10 pt-0.5 mono text-[11px]"
              :class="isPlayingSegment(seg) ? 'text-[#D44A2E] font-semibold' : 'text-[#868B97]'"
            >
              {{ formatMs(seg.startMs) }}
            </span>
            <div class="min-w-0 flex-1 space-y-0.5">
              <div class="flex items-center gap-2">
                <span
                  class="text-xs font-semibold"
                  :class="isInterviewer(seg.speakerId) ? 'text-[#3849B8]' : 'text-[#191C24]'"
                >
                  {{ resolveSpeakerName(seg.speakerId, speakerMapping) }}
                </span>
                <span class="mono text-[10px] text-[#B0B4BE]">#{{ seg.seqId }}</span>
                <span
                  v-if="seg.editSource === 'MANUAL'"
                  class="text-[10px] font-medium text-[#1F7A5C]"
                >
                  · 人工修订
                </span>
              </div>
              <p
                class="m-0 text-[13.5px] leading-[1.75] text-[#282C36] whitespace-pre-wrap"
                v-html="highlightText(seg.editedText)"
              />
            </div>
          </div>
        </div>
      </template>

      <!-- Edit Mode -->
      <template v-else>
        <div
          v-for="row in visibleDraftSegments"
          :key="row.seqId"
          class="group rounded-[12px] border p-3 space-y-2 transition"
          :class="
            row.status === 'ACTIVE'
              ? 'bg-[#FAF9F6] border-[#E5E2DA] hover:border-[#CFCBC0]'
              : 'bg-[#F2F1EC]/70 border-dashed border-[#CFCBC0] opacity-75'
          "
          style="content-visibility: auto; contain-intrinsic-size: 112px"
        >
          <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
            <div class="flex items-center gap-2">
              <span class="mono text-[11px] text-[#868B97]">
                #{{ row.seqId }} · {{ formatMs(row.startMs) }}
              </span>
              <select
                v-if="row.status === 'ACTIVE'"
                v-model="row.speakerId"
                class="h-6 rounded-[7px] bg-white border border-[#E5E2DA] px-1.5 text-[11px] font-medium text-[#191C24] focus:outline-none focus:border-[#3849B8]"
              >
                <option v-for="spk in distinctSpeakerIds" :key="spk" :value="spk">
                  #{{ spk }} ({{ draftMapping[spk] || '未映射' }})
                </option>
              </select>
              <span
                v-else-if="row.status === 'MERGED'"
                class="rounded bg-[#EEF1FC] px-1.5 py-0.5 text-[10.5px] font-medium text-[#3849B8]"
              >
                已合并至 #{{ row.mergedIntoSeqId }}
              </span>
              <span
                v-else
                class="rounded bg-[#FDF2F1] px-1.5 py-0.5 text-[10.5px] font-medium text-[#BC3A3A]"
              >
                已删除
              </span>
            </div>

            <div class="flex items-center gap-1.5">
              <button
                type="button"
                class="px-1.5 py-0.5 text-[11px] font-medium text-[#C53F24] hover:underline cursor-pointer"
                @click="$emit('seek', row.startMs)"
              >
                ▶ 试听
              </button>

              <template v-if="row.status === 'ACTIVE'">
                <button
                  v-if="findPrevActiveRow(row.seqId)"
                  type="button"
                  class="opacity-0 group-hover:opacity-100 focus:opacity-100 rounded-[6px] bg-[#EEF1FC] border border-[#D4DCFA] px-2 py-0.5 text-[10.5px] font-medium text-[#3849B8] transition cursor-pointer"
                  title="合并到上一条有效句（支持顶部一键撤销）"
                  @click="mergeIntoPrevious(row)"
                >
                  合并到上句
                </button>
                <button
                  type="button"
                  class="opacity-0 group-hover:opacity-100 focus:opacity-100 rounded-[6px] bg-white border border-[#F0D0CC] px-2 py-0.5 text-[10.5px] font-medium text-[#BC3A3A] hover:bg-[#FDF4F3] transition cursor-pointer"
                  @click="requestDeleteRow(row)"
                >
                  删除本句
                </button>
              </template>

              <button
                v-else
                type="button"
                class="rounded-[6px] bg-[#EAF6F4] border border-[#C1E5DF] px-2 py-0.5 text-[10.5px] font-medium text-[#1B7A6E] cursor-pointer"
                @click="restoreRow(row)"
              >
                恢复原句
              </button>
            </div>
          </div>

          <textarea
            v-if="row.status === 'ACTIVE'"
            v-model="row.editedText"
            rows="2"
            class="bench-input !text-[13px] !leading-[1.65] resize-y"
          />
          <p v-else class="m-0 text-xs text-[#868B97] line-through whitespace-pre-wrap">
            {{ row.rawText || row.editedText }}
          </p>
        </div>
      </template>
    </div>

    <ConfirmModal
      v-model:visible="deleteRowModalVisible"
      :title="`隐藏第 #${pendingDeleteRow?.seqId ?? ''} 句？`"
      subtitle="删除后该句将从展示与 AI 问答提取中隐藏"
      notice="底层仍完整保留原始底稿，在保存前可随时撤销或勾选「已删/合并」恢复原句。"
      tone="danger"
      confirm-text="确认隐藏本句"
      @confirm="executeDeleteRow"
    />
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import ConfirmModal from '@/components/ConfirmModal.vue'
import type {
  GradInterviewSubtype,
  InterviewType,
  SegmentStatus,
  TranscriptSegment,
  TranscriptSegmentUpdate,
  UpdateTranscriptPayload,
} from '@/types/interview'
import { formatMs, getSceneMeta, isInterviewerName, resolveSpeakerName } from '@/utils/format'

interface DraftRow {
  seqId: number
  startMs: number
  speakerId: string
  rawText: string
  editedText: string
  status: SegmentStatus
  mergedIntoSeqId: number | null
}

interface UndoEntry {
  label: string
  snapshots: Array<{
    seqId: number
    editedText: string
    status: SegmentStatus
    mergedIntoSeqId: number | null
  }>
}

const props = defineProps<{
  segments: TranscriptSegment[]
  speakerMapping: Record<string, string>
  interviewType?: InterviewType
  gradSubtype?: GradInterviewSubtype | null
  hasAudio?: boolean
  lastErrorMessage?: string | null
  isFailed?: boolean
  isProofreadFailed?: boolean
  actionLoading?: boolean
  transcriptVersion: number
  qaSourceVersion: number | null
  transcriptStale: boolean
  currentAudioMs: number
  highlightRange: { startSeqId: number; endSeqId: number } | null
  disabledEdit?: boolean
  saving?: boolean
}>()

const emit = defineEmits<{
  (e: 'seek', ms: number): void
  (e: 'save', payload: UpdateTranscriptPayload): void
  (e: 'request-reextract'): void
  (e: 'retry'): void
  (e: 'skip-proofread'): void
  (e: 'request-upload-audio'): void
}>()

const scrollContainerRef = ref<HTMLElement | null>(null)
const rowRefs = new Map<number, HTMLElement>()
const searchKeyword = ref('')
const activeMatchIdx = ref(0)

const editMode = ref(false)
const showHiddenInEdit = ref(false)
const draftMapping = reactive<Record<string, string>>({})
const draftSegments = ref<DraftRow[]>([])
const undoStack = ref<UndoEntry[]>([])

const deleteRowModalVisible = ref(false)
const pendingDeleteRow = ref<DraftRow | null>(null)

function setRowRef(seqId: number, el: HTMLElement | null) {
  if (el) rowRefs.set(seqId, el)
  else rowRefs.delete(seqId)
}

const activeSegments = computed(() =>
  props.segments.filter((s) => (s.status || 'ACTIVE') === 'ACTIVE')
)

const distinctSpeakerIds = computed(() => {
  const set = new Set<string>(Object.keys(props.speakerMapping || {}))
  for (const seg of props.segments) {
    set.add(seg.speakerId)
    set.add(seg.rawSpeakerId)
  }
  return Array.from(set).sort()
})

const searchMatches = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  if (!kw) return []
  return activeSegments.value
    .filter((s) => s.editedText.toLowerCase().includes(kw))
    .map((s) => s.seqId)
})

watch(searchKeyword, () => {
  activeMatchIdx.value = 0
  if (searchMatches.value.length > 0) {
    scrollToSeq(searchMatches.value[0])
  }
})

function jumpMatch(delta: number) {
  if (searchMatches.value.length === 0) return
  activeMatchIdx.value =
    (activeMatchIdx.value + delta + searchMatches.value.length) % searchMatches.value.length
  scrollToSeq(searchMatches.value[activeMatchIdx.value])
}

function scrollToSeq(seqId: number) {
  const el = rowRefs.get(seqId)
  if (el) {
    el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }
}

function isPlayingSegment(seg: TranscriptSegment): boolean {
  return props.currentAudioMs >= seg.startMs && props.currentAudioMs <= seg.endMs
}

function isHighlightedByQa(seg: TranscriptSegment): boolean {
  if (!props.highlightRange) return false
  return seg.seqId >= props.highlightRange.startSeqId && seg.seqId <= props.highlightRange.endSeqId
}

function getSegmentRowClass(seg: TranscriptSegment): string {
  if (isPlayingSegment(seg)) {
    return 'bg-[#FDF6F4] border-[#D44A2E]/35 shadow-sm'
  }
  if (isHighlightedByQa(seg)) {
    return 'bg-[#F5F7FE] border-[#D4DCFA]'
  }
  return 'border-transparent hover:bg-[#FAF9F6]'
}

const sceneMeta = computed(() => getSceneMeta(props.interviewType, props.gradSubtype))

function isInterviewer(speakerId: string): boolean {
  return isInterviewerName(resolveSpeakerName(speakerId, props.speakerMapping))
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function highlightText(text: string): string {
  const safe = escapeHtml(text)
  const kw = searchKeyword.value.trim()
  if (!kw) return safe
  const escapedKw = kw.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return safe.replace(new RegExp(`(${escapedKw})`, 'gi'), '<mark class="hl">$1</mark>')
}

function enterEditMode() {
  Object.keys(draftMapping).forEach((k) => delete draftMapping[k])
  for (const spk of distinctSpeakerIds.value) {
    draftMapping[spk] = props.speakerMapping[spk] || ''
  }
  draftSegments.value = props.segments.map((s) => ({
    seqId: s.seqId,
    startMs: s.startMs,
    speakerId: s.speakerId,
    rawText: s.rawText ?? s.editedText,
    editedText: s.editedText,
    status: s.status || 'ACTIVE',
    mergedIntoSeqId: s.mergedIntoSeqId ?? null,
  }))
  undoStack.value = []
  showHiddenInEdit.value = false
  editMode.value = true
}

function cancelEditMode() {
  undoStack.value = []
  editMode.value = false
}

const draftHiddenCount = computed(
  () => draftSegments.value.filter((r) => r.status !== 'ACTIVE').length
)

const visibleDraftSegments = computed(() =>
  showHiddenInEdit.value
    ? draftSegments.value
    : draftSegments.value.filter((r) => r.status === 'ACTIVE')
)

function findPrevActiveRow(seqId: number): DraftRow | null {
  let prev: DraftRow | null = null
  for (const r of draftSegments.value) {
    if (r.seqId === seqId) return prev
    if (r.status === 'ACTIVE') prev = r
  }
  return null
}

function pushUndo(label: string, rows: DraftRow[]) {
  undoStack.value.push({
    label,
    snapshots: rows.map((r) => ({
      seqId: r.seqId,
      editedText: r.editedText,
      status: r.status,
      mergedIntoSeqId: r.mergedIntoSeqId,
    })),
  })
}

function undoLastAction() {
  const entry = undoStack.value.pop()
  if (!entry) return
  const draftMap = new Map<number, DraftRow>()
  for (const r of draftSegments.value) {
    draftMap.set(r.seqId, r)
  }
  for (const snap of entry.snapshots) {
    const row = draftMap.get(snap.seqId)
    if (row) {
      row.editedText = snap.editedText
      row.status = snap.status
      row.mergedIntoSeqId = snap.mergedIntoSeqId
    }
  }
  ElMessage.info(`已撤销：${entry.label}`)
}

function mergeIntoPrevious(row: DraftRow) {
  const target = findPrevActiveRow(row.seqId)
  if (!target) return

  const affectedChildren = draftSegments.value.filter(
    (child) => child.status === 'MERGED' && child.mergedIntoSeqId === row.seqId
  )
  pushUndo(`合并 #${row.seqId} 到 #${target.seqId}`, [target, row, ...affectedChildren])

  const appendText = row.editedText.trim()
  if (appendText) {
    const base = target.editedText.trimEnd()
    target.editedText = base ? `${base}${appendText}` : appendText
  }
  row.status = 'MERGED'
  row.mergedIntoSeqId = target.seqId
  for (const child of affectedChildren) {
    child.mergedIntoSeqId = target.seqId
  }
  ElMessage.success(`已合并 #${row.seqId} 到 #${target.seqId}`)
}

function requestDeleteRow(row: DraftRow) {
  pendingDeleteRow.value = row
  deleteRowModalVisible.value = true
}

function executeDeleteRow() {
  const row = pendingDeleteRow.value
  if (!row) return
  pushUndo(`删除 #${row.seqId}`, [row])
  row.status = 'DELETED'
  row.mergedIntoSeqId = null
  deleteRowModalVisible.value = false
  pendingDeleteRow.value = null
  ElMessage.success(`已隐藏 #${row.seqId}（保留底稿，可随时撤销）`)
}

function restoreRow(row: DraftRow) {
  pushUndo(`恢复 #${row.seqId}`, [row])
  row.status = 'ACTIVE'
  row.mergedIntoSeqId = null
  row.editedText = row.rawText
}

const segmentBySeqMap = computed(() => {
  const map = new Map<number, TranscriptSegment>()
  for (const seg of props.segments) {
    map.set(seg.seqId, seg)
  }
  return map
})

function isRowDirty(row: DraftRow, orig: TranscriptSegment): boolean {
  const origStatus = orig.status || 'ACTIVE'
  const origMerged = orig.mergedIntoSeqId ?? null
  return (
    orig.speakerId !== row.speakerId ||
    orig.editedText !== row.editedText ||
    origStatus !== row.status ||
    origMerged !== row.mergedIntoSeqId
  )
}

const dirtySeqCount = computed(() => {
  if (!editMode.value) return 0
  const map = segmentBySeqMap.value
  let count = 0
  for (const row of draftSegments.value) {
    const orig = map.get(row.seqId)
    if (orig && isRowDirty(row, orig)) count++
  }
  return count
})

function confirmSave() {
  const cleanedMapping: Record<string, string> = {}
  for (const [k, v] of Object.entries(draftMapping)) {
    if (v && v.trim()) cleanedMapping[k] = v.trim()
  }

  const map = segmentBySeqMap.value
  const updates: TranscriptSegmentUpdate[] = []
  for (const row of draftSegments.value) {
    const orig = map.get(row.seqId)
    if (!orig) continue
    if (isRowDirty(row, orig)) {
      updates.push({
        seqId: row.seqId,
        speakerId: row.speakerId,
        editedText: row.editedText,
        status: row.status,
        mergedIntoSeqId: row.mergedIntoSeqId,
      })
    }
  }

  const mappingChanged =
    JSON.stringify(cleanedMapping) !== JSON.stringify(props.speakerMapping || {})
  if (!mappingChanged && updates.length === 0) {
    ElMessage.info('未检测到任何修改')
    editMode.value = false
    return
  }

  emit('save', {
    speakerMapping: cleanedMapping,
    updates,
  })
  undoStack.value = []
  editMode.value = false
}

defineExpose({
  scrollToSeq,
})
</script>
