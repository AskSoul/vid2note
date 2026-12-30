import { reactive } from 'vue'
import { getSettings, saveSettings } from '@/api/settings'
import { normalizeLanguagePair } from '@/utils/learnLanguage'

/**
 * 学习模式偏好（跨组件共享的轻量 store）：
 * 设置页保存后同步更新；播放器/查词悬浮窗等直接读取，避免逐层传 props。
 * - nativeLang：第一语言（zh/en/ja/ko，AI 讲解与默认总结输出参考）
 * - secondLang：第二语言（zh/en/ja/ko，默认 en，仅总结/导图翻译目标语言，#105）
 * - summaryVideoLanguageDefault：总结/导图默认用视频语言生成（默认 false=第一语言，#105）
 * - repeatCount：单句复读遍数（0=手动停止，1-9=复读 N 遍后自动下一句）
 * - pauseHidden：播放器切到后台自动暂停（学习模式生效）
 * - pronVoice：查词自动发音（us 美音默认 / uk 英音 / off 关闭）
 * （原 listDualSub「字幕列表同步双语」已移除：文稿/全屏板块双语统一跟随播放器「双语字幕」开关，2026-10-26）
 */
export const learnPrefs = reactive({
  loaded: false,
  nativeLang: 'zh',
  secondLang: 'en',
  summaryVideoLanguageDefault: false,
  /** 翻译同步开关（#105）：原文译文同时修改自动按最后修改侧同步 */
  translationAutoSync: false,
  repeatCount: 0,
  /** 复读完后的停顿秒数（0=无停顿） */
  repeatPauseSec: 0,
  pauseHidden: false,
  pronVoice: 'us' as 'us' | 'uk' | 'off',
  /** 词块级高亮（P1）：主行按短语 chunk 分色（默认开） */
  chunkHints: true,
  /** 整句 IPA（P1）：句卡下方显示音标行（默认关） */
  sentIpa: false,
  /** 词汇表展开自动发音（#12 2026-11-17，默认关）：展开词条时读一次，口音跟随 pronVoice（off 按美音兜底） */
  vocabAutoPron: false,
})

export async function loadLearnPrefs() {
  try {
    const s = await getSettings()
    const pair = normalizeLanguagePair(s.learnNativeLang, s.learnSecondLang)
    learnPrefs.nativeLang = pair.first
    learnPrefs.secondLang = pair.second
    learnPrefs.summaryVideoLanguageDefault = !!s.summaryVideoLanguageDefault
    learnPrefs.translationAutoSync = !!s.translationAutoSync
    learnPrefs.repeatCount = s.learnRepeatCount ?? 0
    learnPrefs.repeatPauseSec = s.learnRepeatPauseSec ?? 0
    learnPrefs.pauseHidden = !!s.learnPauseHidden
    learnPrefs.pronVoice = s.learnPronVoice || 'us'
    learnPrefs.chunkHints = s.learnChunkHints !== false
    learnPrefs.sentIpa = !!s.learnSentIpa
    learnPrefs.vocabAutoPron = !!s.learnVocabAutoPron
    learnPrefs.loaded = true
  } catch {
    /* 未登录/失败时用默认值 */
  }
}

/** 切换整句 IPA 并持久化（user_setting.learn_sent_ipa，买家白名单内）；学习功能栏「音标」按钮与设置页开关共用 */
export async function setSentIpa(v: boolean) {
  learnPrefs.sentIpa = v
  try {
    await saveSettings({ learnSentIpa: v })
  } catch {
    /* 保存失败不影响本地态（下次加载回落服务端值） */
  }
}

/** 切换词块标注显示并持久化（user_setting.learn_chunk_hints，买家白名单内）；
 *  控制条「设置」弹层/手机 ⚙更多 与设置→学习模式开关共用同一状态（learnPrefs.chunkHints 响应式，改即生效） */
export async function setChunkHints(v: boolean) {
  learnPrefs.chunkHints = v
  try {
    await saveSettings({ learnChunkHints: v })
  } catch {
    /* 保存失败不影响本地态（下次加载回落服务端值） */
  }
}

/** 切换词汇表展开自动发音并持久化（user_setting.learn_vocab_auto_pron，买家白名单内，#12 2026-11-17） */
export async function setVocabAutoPron(v: boolean) {
  learnPrefs.vocabAutoPron = v
  try {
    await saveSettings({ learnVocabAutoPron: v })
  } catch {
    /* 保存失败不影响本地态（下次加载回落服务端值） */
  }
}

/** 设置页保存后同步内存态 */
export function applyLearnPrefs(p: Partial<typeof learnPrefs>) {
  if (p.nativeLang !== undefined) learnPrefs.nativeLang = p.nativeLang
  if (p.secondLang !== undefined) learnPrefs.secondLang = p.secondLang
  if (p.summaryVideoLanguageDefault !== undefined) learnPrefs.summaryVideoLanguageDefault = p.summaryVideoLanguageDefault
  if (p.translationAutoSync !== undefined) learnPrefs.translationAutoSync = p.translationAutoSync
  if (p.repeatCount !== undefined) learnPrefs.repeatCount = p.repeatCount
  if (p.repeatPauseSec !== undefined) learnPrefs.repeatPauseSec = p.repeatPauseSec
  if (p.pauseHidden !== undefined) learnPrefs.pauseHidden = p.pauseHidden
  if (p.pronVoice !== undefined) learnPrefs.pronVoice = p.pronVoice
  if (p.chunkHints !== undefined) learnPrefs.chunkHints = p.chunkHints
  if (p.sentIpa !== undefined) learnPrefs.sentIpa = p.sentIpa
  if (p.vocabAutoPron !== undefined) learnPrefs.vocabAutoPron = p.vocabAutoPron
}
