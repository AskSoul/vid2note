import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { saveSettings } from '@/api/settings'
import { syncTaskSummaryTranslation, translateTaskMap, translateTaskSummary } from '@/api/tasks'
import { applyLearnPrefs, learnPrefs } from '@/stores/learnPrefs'
import type { MapTranslationVersion, NoteVO, SummarySyncResult, SummaryTranslationVersion, TranslateLang, TranslationState } from '@/api/types'
import type { PlayerCtx } from '@/components/player/PlayerTypes'
import { t as i18nT } from '@/i18n'
import {
  effectiveSecondLang,
  langBadgeOf,
  langFullName,
  nextToggleLang,
  resolveDisplayLang,
  resolveLangToggleClick,
  toggleShownLangCode,
  type DisplayLang,
  type LangToggleState,
} from '@/utils/translationUi'

/**
 * 播放器总结/导图翻译运行时（#105 2026-12-29；#113/2026-12-29 单按钮动态语言对 + 分语言译文缓存）：
 * - 每资源维护当前显示语言 sumDisplayLang/mapDisplayLang（'source' 或目标语言码）；版本失效自动回落原文；
 * - 单按钮语言切换两端：第一语言 + 实际第二语言（视频语言既非第一也非第二时由视频语言替代，否则配置第二语言；
 *   后端 translation.lang 下发实际第二语言）；点击切到另一端：目标==源语言直接显示原文不请求、已有该语言有效
 *   译文缓存直接切换不请求、否则请求翻译并 loading（该资源按钮禁用），成功后切到该语言；
 * - 无额外「原文」按钮；单按钮展示当前语言徽标与「当前：X，点击切换到 Y」提示；
 * - 显示译文时编辑该语言译文（保存带 lang），显示原文时编辑原文；同步图标/冲突弹窗按当前译文语言传 lang；
 * - 刷新/切换任务回原文视图；第二语言/视频语言变更或源变化后后端读时失效并快照进历史。
 */
export function initTranslation(ctx: PlayerCtx) {
  ctx.sumDisplayLang = ref<DisplayLang>('source')
  ctx.mapDisplayLang = ref<DisplayLang>('source')
  ctx.sumTranslating = ref(false)
  ctx.sumTranslatingLang = ref<string | null>(null)
  ctx.mapTranslating = ref(false)
  ctx.mapTranslatingLang = ref<string | null>(null)
  ctx.sumSyncBusy = ref(false)
  ctx.sumSyncConflictVisible = ref(false)
  ctx.sumSyncConflictSide = ref<'source' | 'translation'>('source')
  ctx.sumSyncConflictAuto = ref(false)
  ctx.sumSyncConflictLang = ref<string | null>(null)
  ctx.sumEditTarget = ref<DisplayLang>('source')
  ctx.effectiveSecondLang = computed<TranslateLang>(() =>
    effectiveSecondLang(
      learnPrefs.nativeLang as TranslateLang,
      learnPrefs.secondLang as TranslateLang,
      ctx.note.value?.translation?.lang,
    ),
  )
  ctx.sumSourceLang = computed(() => ctx.note.value?.translation?.summarySourceLang ?? null)
  ctx.mapSourceLang = computed(() => ctx.note.value?.translation?.mapSourceLang ?? null)
  ctx.sumVersions = computed(() => ctx.note.value?.translation?.summaryVersions ?? {})
  ctx.mapVersions = computed(() => ctx.note.value?.translation?.mapVersions ?? {})
  ctx.sumShownLang = computed(() => resolveDisplayLang(ctx.sumDisplayLang.value, ctx.sumVersions.value))
  ctx.mapShownLang = computed(() => resolveDisplayLang(ctx.mapDisplayLang.value, ctx.mapVersions.value))
  ctx.sumShownVersion = computed<SummaryTranslationVersion | null>(() => versionOf(ctx.sumShownLang.value, ctx.sumVersions.value))
  ctx.mapShownVersion = computed<MapTranslationVersion | null>(() => versionOf(ctx.mapShownLang.value, ctx.mapVersions.value))
  ctx.sumDisplayMd = computed(() => {
    const n = ctx.note.value
    if (!n) return ''
    return ctx.sumShownVersion.value?.text ?? (n.summaryMd || '')
  })
  ctx.mapDisplayTree = computed(() => {
    const n = ctx.note.value
    if (!n) return null
    return ctx.mapShownVersion.value?.tree ?? n.mapTree
  })
  /** 只有当前正在显示的译文版本支持同步（图标仅在该译文 outOfSync 时出现，点击按该语言传 lang） */
  ctx.sumSyncVisible = computed(() => !!ctx.sumShownVersion.value?.outOfSync)
  ctx.sumSyncConflictLangLabel = computed(() => {
    const lang = ctx.sumSyncConflictLang.value
    if (!lang) return ''
    return ctx.sumVersions.value[lang]?.langLabel ?? langFullName(lang)
  })
  ctx.sumToggleBadge = computed(() => {
    const code = toggleShownLangCode(sumToggleState(ctx))
    return code ? langBadgeOf(code) : ''
  })
  ctx.sumToggleTip = computed(() =>
    toggleTipOf(
      sumToggleState(ctx),
      ctx.sumShownLang.value,
      ctx.sumShownVersion.value,
      ctx.sumTranslating.value,
      ctx.sumTranslatingLang.value,
    ),
  )
  ctx.mapToggleBadge = computed(() => {
    const code = toggleShownLangCode(mapToggleState(ctx))
    return code ? langBadgeOf(code) : ''
  })
  ctx.mapToggleTip = computed(() =>
    toggleTipOf(
      mapToggleState(ctx),
      ctx.mapShownLang.value,
      ctx.mapShownVersion.value,
      ctx.mapTranslating.value,
      ctx.mapTranslatingLang.value,
    ),
  )
  ctx.onSummaryLangClick = onSummaryLangClick.bind(null, ctx)
  ctx.onMapLangClick = onMapLangClick.bind(null, ctx)
  ctx.syncSummaryTranslate = syncSummaryTranslate.bind(null, ctx)
  ctx.onSyncConflictConfirm = onSyncConflictConfirm.bind(null, ctx)
}

function versionOf<T>(lang: DisplayLang, versions: Record<string, T>): T | null {
  return lang === 'source' ? null : (versions[lang] ?? null)
}

function langLabelOf(ctx: PlayerCtx, lang: string): string {
  return ctx.sumVersions.value[lang]?.langLabel ?? langFullName(lang)
}

function sumToggleState(ctx: PlayerCtx): LangToggleState {
  return {
    displayLang: ctx.sumDisplayLang.value,
    sourceLang: ctx.sumSourceLang.value,
    versions: ctx.sumVersions.value,
    first: learnPrefs.nativeLang as TranslateLang,
    second: ctx.effectiveSecondLang.value,
  }
}

function mapToggleState(ctx: PlayerCtx): LangToggleState {
  return {
    displayLang: ctx.mapDisplayLang.value,
    sourceLang: ctx.mapSourceLang.value,
    versions: ctx.mapVersions.value,
    first: learnPrefs.nativeLang as TranslateLang,
    second: ctx.effectiveSecondLang.value,
  }
}

function toggleTipOf(
  state: LangToggleState,
  shownLang: DisplayLang,
  version: { langLabel?: string } | null,
  translating: boolean,
  translatingLang: string | null,
): string {
  if (translating) return i18nT('player.langTranslating', [langFullName(translatingLang)])
  const current = shownLang !== 'source'
    ? (version?.langLabel || langFullName(shownLang))
    : (state.sourceLang ? langFullName(state.sourceLang) : i18nT('player.ff8195a9'))
  return i18nT('player.langToggleTip', [current, langFullName(nextToggleLang(state))])
}

async function onSummaryLangClick(ctx: PlayerCtx): Promise<void> {
  const note = ctx.note.value
  if (!note || ctx.sumTranslating.value) return
  const action = resolveLangToggleClick(sumToggleState(ctx))
  if (action.kind === 'show') {
    ctx.sumDisplayLang.value = action.lang
    return
  }
  await requestSummaryTranslation(ctx, note, action.lang)
}

async function requestSummaryTranslation(ctx: PlayerCtx, note: NoteVO, lang: TranslateLang): Promise<void> {
  ctx.sumTranslating.value = true
  ctx.sumTranslatingLang.value = lang
  try {
    const st = await translateTaskSummary(ctx.taskId, lang)
    note.translation = st
    const version = st.summaryVersions?.[lang]
    ctx.sumDisplayLang.value = version ? lang : 'source'
    ElMessage.success(version ? i18nT('player.9cf59c83', [version.langLabel || langFullName(lang)]) : i18nT('player.f0e1ce02'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : i18nT('player.d7c91f13'))
  } finally {
    ctx.sumTranslating.value = false
    ctx.sumTranslatingLang.value = null
  }
}

async function onMapLangClick(ctx: PlayerCtx): Promise<void> {
  const note = ctx.note.value
  if (!note || ctx.mapTranslating.value) return
  const action = resolveLangToggleClick(mapToggleState(ctx))
  if (action.kind === 'show') {
    ctx.mapDisplayLang.value = action.lang
    return
  }
  await requestMapTranslation(ctx, note, action.lang)
}

async function requestMapTranslation(ctx: PlayerCtx, note: NoteVO, lang: TranslateLang): Promise<void> {
  ctx.mapTranslating.value = true
  ctx.mapTranslatingLang.value = lang
  try {
    const st = await translateTaskMap(ctx.taskId, lang)
    note.translation = st
    const version = st.mapVersions?.[lang]
    ctx.mapDisplayLang.value = version ? lang : 'source'
    const label = version?.langLabel ?? langFullName(lang)
    ElMessage.success(version ? i18nT('player.9cf59c83', [label]) : i18nT('player.f0e1ce02'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : i18nT('player.d7c91f13'))
  } finally {
    ctx.mapTranslating.value = false
    ctx.mapTranslatingLang.value = null
  }
}

function applySyncResult(ctx: PlayerCtx, res: SummarySyncResult): void {
  const note = ctx.note.value
  if (!note) return
  if (res.summaryMd !== null && res.summaryMd !== undefined) {
    note.summaryMd = res.summaryMd
    note.hasSummary = !!res.summaryMd.trim()
  }
  if (res.summaryRevision) note.summaryRevision = res.summaryRevision
  if (res.translation) note.translation = res.translation
}

async function syncSummaryTranslate(ctx: PlayerCtx, side?: 'source' | 'translation', lang?: string | null): Promise<void> {
  if (ctx.sumSyncBusy.value) return
  const shown = ctx.sumShownLang.value
  const targetLang = lang ?? (shown === 'source' ? null : shown)
  if (!targetLang) return
  ctx.sumSyncBusy.value = true
  try {
    const res = await syncTaskSummaryTranslation(ctx.taskId, side, targetLang)
    if (res.conflict) {
      ctx.sumSyncConflictSide.value = 'source'
      ctx.sumSyncConflictAuto.value = learnPrefs.translationAutoSync
      ctx.sumSyncConflictLang.value = targetLang
      ctx.sumSyncConflictVisible.value = true
      if (res.translation) {
        const note = ctx.note.value
        if (note) note.translation = res.translation
      }
      return
    }
    applySyncResult(ctx, res)
    if (res.synced) {
      const label = langLabelOf(ctx, targetLang)
      ElMessage.success(
        res.side === 'translation'
          ? i18nT('player.73d99834', [label])
          : i18nT('player.da0909ba', [label]),
      )
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : i18nT('player.41875c74'))
  } finally {
    ctx.sumSyncBusy.value = false
  }
}

async function onSyncConflictConfirm(
  ctx: PlayerCtx,
  payload: { side: 'source' | 'translation'; auto: boolean },
): Promise<void> {
  ctx.sumSyncConflictVisible.value = false
  if (payload.auto && !learnPrefs.translationAutoSync) {
    try {
      await saveSettings({ translationAutoSync: true })
      applyLearnPrefs({ translationAutoSync: true })
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : i18nT('player.75c06dea'))
    }
  }
  ctx.sumSyncConflictSide.value = payload.side
  await syncSummaryTranslate(ctx, payload.side, ctx.sumSyncConflictLang.value)
}

/** 保存/刷新后同步译文状态到 note（供编辑保存等场景复用） */
export function applyTranslationState(ctx: PlayerCtx, st: TranslationState | null | undefined): void {
  if (st === undefined) return
  const note = ctx.note.value
  if (note) note.translation = st
}