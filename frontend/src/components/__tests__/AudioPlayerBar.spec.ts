import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AudioPlayerBar from '@/components/AudioPlayerBar.vue'

const apiMocks = vi.hoisted(() => ({
  getAudioUrl: vi.fn(),
}))

const messageMocks = vi.hoisted(() => ({
  error: vi.fn(),
}))

vi.mock('@/api/interviews', () => ({
  interviewApi: apiMocks,
}))

vi.mock('element-plus/es/components/message/index', () => ({
  ElMessage: messageMocks,
}))

function futureIso(): string {
  return new Date(Date.now() + 20 * 60 * 1000).toISOString()
}

describe('AudioPlayerBar retry budget and stale response guard', () => {
  let loadSpy: ReturnType<typeof vi.spyOn>
  let pauseSpy: ReturnType<typeof vi.spyOn>
  let playSpy: ReturnType<typeof vi.spyOn>

  beforeEach(() => {
    apiMocks.getAudioUrl.mockReset()
    messageMocks.error.mockReset()
    loadSpy = vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
    pauseSpy = vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
    playSpy = vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue(undefined)
  })

  it('caps repeated OSS load errors at 3 total loads (initial + 2 auto renewals)', async () => {
    let callSeq = 0
    apiMocks.getAudioUrl.mockImplementation(async (id: number) => ({
      url: `https://oss.example/audio-${id}-${++callSeq}.mp3`,
      expiresAt: futureIso(),
    }))

    const wrapper = mount(AudioPlayerBar, {
      props: { interviewId: 1, hasAudio: true, durationMs: 60_000 },
    })
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(1)
    expect(loadSpy).toHaveBeenCalledTimes(1)

    const audio = wrapper.find('audio')
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(2)

    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(3)
    expect(messageMocks.error).not.toHaveBeenCalled()

    // 3rd failure hits circuit breaker: stops requesting new presigned URLs
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(3)
    expect(loadSpy).toHaveBeenCalledTimes(3)
    expect(messageMocks.error).toHaveBeenCalledWith('音频加载失败，请稍后重试')

    wrapper.unmount()
  })

  it('does not reset retry budget on loadedmetadata alone when subsequent media errors recur', async () => {
    let callSeq = 0
    apiMocks.getAudioUrl.mockImplementation(async () => ({
      url: `https://oss.example/range-fail-${++callSeq}.mp3`,
      expiresAt: futureIso(),
    }))

    const wrapper = mount(AudioPlayerBar, {
      props: { interviewId: 2, hasAudio: true, durationMs: 60_000 },
    })
    await flushPromises()
    const audio = wrapper.find('audio')

    // Cycle 1: metadata loads fine, then Range/decode fails
    await audio.trigger('loadedmetadata')
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(2)

    // Cycle 2: metadata loads fine again, then Range/decode fails again
    await audio.trigger('loadedmetadata')
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(3)

    // Cycle 3: metadata loads fine again, then fails -> circuit breaker MUST trip
    await audio.trigger('loadedmetadata')
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(3)
    expect(messageMocks.error).toHaveBeenCalledWith('音频加载失败，请稍后重试')

    // After budget exhaustion, cached URL is invalidated so a manual Play click fetches a fresh URL
    await wrapper.find('button[title="播放 (Space)"]').trigger('click')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(4)

    wrapper.unmount()
  })

  it('resets retry budget after genuine playback progress advances', async () => {
    let callSeq = 0
    apiMocks.getAudioUrl.mockImplementation(async () => ({
      url: `https://oss.example/recover-${++callSeq}.mp3`,
      expiresAt: futureIso(),
    }))

    const wrapper = mount(AudioPlayerBar, {
      props: { interviewId: 3, hasAudio: true, durationMs: 60_000 },
    })
    await flushPromises()
    const audio = wrapper.find('audio')
    const el = audio.element as HTMLAudioElement

    // Consume 2 retries
    await audio.trigger('error')
    await flushPromises()
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(3)

    // Simulate real playback advancing past baseline while not paused
    Object.defineProperty(el, 'paused', { value: false, configurable: true })
    Object.defineProperty(el, 'currentTime', { value: 3.5, writable: true, configurable: true })
    await audio.trigger('timeupdate')

    // Now a fresh error gets a fresh renewal instead of tripping immediately
    await audio.trigger('error')
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledTimes(4)
    expect(messageMocks.error).not.toHaveBeenCalled()

    wrapper.unmount()
  })

  it('ignores stale /audio-url response after switching interviewId and resets retry budget', async () => {
    let resolveFirst!: (val: { url: string; expiresAt: string }) => void
    let resolveSecond!: (val: { url: string; expiresAt: string }) => void
    apiMocks.getAudioUrl
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveFirst = resolve
          })
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveSecond = resolve
          })
      )

    const wrapper = mount(AudioPlayerBar, {
      props: { interviewId: 10, hasAudio: true, durationMs: 60_000 },
    })
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledWith(10)

    // Switch to interview 20 before interview 10 URL resolves
    await wrapper.setProps({ interviewId: 20 })
    await flushPromises()
    expect(apiMocks.getAudioUrl).toHaveBeenCalledWith(20)
    expect(pauseSpy).toHaveBeenCalled()

    // Interview 20 resolves first
    resolveSecond({ url: 'https://oss.example/interview-20.mp3', expiresAt: futureIso() })
    await flushPromises()
    const audioEl = wrapper.find('audio').element as HTMLAudioElement
    expect(audioEl.getAttribute('src')).toBe('https://oss.example/interview-20.mp3')

    // Stale interview 10 resolves late -> MUST NOT overwrite src or trigger load
    resolveFirst({ url: 'https://oss.example/interview-10-stale.mp3', expiresAt: futureIso() })
    await flushPromises()
    expect(audioEl.getAttribute('src')).toBe('https://oss.example/interview-20.mp3')
    expect(loadSpy).toHaveBeenCalledTimes(1)
    expect(playSpy).not.toHaveBeenCalled()

    wrapper.unmount()
  })
})
