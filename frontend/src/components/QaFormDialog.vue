<template>
  <Teleport to="body">
    <div
      v-if="visible"
      class="fixed inset-0 z-50 bg-[#191C24]/40 backdrop-blur-[3px] flex items-center justify-center p-4"
      @click="handleClose"
    >
      <div
        class="pop-in bench-card w-full max-w-[560px] !shadow-2xl flex flex-col max-h-[88vh]"
        @click.stop
      >
        <div class="shrink-0 px-6 pt-5 pb-3.5 border-b border-[#EFECE4] bg-[#FAF9F6] flex items-center justify-between">
          <h3 class="m-0 text-[15.5px] font-bold text-[#191C24]">
            {{ editingQa ? '编辑问答记录' : '手动新增问答' }}
          </h3>
          <button
            type="button"
            class="w-7 h-7 rounded-[8px] hover:bg-[#EFECE5] text-[#5E6370] hover:text-[#191C24] flex items-center justify-center cursor-pointer"
            @click="handleClose"
          >
            <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
              <path stroke-linecap="round" d="M6 18L18 6M6 6l12 12" />
            </svg>
          </button>
        </div>

        <div class="flex-1 overflow-y-auto px-6 py-4 space-y-4 text-xs">
          <div class="grid grid-cols-2 gap-3.5">
            <div>
              <label class="block font-semibold text-[#343844] mb-1">
                环节分类 <span class="text-[#BC3A3A]">*</span>
              </label>
              <select v-model="form.category" class="bench-input">
                <option v-for="cat in categoryOptions" :key="cat" :value="cat">
                  {{ cat }}
                </option>
              </select>
            </div>
            <div>
              <label class="block text-[#5E6370] mb-1">掌握状态</label>
              <select v-model="form.masteryStatus" class="bench-input">
                <option value="TODO">待复盘</option>
                <option value="ORGANIZED">已整理</option>
                <option value="MASTERED">已掌握</option>
              </select>
            </div>
          </div>

          <div>
            <label class="block font-semibold text-[#343844] mb-1">
              面试问题 <span class="text-[#BC3A3A]">*</span>
            </label>
            <input
              v-model="form.question"
              maxlength="512"
              class="bench-input"
              :class="{ err: questionError }"
              placeholder="输入提炼后的面试官提问"
              @input="questionError = false"
            />
            <div v-if="questionError" class="mt-1 text-[11px] text-[#BC3A3A]">请输入面试问题</div>
          </div>

          <div>
            <label class="block text-[#5E6370] mb-1">原始回答要点</label>
            <textarea
              v-model="form.answerSummary"
              rows="2"
              class="bench-input"
              placeholder="概括当时回答的核心内容"
            />
          </div>

          <div v-if="!editingQa" class="grid grid-cols-2 gap-3.5">
            <div>
              <label class="block text-[#5E6370] mb-1">关联起始句序号（可选）</label>
              <input
                v-model.number="form.startSeqId"
                type="number"
                min="1"
                class="bench-input mono"
                placeholder="如：3"
              />
            </div>
            <div>
              <label class="block text-[#5E6370] mb-1">关联结束句序号（可选）</label>
              <input
                v-model.number="form.endSeqId"
                type="number"
                min="1"
                class="bench-input mono"
                placeholder="如：4"
              />
            </div>
          </div>

          <div>
            <label class="block text-[#5E6370] mb-1">个人复盘笔记</label>
            <textarea
              v-model="form.userNotes"
              rows="2"
              class="bench-input"
              placeholder="记录复盘结论、薄弱点与改进方向"
            />
          </div>

          <div>
            <label class="block text-[#5E6370] mb-1">{{ sceneMeta.referenceLabel }}</label>
            <textarea
              v-model="form.userReference"
              rows="2"
              class="bench-input mono"
              :placeholder="sceneMeta.referencePlaceholder"
            />
          </div>

          <label class="inline-flex items-center gap-2 text-[#343844] cursor-pointer select-none">
            <input v-model="form.isStarred" type="checkbox" class="accent-[#3849B8] cursor-pointer" />
            <span>标星为重点复盘题目</span>
          </label>
        </div>

        <div class="shrink-0 px-6 py-3.5 border-t border-[#EFECE4] bg-[#FAF9F6] flex items-center justify-end gap-2.5">
          <button
            type="button"
            :disabled="saving"
            class="btn-tactile-ghost px-4 py-1.5 text-xs font-medium cursor-pointer"
            @click="handleClose"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="saving || readonly"
            :title="readonly ? '问答正在提取中，暂不支持编辑' : undefined"
            class="btn-tactile-accent px-4 py-1.5 text-xs font-semibold cursor-pointer disabled:opacity-60 disabled:cursor-not-allowed"
            @click="handleSubmit"
          >
            {{ saving ? '保存中...' : '保存' }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import type {
  CreateQaPayload,
  GradInterviewSubtype,
  InterviewType,
  MasteryStatus,
  QaCategory,
  QaItem,
  UpdateQaPayload,
} from '@/types/interview'
import { getSceneMeta } from '@/utils/format'

const props = defineProps<{
  visible: boolean
  editingQa: QaItem | null
  interviewType?: InterviewType
  gradSubtype?: GradInterviewSubtype | null
  saving?: boolean
  readonly?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
  (e: 'create', payload: CreateQaPayload): void
  (e: 'update', qaId: number, payload: UpdateQaPayload): void
}>()

const sceneMeta = computed(() => getSceneMeta(props.interviewType, props.gradSubtype))
const categoryOptions = computed<QaCategory[]>(() => {
  const base = [...sceneMeta.value.categories]
  if (props.editingQa && !base.includes(props.editingQa.category)) {
    base.unshift(props.editingQa.category)
  }
  return base
})

const questionError = ref(false)

const form = reactive({
  category: '基础知识' as QaCategory,
  question: '',
  answerSummary: '',
  startSeqId: undefined as number | undefined,
  endSeqId: undefined as number | undefined,
  userNotes: '',
  userReference: '',
  masteryStatus: 'TODO' as MasteryStatus,
  isStarred: false,
})

watch(
  () => [props.visible, props.editingQa] as const,
  ([vis, qa]) => {
    if (!vis) return
    questionError.value = false
    if (qa) {
      form.category = qa.category
      form.question = qa.question
      form.answerSummary = qa.answerSummary || ''
      form.startSeqId = qa.startSeqId ?? undefined
      form.endSeqId = qa.endSeqId ?? undefined
      form.userNotes = qa.userNotes || ''
      form.userReference = qa.userReference || ''
      form.masteryStatus = qa.masteryStatus
      form.isStarred = qa.isStarred
    } else {
      form.category = sceneMeta.value.defaultQaCategory
      form.question = ''
      form.answerSummary = ''
      form.startSeqId = undefined
      form.endSeqId = undefined
      form.userNotes = ''
      form.userReference = ''
      form.masteryStatus = 'TODO'
      form.isStarred = false
    }
  }
)

function handleClose() {
  if (props.saving) return
  emit('update:visible', false)
}

function handleSubmit() {
  if (props.saving || props.readonly) return
  const q = form.question.trim()
  if (!q) {
    questionError.value = true
    return
  }

  if (props.editingQa) {
    emit('update', props.editingQa.id, {
      category: form.category,
      question: q,
      answerSummary: form.answerSummary.trim(),
      userNotes: form.userNotes.trim(),
      userReference: form.userReference.trim(),
      masteryStatus: form.masteryStatus,
      isStarred: form.isStarred,
    })
  } else {
    emit('create', {
      category: form.category,
      question: q,
      answerSummary: form.answerSummary.trim() || undefined,
      startSeqId: form.startSeqId && form.startSeqId > 0 ? form.startSeqId : null,
      endSeqId: form.endSeqId && form.endSeqId > 0 ? form.endSeqId : null,
      userNotes: form.userNotes.trim() || undefined,
      userReference: form.userReference.trim() || undefined,
      masteryStatus: form.masteryStatus,
      isStarred: form.isStarred,
    })
  }
}
</script>
