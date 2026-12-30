import { ElMessage } from 'element-plus'
import { regenTask } from '@/api/tasks'
import { listSentFavs, listSentNotes, saveCues, toggleSentFav, getSubtitleI18n, translateSubtitle, saveSubtitleI18n, fetchIpa } from '@/api/learn'
import { type Cue } from '@/api/types'
import { readBack } from '@/utils/nav'
import { type PipSubsSnapshot } from '@/composables/pipKeepalive'
import { type SubLang, type VideoLang } from '@/utils/lang'
import { subPrefs } from '@/stores/subPrefs'
import { learnPrefs } from '@/stores/learnPrefs'
import type { LookupRect } from './PlayerTypes'
import { applyPickRange, mergeSentenceText, type Sentence } from '@/utils/transcript'
import type { PlayerCtx } from './PlayerTypes'
import { t as tr } from '@/i18n'

export function backToWorkbench(__v2nCtx: PlayerCtx) {
  // ★2026-12-08「从哪进回哪」统一口径：优先回到 ?back= 声明的来源页（原样恢复其筛选/搜索/滚动）。
  //   back 由各入口 withBack() 写入；旧链接/直接打开没有 back，才走下面的兼容分支。
  const back = readBack(__v2nCtx.route.query)
  if (back) {
    __v2nCtx.router.push(back)
    return
  }
  // 2026-12-05-12 用户口径「从哪里进来就从哪里出去」：从设置页进布局编辑 → 返回设置；
  // 同时清掉 layoutEdit，避免把编辑态参数带回设置页再误带出去。
  if (__v2nCtx.route.query.from === 'settings') {
    __v2nCtx.router.push({ path: '/settings', query: { tab: 'general' } })
    return
  }
  // 2026-12-05-13：从频道专属页进来 → 返回那个频道页（用户口径「点击后返回创作者视频页面」）
  if (__v2nCtx.route.query.from === 'channel' && __v2nCtx.route.query.subId) {
    __v2nCtx.router.push({
      path: `/channel/${__v2nCtx.route.query.subId}`,
      query: {
        name: __v2nCtx.route.query.name ?? '',
        platform: __v2nCtx.route.query.platform ?? '',
        uid: __v2nCtx.route.query.uid ?? '',
        // 老链接（无 back）按频道页兜底口径补上：频道页「← 订阅」统一走 goChanBack
        back: '/following?tab=channels',
      },
    })
    return
  }
  // 2026-12-06 用户口径「从这里（订阅页已处理）打开视频播放器页面，返回也应该返回到这个页面」：
  // 回订阅页，并把当时所在的板块（动态/频道）带回去。订阅页的板块选择本身也落 localStorage，
  // 两处一致，刷新/回退都不会跳错。
  if (__v2nCtx.route.query.from === 'following') {
    const t = __v2nCtx.route.query.tab === 'channels' ? 'channels' : 'dynamics'
    __v2nCtx.router.push({ path: '/following', query: { tab: t } })
    return
  }
  __v2nCtx.router.push({ path: '/workbench', query: __v2nCtx.route.query })
}

export async function loadSubtitleI18n(__v2nCtx: PlayerCtx) {
  try {
    const s = await getSubtitleI18n(__v2nCtx.taskId)
    // 后端 NON_NULL 序列化：null 字段整键缺失，统一归一为 null
    __v2nCtx.i18nState.zh = s.zh ?? null
    __v2nCtx.i18nState.en = s.en ?? null
    __v2nCtx.i18nBusy.zh = !!s.translatingZh
    __v2nCtx.i18nBusy.en = !!s.translatingEn
    const busyZh = !!s.translatingZh
    const busyEn = !!s.translatingEn
    if (busyZh || busyEn) __v2nCtx.armI18nPoll()
    else __v2nCtx.stopI18nPoll()
    if (__v2nCtx.prevI18nBusy.en && !busyEn) {
      if (s.en) ElMessage.success(tr('player.ce755ace'))
      else if (s.error) ElMessage.error(tr('player.99c1c114', [s.error]))
    }
    if (__v2nCtx.prevI18nBusy.zh && !busyZh) {
      if (s.zh) ElMessage.success(tr('player.846d387a'))
      else if (s.error) ElMessage.error(tr('player.c9f17f08', [s.error]))
    }
    __v2nCtx.prevI18nBusy = { zh: busyZh, en: busyEn }
  } catch {
    /* 状态加载失败不阻塞播放 */
  }
}

export function armI18nPoll(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.i18nPollTimer != null) return
  __v2nCtx.i18nPollTimer = window.setInterval(__v2nCtx.loadSubtitleI18n, 3000)
}

export function stopI18nPoll(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.i18nPollTimer != null) {
    window.clearInterval(__v2nCtx.i18nPollTimer)
    __v2nCtx.i18nPollTimer = undefined
  }
}

export async function ensureSubLang(__v2nCtx: PlayerCtx, lang: VideoLang) {
  if (lang === __v2nCtx.videoLang.value) return
  // #38：译文目标档只有 zh/en——ja/ko 是原文语言标记（上方已按原文语言提前返回），此处收窄
  if (lang !== 'zh' && lang !== 'en') return
  if (__v2nCtx.i18nState[lang] || __v2nCtx.i18nBusy[lang]) return
  __v2nCtx.i18nBusy[lang] = true
  try {
    await translateSubtitle(__v2nCtx.taskId, lang)
    __v2nCtx.armI18nPoll()
  } catch (e) {
    __v2nCtx.i18nBusy[lang] = false
    ElMessage.error(e instanceof Error ? e.message : tr('player.5cd40e6d'))
  }
}

export function ensureNeededLangs(__v2nCtx: PlayerCtx) {
  // 主字幕译文：字幕关闭（sel=off）时不需要；副字幕译文：任一组开着双语就都要（译文共享）
  if (subPrefs.sel !== 'off') __v2nCtx.ensureSubLang(__v2nCtx.mainLang.value)
  if (__v2nCtx.secLang.value || __v2nCtx.transcriptSecLang.value) __v2nCtx.ensureSubLang(subPrefs.sec)
}

export function subTextOf(__v2nCtx: PlayerCtx, lang: VideoLang, idx: number): string {
  const cue = __v2nCtx.cues.value[idx]
  if (!cue) return ''
  if (lang === __v2nCtx.videoLang.value) return cue.t
  // #38：ja/ko 是原文语言标记（译文目标档只有 zh/en），按原文兜底
  if (lang !== 'zh' && lang !== 'en') return cue.t
  return __v2nCtx.i18nMaps.value[lang].get(cue.s) ?? cue.t
}

export function buildPipSubs(__v2nCtx: PlayerCtx): PipSubsSnapshot | null {
  const cs = __v2nCtx.cues.value
  if (!cs.length) return null
  const sec = __v2nCtx.secLang.value
  return {
    subOn: subPrefs.sel !== 'off',
    cues: cs.map((c: Cue, i: number) => ({ start: c.s, end: c.e, main: __v2nCtx.subTextOf(__v2nCtx.mainLang.value, i), sec: sec ? __v2nCtx.subTextOf(sec, i) : '' })),
  }
}

export function onDictPlay(__v2nCtx: PlayerCtx, sent: { s: number; e: number }) {
  __v2nCtx.videoPane.value?.seekTo(sent.s, true, { quiet: true })
  __v2nCtx.dictSent.value = sent
}

export async function loadIpa(__v2nCtx: PlayerCtx) {
  // #38：音标是英语特化件，非英文视频不请求（后端 Latin 词提取空返回 null，前端省一次调用）
  if (!learnPrefs.sentIpa || !__v2nCtx.langCaps.value.sentIpa) {
    __v2nCtx.ipaLines.value = null
    return
  }
  try {
    const vo = await fetchIpa(__v2nCtx.taskId)
    __v2nCtx.ipaLines.value = vo?.ipa ?? null
  } catch {
    __v2nCtx.ipaLines.value = null
  }
}

export async function loadLearnData(__v2nCtx: PlayerCtx) {
  try {
    const [favRows, noteRows] = await Promise.all([listSentFavs(__v2nCtx.taskId), listSentNotes(__v2nCtx.taskId)])
    __v2nCtx.sentFavs.value = new Set(favRows.map((f) => f.sentIdx))
    __v2nCtx.sentNotes.value = new Map(noteRows.map((n) => [n.sentIdx, n.content]))
  } catch {
    /* 学习数据加载失败不阻塞播放 */
  }
}

export function onSentAction(__v2nCtx: PlayerCtx, name: 'explain' | 'fav' | 'note' | 'copy', sentIdx: number) {
  const sent = __v2nCtx.sentences.value.find((s: Sentence) => s.startIdx === sentIdx)
  if (!sent) return
  if (name === 'explain') {
    __v2nCtx.exitTransPick() // 句菜单讲解与选句模式互斥：预选触发句直接开讲
    __v2nCtx.explainInitial.value = [sentIdx]
    __v2nCtx.explainAutostart.value = true
    __v2nCtx.explainVisible.value = true
  } else if (name === 'note') {
    __v2nCtx.noteSentIdx.value = sentIdx
    __v2nCtx.noteDialogVisible.value = true
  } else if (name === 'fav') {
    void __v2nCtx.doToggleFav(sentIdx)
  } else if (name === 'copy') {
    void __v2nCtx.copySentence(sent.text)
  }
}

export async function doToggleFav(__v2nCtx: PlayerCtx, sentIdx: number) {
  try {
    const fav = await toggleSentFav(__v2nCtx.taskId, sentIdx)
    const next = new Set(__v2nCtx.sentFavs.value)
    if (fav) next.add(sentIdx)
    else next.delete(sentIdx)
    __v2nCtx.sentFavs.value = next
    ElMessage.success(fav ? tr('player.7f1402f3') : tr('player.070d25b5'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
  }
}

export async function copySentence(__v2nCtx: PlayerCtx, text: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(tr('player.7a81646d'))
  } catch {
    ElMessage.error(tr('player.a1b681e8'))
  }
}

export function onNoteSaved(__v2nCtx: PlayerCtx, sentIdx: number, content: string) {
  const next = new Map(__v2nCtx.sentNotes.value)
  if (content) next.set(sentIdx, content)
  else next.delete(sentIdx)
  __v2nCtx.sentNotes.value = next
}

export function onFavToggled(__v2nCtx: PlayerCtx, sentIdx: number, fav: boolean) {
  const next = new Set(__v2nCtx.sentFavs.value)
  if (fav) next.add(sentIdx)
  else next.delete(sentIdx)
  __v2nCtx.sentFavs.value = next
}

export async function onEditSentence(__v2nCtx: PlayerCtx, sentIdx: number, text: string) {
  const sent = __v2nCtx.sentences.value.find((s: Sentence) => s.startIdx === sentIdx)
  if (!sent) return
  const nextCues = mergeSentenceText(__v2nCtx.cues.value, sent, text)
  try {
    await saveCues(__v2nCtx.taskId, nextCues)
    __v2nCtx.cues.value = nextCues
    ElMessage.success(tr('player.a1f76488'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.88076f99'))
  }
}

export async function onEditTranslation(__v2nCtx: PlayerCtx, sentIdx: number, lang: SubLang, text: string) {
  const sent = __v2nCtx.sentences.value.find((s: Sentence) => s.startIdx === sentIdx)
  if (!sent) return
  const keys: number[] = []
  for (let i = sent.startIdx; i <= sent.endIdx; i++) keys.push(__v2nCtx.cues.value[i].s)
  const prev = __v2nCtx.i18nState[lang] ?? []
  const kept = prev.filter((c: Cue) => !keys.includes(c.s))
  let next: Cue[]
  const t = text.trim()
  if (!t) {
    next = [...kept].sort((a, b) => a.s - b.s)
  } else {
    // 整句译文按句内各 cue 原文字符占比切成片段（保持叠加字幕逐段节奏），以 cue.s 为键写回
    const weights = keys.map((_, i) => Math.max((__v2nCtx.cues.value[sent.startIdx + i].t || '').length, 1))
    const total = weights.reduce((a, b) => a + b, 0)
    const cutPoints: number[] = []
    let acc = 0
    for (let i = 0; i < weights.length - 1; i++) {
      acc += weights[i]
      cutPoints.push(Math.round((t.length * acc) / total))
    }
    let pos = 0
    const span = Math.max(__v2nCtx.cues.value[sent.endIdx].e - sent.s, 0.2)
    let time = sent.s
    const slices: Cue[] = keys.map((k, i) => {
      const end = i === keys.length - 1 ? t.length : cutPoints[i]
      const sliceText = t.slice(pos, end).trim() || t.slice(pos, pos + 1)
      pos = end
      const dur = i === keys.length - 1 ? __v2nCtx.cues.value[sent.endIdx].e - time : (span * weights[i]) / total
      const cue = { s: k, e: Math.round((time + dur) * 100) / 100, t: sliceText }
      time += dur
      return cue
    })
    next = [...kept, ...slices].sort((a, b) => a.s - b.s)
  }
  try {
    await saveSubtitleI18n(__v2nCtx.taskId, lang, next)
    __v2nCtx.i18nState[lang] = next
    ElMessage.success(tr('player.74327f29'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.44a51266'))
  }
}

export async function genVocab(__v2nCtx: PlayerCtx) {
  try {
    await regenTask(__v2nCtx.taskId, ['vocab'])
    ElMessage.success(tr('player.1d5fde72'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.78263482'))
  }
}

export function onToolView(__v2nCtx: PlayerCtx, v: 'subs' | 'favs' | 'vocab' | 'dict') {
  __v2nCtx.transView.value = __v2nCtx.transView.value === v ? 'subs' : v
}

export function onToolExplain(__v2nCtx: PlayerCtx) {
  // 选句式讲解：首点进入选句模式（句行点击打勾，功能区替换为选句条），「完成」确认开讲；← / Esc 取消。
  // 进入时词汇视图切回字幕、编辑模式自动取消（已收藏句视图保留，可正常选句）；
  // 文章模式临时切到字幕态选句，退出选句自动还原文章态
  if (!__v2nCtx.transPickMode.value) {
    __v2nCtx.transPickWasArticle = __v2nCtx.transcriptMode.value === 'article'
    if (__v2nCtx.transPickWasArticle) __v2nCtx.transcriptMode.value = 'subtitle'
    if (__v2nCtx.transView.value === 'vocab') __v2nCtx.transView.value = 'subs'
    __v2nCtx.editMode.value = false
    __v2nCtx.transPickMode.value = true
    __v2nCtx.transPicked.value = new Set()
    return
  }
  if (!__v2nCtx.transPicked.value.size) return
  // 完成校验：所选句必须连续（中间取消会留下空洞）
  const orders = [...__v2nCtx.transPicked.value].map((s) => __v2nCtx.sentOrderMap.value.get(s) ?? -1).sort((a, b) => a - b)
  if (orders[0] < 0 || orders[orders.length - 1] - orders[0] + 1 !== orders.length) {
    ElMessage.warning(tr('player.5a7452bc'))
    return
  }
  __v2nCtx.explainInitial.value = [...__v2nCtx.transPicked.value]
  __v2nCtx.explainAutostart.value = true
  __v2nCtx.explainVisible.value = true
  __v2nCtx.exitTransPick()
}

export function exitTransPick(__v2nCtx: PlayerCtx) {
  __v2nCtx.transPickMode.value = false
  __v2nCtx.transPicked.value = new Set()
  if (__v2nCtx.transPickWasArticle) {
    __v2nCtx.transPickWasArticle = false
    __v2nCtx.transcriptMode.value = 'article' // 选句前的文章态还原
  }
}

export function onTransPick(__v2nCtx: PlayerCtx, sentIdx: number) {
  // 连续区间模型：点远处句自动补齐中间句；点已选句取消它及其后（详见 utils/transcript applyPickRange）
  const r = applyPickRange(__v2nCtx.transPicked.value, __v2nCtx.sentences.value, sentIdx)
  if (!r.ok) {
    if (r.msg) ElMessage.warning(r.msg)
    return
  }
  __v2nCtx.transPicked.value = r.next!
}

export function onToolEdit(__v2nCtx: PlayerCtx) {
  __v2nCtx.editMode.value = !__v2nCtx.editMode.value
}

export function onOverlayAction(__v2nCtx: PlayerCtx, name: 'explain' | 'fav' | 'note' | 'copy') {
  const info = __v2nCtx.learnActiveInfo.value
  if (info) __v2nCtx.onSentAction(name, info.startIdx)
}

export function clearRepeatPause(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.repeatPauseTimer != null) {
    window.clearTimeout(__v2nCtx.repeatPauseTimer)
    __v2nCtx.repeatPauseTimer = undefined
  }
  __v2nCtx.repeatPausing.value = false
}

export function currentSentenceIdx(__v2nCtx: PlayerCtx, t: number): number {
  const list = __v2nCtx.sentences.value
  let idx = -1
  for (let i = 0; i < list.length; i++) {
    if (list[i].s <= t + 0.001) idx = i
    else break
  }
  return idx
}

export function seekSentence(__v2nCtx: PlayerCtx, i: number, quiet = false) {
  const list = __v2nCtx.sentences.value
  if (!list.length) return
  const clamped = Math.min(Math.max(i, 0), list.length - 1)
  __v2nCtx.repeatSentIdx.value = clamped
  __v2nCtx.activeIdx.value = list[clamped].startIdx
  __v2nCtx.videoPane.value?.seekTo(list[clamped].s, true, quiet ? { quiet: true } : undefined)
}

export function learnPrev(__v2nCtx: PlayerCtx) {
  if (!__v2nCtx.sentences.value.length) return
  __v2nCtx.seekSentence(__v2nCtx.currentSentenceIdx(__v2nCtx.videoPane.value?.currentTime() ?? 0) - 1)
}

export function learnNext(__v2nCtx: PlayerCtx) {
  if (!__v2nCtx.sentences.value.length) return
  const i = __v2nCtx.currentSentenceIdx(__v2nCtx.videoPane.value?.currentTime() ?? 0)
  __v2nCtx.seekSentence(i < 0 ? 0 : i + 1)
}

export function toggleSentenceRepeat(__v2nCtx: PlayerCtx) {
  __v2nCtx.sentenceRepeat.value = !__v2nCtx.sentenceRepeat.value
  if (!__v2nCtx.sentenceRepeat.value) __v2nCtx.clearRepeatPause()
  if (__v2nCtx.sentenceRepeat.value) {
    __v2nCtx.ab.active = false
    // 开启即回到当前句开头重听，并锁定该句为复读目标（按 Q 属程序化跳转，不唤醒控制条）
    __v2nCtx.repeatSentIdx.value = __v2nCtx.currentSentenceIdx(__v2nCtx.videoPane.value?.currentTime() ?? 0)
    if (__v2nCtx.repeatSentIdx.value >= 0) __v2nCtx.seekSentence(__v2nCtx.repeatSentIdx.value, true)
  }
}

export function onDualToggleClick(__v2nCtx: PlayerCtx, e: MouseEvent) {
  const t = e.target as Element
  if (t.closest('.el-switch')) return // 点 switch 本体：交给 EP 自己处理
  const box = e.currentTarget as Element
  box.querySelector<HTMLInputElement>('.el-switch input')?.click()
}

export function toggleMask(__v2nCtx: PlayerCtx) {
  __v2nCtx.maskOn.value = !__v2nCtx.maskOn.value
}

export function toggleAb(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.ab.a == null || __v2nCtx.ab.b == null) {
    ElMessage.warning(tr('player.a627d21c'))
    __v2nCtx.abPanelVisible.value = true
    return
  }
  __v2nCtx.ab.active = !__v2nCtx.ab.active
  if (__v2nCtx.ab.active) {
    __v2nCtx.sentenceRepeat.value = false
    __v2nCtx.videoPane.value?.seekTo(__v2nCtx.ab.a, true, { quiet: true }) // 程序化跳到 A 点（按 E 属键盘操作，不唤醒控制条）
  }
}

export function openAbPanel(__v2nCtx: PlayerCtx) {
  __v2nCtx.abPanelVisible.value = true
}

export function clearAbRange(__v2nCtx: PlayerCtx) {
  __v2nCtx.ab.active = false
  __v2nCtx.ab.a = null
  __v2nCtx.ab.b = null
}

export function onAbApplied(__v2nCtx: PlayerCtx, a: number, b: number) {
  __v2nCtx.ab.a = a
  __v2nCtx.ab.b = b
  __v2nCtx.ab.active = true
  __v2nCtx.sentenceRepeat.value = false
  __v2nCtx.abPanelVisible.value = false
  __v2nCtx.videoPane.value?.seekTo(__v2nCtx.ab.a, true, { quiet: true }) // 程序化跳到 A 点（面板应用区间，不唤醒控制条）
}

export function popupPos(__v2nCtx: PlayerCtx, ev: MouseEvent): { x: number; y: number } {
  if (!__v2nCtx.paneFullscreen.value) return { x: ev.clientX, y: ev.clientY }
  const el = __v2nCtx.videoPane.value?.paneEl
  if (!el) return { x: ev.clientX, y: ev.clientY }
  const r = el.getBoundingClientRect()
  return { x: ev.clientX - r.left, y: ev.clientY - r.top }
}

export function tokenRectOf(__v2nCtx: PlayerCtx, target: EventTarget | null): LookupRect | undefined {
  if (!(target instanceof Element)) return undefined
  const r = target.getBoundingClientRect()
  if (!__v2nCtx.paneFullscreen.value) return { left: r.left, top: r.top, right: r.right, bottom: r.bottom }
  const pr = __v2nCtx.videoPane.value?.paneEl?.getBoundingClientRect()
  if (!pr) return { left: r.left, top: r.top, right: r.right, bottom: r.bottom }
  return { left: r.left - pr.left, top: r.top - pr.top, right: r.right - pr.left, bottom: r.bottom - pr.top }
}

export function detachLookupToken(__v2nCtx: PlayerCtx) {
  if (__v2nCtx.lookupToken) {
    __v2nCtx.lookupToken.removeEventListener('mouseenter', __v2nCtx.cancelLookupClose)
    __v2nCtx.lookupToken.removeEventListener('mouseleave', __v2nCtx.armLookupClose)
    __v2nCtx.lookupToken = null
  }
}

export function closeLookup(__v2nCtx: PlayerCtx) {
  window.clearTimeout(__v2nCtx.lookupCloseTimer)
  __v2nCtx.popupZoneHovered = false
  __v2nCtx.detachLookupToken()
  __v2nCtx.lookup.value = null
  __v2nCtx.lookupPinned.value = false
  if (__v2nCtx.resumeAfterLookup) {
    __v2nCtx.resumeAfterLookup = false
    __v2nCtx.videoPane.value?.playAll()
  }
}

export function onPopupZoneEnter(__v2nCtx: PlayerCtx) {
  __v2nCtx.popupZoneHovered = true
  __v2nCtx.cancelLookupClose()
}

export function onPopupZoneLeave(__v2nCtx: PlayerCtx) {
  __v2nCtx.popupZoneHovered = false
  __v2nCtx.armLookupClose()
}

export function armLookupClose(__v2nCtx: PlayerCtx) {
  if (!__v2nCtx.lookup.value || __v2nCtx.lookupPinned.value || __v2nCtx.popupZoneHovered) return
  window.clearTimeout(__v2nCtx.lookupCloseTimer)
  __v2nCtx.lookupCloseTimer = window.setTimeout(() => {
    if (__v2nCtx.lookup.value && !__v2nCtx.lookupPinned.value) __v2nCtx.closeLookup()
  }, 220)
}

export function cancelLookupClose(__v2nCtx: PlayerCtx) {
  window.clearTimeout(__v2nCtx.lookupCloseTimer)
}

export function onLookup(__v2nCtx: PlayerCtx, word: string, ev: MouseEvent, context?: string) {
  __v2nCtx.cancelLookupClose()
  if (__v2nCtx.lookup.value && __v2nCtx.lookupPinned.value) {
    // 固定中：原位换词（位置不动，同词点击不动作）；确保暂停但沿用首次记录的恢复标志
    if (__v2nCtx.lookup.value.word === word) return
    __v2nCtx.videoPane.value?.pauseAll()
    __v2nCtx.videoPane.value?.blockAutoResume()
    const i = __v2nCtx.activeIdx.value >= 0 ? __v2nCtx.sentOfCueMap.value[__v2nCtx.activeIdx.value] : -1
    __v2nCtx.lookup.value = {
      word,
      x: __v2nCtx.lookup.value.x,
      y: __v2nCtx.lookup.value.y,
      context: context ?? (i >= 0 ? __v2nCtx.sentences.value[i]?.text ?? '' : ''),
      token: __v2nCtx.lookup.value.token,
    }
    return
  }
  if (__v2nCtx.lookup.value?.word === word) {
    __v2nCtx.closeLookup() // 同词再点 = 收起（resumeAfterLookup 保留首次查词记录 → 恢复播放）
    return
  }
  // 新弹窗：记录查词前播放状态并暂停（同词收起路径不能重记，否则已暂停态会把恢复标志冲掉）
  __v2nCtx.resumeAfterLookup = __v2nCtx.videoPane.value?.pauseAll() ?? false
  // 阻断 seek 两段式恢复的兜底 playAll（如 AB 应用/点句跳转后 1.2s 内点词），保证查词暂停不被覆盖
  __v2nCtx.videoPane.value?.blockAutoResume()
  const i = __v2nCtx.activeIdx.value >= 0 ? __v2nCtx.sentOfCueMap.value[__v2nCtx.activeIdx.value] : -1
  __v2nCtx.detachLookupToken()
  const pos = __v2nCtx.popupPos(ev)
  __v2nCtx.lookup.value = {
    word,
    x: pos.x,
    y: pos.y,
    context: context ?? (i >= 0 ? __v2nCtx.sentences.value[i]?.text ?? '' : ''),
    token: __v2nCtx.tokenRectOf(ev.target),
  }
  // 监听触发词：鼠标离开词（未进弹窗）也自动关闭
  if (ev.target instanceof HTMLElement) {
    __v2nCtx.lookupToken = ev.target
    ev.target.addEventListener('mouseenter', __v2nCtx.cancelLookupClose)
    ev.target.addEventListener('mouseleave', __v2nCtx.armLookupClose)
  }
}

export function acquirePauseLease(__v2nCtx: PlayerCtx, id: string) {
  window.clearTimeout(__v2nCtx.pauseResumeTimer) // 取消待执行的恢复（同拍先释放又打开的场景）
  __v2nCtx.pauseResumeTimer = undefined
  __v2nCtx.pauseLeases.add(id)
  if (__v2nCtx.pauseLeaseWasPlaying) {
    // 播放态记账保持粘性：同拍「关菜单又开弹窗」时视频已被首次租约暂停，
    // 不能重拍暂停前状态（会误记为已暂停导致关闭后不恢复），沿用首次快照保持暂停即可
    return
  }
  // #61（2026-12-04）：面板已开时导航进播放器，video 尚未挂载 → pauseAll 返回 false 且租约形同虚设；
  // 记下「待补暂停」，视频就绪（能播放）后再执行一次，避免自动播放把租约绕过。
  if (!__v2nCtx.videoPane.value) {
    __v2nCtx.pendingPauseLease = true
    return
  }
  __v2nCtx.pauseLeaseWasPlaying = __v2nCtx.videoPane.value?.pauseAll() ?? false
  __v2nCtx.videoPane.value?.blockAutoResume()
}

export function flushPendingPauseLease(__v2nCtx: PlayerCtx) {
  if (!__v2nCtx.pendingPauseLease || !__v2nCtx.videoPane.value) return
  if (__v2nCtx.pauseLeases.size === 0) { __v2nCtx.pendingPauseLease = false; return } // 期间面板被关 → 不必暂停
  const pane = __v2nCtx.videoPane.value as unknown as { $el?: HTMLElement }
  const hasVideo = !!(pane.$el?.querySelector('video') ?? document.querySelector('.video-pane video'))
  if (!hasVideo) return // 继续等
  __v2nCtx.pendingPauseLease = false
  __v2nCtx.pauseLeaseWasPlaying = __v2nCtx.videoPane.value.pauseAll() ?? false
  __v2nCtx.videoPane.value.blockAutoResume()
}

export function releasePauseLease(__v2nCtx: PlayerCtx, id: string) {
  if (!__v2nCtx.pauseLeases.delete(id)) return
  if (__v2nCtx.pauseLeases.size > 0 || !__v2nCtx.pauseLeaseWasPlaying) return
  // 关菜单又立刻开弹窗（如菜单点「AI 讲解/笔记」）发生在同一 tick：延迟一拍复查，避免闪播
  window.clearTimeout(__v2nCtx.pauseResumeTimer)
  __v2nCtx.pauseResumeTimer = window.setTimeout(() => {
    __v2nCtx.pauseResumeTimer = undefined
    if (__v2nCtx.pauseLeases.size === 0 && __v2nCtx.pauseLeaseWasPlaying) {
      __v2nCtx.pauseLeaseWasPlaying = false
      __v2nCtx.videoPane.value?.playAll()
    }
  }, 60)
}

export function resetPauseLeases(__v2nCtx: PlayerCtx) {
  __v2nCtx.pendingPauseLease = false
  window.clearTimeout(__v2nCtx.pauseResumeTimer)
  __v2nCtx.pauseLeases.clear()
  __v2nCtx.pauseLeaseWasPlaying = false
}
