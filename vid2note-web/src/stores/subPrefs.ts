import { reactive, watch } from 'vue'
import type { SubLang } from '@/utils/lang'

/**
 * 字幕偏好（播放器字幕菜单全局 store，localStorage 持久化）：
 * - sel：主字幕语言 off=关闭 / zh / en / auto=跟随视频语言（旧档，菜单已移除；全局共享；菜单顶部列表即主字幕选择）。
 *   2026-11-14 起进入播放器/换视频时 sel 自动同步为视频主语言（文稿检测 detectVideoLang）；
 *   off=显式关闭字幕不参与同步，菜单内手动改语言仅当次会话有效（下次进页重新跟随视频）
 * - sec：副字幕语言（zh/en，默认母语，母语非中英时回落中文；全局共享）
 * - dual：视频画面字幕双语开关（字幕菜单「双语字幕」行）
 * - transcriptDual：文稿 + 全屏字幕板块双语开关（字幕菜单「文稿双语」行；两组始终共用此状态）
 * - link：双语字幕关联（设置→大模型，后端持久化，默认开）——开启时菜单里两个双语开关联动同步，
 *   关闭后视频画面字幕与文稿/全屏板块可分别控制；主/副字幕语言不参与分组，始终共享。
 * 主副语言相同（auto 解析后）时只显示主字幕一行，等效单字幕。
 */
type SubSel = 'off' | 'zh' | 'en' | 'auto'

const KEY = 'v2n-sub-prefs-v1'

export const subPrefs = reactive({
  sel: 'off' as SubSel,
  dual: false,
  /** 文稿/全屏板块双语：旧数据无此字段时迁移为 dual（升级前后行为一致） */
  transcriptDual: false,
  sec: 'zh' as SubLang,
  /** 副字幕缺省是否已按母语落定（未持久化过时按 learnPrefs.nativeLang 补默认） */
  nativeApplied: false,
  /** 双语字幕关联（设置→大模型，默认开）：开启时菜单里两个双语开关联动写透 */
  link: true,
  /** 挖空模式（P1，学习功能栏切换）：主行按词遮蔽点击揭示，副行（译文）隐藏防抄答案 */
  cloze: false,
  /** 用户是否手动动过双语开关（setVideoDual/setTranscriptDual/CC 快捷开关置位）：
   *  置位后买家默认双语（applySessionDualDefault）不再强开/回退，尊重用户设置（仿 nativeApplied） */
  dualTouched: false,
  /** 当前双语开启是否为买家会话默认施加（非用户选择）：同浏览器切回员工会话时据此回退关 */
  dualDefaultApplied: false,
})

/** 旧版播放器偏好（v2n-player-prefs-v1 的 sub 字段）迁移：true 时旧「中文（AI）」实际显示视频语言文稿 → auto */
function migrateOldSubFlag(): 'auto' | 'off' | null {
  try {
    const o = JSON.parse(localStorage.getItem('v2n-player-prefs-v1') || '{}')
    if (typeof o.sub === 'boolean') return o.sub ? 'auto' : 'off'
  } catch {
    /* ignore */
  }
  return null
}

export function loadSubPrefs() {
  let restored = false
  try {
    const o = JSON.parse(localStorage.getItem(KEY) || '{}')
    if (o.sel === 'off' || o.sel === 'zh' || o.sel === 'en' || o.sel === 'auto') {
      subPrefs.sel = o.sel
      restored = true
    }
    if (typeof o.dual === 'boolean') {
      subPrefs.dual = o.dual
      restored = true
    }
    // transcriptDual 缺失（旧版数据）→ 迁移为 dual，升级前后文稿双语行为一致
    subPrefs.transcriptDual = typeof o.transcriptDual === 'boolean' ? o.transcriptDual : subPrefs.dual
    if (o.sec === 'zh' || o.sec === 'en') {
      subPrefs.sec = o.sec
      restored = true
    }
    // 显式持久化「母语缺省是否已应用过」：旧实现由 sec 字段存在推断，
    // 用户动过主字幕/双语开关就会把默认 sec:'zh' 落盘 → 母语缺省从此永不生效
    if (typeof o.nativeApplied === 'boolean') {
      subPrefs.nativeApplied = o.nativeApplied
      restored = true
    }
    if (typeof o.cloze === 'boolean') {
      subPrefs.cloze = o.cloze
    }
    if (typeof o.dualTouched === 'boolean') {
      subPrefs.dualTouched = o.dualTouched
    }
    if (typeof o.dualDefaultApplied === 'boolean') {
      subPrefs.dualDefaultApplied = o.dualDefaultApplied
    }
  } catch {
    /* 持久化数据损坏时用默认偏好 */
  }
  if (!restored) {
    const legacy = migrateOldSubFlag()
    if (legacy !== null) subPrefs.sel = legacy ? 'auto' : 'off'
  }
}

loadSubPrefs()

/** 母语设置加载后补副字幕缺省（仅在用户未自定义过副字幕时生效一次） */
export function applyNativeSecDefault(nativeLang: string | null | undefined) {
  if (subPrefs.nativeApplied) return
  subPrefs.nativeApplied = true
  if (nativeLang === 'en') subPrefs.sec = 'en'
  else subPrefs.sec = 'zh' // ja/ko 等暂只支持中英字幕，回落中文
}

watch(subPrefs, () => {
  try {
    localStorage.setItem(
      KEY,
      JSON.stringify({
        sel: subPrefs.sel,
        dual: subPrefs.dual,
        transcriptDual: subPrefs.transcriptDual,
        sec: subPrefs.sec,
        nativeApplied: subPrefs.nativeApplied,
        cloze: subPrefs.cloze,
        dualTouched: subPrefs.dualTouched,
        dualDefaultApplied: subPrefs.dualDefaultApplied,
      }),
    )
  } catch {
    /* ignore */
  }
})

/** 用户手动动过双语开关（置 dualTouched，此后买家默认双语不再强开/回退） */
function markDualTouched() {
  subPrefs.dualTouched = true
  subPrefs.dualDefaultApplied = false
}

/** 菜单写透：双语字幕关联开启时，改任一组的双语开关同步另一组（组语言 sel/sec 始终共享）。
 *  视频双语开启时自带识别（videoLang=播放器检测的视频语言）：主字幕=视频语言、副字幕=另一语言，
 *  用户之后仍可在菜单里手动改主/副；视频语言未知（无文稿）时保持当前选择。
 *  #38（2026-11-28）：videoLang 四向化——ja/ko 不落 sel 具体档（sel 类型无此档），置 auto
 *  （mainLang 回落 videoLang 显示原文），副字幕落中文（ja/ko 的译文目标走 zh/en 档位） */
export function setVideoDual(v: boolean, videoLang?: 'zh' | 'en' | 'ja' | 'ko') {
  markDualTouched()
  subPrefs.dual = v
  if (v && videoLang) {
    subPrefs.sel = videoLang === 'zh' || videoLang === 'en' ? videoLang : 'auto'
    // 副字幕=另一语言：en→zh、zh→en；ja/ko 走中文（译文目标只有 zh/en 档）
    subPrefs.sec = videoLang === 'zh' ? 'en' : 'zh'
  }
  if (subPrefs.link) subPrefs.transcriptDual = v
}
export function setTranscriptDual(v: boolean) {
  markDualTouched()
  subPrefs.transcriptDual = v
  if (subPrefs.link) subPrefs.dual = v
}
