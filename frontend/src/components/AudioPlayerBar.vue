<template>
  <div class="fixed bottom-4 left-1/2 -translate-x-1/2 z-30 w-[calc(100%-2.5rem)] max-w-[880px]">
    <audio
      ref="audioRef"
      preload="metadata"
      @timeupdate="handleTimeUpdate"
      @loadedmetadata="handleLoadedMetadata"
      @play="isPlaying = true"
      @pause="isPlaying = false"
      @ended="isPlaying = false"
      @error="handleAudioError"
    />

    <div class="audio-deck px-4 py-2.5 flex items-center gap-4">
      <template v-if="!hasAudio">
        <div class="flex w-full items-center justify-between gap-3 text-xs text-[#5E6370]">
          <span>当前场次尚未上传录音，补传后即可在此进行音文联动回听。</span>
          <button
            type="button"
            class="btn-tactile-accent px-3 py-1 text-[11px] font-semibold cursor-pointer shrink-0"
            @click="$emit('request-upload')"
          >
            补传录音
          </button>
        </div>
      </template>

      <template v-else>
        <!-- Recessed Transport Controls -->
        <div class="recessed-tray !rounded-full p-1 flex items-center gap-1 shrink-0">
          <button
            type="button"
            title="后退 5 秒 (←)"
            :disabled="renewing"
            class="w-7 h-7 rounded-full hover:bg-white mono text-[10px] font-semibold text-[#6E6A63] transition cursor-pointer disabled:opacity-40"
            @click="skipSeconds(-5)"
          >
            -5
          </button>

          <button
            type="button"
            :disabled="renewing"
            :title="isPlaying ? '暂停 (Space)' : '播放 (Space)'"
            class="btn-tactile-rec w-8 h-8 flex items-center justify-center cursor-pointer disabled:opacity-60"
            @click="togglePlay"
          >
            <svg v-if="isPlaying" class="w-3.5 h-3.5 fill-current" viewBox="0 0 24 24">
              <path d="M6 5h4v14H6V5zm8 0h4v14h-4V5z" />
            </svg>
            <svg v-else class="w-3.5 h-3.5 fill-current" viewBox="0 0 24 24">
              <path d="M8 5.14v14l11-7-11-7z" />
            </svg>
          </button>

          <button
            type="button"
            title="前进 5 秒 (→)"
            :disabled="renewing"
            class="w-7 h-7 rounded-full hover:bg-white mono text-[10px] font-semibold text-[#6E6A63] transition cursor-pointer disabled:opacity-40"
            @click="skipSeconds(5)"
          >
            +5
          </button>
        </div>

        <!-- Interactive Timeline with Anchor Markers -->
        <div class="flex-1 min-w-0 flex items-center gap-3">
          <span class="w-11 text-right mono text-xs font-semibold text-[#191C24]">
            {{ formatMs(currentMs) }}
          </span>
          <div
            ref="timelineRef"
            class="relative flex-1 h-7 flex items-center cursor-pointer select-none"
            @click="handleTimelineClick"
          >
            <div class="w-full h-1.5 rounded-full bg-[#EFECE5] shadow-inner overflow-hidden">
              <div
                class="h-full bg-[#191C24] rounded-full transition-[width] duration-100"
                :style="{ width: `${progressPercent}%` }"
              ></div>
            </div>

            <div
              v-for="(m, idx) in normalizedMarkers"
              :key="idx"
              class="tick-dot absolute top-1/2 -translate-y-1/2 -translate-x-1/2 z-10"
              :style="{ left: `${m.leftPercent}%` }"
              @click.stop="handleMarkerClick(m)"
            >
              <div class="w-2.5 h-2.5 rounded-full bg-[#D44A2E] ring-2 ring-white shadow-sm"></div>
              <div class="tick-tip absolute bottom-5 left-1/2 w-56 rounded-[12px] bg-[#191C24] text-white px-3 py-2 text-[11px] shadow-xl">
                <div class="mono text-[#F2A492] mb-0.5">{{ formatMs(m.ms) }} · {{ m.sub }}</div>
                <div class="line-clamp-2">{{ m.label }}</div>
              </div>
            </div>

            <div
              class="absolute top-1/2 -translate-y-1/2 -translate-x-1/2 w-3.5 h-3.5 rounded-full bg-[#191C24] ring-2 ring-white shadow pointer-events-none"
              :style="{ left: `${progressPercent}%` }"
            ></div>
          </div>
          <span class="w-11 mono text-xs text-[#8C887F]">
            {{ formatMs(effectiveDurationMs) }}
          </span>
        </div>

        <!-- Speed Tray -->
        <div class="recessed-tray !rounded-full p-0.5 hidden sm:flex items-center gap-0.5 shrink-0">
          <button
            v-for="rate in PLAYBACK_RATES"
            :key="rate"
            type="button"
            class="px-2 py-1 rounded-full mono text-[11px] transition cursor-pointer"
            :class="
              playbackRate === rate
                ? 'bg-white text-[#1A1918] font-semibold shadow-sm'
                : 'text-[#6E6A63] hover:text-[#1A1918]'
            "
            @click="setPlaybackRate(rate)"
          >
            {{ rate }}x
          </button>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { interviewApi } from '@/api/interviews'
import { formatMs } from '@/utils/format'

export interface AudioDeckMarker {
  ms: number
  label: string
  sub: string
  startSeqId: number | null
  endSeqId: number | null
}

const PLAYBACK_RATES = [1.0, 1.25, 1.5, 2.0] as const

const props = withDefaults(
  defineProps<{
    interviewId: number
    hasAudio: boolean
    durationMs: number | null
    markers?: AudioDeckMarker[]
  }>(),
  {
    markers: () => [],
  }
)

const emit = defineEmits<{
  (e: 'time-update', ms: number): void
  (e: 'jump-marker', marker: AudioDeckMarker): void
  (e: 'request-upload'): void
}>()

const audioRef = ref<HTMLAudioElement | null>(null)
const timelineRef = ref<HTMLElement | null>(null)
const audioUrl = ref<string | null>(null)
const expiresAtMs = ref<number>(0)
const isPlaying = ref(false)
const renewing = ref(false)
const playbackRate = ref<number>(1.0)

const currentMs = ref(0)
const loadedDurationMs = ref(0)

let pendingSeekSec: number | null = null
let pendingAutoPlay = false
let consecutiveErrorCount = 0
let lastProgressBaselineMs = 0
let audioRequestSeq = 0
let unmounted = false

const effectiveDurationMs = computed(() => {
  if (loadedDurationMs.value > 0) return loadedDurationMs.value
  return props.durationMs || 0
})

const progressPercent = computed(() => {
  if (effectiveDurationMs.value <= 0) return 0
  return Math.min(100, Math.max(0, (currentMs.value / effectiveDurationMs.value) * 100))
})

const normalizedMarkers = computed(() => {
  const maxMs = effectiveDurationMs.value
  if (maxMs <= 0 || !props.markers.length) return []
  return props.markers.map((m) => ({
    ...m,
    leftPercent: Math.min(98, Math.max(2, (m.ms / maxMs) * 100)),
  }))
})

function isUrlExpiringSoon(): boolean {
  if (!audioUrl.value || !expiresAtMs.value) return true
  return Date.now() >= expiresAtMs.value - 30_000
}

function resetAudioState() {
  audioRequestSeq += 1
  renewing.value = false
  consecutiveErrorCount = 0
  lastProgressBaselineMs = 0
  pendingSeekSec = null
  pendingAutoPlay = false
  isPlaying.value = false
  audioUrl.value = null
  expiresAtMs.value = 0
  currentMs.value = 0
  loadedDurationMs.value = 0
  const audio = audioRef.value
  if (audio) {
    audio.pause()
    audio.removeAttribute('src')
  }
}

async function ensureFreshAudioUrl(targetSec?: number, autoPlay = false): Promise<boolean> {
  if (unmounted || !props.hasAudio) return false
  if (!isUrlExpiringSoon() && audioRef.value?.src) {
    return true
  }
  if (renewing.value) return false

  const reqSeq = ++audioRequestSeq
  const targetInterviewId = props.interviewId
  renewing.value = true
  try {
    const res = await interviewApi.getAudioUrl(targetInterviewId)
    if (
      unmounted ||
      reqSeq !== audioRequestSeq ||
      !props.hasAudio ||
      props.interviewId !== targetInterviewId
    ) {
      return false
    }
    audioUrl.value = res.url
    const parsed = Date.parse(res.expiresAt)
    expiresAtMs.value = Number.isNaN(parsed) ? Date.now() + 29 * 60 * 1000 : parsed

    const audio = audioRef.value
    if (audio) {
      const nextTargetSec = targetSec ?? currentMs.value / 1000
      pendingSeekSec = nextTargetSec
      pendingAutoPlay = autoPlay
      lastProgressBaselineMs = Math.round(nextTargetSec * 1000)
      audio.src = res.url
      audio.load()
    }
    return true
  } catch (err) {
    if (unmounted || reqSeq !== audioRequestSeq) {
      return false
    }
    ElMessage.error(err instanceof Error ? err.message : '获取播放链接失败')
    return false
  } finally {
    if (reqSeq === audioRequestSeq) {
      renewing.value = false
    }
  }
}

function handleLoadedMetadata() {
  const audio = audioRef.value
  if (!audio) return
  if (Number.isFinite(audio.duration) && audio.duration > 0) {
    loadedDurationMs.value = Math.round(audio.duration * 1000)
  }
  audio.playbackRate = playbackRate.value
  if (pendingSeekSec !== null) {
    const safeTarget = Math.max(0, Math.min(pendingSeekSec, audio.duration || pendingSeekSec))
    audio.currentTime = safeTarget
    currentMs.value = Math.round(safeTarget * 1000)
    pendingSeekSec = null
  }
  lastProgressBaselineMs = currentMs.value
  if (pendingAutoPlay) {
    pendingAutoPlay = false
    audio.play().catch(() => {
      isPlaying.value = false
    })
  }
}

async function handleAudioError() {
  if (unmounted || !props.hasAudio || renewing.value) return
  if (consecutiveErrorCount >= 2) {
    isPlaying.value = false
    pendingAutoPlay = false
    audioUrl.value = null
    expiresAtMs.value = 0
    ElMessage.error('音频加载失败，请稍后重试')
    return
  }
  consecutiveErrorCount += 1
  const resumeSec = currentMs.value / 1000
  const shouldPlay = isPlaying.value || pendingAutoPlay
  audioUrl.value = null
  expiresAtMs.value = 0
  await ensureFreshAudioUrl(resumeSec, shouldPlay)
}

function handleTimeUpdate() {
  const audio = audioRef.value
  if (!audio) return
  const ms = Math.round(audio.currentTime * 1000)
  if (consecutiveErrorCount > 0 && !audio.paused && ms > lastProgressBaselineMs) {
    consecutiveErrorCount = 0
  }
  currentMs.value = ms
  emit('time-update', ms)
}

async function togglePlay() {
  const audio = audioRef.value
  if (!audio || !props.hasAudio) return

  if (isPlaying.value) {
    audio.pause()
    return
  }

  consecutiveErrorCount = 0
  lastProgressBaselineMs = currentMs.value
  if (isUrlExpiringSoon() || !audio.src) {
    await ensureFreshAudioUrl(currentMs.value / 1000, true)
    return
  }
  audio.playbackRate = playbackRate.value
  audio.play().catch(() => {
    isPlaying.value = false
  })
}

async function seekToMs(ms: number, autoPlay = true) {
  const audio = audioRef.value
  if (!audio || !props.hasAudio) return
  const targetSec = Math.max(0, ms / 1000)
  consecutiveErrorCount = 0
  lastProgressBaselineMs = Math.round(targetSec * 1000)

  if (isUrlExpiringSoon() || !audio.src) {
    await ensureFreshAudioUrl(targetSec, autoPlay)
    return
  }

  audio.currentTime = targetSec
  currentMs.value = Math.round(targetSec * 1000)
  audio.playbackRate = playbackRate.value
  if (autoPlay) {
    audio.play().catch(() => {
      isPlaying.value = false
    })
  }
}

function skipSeconds(deltaSec: number) {
  const targetMs = Math.max(0, Math.min(effectiveDurationMs.value, currentMs.value + deltaSec * 1000))
  seekToMs(targetMs, isPlaying.value)
}

function handleTimelineClick(e: MouseEvent) {
  const el = timelineRef.value
  if (!el || effectiveDurationMs.value <= 0) return
  const rect = el.getBoundingClientRect()
  const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width))
  seekToMs(Math.round(ratio * effectiveDurationMs.value), isPlaying.value)
}

function handleMarkerClick(m: AudioDeckMarker) {
  seekToMs(m.ms, true)
  emit('jump-marker', m)
}

function setPlaybackRate(rate: number) {
  playbackRate.value = rate
  if (audioRef.value) {
    audioRef.value.playbackRate = rate
  }
}

function handleKeydown(e: KeyboardEvent) {
  if (!props.hasAudio) return
  const tag = ((e.target as HTMLElement | null)?.tagName || '').toUpperCase()
  if (['INPUT', 'TEXTAREA', 'SELECT', 'BUTTON'].includes(tag)) return
  if (e.code === 'Space') {
    e.preventDefault()
    togglePlay()
  } else if (e.key === 'ArrowLeft') {
    e.preventDefault()
    skipSeconds(-5)
  } else if (e.key === 'ArrowRight') {
    e.preventDefault()
    skipSeconds(5)
  }
}

watch(
  () => [props.interviewId, props.hasAudio] as const,
  async ([, hasAudio]) => {
    resetAudioState()
    if (hasAudio) {
      await ensureFreshAudioUrl(0, false)
    }
  }
)

onMounted(() => {
  unmounted = false
  if (props.hasAudio) {
    ensureFreshAudioUrl(0, false)
  }
  window.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  unmounted = true
  resetAudioState()
  window.removeEventListener('keydown', handleKeydown)
})

defineExpose({
  seekToMs,
})
</script>
