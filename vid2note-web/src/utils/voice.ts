/**
 * 单词发音共享工具（#12③，2026-11-17）：有道公开 dictvoice 音源（type=1 英 / 2 美）。
 * WordPopup 查词弹窗与词汇表展开面板两处共用（勿复制）；模块级单例 audio=新发音打断上一条，防叠音。
 */
let audio: HTMLAudioElement | null = null

export function playDictVoice(word: string, type: 1 | 2) {
  try {
    audio?.pause()
    audio = new Audio(`https://dict.youdao.com/dictvoice?audio=${encodeURIComponent(word)}&type=${type}`)
    audio.play().catch(() => undefined)
  } catch {
    /* ignore */
  }
}

/** 组件卸载时停掉在播发音 */
export function stopDictVoice() {
  audio?.pause()
}
