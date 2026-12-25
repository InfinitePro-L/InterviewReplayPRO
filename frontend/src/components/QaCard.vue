<template>
  <article
    class="recessed-well !bg-[#FAF9F6]/85 p-5 space-y-3 transition"
    :class="active ? '!border-[#3849B8]/40 !bg-white shadow-sm' : 'hover:!border-[#CFCBC0]'"
  >
    <!-- Top Meta & Actions -->
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex flex-wrap items-center gap-2 text-xs">
        <span class="mono font-bold text-[#868B97]">
          Q{{ String(qa.sortOrder).padStart(2, '0') }}
        </span>
        <span class="rounded-[6px] bg-white border border-[#E5E2DA] px-2 py-0.5 text-[11px] font-medium text-[#343844]">
          {{ qa.category }}
        </span>

        <button
          v-if="qa.startMs !== null"
          type="button"
          class="inline-flex items-center gap-1 rounded-[6px] bg-[#FDF2EF] border border-[#F3CCC2] px-2 py-0.5 mono text-[11px] font-medium text-[#C53F24] hover:bg-[#FCE6E0] transition cursor-pointer"
          title="点击跳转对应录音时间点并定位逐字稿"
          @click="$emit('jump', qa)"
        >
          <span>▶ {{ formatMs(qa.startMs) }}</span>
          <span v-if="qa.startSeqId !== null" class="opacity-70">
            (#{{ qa.startSeqId }}<template v-if="qa.endSeqId && qa.endSeqId !== qa.startSeqId">-{{ qa.endSeqId }}</template>)
          </span>
        </button>

        <span
          v-else-if="qa.source === 'MANUAL'"
          class="text-[11px] text-[#868B97]"
        >
          手动补充
        </span>
      </div>

      <div class="flex items-center gap-2.5">
        <button
          type="button"
          :disabled="readonly"
          :title="readonly ? '问答正在提取中，暂不支持编辑' : undefined"
          class="text-[11px] font-medium text-[#5E6370] hover:text-[#3849B8] cursor-pointer disabled:opacity-45 disabled:cursor-not-allowed"
          @click="toggleInlineEdit"
        >
          {{ inlineEditing ? '收起笔记' : '编辑笔记' }}
        </button>
        <button
          type="button"
          :disabled="readonly"
          :title="readonly ? '问答正在提取中，暂不支持编辑' : undefined"
          class="text-[11px] text-[#5E6370] hover:text-[#3849B8] cursor-pointer disabled:opacity-45 disabled:cursor-not-allowed"
          @click="!readonly && $emit('edit', qa)"
        >
          编辑问答
        </button>
        <button
          type="button"
          :disabled="readonly"
          :title="readonly ? '问答正在提取中，暂不支持编辑' : undefined"
          class="text-[11px] text-[#9A9EA8] hover:text-[#BC3A3A] cursor-pointer disabled:opacity-45 disabled:cursor-not-allowed"
          @click="!readonly && $emit('delete', qa)"
        >
          删除
        </button>
        <button
          type="button"
          :disabled="readonly"
          class="cursor-pointer flex items-center disabled:opacity-45 disabled:cursor-not-allowed"
          :title="readonly ? '问答正在提取中，暂不支持编辑' : (qa.isStarred ? '取消标星' : '标星重点复盘')"
          @click="!readonly && $emit('toggle-star', qa)"
        >
          <svg
            v-if="qa.isStarred"
            class="w-3.5 h-3.5 text-[#D48A1E] fill-current"
            viewBox="0 0 24 24"
          >
            <path d="M12 2l2.9 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l7.1-1.01L12 2z" />
          </svg>
          <svg
            v-else
            class="w-3.5 h-3.5 text-[#CEC9BE] hover:text-[#D48A1E]"
            fill="none"
            stroke="currentColor"
            stroke-width="1.7"
            viewBox="0 0 24 24"
          >
            <path stroke-linejoin="round" d="M12 2l2.9 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l7.1-1.01L12 2z" />
          </svg>
        </button>
        <button
          type="button"
          :disabled="readonly"
          :title="readonly ? '问答正在提取中，暂不支持编辑' : '点击切换掌握状态'"
          class="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[11px] font-medium cursor-pointer transition disabled:opacity-50 disabled:cursor-not-allowed"
          :style="{
            background: masteryMeta.bg,
            color: masteryMeta.fg,
            borderColor: masteryMeta.bd,
          }"
          @click="!readonly && $emit('change-mastery', qa, masteryMeta.next)"
        >
          <span class="w-1.5 h-1.5 rounded-full" :style="{ background: masteryMeta.dot }"></span>
          {{ masteryMeta.label }}
        </button>
      </div>
    </div>

    <!-- Question -->
    <h3 class="m-0 text-[15.5px] font-bold tracking-[-0.015em] text-[#191C24] leading-snug">
      {{ qa.question }}
    </h3>

    <!-- Answer Summary -->
    <div
      v-if="qa.answerSummary"
      class="rounded-[10px] bg-white border border-[#EAE7DF] px-3.5 py-2.5 text-xs leading-relaxed text-[#4F5461]"
    >
      <span class="font-semibold text-[#868B97] mr-1.5">当时回答</span>
      <span class="whitespace-pre-wrap">{{ qa.answerSummary }}</span>
    </div>

    <!-- Inline Notes Editor -->
    <div v-if="inlineEditing" class="space-y-2.5 pt-2 border-t border-dashed border-[#DFDBD1]">
      <div>
        <label class="block text-[11px] font-semibold text-[#3849B8] mb-1">复盘笔记</label>
        <textarea
          v-model="draftNotes"
          rows="2"
          :disabled="readonly || inlineSaving"
          class="bench-input !text-xs disabled:opacity-60"
          placeholder="记录回答不足、追问反思或下次改进方向..."
        />
      </div>
      <div>
        <label class="block text-[11px] text-[#5E6370] mb-1">补充参考思路 / 代码 / 论文要点</label>
        <textarea
          v-model="draftReference"
          rows="2"
          :disabled="readonly || inlineSaving"
          class="bench-input !text-xs mono disabled:opacity-60"
          placeholder="选填"
        />
      </div>
      <div class="flex justify-end gap-2">
        <button
          type="button"
          :disabled="inlineSaving"
          class="btn-tactile-ghost px-3 py-1 text-[11px] cursor-pointer disabled:opacity-50"
          @click="inlineEditing = false"
        >
          取消
        </button>
        <button
          type="button"
          :disabled="readonly || inlineSaving"
          class="btn-tactile-accent px-3 py-1 text-[11px] font-semibold cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
          @click="saveInlineNotes"
        >
          {{ inlineSaving ? '保存中...' : '保存笔记' }}
        </button>
      </div>
    </div>

    <!-- Read-only Notes & Reference -->
    <template v-else>
      <div v-if="qa.userNotes" class="text-[13px] leading-relaxed text-[#191C24]">
        <span class="text-xs font-semibold text-[#3849B8] mr-1.5">复盘笔记</span>
        <span class="whitespace-pre-wrap">{{ qa.userNotes }}</span>
      </div>

      <div
        v-if="qa.userReference"
        class="rounded-[10px] bg-[#F1EFE9] border border-[#E3DFD6] px-3.5 py-2 text-xs text-[#343844] mono overflow-x-auto"
      >
        <pre class="m-0 whitespace-pre-wrap">{{ qa.userReference }}</pre>
      </div>
    </template>
  </article>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import type { MasteryStatus, QaItem } from '@/types/interview'
import { formatMs, MASTERY_STATUS_META } from '@/utils/format'

const props = defineProps<{
  qa: QaItem
  active?: boolean
  readonly?: boolean
}>()

const emit = defineEmits<{
  (e: 'jump', qa: QaItem): void
  (e: 'toggle-star', qa: QaItem): void
  (e: 'change-mastery', qa: QaItem, status: MasteryStatus): void
  (
    e: 'save-notes',
    qa: QaItem,
    payload: { userNotes: string; userReference: string },
    done: (succeeded: boolean) => void
  ): void
  (e: 'edit', qa: QaItem): void
  (e: 'delete', qa: QaItem): void
}>()

const masteryMeta = computed(() => MASTERY_STATUS_META[props.qa.masteryStatus])

const inlineEditing = ref(false)
const inlineSaving = ref(false)
const draftNotes = ref('')
const draftReference = ref('')

function toggleInlineEdit() {
  if (props.readonly) return
  if (inlineEditing.value) {
    inlineEditing.value = false
    return
  }
  draftNotes.value = props.qa.userNotes || ''
  draftReference.value = props.qa.userReference || ''
  inlineEditing.value = true
}

function saveInlineNotes() {
  if (props.readonly || inlineSaving.value) return
  inlineSaving.value = true
  emit(
    'save-notes',
    props.qa,
    {
      userNotes: draftNotes.value.trim(),
      userReference: draftReference.value.trim(),
    },
    (succeeded: boolean) => {
      inlineSaving.value = false
      if (succeeded) {
        inlineEditing.value = false
      }
    }
  )
}
</script>
