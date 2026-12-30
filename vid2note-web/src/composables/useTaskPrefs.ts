import { computed, inject, reactive, type InjectionKey } from 'vue'
import { ElMessage } from 'element-plus'
import { saveSettings } from '@/api/settings'
import { subPrefs } from '@/stores/subPrefs'
import { normalizeSummaryMode } from '@/utils/summaryMode'
import { t as tr } from '@/i18n'

export interface LoadedTaskPrefs {
  llmNoThinking: boolean
  noSummary: boolean
  regenOldHintOff: boolean
  bilingualSubAuto: boolean
  summaryTsMode: string
  summaryMode?: string
  regenClearLearn: boolean
  regenClearPrompt: boolean
  subBilingualLink?: boolean
  speakerDiarization?: boolean
  chunkAnnotation?: boolean
  punctPreferAsr?: boolean
}

interface TaskPrefState {
  noThinking: boolean
  noSummary: boolean
  regenOldHintOff: boolean
  bilingualSubAuto: boolean
  summaryTsMode: 'point' | 'range'
  summaryMode: 'full' | 'chunked'
  regenClearLearn: boolean
  regenClearPrompt: boolean
  subBilingualLink: boolean
  speakerDiarization: boolean
  chunkAnnotation: boolean
  punctPreferAsr: boolean
}

function applyLoadedToPref(pref: TaskPrefState, s: LoadedTaskPrefs) {
  pref.noThinking = s.llmNoThinking
  pref.noSummary = s.noSummary
  pref.regenOldHintOff = s.regenOldHintOff
  pref.bilingualSubAuto = s.bilingualSubAuto
  pref.summaryTsMode = s.summaryTsMode === 'range' ? 'range' : 'point'
  pref.summaryMode = normalizeSummaryMode(s.summaryMode)
  pref.regenClearLearn = s.regenClearLearn
  pref.regenClearPrompt = s.regenClearPrompt
  pref.subBilingualLink = s.subBilingualLink !== false
  pref.speakerDiarization = s.speakerDiarization === true
  pref.chunkAnnotation = s.chunkAnnotation !== false
  pref.punctPreferAsr = s.punctPreferAsr === true
  subPrefs.link = pref.subBilingualLink
}

function settingsPayloadOf(pref: TaskPrefState) {
  return {
    noThinking: pref.noThinking,
    noSummary: pref.noSummary,
    regenOldHintOff: pref.regenOldHintOff,
    bilingualSubAuto: pref.bilingualSubAuto,
    summaryTsMode: pref.summaryTsMode,
    summaryMode: pref.summaryMode,
    regenClearLearn: pref.regenClearLearn,
    regenClearPrompt: pref.regenClearPrompt,
    subBilingualLink: pref.subBilingualLink,
    speakerDiarization: pref.speakerDiarization,
    chunkAnnotation: pref.chunkAnnotation,
    punctPreferAsr: pref.punctPreferAsr,
  }
}

/** 任务行为 / 生成偏好（设置→供应商页签内的行为开关 + 常规页签的重新生成行为共用） */
export function useTaskPrefs() {
  /** 行为开关（保存于基础设置，对启用的供应商生效）；summaryTsMode=总结定位时间戳格式（point 单点默认 / range 时间段） */
  const pref = reactive<TaskPrefState>({
    noThinking: false,
    noSummary: false,
    regenOldHintOff: false,
    bilingualSubAuto: false,
    summaryTsMode: 'point',
    /** 总结方式（2026-12-28）：full=全文单次（默认）/ chunked=分段摘要 */
    summaryMode: 'full',
    regenClearLearn: true,
    regenClearPrompt: true,
    /** 双语字幕关联（默认开）：开=视频画面字幕与文稿/全屏板块双语开关联动；关=分开控制 */
    subBilingualLink: true,
    /** 转写说话人分离（默认关）：开=豆包转写时区分不同声音（重生成文稿生效） */
    speakerDiarization: false,
    /** 词块标注生成开关（默认开）：关=新任务/重新生成不标注词块（播放器打开显示开关时按需补标） */
    chunkAnnotation: true,
    /** 文稿标点优先（2026-12-09，默认关）：开=平台字幕无标点时改走语音识别，文稿才有句读；关=沿用字幕原文 */
    punctPreferAsr: false,
  })

  /** 「生成总结」开关 = 后端 noSummary（仅生成文稿）取反显示：默认开=生成总结；存量设置无缝对应 */
  const genSummary = computed({
    get: () => !pref.noSummary,
    set: (v: boolean) => {
      pref.noSummary = !v
      void savePrefs()
    },
  })

  /** 双语字幕关联开关：开启时把文稿双语立即对齐视频画面双语（此后菜单里任一开关写透同步） */
  function setSubBilingualLink(v: string | number | boolean) {
    pref.subBilingualLink = !!v
    subPrefs.link = pref.subBilingualLink
    if (subPrefs.link) subPrefs.transcriptDual = subPrefs.dual
    void savePrefs()
  }

  /** 总结定位时间戳格式开关：关=单点（默认），开=时间段 */
  function setTsMode(v: string | number | boolean) {
    pref.summaryTsMode = v ? 'range' : 'point'
    void savePrefs()
  }

  /** 总结方式切换：full=全文单次（默认）/ chunked=分段摘要 */
  function setSummaryMode(v: string | number | boolean) {
    pref.summaryMode = normalizeSummaryMode(v)
    void savePrefs()
  }

  async function savePrefs() {
    try {
      await saveSettings(settingsPayloadOf(pref))
      ElMessage.success(tr('ui.b83f0980'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.02a6dc83'))
    }
  }

  /** 把 getSettings 返回的偏好写回（load() 调用） */
  function applyLoadedPrefs(s: LoadedTaskPrefs) {
    applyLoadedToPref(pref, s)
  }

  return { pref, genSummary, savePrefs, setSubBilingualLink, setTsMode, setSummaryMode, applyLoadedPrefs }
}

export type TaskPrefsApi = ReturnType<typeof useTaskPrefs>
export const TASK_PREFS_KEY: InjectionKey<TaskPrefsApi> = Symbol('taskPrefs')

export function injectTaskPrefs(): TaskPrefsApi {
  const api = inject(TASK_PREFS_KEY)
  if (!api) throw new Error(tr('ui.8124079c'))
  return api
}
