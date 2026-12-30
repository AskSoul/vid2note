import { ElMessage, ElMessageBox } from 'element-plus'
import { getNote, getTask, regenTask, getTaskHistory, getTaskHistoryContent } from '@/api/tasks'
import { loadDefaultLayout, saveDefaultLayout } from '@/stores/playerLayout'
import { listTemplates } from '@/api/templates'
import { isLandscapePhone, isNarrow } from '@/composables/useDevice'
import { reportHistory } from '@/api/history'
import { type PanelKey, type SlotKey } from '@/composables/playerTypes'
import { type HistoryContentVO, type NoteVO, type RegenTarget } from '@/api/types'
import { normalizeRegenTemplateId, regenConfirmMessage, type RegenDialogTarget } from '@/utils/regenOptions'
import { applyTranslationState } from './PlayerTranslation'
import type { PlayerCtx } from './PlayerTypes'
import { getLocale, t as tr } from '@/i18n'

export function onMediaPause(__v2nCtx: PlayerCtx, v: boolean, id: string) {
  if (v) __v2nCtx.acquirePauseLease(id)
  else __v2nCtx.releasePauseLease(id)
}

export function loadLayout(__v2nCtx: PlayerCtx) {
  try {
    const o = JSON.parse(localStorage.getItem(__v2nCtx.LAYOUT_KEY) || '{}')
    const valid = (v: unknown): v is PanelKey => v === 'video' || v === 'summary' || v === 'transcript'
    if (o.slots && valid(o.slots.top) && valid(o.slots.bottom) && valid(o.slots.right) && new Set(Object.values(o.slots)).size === 3) {
      __v2nCtx.slots.value = o.slots
    }
    if (typeof o.colRight === 'number') __v2nCtx.colRight.value = o.colRight
    if (typeof o.rowTop === 'number') __v2nCtx.rowTop.value = o.rowTop
  } catch {
    /* 持久化数据损坏时使用默认布局 */
  }
}

export function persistLayout(__v2nCtx: PlayerCtx) {
  // 默认布局编辑模式：不写「本次布局」（那是用户实际使用中的布局），
  // 改动只在内存里等着被「保存为默认」采集
  if (__v2nCtx.layoutEditMode.value) return
  try {
    localStorage.setItem(__v2nCtx.LAYOUT_KEY, JSON.stringify({ slots: __v2nCtx.slots.value, colRight: __v2nCtx.colRight.value, rowTop: __v2nCtx.rowTop.value }))
  } catch {
    /* ignore */
  }
}

export function saveLayoutAsDefault(__v2nCtx: PlayerCtx) {
  const set = new Set([__v2nCtx.slots.value.top, __v2nCtx.slots.value.bottom, __v2nCtx.slots.value.right])
  if (set.size !== 3) {
    ElMessage.warning(tr('player.5fbbd416'))
    return
  }
  // 槽位 + 编辑时拖出的列宽/行高一起存为默认（用户口径：编辑所见 = 重置布局后所见）
  saveDefaultLayout({ slots: { ...__v2nCtx.slots.value }, colRight: __v2nCtx.colRight.value, rowTop: __v2nCtx.rowTop.value })
  __v2nCtx.layoutEditMode.value = false
  __v2nCtx.layoutEditSnapshot = null
  ElMessage.success(tr('player.d5fbc7bf'))
  // ★2026-12-05-17 修复：原来 replace 到不带 query 的 /player/:id，会把 from=settings 冲掉，
  //  顶栏返回按钮就从「设置」变回「工作台」。保留 query（只去掉 layoutEdit），从哪进回哪。
  const q = { ...__v2nCtx.route.query }
  delete q.layoutEdit
  __v2nCtx.router.replace({ path: `/player/${__v2nCtx.taskId}`, query: q })
}

export function cancelLayoutEdit(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.layoutEditSnapshot) {
    __v2nCtx.slots.value = { ...__v2nCtx.layoutEditSnapshot.slots }
    __v2nCtx.colRight.value = __v2nCtx.layoutEditSnapshot.colRight
    __v2nCtx.rowTop.value = __v2nCtx.layoutEditSnapshot.rowTop
  }
  __v2nCtx.layoutEditMode.value = false
  __v2nCtx.layoutEditSnapshot = null
  const q = { ...__v2nCtx.route.query }
  delete q.layoutEdit
  __v2nCtx.router.replace({ path: `/player/${__v2nCtx.taskId}`, query: q })
}

export function resetToDefaultInEdit(__v2nCtx: PlayerCtx) {
  const d = loadDefaultLayout()
  __v2nCtx.slots.value = { ...d.slots }
  __v2nCtx.colRight.value = d.colRight
  __v2nCtx.rowTop.value = d.rowTop
  ElMessage.success(tr('player.0ea012d2'))
}

export function resetLayout(__v2nCtx: PlayerCtx) {
  // ★2026-12-05-17：默认值每次现读（保存为默认后立刻生效）；
  //  若用户在编辑态保存过列宽/行高，重置时也一并还原成那套尺寸，否则才走下面的按比例自动计算。
  const d = loadDefaultLayout()
  __v2nCtx.slots.value = { ...d.slots }
  __v2nCtx.colRight.value = d.colRight
  __v2nCtx.rowTop.value = d.rowTop
  const hasSavedSize = d.colRight != null || d.rowTop != null
  const aspect = __v2nCtx.videoPane.value?.videoAspect ?? null
  const el = __v2nCtx.layoutEl.value
  if (!hasSavedSize && aspect && aspect >= 1 && __v2nCtx.slots.value.top === 'video' && el) {
    const rect = el.getBoundingClientRect()
    const SPLIT_V = 5
    const SLOT_PAD_X = 20
    const SLOT_HEAD_H = 24
    const BOTTOM_MIN = 200
    const defRight = Math.max(320, Math.floor((rect.width - SPLIT_V) / 2))
    const defLeft = Math.max(__v2nCtx.MIN_LEFT_COL, rect.width - defRight - SPLIT_V)
    const defTop = Math.floor((rect.height - SPLIT_V) / 2)
    const availH = Math.max(120, defTop - SLOT_HEAD_H) // 槽内可用画面高
    const needH = Math.round((defLeft - SLOT_PAD_X) / aspect) // 宽度撑满所需画面高
    if (needH <= availH) {
      // 宽度撑满：抬高上排到刚好容纳画面
      const total = needH + SLOT_HEAD_H
      if (total >= __v2nCtx.MIN_TOP_ROW && total <= rect.height - BOTTOM_MIN) __v2nCtx.rowTop.value = total
    } else {
      // 高度受限：收窄左列，令画面按可用高度等比铺满（依旧零黑边）
      const videoW = Math.round(availH * aspect)
      const leftW = videoW + SLOT_PAD_X
      const rightW = rect.width - leftW - SPLIT_V
      if (leftW >= __v2nCtx.MIN_LEFT_COL && rightW >= __v2nCtx.MIN_RIGHT_COL) __v2nCtx.colRight.value = rightW
    }
  }
  __v2nCtx.persistLayout()
  ElMessage.success(tr('player.cb200b45'))
}

export function onDragStart(__v2nCtx: PlayerCtx, s: SlotKey, e: DragEvent) {
  __v2nCtx.dragFrom.value = s
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'move'
    e.dataTransfer.setData('text/plain', s)
  }
}

export function onDragEnd(__v2nCtx: PlayerCtx) {
  __v2nCtx.dragFrom.value = null
  __v2nCtx.dropTarget.value = null
}

export function isDropTarget(__v2nCtx: PlayerCtx, s: SlotKey) {
  return __v2nCtx.dropTarget.value === s && __v2nCtx.dragFrom.value !== null && __v2nCtx.dragFrom.value !== s
}

export function onDropTo(__v2nCtx: PlayerCtx, s: SlotKey) {
  const from = __v2nCtx.dragFrom.value
  if (from && from !== s) {
    const tmp = __v2nCtx.slots.value[s]
    __v2nCtx.slots.value[s] = __v2nCtx.slots.value[from]
    __v2nCtx.slots.value[from] = tmp
    __v2nCtx.persistLayout()
  }
  __v2nCtx.onDragEnd()
}

export function startV(__v2nCtx: PlayerCtx, e: PointerEvent) {
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  const move = (ev: PointerEvent) => {
    const el = __v2nCtx.layoutEl.value
    if (!el) return
    const rect = el.getBoundingClientRect()
    __v2nCtx.colRight.value = Math.min(Math.max(rect.right - ev.clientX - 18, __v2nCtx.MIN_RIGHT_COL), rect.width - __v2nCtx.MIN_LEFT_COL)
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    __v2nCtx.persistLayout()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
}

export function startH(__v2nCtx: PlayerCtx, e: PointerEvent) {
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  const move = (ev: PointerEvent) => {
    const el = __v2nCtx.layoutEl.value
    if (!el) return
    const rect = el.getBoundingClientRect()
    __v2nCtx.rowTop.value = Math.min(Math.max(ev.clientY - rect.top, __v2nCtx.MIN_TOP_ROW), rect.height - 200)
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    __v2nCtx.persistLayout()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
}

export function onViewportResize(__v2nCtx: PlayerCtx) {
  __v2nCtx.viewportW.value = window.innerWidth
  __v2nCtx.viewportH.value = window.innerHeight
}

/**
 * 总结/导图头布局模式测量：中文沿用 600(icon)/460(stack) 阈值；
 * 英文文案较长（Overview/Summary/Mindmap/Quick note + Summary timestamps/Regenerate/Full page 等），
 * 2026-12-30：<1100 用单行图标态（保留页签文字，工具按钮只显图标+tooltip，不换行不压页签），
 * 仅极窄桌面面板 <520 才回落 stack；≥1100 恢复同排完整文字。
 */
export function measureSumHead(__v2nCtx: PlayerCtx) {
  const el = __v2nCtx.sumPanelEl.value
  if (!el || isNarrow.value || isLandscapePhone.value) {
    __v2nCtx.sumHeadMode.value = 'full'
    return
  }
  const w = el.clientWidth
  const en = getLocale() === 'en'
  const stackBp = en ? 520 : __v2nCtx.SUM_STACK_BP
  const iconBp = en ? 1100 : __v2nCtx.SUM_ICON_BP
  __v2nCtx.sumHeadMode.value = w < stackBp ? 'stack' : w < iconBp ? 'icon' : 'full'
}

export function setSumPanelRef(__v2nCtx: PlayerCtx, el: unknown) {
  const next = (el as HTMLElement | null) ?? null
  const prev = __v2nCtx.sumPanelEl.value
  if (prev && prev !== next) __v2nCtx.sumRo?.unobserve(prev)
  __v2nCtx.sumPanelEl.value = next
  if (next) {
    if (!__v2nCtx.sumRo) __v2nCtx.sumRo = new ResizeObserver(() => __v2nCtx.measureSumHead())
    __v2nCtx.sumRo.observe(next)
    __v2nCtx.measureSumHead()
  }
}

export function onWide(__v2nCtx: PlayerCtx, v: boolean) {
  __v2nCtx.wideMode.value = v
  if (v) __v2nCtx.layoutEl.value?.scrollTo({ top: 0 })
}

export function toggleWideMode(__v2nCtx: PlayerCtx) {
  __v2nCtx.onWide(!__v2nCtx.wideMode.value)
}

export function onSumSeek(__v2nCtx: PlayerCtx, t: number) {
  __v2nCtx.videoPane.value?.seekTo(t, true)
}

export function startSumEdit(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.regenState.value) return
  const note = __v2nCtx.note.value
  // 显示译文时编辑该语言译文（原文始终保留）；显示原文时编辑原文。没有总结也允许从零手写原文
  const shown = __v2nCtx.sumShownLang.value
  const version = shown === 'source' ? null : (__v2nCtx.sumVersions.value[shown] ?? null)
  __v2nCtx.sumEditTarget.value = version ? shown : 'source'
  __v2nCtx.sumEditText.value = version ? version.text : (note?.summaryMd || '')
  __v2nCtx.sumEditMode.value = 'live'
  __v2nCtx.sumOutlineOpen.value = false
  __v2nCtx.sumToolsOpen.value = false
  __v2nCtx.sumEditOutline.value = []
  __v2nCtx.sumEditApi.value = null
  __v2nCtx.sumEditing.value = true
}

export function onSumEditSaved(
  __v2nCtx: PlayerCtx,
  payload: {
    md: string
    target?: 'source' | 'translation'
    lang?: string | null
    mapTree?: unknown
    revision?: string | null
    mapStale?: boolean
    translation?: NoteVO['translation']
  },
) {
  const note = __v2nCtx.note.value
  if (!note) return
  applyTranslationState(__v2nCtx, payload.translation)
  if (payload.target === 'translation') {
    // 编辑译文不覆盖原文/导图过期标记，译文版本与同步状态已随翻译状态更新
    return
  }
  note.summaryMd = payload.md
  note.hasSummary = !!(payload.md || '').trim()
  if (payload.mapTree !== undefined) note.mapTree = payload.mapTree as NoteVO['mapTree']
  if (payload.revision !== undefined) note.summaryRevision = payload.revision
  // 解耦后编辑总结保存不再自动重建导图：标记导图待更新（后端未给字段时按 true 兜底）
  note.mapStale = payload.mapStale ?? true
}

export function finishSumEdit(__v2nCtx: PlayerCtx) {
  __v2nCtx.sumEditing.value = false
  __v2nCtx.sumEditText.value = ''
  __v2nCtx.sumEditMode.value = 'live'
  __v2nCtx.sumEditTarget.value = 'source'
  __v2nCtx.sumOutlineOpen.value = false
  __v2nCtx.sumToolsOpen.value = false
  __v2nCtx.sumEditOutline.value = []
  __v2nCtx.sumEditApi.value = null
}

export function onHistRestored(__v2nCtx: PlayerCtx, what: 'summary' | 'cues', restoredCues?: { s: number; e: number; t: string }[]) {
  if (what === 'cues' && restoredCues) __v2nCtx.cues.value = restoredCues
  __v2nCtx.refreshNote()
}

export function regenerating(__v2nCtx: PlayerCtx, t: RegenTarget) {
  return __v2nCtx.regenState.value?.targets.includes(t) ?? false
}

export async function askRegen(__v2nCtx: PlayerCtx, target: RegenDialogTarget) {
  if (__v2nCtx.regenState.value) return
  if (__v2nCtx.sumEditing.value) {
    ElMessage.warning(tr('player.86349002'))
    return
  }
  // #107：导图由文稿直出、不再依赖总结，缺少总结也可直接重构导图（缺文稿时由后端返回可读校验错误）
  const askTarget = target
  __v2nCtx.regenAskMessage.value = regenConfirmMessage(askTarget)
  __v2nCtx.regenAskTarget.value = askTarget
  __v2nCtx.regenPresetLinkMindmap.value = false
  __v2nCtx.regenTemplateId.value = __v2nCtx.note.value?.templateId ?? 0
  __v2nCtx.regenAskVisible.value = true
  if (!__v2nCtx.regenTemplatesLoaded) {
    __v2nCtx.regenTemplatesLoaded = true
    try {
      __v2nCtx.regenTemplates.value = await listTemplates()
      __v2nCtx.regenTemplateId.value = normalizeRegenTemplateId(__v2nCtx.regenTemplateId.value, __v2nCtx.regenTemplates.value)
    } catch {
      __v2nCtx.regenTemplates.value = [] // 模板列表加载失败不阻塞重新生成
    }
  }
}

/** 重构确认面板回调：payload.targets 已按关联勾选组合好（默认不关联下游）；templateId 仅在含总结时下发 */
export async function onRegenDialogConfirm(
  __v2nCtx: PlayerCtx,
  payload: { targets: RegenTarget[]; templateId?: number },
) {
  __v2nCtx.regenAskVisible.value = false
  const targets = Array.isArray(payload?.targets) ? payload.targets : []
  if (!targets.length) return
  // 重新生成文稿：按设置决定是否顺带清空该视频的句子收藏/笔记（有数据且开了提示时先询问）
  let clearLearn = false
  if (targets.includes('transcript') && __v2nCtx.regenClearLearn.value) {
    clearLearn = true
    if ((__v2nCtx.sentFavs.value.size > 0 || __v2nCtx.sentNotes.value.size > 0) && __v2nCtx.regenClearPrompt.value) {
      try {
        await ElMessageBox.confirm(
          tr('player.48eb0076'),
          tr('player.179b80bb'),
          { confirmButtonText: tr('player.9e1c6cb8'), cancelButtonText: tr('player.bb29b920'), type: 'warning' },
        )
      } catch {
        clearLearn = false // 用户选择保留：重生成后按时间戳重映射
      }
    }
  }
  __v2nCtx.startRegen(targets, payload.templateId, clearLearn)
}

export async function startRegen(__v2nCtx: PlayerCtx, targets: RegenTarget[], templateId?: number, clearLearn?: boolean) {
  if (__v2nCtx.regenState.value) return
  try {
    await regenTask(__v2nCtx.taskId, targets, templateId, clearLearn)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.78263482'))
    return
  }
  __v2nCtx.regenState.value = { targets, status: 'PENDING', progress: 0, detail: tr('player.b5a9317f') }
  __v2nCtx.pollRegen()
  __v2nCtx.regenTimer = window.setInterval(__v2nCtx.pollRegen, 3000)
}

export async function pollRegen(__v2nCtx: PlayerCtx) {
  try {
    const t = await getTask(__v2nCtx.taskId)
    if (!__v2nCtx.regenState.value) return
    __v2nCtx.regenState.value.status = t.status
    __v2nCtx.regenState.value.progress = t.progress
    __v2nCtx.regenState.value.detail = t.stepDetail || ''
    if (t.status === 'DONE' || t.status === 'FAILED') {
      __v2nCtx.stopRegenWatch()
      const failed = t.status === 'FAILED'
      await __v2nCtx.refreshNote()
      if (failed) ElMessage.error(tr('player.0f550960', [t.errorMsg || tr('player.5838557c')]))
      else ElMessage.success(tr('player.5b6a0016'))
      __v2nCtx.regenState.value = null
    }
  } catch {
    // 单次轮询失败（网络抖动/续期中）忽略，等下一轮
  }
}

export function stopRegenWatch(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.regenTimer != null) {
    window.clearInterval(__v2nCtx.regenTimer)
    __v2nCtx.regenTimer = null
  }
}

export function isEnglishCues(__v2nCtx: PlayerCtx): boolean {
  let text = ''
  for (const c of __v2nCtx.cues.value) {
    text += (c.t ?? '') + ' '
    if (text.length >= 5000) break
  }
  text = text.slice(0, 5000)
  let letters = 0
  let total = 0
  for (const ch of text) {
    if (/\s/.test(ch)) continue
    total++
    if (/[a-zA-Z]/.test(ch)) letters++
  }
  return total > 0 && letters / total > 0.6
}

export async function maybeGenChunks(__v2nCtx: PlayerCtx) {
  // regen 进行中/笔记未加载/无文稿/已有标注/不可编辑（买家看平台内容）→ 不触发
  if (__v2nCtx.regenState.value || !__v2nCtx.note.value || !__v2nCtx.cues.value.length) return
  if (__v2nCtx.note.value.chunks?.chunks?.length) return
  if (!__v2nCtx.canEdit.value) return
  if (!__v2nCtx.isEnglishCues()) {
    ElMessage.info(tr('player.5348a8b0'))
    return
  }
  __v2nCtx.startRegen(['chunks'])
}

function applyHistoryContent(__v2nCtx: PlayerCtx, type: string, content: HistoryContentVO): boolean {
  if (type === 'cues' && content.cues?.length) {
    __v2nCtx.cues.value = content.cues
    return true
  }
  if (type === 'summary' && content.text) {
    __v2nCtx.note.value!.summaryMd = content.text
    return true
  }
  if (type === 'map' && content.mapTree) {
    __v2nCtx.note.value!.mapTree = content.mapTree
    return true
  }
  if (type === 'vocab' && content.vocab) {
    __v2nCtx.note.value!.vocab = content.vocab
    return true
  }
  return false
}

async function fillHistoryType(__v2nCtx: PlayerCtx, type: string, h: { id: number }, state: { filled: boolean }) {
  try {
    const content = await getTaskHistoryContent(__v2nCtx.taskId, h.id)
    if (applyHistoryContent(__v2nCtx, type, content)) state.filled = true
  } catch {
    // 单项快照读取失败跳过
  }
}

export async function fillFromHistory(__v2nCtx: PlayerCtx) {
  if (!__v2nCtx.note.value) return
  let list: { id: number; type: string }[] = []
  try {
    list = await getTaskHistory(__v2nCtx.taskId)
  } catch {
    return // 历史接口失败按无旧内容处理
  }
  if (!list.length) return
  const need: string[] = []
  if (!__v2nCtx.cues.value.length && __v2nCtx.histLatest(list, 'cues')) need.push('cues')
  if (!__v2nCtx.note.value.summaryMd?.trim() && __v2nCtx.histLatest(list, 'summary')) need.push('summary')
  // 导图生成失败（mapError）时展示「导图生成失败」原因占位，不用历史旧图盖掉失败提示
  if (!__v2nCtx.note.value.mapError && !__v2nCtx.note.value.mapTree && __v2nCtx.histLatest(list, 'map')) need.push('map')
  if (!__v2nCtx.note.value.vocab && __v2nCtx.histLatest(list, 'vocab')) need.push('vocab')
  if (!need.length) {
    __v2nCtx.showingOld.value = false // 产物齐全（重新生成已完成）→ 不再是旧内容展示
    return
  }
  const fillState = { filled: false }
  await Promise.all(
    need.map(async (type) => {
      const h = __v2nCtx.histLatest(list, type)!
      await fillHistoryType(__v2nCtx, type, h, fillState)
    }),
  )
  __v2nCtx.showingOld.value = fillState.filled
}

export async function refreshNote(__v2nCtx: PlayerCtx) {
  try {
    __v2nCtx.note.value = await getNote(__v2nCtx.taskId)
    __v2nCtx.cues.value = __v2nCtx.note.value.cues
    // 刷新/切换任务/译文失效后回原文视图（各语言版本由后端状态提供）
    __v2nCtx.sumDisplayLang.value = 'source'
    __v2nCtx.mapDisplayLang.value = 'source'
    __v2nCtx.sumEditTarget.value = 'source'
    __v2nCtx.sumSyncConflictVisible.value = false
    __v2nCtx.sumSyncConflictLang.value = null
    document.title = `${__v2nCtx.note.value.title || tr('player.462c6304')} · Vid2Note`
    __v2nCtx.activeIdx.value = -1
    // 文稿重生成后译文缓存已被后端失效：重置本地译文并重新拉取/按需补翻
    __v2nCtx.i18nState.zh = null
    __v2nCtx.i18nState.en = null
    __v2nCtx.prevI18nBusy = { zh: false, en: false }
    await __v2nCtx.loadSubtitleI18n()
    __v2nCtx.ensureNeededLangs()
    // 重新生成成功则产物齐全（不再回填）；失败则继续用历史快照兜底显示旧内容
    await __v2nCtx.fillFromHistory()
    // 句子边界已重排（后端已按下标重映射收藏/笔记）：重拉学习数据，旧内存态会贴错句子
    __v2nCtx.loadLearnData()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.b73c9152'))
  }
}

export function activeCueIdxAt(__v2nCtx: PlayerCtx, t: number): number {
  const list = __v2nCtx.cues.value
  const order = __v2nCtx.cueStartOrder.value
  if (!order.length || list[order[0]].s > t) return -1
  let lo = 0
  let hi = order.length - 1
  while (lo < hi) {
    const mid = (lo + hi + 1) >> 1
    if (list[order[mid]].s <= t) lo = mid
    else hi = mid - 1
  }
  return order[lo]
}

export function reportWatchNow(__v2nCtx: PlayerCtx, extra?: { fresh?: boolean }) {
  const t = __v2nCtx.videoPane.value?.currentTime()
  if (t == null || !Number.isFinite(t)) return
  let delta = 0
  if (__v2nCtx.playingSince != null) {
    delta = Math.min(30, Math.max(0, (Date.now() - __v2nCtx.playingSince) / 1000)) // 前端同口径钳 30s 双保险
    __v2nCtx.playingSince = Date.now()
  }
  reportHistory({
    taskId: __v2nCtx.taskId,
    position: t,
    duration: __v2nCtx.note.value?.duration ?? undefined,
    device: isNarrow.value ? tr('player.7eaa3b90') : tr('player.837af0da'),
    deltaSeconds: Math.round(delta * 10) / 10,
    fresh: extra?.fresh,
  }).catch(() => {}) // 历史上报失败静默（不干扰播放）
}

export function onHistTick(__v2nCtx: PlayerCtx) {
  const playing = !!__v2nCtx.videoPane.value?.isPlaying
  // 起播沿：本会话首次起播发 fresh=true（计播放次数）；会话内暂停后恢复只重设锚点不再计次
  if (playing && !__v2nCtx.histWasPlaying) {
    if (!__v2nCtx.freshSent) {
      __v2nCtx.freshSent = true
      __v2nCtx.playingSince = Date.now()
      __v2nCtx.lastHistAt = Date.now()
      __v2nCtx.reportWatchNow({ fresh: true })
    } else if (__v2nCtx.playingSince == null) {
      __v2nCtx.playingSince = Date.now()
    }
  }
  __v2nCtx.histWasPlaying = playing
  if (Date.now() - __v2nCtx.lastHistAt < 15000) return
  if (!playing) return
  __v2nCtx.lastHistAt = Date.now()
  __v2nCtx.reportWatchNow()
}

export function onWatchPause(__v2nCtx: PlayerCtx) {
  // 起播前 metadata 阶段的 pause 抖动不上报（position<1s 无意义），但锚点照清（暂停期间不计时长）
  const t = __v2nCtx.videoPane.value?.currentTime() ?? 0
  if (t >= 1) __v2nCtx.reportWatchNow() // 暂停上报含最后一段净播放（锚点段）
  __v2nCtx.playingSince = null
  // 暂停期间 timeupdate 停发：起播沿检测标志在此同步落位，否则恢复播放检测不到沿、锚点不重置
  __v2nCtx.histWasPlaying = false
}

export function onWatchEnded(__v2nCtx: PlayerCtx) {
  __v2nCtx.reportWatchNow() // ended 前浏览器已发 pause（锚点已清）→ 此条 delta=0，仅补齐 position/最近观看时间
}
