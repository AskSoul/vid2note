import { onBeforeUnmount, ref, type Ref } from 'vue'
import { ApiError } from '@/api/http'
import { transcribeAiVoice } from '@/api/aiChat'
import { t as tr } from '@/i18n'

/**
 * ★2026-12-08 #8③ 语音输入：🎤 录一段 → 后端用已配置的 ASR 卡转文字 → 填进输入框。
 * 只用浏览器原生 MediaRecorder（不引第三方库）：Chrome/Edge/Firefox/Safari 14+ 都支持；
 * 录出的 blob 格式各浏览器不同（webm/ogg/mp4），后端按内容嗅探，扩展名只影响临时文件名。
 * 转写在服务端做（复用 设置→语音识别 里已配的云 ASR 卡），前端不直接碰 ASR key。
 */
export function useAiVoice(input: Ref<string>) {
  const voiceRec = ref<MediaRecorder | null>(null)
  const voiceOn = ref(false)
  const voiceBusy = ref(false)
  const voiceErr = ref('')
  /** 录音计时（超过上限自动停，避免用户录太久） */
  const voiceSec = ref(0)
  let voiceTimer: number | undefined
  let voiceChunks: BlobPart[] = []
  /** 单次录音上限（秒）：与后端 8MB 上限对齐，webm/opus 约 32kbps → 8MB≈33分钟，这里按用户体验收紧到 120s */
  const VOICE_MAX_SEC = 120

  function fmtVoiceSec(n: number): string {
    const m = Math.floor(n / 60)
    const ss = String(n % 60).padStart(2, '0')
    return `${m}:${ss}`
  }

  function stopVoiceTimer() {
    if (voiceTimer) window.clearInterval(voiceTimer)
    voiceTimer = undefined
  }

  /** 开始录音（首次会弹麦克风授权） */
  async function startVoice() {
    if (voiceOn.value || voiceBusy.value) return
    voiceErr.value = ''
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      voiceErr.value = tr('ai.482cc251')
      return
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
      // 优先 webm/opus（Chrome/Edge 体积小）；Safari 只支持 mp4，交给浏览器自己挑
      const mime = MediaRecorder.isTypeSupported('audio/webm;codecs=opus')
        ? 'audio/webm;codecs=opus'
        : MediaRecorder.isTypeSupported('audio/webm')
          ? 'audio/webm'
          : ''
      const rec = mime ? new MediaRecorder(stream, { mimeType: mime }) : new MediaRecorder(stream)
      voiceChunks = []
      rec.ondataavailable = (e) => {
        if (e.data && e.data.size > 0) voiceChunks.push(e.data)
      }
      rec.onstop = () => {
        // 录音结束：释放麦克风（不释放会一直亮着录音指示灯）
        stream.getTracks().forEach((t) => t.stop())
        void uploadVoice(rec.mimeType || 'audio/webm')
      }
      rec.start()
      voiceRec.value = rec
      voiceOn.value = true
      voiceSec.value = 0
      stopVoiceTimer()
      voiceTimer = window.setInterval(() => {
        voiceSec.value += 1
        if (voiceSec.value >= VOICE_MAX_SEC) endVoice() // 到上限自动收尾并转写
      }, 1000)
    } catch (e) {
      const name = (e as DOMException)?.name
      voiceErr.value =
        name === 'NotAllowedError'
          ? tr('ai.e642749f')
          : name === 'NotFoundError'
            ? tr('ai.cc3a5b8a')
            : tr('ai.a16d7ab0') + ((e as Error)?.message || tr('ai.3ca93c74'))
    }
  }

  /** 停止录音（自动触发上传转写） */
  function endVoice() {
    stopVoiceTimer()
    const rec = voiceRec.value
    voiceRec.value = null
    voiceOn.value = false
    if (rec && rec.state !== 'inactive') rec.stop()
  }

  /** 上传转写：把音频贴到输入框光标处（不清空用户已输入的内容） */
  async function uploadVoice(mimeType: string) {
    if (!voiceChunks.length) return
    voiceBusy.value = true
    try {
      const blob = new Blob(voiceChunks, { type: mimeType })
      const ext = mimeType.includes('mp4') ? 'mp4' : mimeType.includes('ogg') ? 'ogg' : 'webm'
      const fd = new FormData()
      fd.append('file', blob, `voice.${ext}`)
      const res = await transcribeAiVoice(fd)
      const text = (res?.text || '').trim()
      if (!text) {
        voiceErr.value = tr('ai.5cb0caf9')
        return
      }
      // 追加到输入框（保留原有文字，中间补空格）
      input.value = input.value ? `${input.value.trimEnd()} ${text}` : text
    } catch (e) {
      if (e instanceof ApiError && e.code !== -1) voiceErr.value = e.message || tr('ai.9916e274')
      else voiceErr.value = tr('ai.7ae4049a') + ((e as Error)?.message || tr('ai.b9269ace'))
    } finally {
      voiceBusy.value = false
      voiceChunks = []
    }
  }

  onBeforeUnmount(() => {
    if (voiceOn.value) endVoice()
    stopVoiceTimer()
  })

  return { voiceOn, voiceBusy, voiceErr, voiceSec, fmtVoiceSec, startVoice, endVoice }
}
