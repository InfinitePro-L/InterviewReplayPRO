import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { DEFAULT_PART_TIMEOUT_MS, uploadAudioMultipart } from '@/utils/multipartUploader'

const apiMocks = vi.hoisted(() => ({
  initMultipartUpload: vi.fn(),
  signMultipartParts: vi.fn(),
  completeMultipartUpload: vi.fn(),
}))

vi.mock('@/api/interviews', () => ({
  interviewApi: apiMocks,
}))

type XhrOutcome = 'ok' | 'timeout' | { status: number }

class FakeMd5Worker {
  onmessage: ((event: MessageEvent) => void) | null = null
  onerror: ((event: ErrorEvent) => void) | null = null

  postMessage(): void {
    queueMicrotask(() => {
      this.onmessage?.({
        data: { type: 'done', md5: '0123456789abcdef0123456789abcdef' },
      } as MessageEvent)
    })
  }

  terminate(): void {}
}

describe('multipartUploader part timeout and retry recovery', () => {
  let outcomes: XhrOutcome[]
  let recordedTimeouts: number[]
  let recordedUrls: string[]

  beforeEach(() => {
    vi.useFakeTimers()
    outcomes = []
    recordedTimeouts = []
    recordedUrls = []

    apiMocks.initMultipartUpload.mockReset()
    apiMocks.signMultipartParts.mockReset()
    apiMocks.completeMultipartUpload.mockReset()

    apiMocks.initMultipartUpload.mockResolvedValue({
      uploadId: 'up-1',
      partSize: 5,
      totalParts: 1,
      resumed: false,
      uploadedParts: [],
    })
    apiMocks.signMultipartParts.mockResolvedValue({
      urls: [{ partNumber: 1, url: 'https://oss.example/part-1?sig=initial' }],
    })
    apiMocks.completeMultipartUpload.mockResolvedValue({
      jobId: 101,
      analysisStatus: 'TRANSCODING',
    })

    vi.stubGlobal('Worker', FakeMd5Worker)

    class FakeXmlHttpRequest {
      timeout = 0
      status = 0
      upload: { onprogress: ((event: ProgressEvent) => void) | null } = { onprogress: null }
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      ontimeout: (() => void) | null = null
      private currentUrl = ''

      open(_method: string, url: string): void {
        this.currentUrl = url
      }

      send(): void {
        recordedTimeouts.push(this.timeout)
        recordedUrls.push(this.currentUrl)
        const next = outcomes.shift() ?? 'ok'
        queueMicrotask(() => {
          if (next === 'timeout') {
            this.ontimeout?.()
          } else if (next === 'ok') {
            this.status = 200
            this.onload?.()
          } else {
            this.status = next.status
            this.onload?.()
          }
        })
      }
    }

    vi.stubGlobal('XMLHttpRequest', FakeXmlHttpRequest)
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('sets default 120s xhr.timeout and recovers after a transient timeout', async () => {
    outcomes = ['timeout', 'ok']
    const file = new File(['hello'], 'interview.mp3', { type: 'audio/mpeg' })

    const uploadPromise = uploadAudioMultipart(10, file)
    await vi.runAllTimersAsync()
    const res = await uploadPromise

    expect(res).toEqual({ jobId: 101, analysisStatus: 'TRANSCODING' })
    expect(recordedTimeouts).toEqual([DEFAULT_PART_TIMEOUT_MS, DEFAULT_PART_TIMEOUT_MS])
    expect(apiMocks.completeMultipartUpload).toHaveBeenCalledTimes(1)
    expect(apiMocks.completeMultipartUpload).toHaveBeenCalledWith(10, 'up-1')
  })

  it('honors custom partTimeoutMs and rejects cleanly after exhausting retries', async () => {
    outcomes = ['timeout', 'timeout', 'timeout']
    const file = new File(['hello'], 'interview.mp3', { type: 'audio/mpeg' })

    const uploadPromise = uploadAudioMultipart(10, file, {
      maxPartRetries: 2,
      partTimeoutMs: 15_000,
    })
    uploadPromise.catch(() => {})
    await vi.runAllTimersAsync()

    await expect(uploadPromise).rejects.toThrow('分片上传超时')
    expect(recordedTimeouts).toEqual([15_000, 15_000, 15_000])
    expect(apiMocks.completeMultipartUpload).not.toHaveBeenCalled()
  })

  it('re-signs part URL on HTTP 403 and completes upload', async () => {
    outcomes = [{ status: 403 }, 'ok']
    apiMocks.signMultipartParts
      .mockResolvedValueOnce({
        urls: [{ partNumber: 1, url: 'https://oss.example/part-1?sig=expired' }],
      })
      .mockResolvedValueOnce({
        urls: [{ partNumber: 1, url: 'https://oss.example/part-1?sig=fresh' }],
      })
    const file = new File(['hello'], 'interview.mp3', { type: 'audio/mpeg' })

    const uploadPromise = uploadAudioMultipart(10, file)
    await vi.runAllTimersAsync()
    const res = await uploadPromise

    expect(res.jobId).toBe(101)
    expect(recordedUrls).toEqual([
      'https://oss.example/part-1?sig=expired',
      'https://oss.example/part-1?sig=fresh',
    ])
    expect(apiMocks.signMultipartParts).toHaveBeenCalledTimes(2)
  })
})
