<template>
  <Teleport to="body">
    <div
      v-if="visible"
      class="fixed inset-0 z-50 bg-[#191C24]/40 backdrop-blur-[3px] flex items-center justify-center p-4"
      @click="handleCancel"
    >
      <div
        role="dialog"
        aria-modal="true"
        :aria-label="title"
        class="pop-in bench-card w-full max-w-[440px] !shadow-2xl overflow-hidden"
        @click.stop
      >
        <div class="px-6 pt-6 pb-4 space-y-3.5">
          <div class="flex items-start justify-between gap-3">
            <div class="flex items-center gap-2.5 min-w-0">
              <span
                v-if="tone === 'danger'"
                class="w-9 h-9 rounded-[10px] bg-[#FDF2F1] border border-[#F2CBC7] text-[#BC3A3A] flex items-center justify-center shrink-0"
              >
                <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
                  <path stroke-linecap="round" stroke-linejoin="round" d="M4 7h16M10 11v6M14 11v6M6 7l1 12a2 2 0 002 2h6a2 2 0 002-2l1-12M9 7V5a1 1 0 011-1h4a1 1 0 011 1v2" />
                </svg>
              </span>
              <span
                v-else-if="tone === 'warning'"
                class="w-9 h-9 rounded-[10px] bg-[#FCF6EC] border border-[#F0D9B5] text-[#B86B14] flex items-center justify-center shrink-0"
              >
                <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
                  <path stroke-linecap="round" stroke-linejoin="round" d="M12 9v4m0 4h.01M10.29 3.86L1.82 18a2 2 0 001.71 3h16.94a2 2 0 001.71-3L13.71 3.86a2 2 0 00-3.42 0z" />
                </svg>
              </span>
              <div class="min-w-0">
                <h3 class="m-0 text-[15.5px] font-bold text-[#191C24] leading-snug">{{ title }}</h3>
                <div v-if="subtitle" class="text-[11.5px] text-[#868B97] mt-0.5">{{ subtitle }}</div>
              </div>
            </div>
            <button
              type="button"
              :disabled="loading"
              class="w-7 h-7 rounded-[8px] hover:bg-[#F1EFE9] text-[#868B97] hover:text-[#191C24] flex items-center justify-center cursor-pointer disabled:opacity-40"
              @click="handleCancel"
            >
              <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
                <path stroke-linecap="round" d="M6 18L18 6M6 6l12 12" />
              </svg>
            </button>
          </div>

          <div
            v-if="items && items.length > 0"
            class="recessed-well px-3.5 py-2.5 space-y-1.5 text-xs text-[#343844]"
          >
            <div v-for="(item, idx) in items" :key="idx" class="truncate font-medium">
              · {{ item }}
            </div>
            <div v-if="extraCount && extraCount > 0" class="text-[#868B97]">
              …等共 {{ items.length + extraCount }} 项
            </div>
          </div>

          <div
            v-if="notice"
            class="rounded-[10px] px-3.5 py-2.5 text-[12px] leading-relaxed"
            :class="
              tone === 'danger'
                ? 'bg-[#FDF5F4] border border-[#F0D0CC] text-[#9A2D2D]'
                : 'bg-[#FCF6EC] border border-[#F0D9B5] text-[#8F530F]'
            "
          >
            {{ notice }}
          </div>

          <slot />
        </div>

        <div class="px-6 py-3.5 border-t border-[#EFECE4] bg-[#FAF9F6] flex items-center justify-end gap-2.5">
          <button
            type="button"
            :disabled="loading"
            class="btn-tactile-ghost px-4 py-1.5 text-xs font-semibold cursor-pointer disabled:opacity-50"
            @click="handleCancel"
          >
            {{ cancelText || '取消' }}
          </button>
          <button
            type="button"
            :disabled="loading"
            class="px-4 py-1.5 text-xs font-semibold transition cursor-pointer disabled:opacity-60"
            :class="
              tone === 'danger'
                ? 'rounded-[10px] bg-[#BC3A3A] hover:bg-[#A63131] text-white border border-[#992B2B] shadow-sm'
                : 'btn-tactile-accent'
            "
            @click="$emit('confirm')"
          >
            {{ loading ? (loadingText || '处理中...') : (confirmText || '确认') }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue'

const props = withDefaults(
  defineProps<{
    visible: boolean
    title: string
    subtitle?: string
    items?: string[]
    extraCount?: number
    notice?: string
    tone?: 'danger' | 'warning' | 'accent'
    confirmText?: string
    cancelText?: string
    loading?: boolean
    loadingText?: string
  }>(),
  {
    tone: 'danger',
    loading: false,
  }
)

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
  (e: 'confirm'): void
  (e: 'cancel'): void
}>()

function handleCancel() {
  if (props.loading) return
  emit('update:visible', false)
  emit('cancel')
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && props.visible && !props.loading) {
    handleCancel()
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
})

onUnmounted(() => {
  window.removeEventListener('keydown', onKeydown)
})
</script>
