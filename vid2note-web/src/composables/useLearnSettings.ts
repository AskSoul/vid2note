import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { saveSettings } from '@/api/settings'
import { applyLearnPrefs } from '@/stores/learnPrefs'
import { normalizeLanguagePair, type LearnLang } from '@/utils/learnLanguage'
import {
  deleteDict,
  downloadBuiltinDict,
  generateLlmDict,
  listDicts,
  setDictDefault,
  setDictEnabled,
  uploadDict,
  lookupWord,
  type DictLibraryVO,
} from '@/api/learn'
import { t as tr } from '@/i18n'

export interface LearnSettingsCtx {
  /** 保存词典密钥后重新加载整页设置（Settings.load） */
  reloadAll: () => Promise<void>
}

export interface LoadedLearnSettings {
  learnNativeLang?: string | null
  learnSecondLang?: string | null
  summaryVideoLanguageDefault?: boolean | null
  translationAutoSync?: boolean | null
  learnRepeatCount?: number | null
  learnPauseHidden?: boolean | null
  learnPronVoice?: string | null
  learnRepeatPauseSec?: number | null
  learnChunkHints?: boolean | null
  learnSentIpa?: boolean | null
  learnVocabAutoPron?: boolean | null
  dictProvider?: string | null
  hasYoudao?: boolean
  hasBaidu?: boolean
}

interface LearnState {
  nativeLang: LearnLang
  secondLang: LearnLang
  summaryVideoLanguageDefault: boolean
  translationAutoSync: boolean
  repeatCount: number
  repeatPauseSec: number
  pauseHidden: boolean
  pronVoice: 'us' | 'uk' | 'off'
  chunkHints: boolean
  sentIpa: boolean
  vocabAutoPron: boolean
}

interface DictState {
  provider: 'llm' | 'youdao' | 'baidu'
  hasYoudao: boolean
  hasBaidu: boolean
}

/** getSettings 返回值写回学习/查词状态（模块级纯映射，避免撑大 useLearnSettings 函数行数） */
function applyLoadedToLearn(learn: LearnState, dict: DictState, s: LoadedLearnSettings) {
  dict.provider = (s.dictProvider as 'llm' | 'youdao' | 'baidu' | undefined) ?? 'llm'
  dict.hasYoudao = s.hasYoudao === true
  dict.hasBaidu = s.hasBaidu === true
  const pair = normalizeLanguagePair(s.learnNativeLang, s.learnSecondLang)
  learn.nativeLang = pair.first
  learn.secondLang = pair.second
  learn.summaryVideoLanguageDefault = !!s.summaryVideoLanguageDefault
  learn.translationAutoSync = !!s.translationAutoSync
  learn.repeatCount = s.learnRepeatCount ?? 0
  learn.pauseHidden = !!s.learnPauseHidden
  learn.pronVoice = (s.learnPronVoice as 'us' | 'uk' | 'off') || 'us'
  learn.repeatPauseSec = s.learnRepeatPauseSec ?? 0
  learn.chunkHints = s.learnChunkHints !== false
  learn.sentIpa = !!s.learnSentIpa
  learn.vocabAutoPron = !!s.learnVocabAutoPron
}

function initialLearnState(): LearnState {
  return {
    nativeLang: 'zh',
    /** 第二语言（#105，仅总结/导图翻译目标语言，默认 en，与第一语言不同） */
    secondLang: 'en',
    /** 总结/导图默认语言（#105）：false=第一语言（默认），true=视频语言 */
    summaryVideoLanguageDefault: false,
    /** 翻译同步（#105）：原文译文同时修改自动按最后修改侧同步（默认关） */
    translationAutoSync: false,
    repeatCount: 0,
    repeatPauseSec: 0,
    pauseHidden: false,
    pronVoice: 'us',
    /** 词块级高亮（P1，默认开） */
    chunkHints: true,
    /** 整句 IPA（P1，默认关） */
    sentIpa: false,
    /** 词汇表展开自动发音（#12，默认关） */
    vocabAutoPron: false,
  }
}

/** 学习模式 + 词典库 + 查词/翻译配置（2026-12-25 从 Settings.vue 抽出） */
export function useLearnSettings(ctx: LearnSettingsCtx) {
  const { reloadAll } = ctx

  /* ---------------- 学习模式：第一/第二语言 + 播放器设置（单句复读/后台暂停/查词自动发音） ---------------- */
  const learn = reactive(initialLearnState())

  async function saveLearn() {
    try {
      await saveSettings({
        learnNativeLang: learn.nativeLang,
        learnSecondLang: learn.secondLang,
        summaryVideoLanguageDefault: learn.summaryVideoLanguageDefault,
        translationAutoSync: learn.translationAutoSync,
        learnRepeatCount: learn.repeatCount,
        learnRepeatPauseSec: learn.repeatPauseSec,
        learnPauseHidden: learn.pauseHidden,
        learnPronVoice: learn.pronVoice,
        learnChunkHints: learn.chunkHints,
        learnSentIpa: learn.sentIpa,
        learnVocabAutoPron: learn.vocabAutoPron,
      })
      applyLearnPrefs({ nativeLang: learn.nativeLang, secondLang: learn.secondLang, summaryVideoLanguageDefault: learn.summaryVideoLanguageDefault, translationAutoSync: learn.translationAutoSync, repeatCount: learn.repeatCount, repeatPauseSec: learn.repeatPauseSec, pauseHidden: learn.pauseHidden, pronVoice: learn.pronVoice, chunkHints: learn.chunkHints, sentIpa: learn.sentIpa, vocabAutoPron: learn.vocabAutoPron })
      ElMessage.success(tr('settings.c54bc712'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    }
  }

  /* ---------------- 词典库：内置 ECDICT（MIT 可商用）+ 自定义词典上传 ---------------- */
  const dicts = ref<DictLibraryVO[]>([])
  const dictsLoading = ref(false)
  const dictUploading = ref(false)
  let dictPollTimer: number | undefined

  async function loadDicts() {
    dictsLoading.value = true
    try {
      dicts.value = await listDicts()
      // 有导入中的词典时轮询进度
      if (dicts.value.some((d) => d.status === 'building')) {
        if (dictPollTimer == null) {
          dictPollTimer = window.setInterval(async () => {
            try {
              dicts.value = await listDicts()
              if (!dicts.value.some((d) => d.status === 'building')) {
                window.clearInterval(dictPollTimer)
                dictPollTimer = undefined
              }
            } catch {
              /* 轮询失败下一轮再试 */
            }
          }, 3000)
        }
      } else if (dictPollTimer != null) {
        window.clearInterval(dictPollTimer)
        dictPollTimer = undefined
      }
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.cd424eb7'))
    } finally {
      dictsLoading.value = false
    }
  }

  const builtinDict = computed(() => dicts.value.find((d) => d.kind === 'builtin'))
  const llmDict = computed(() => dicts.value.find((d) => d.kind === 'llm'))

  async function onDownloadBuiltin() {
    try {
      await downloadBuiltinDict()
      ElMessage.success(tr('settings.ac41eb3a'))
      await loadDicts()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.08e68436'))
    }
  }

  async function onGenerateLlmDict() {
    try {
      await generateLlmDict()
      ElMessage.success(tr('settings.ffdec19c'))
      await loadDicts()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.4f6bdadd'))
    }
  }

  async function onUploadDict(opts: { file: File }) {
    if (dictUploading.value) return
    dictUploading.value = true
    try {
      const d = await uploadDict(opts.file)
      ElMessage.success(tr('settings.f13afd78', [d.name, d.wordCount]))
      await loadDicts()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.7d56a192'))
    } finally {
      dictUploading.value = false
    }
  }

  async function onDictEnabled(d: DictLibraryVO, enabled: boolean) {
    try {
      await setDictEnabled(d.id, enabled)
      d.enabled = enabled
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.3bfe2a05'))
      await loadDicts()
    }
  }

  async function onDictDefault(d: DictLibraryVO) {
    try {
      await setDictDefault(d.id)
      ElMessage.success(tr('settings.df6c3044', [d.name]))
      await loadDicts()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.3bfe2a05'))
    }
  }

  async function onDictDelete(d: DictLibraryVO) {
    try {
      await ElMessageBox.confirm(tr('settings.14c52032', [d.name]), tr('settings.4efa4ed4'), { type: 'warning' })
    } catch {
      return
    }
    try {
      await deleteDict(d.id)
      await loadDicts()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.8ca302bb'))
    }
  }

  onBeforeUnmount(() => {
    if (dictPollTimer != null) window.clearInterval(dictPollTimer)
  })

  /* ---------------- 查词/翻译（已并入「学习模式」板块）：来源切换 + 有道智云/百度翻译密钥 ---------------- */
  const dict = reactive({
    provider: 'llm' as 'llm' | 'youdao' | 'baidu',
    youdaoKey: '',
    youdaoSecret: '',
    baiduAppId: '',
    baiduSecret: '',
    hasYoudao: false,
    hasBaidu: false,
  })

  async function saveDictProvider() {
    try {
      await saveSettings({ dictProvider: dict.provider })
      ElMessage.success(tr('settings.f4670c16'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    }
  }

  async function saveYoudaoDict() {
    try {
      await saveSettings({ youdaoKey: dict.youdaoKey.trim() || undefined, youdaoSecret: dict.youdaoSecret || undefined })
      ElMessage.success(tr('settings.c3d68b8b'))
      dict.youdaoSecret = ''
      await reloadAll()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    }
  }

  async function clearYoudaoDict() {
    try {
      await saveSettings({ clearYoudao: true })
      ElMessage.success(tr('settings.fd9a3a8f'))
      await reloadAll()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.3bfe2a05'))
    }
  }

  async function saveBaiduDict() {
    try {
      await saveSettings({ baiduAppId: dict.baiduAppId.trim() || undefined, baiduSecret: dict.baiduSecret || undefined })
      ElMessage.success(tr('settings.e07dd72b'))
      dict.baiduSecret = ''
      await reloadAll()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.00337186'))
    }
  }

  async function clearBaiduDict() {
    try {
      await saveSettings({ clearBaidu: true })
      ElMessage.success(tr('settings.167a21e0'))
      await reloadAll()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.3bfe2a05'))
    }
  }

  /** 测试查词：走真实查词链路查一个示例词 */
  const dictTesting = ref(false)
  const dictTestResult = ref<{ ok: boolean; msg: string } | null>(null)

  async function testDict() {
    dictTesting.value = true
    dictTestResult.value = null
    try {
      const r = await lookupWord('meaning')
      const first = r.senses[0]
      dictTestResult.value = {
        ok: true,
        msg: `${tr('common.punct.lquote')}${r.word}${tr('common.punct.rquoteColon')}${first ? (first.pos ? first.pos + ' ' : '') + first.def : tr('settings.4ee606c6')}`,
      }
    } catch (e) {
      dictTestResult.value = { ok: false, msg: e instanceof Error ? e.message : tr('settings.17b8bd8d') }
    } finally {
      dictTesting.value = false
    }
  }

  /** 把 getSettings 返回的学习/查词字段写回（load() 调用） */
  function applyLoadedLearn(s: LoadedLearnSettings) {
    applyLoadedToLearn(learn, dict, s)
    applyLearnPrefs({ nativeLang: learn.nativeLang, secondLang: learn.secondLang, summaryVideoLanguageDefault: learn.summaryVideoLanguageDefault, translationAutoSync: learn.translationAutoSync, repeatCount: learn.repeatCount, repeatPauseSec: learn.repeatPauseSec, pauseHidden: learn.pauseHidden, pronVoice: learn.pronVoice, chunkHints: learn.chunkHints, sentIpa: learn.sentIpa, vocabAutoPron: learn.vocabAutoPron })
  }

  return {
    learn,
    saveLearn,
    dicts,
    dictsLoading,
    dictUploading,
    builtinDict,
    llmDict,
    loadDicts,
    onDownloadBuiltin,
    onGenerateLlmDict,
    onUploadDict,
    onDictEnabled,
    onDictDefault,
    onDictDelete,
    dict,
    saveDictProvider,
    saveYoudaoDict,
    clearYoudaoDict,
    saveBaiduDict,
    clearBaiduDict,
    dictTesting,
    dictTestResult,
    testDict,
    applyLoadedLearn,
  }
}
