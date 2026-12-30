import { ElMessage, ElMessageBox } from 'element-plus'
import { getTask, archiveTask, setTaskCategory, listCategories, createCategory, renameCategory, deleteCategory, setTaskGroup, listGroups } from '@/api/tasks'
import { subPrefs, setVideoDual } from '@/stores/subPrefs'
import { actionForBinding, eventBinding, isModifierKey } from '@/stores/shortcuts'
import { learnPrefs } from '@/stores/learnPrefs'
import { type CategoryVO, type Cue, type GroupVO } from '@/api/types'
import { type Sentence } from '@/utils/transcript'
import type { PlayerCtx } from './PlayerTypes'
import { t as tr } from '@/i18n'

function applyDictBoundary(__v2nCtx: PlayerCtx, t: number) {
  // 听写播句（P1）：越过句尾自动暂停（听写态要停在那句写；拖走=用户换位置，取消本次登记）
  const ds = __v2nCtx.dictSent.value
  if (!ds) return
  if (t >= ds.e) {
    __v2nCtx.dictSent.value = null
    __v2nCtx.videoPane.value?.pauseAll()
  } else if (t < ds.s - 1) {
    __v2nCtx.dictSent.value = null
  }
}

function clampRepeatCueIdx(__v2nCtx: PlayerCtx, t: number, idx: number): number {
  // 单句复读：文稿高亮与视频字幕叠加钉在复读句的 cue 段内——越过句尾（及复读停顿期间）位置已指向
  // 下一句，不能让文稿/叠加字幕闪到下一句再滚回；复读句内多段字幕仍随播放逐段推进。
  // 窗口与复读循环同一口径（拖出窗口=用户换位置，高亮照常跟随，复读目标在下方分支同步）。
  if (!__v2nCtx.sentenceRepeat.value || __v2nCtx.repeatSentIdx.value < 0) return idx
  const sent = __v2nCtx.sentences.value[__v2nCtx.repeatSentIdx.value]
  if (!sent || t < sent.s - 0.5 || t > sent.e + 2) return idx
  if (idx > sent.endIdx) return sent.endIdx
  if (idx < sent.startIdx) return sent.startIdx
  return idx
}

function finishRepeatLoop(__v2nCtx: PlayerCtx, sent: Sentence, n: number) {
  if (n > 0) {
    __v2nCtx.repeatLoops.value++
    if (__v2nCtx.repeatLoops.value >= n) {
      __v2nCtx.repeatLoops.value = 0
      if (__v2nCtx.repeatSentIdx.value + 1 < __v2nCtx.sentences.value.length) {
        __v2nCtx.seekSentence(__v2nCtx.repeatSentIdx.value + 1, true) // 自动下一句（程序化，不唤醒控制条）
      } else {
        __v2nCtx.sentenceRepeat.value = false
        __v2nCtx.repeatSentIdx.value = -1
      }
    } else {
      __v2nCtx.videoPane.value?.seekTo(sent.s, true, { quiet: true }) // 回句首再听一遍
    }
  } else {
    __v2nCtx.videoPane.value?.seekTo(sent.s, true, { quiet: true }) // 手动模式：回句首重听
  }
}

function scheduleRepeatPause(__v2nCtx: PlayerCtx, sent: Sentence, n: number, pauseMs: number) {
  // 复读完停顿：暂停播放，N 秒后重听/下一句（程序化暂停不唤醒控制条）
  __v2nCtx.repeatPausing.value = true
  __v2nCtx.videoPane.value?.pauseAll(true)
  __v2nCtx.repeatPauseTimer = window.setTimeout(() => {
    __v2nCtx.repeatPauseTimer = undefined
    __v2nCtx.repeatPausing.value = false
    if (!__v2nCtx.sentenceRepeat.value) return
    // 停顿期间被用户接管则放弃自动重听：旧实现到期无条件 finishLoop，
    // 手动续播（空格）或拖到别处仍被拽回句首
    if (__v2nCtx.videoPane.value?.isPlaying) return
    const now = __v2nCtx.videoPane.value?.currentTime() ?? sent.s
    if (now < sent.s - 0.5 || now > sent.e + 2) return
    finishRepeatLoop(__v2nCtx, sent, n)
  }, pauseMs)
}

function handleSentenceRepeatAt(__v2nCtx: PlayerCtx, t: number) {
  if (!__v2nCtx.sentenceRepeat.value) return
  if (__v2nCtx.repeatSentIdx.value < 0) {
    // Q 开启时还没进入任何句子：播放进入句子后自动锁定当前句
    __v2nCtx.repeatSentIdx.value = __v2nCtx.currentSentenceIdx(t)
    return
  }
  const sent = __v2nCtx.sentences.value[__v2nCtx.repeatSentIdx.value]
  if (!sent) return
  if (t < sent.s - 0.5 || t > sent.e + 2) {
    // 用户拖到别处：复读目标跟随新位置
    __v2nCtx.repeatSentIdx.value = __v2nCtx.currentSentenceIdx(t)
    return
  }
  if (t <= sent.e + 0.05) return
  if (__v2nCtx.repeatPausing.value) return // 停顿计时中（已暂停，防御重复触发）
  // 越过句尾：设置了复读遍数时计数，满 N 遍自动下一句（末句播完停止复读）
  const n = learnPrefs.repeatCount
  const pauseMs = (learnPrefs.repeatPauseSec || 0) * 1000
  if (pauseMs > 0) scheduleRepeatPause(__v2nCtx, sent, n, pauseMs)
  else finishRepeatLoop(__v2nCtx, sent, n)
}

export function onTimeUpdate(__v2nCtx: PlayerCtx, t: number) {
  __v2nCtx.onHistTick()
  // seeking 期间与点击后 600ms 内屏蔽抢占（防高亮闪烁回旧位置）
  if (__v2nCtx.videoPane.value?.isSuppressing()) return
  applyDictBoundary(__v2nCtx, t)
  const list = __v2nCtx.cues.value
  if (!list.length) return
  const idx = clampRepeatCueIdx(__v2nCtx, t, __v2nCtx.activeCueIdxAt(t))
  if (idx !== __v2nCtx.activeIdx.value) __v2nCtx.activeIdx.value = idx

  /* ---------- 语言学习：AB 循环 / 逐句复读 ---------- */
  if (__v2nCtx.ab.active && __v2nCtx.ab.a != null && __v2nCtx.ab.b != null && t >= __v2nCtx.ab.b - 0.05) {
    __v2nCtx.videoPane.value?.seekTo(__v2nCtx.ab.a, true, { quiet: true }) // 播过 B 点回到 A 点（程序化回跳不唤醒控制条）
    return
  }
  handleSentenceRepeatAt(__v2nCtx, t)
}

export function onPanelSeek(__v2nCtx: PlayerCtx, t: number) {
  if (__v2nCtx.sentenceRepeat.value) __v2nCtx.repeatSentIdx.value = __v2nCtx.currentSentenceIdx(t)
}

export function onSelect(__v2nCtx: PlayerCtx, _cue: Cue, idx: number) {
  // 拖选文字后松手会派发 click（mousedown 时选区还没建立、mouseup 时非空）——非空选区时不跳句防误触发；
  // 下一次普通点击 mousedown 会先收起选区，跳句恢复（SentRow.onBodyClick 同款守卫兜住两侧入口）
  if ((window.getSelection()?.toString().length ?? 0) > 0) return
  __v2nCtx.activeIdx.value = idx // 乐观高亮，不等 timeupdate，杜绝文稿闪回
  if (__v2nCtx.sentenceRepeat.value) __v2nCtx.repeatSentIdx.value = __v2nCtx.sentOfCueMap.value[idx] ?? -1
  const cue = __v2nCtx.cues.value[idx]
  __v2nCtx.videoPane.value?.seekTo(cue.s, true)
}

export function onPrevCue(__v2nCtx: PlayerCtx) {
  const list = __v2nCtx.sentences.value
  if (!list.length) return
  const t = __v2nCtx.videoPane.value?.currentTime() ?? 0
  let target = 0
  for (let i = 0; i < list.length; i++) {
    if (list[i].s < t - 0.8) target = i
    else break
  }
  __v2nCtx.activeIdx.value = list[target].startIdx
  if (__v2nCtx.sentenceRepeat.value) __v2nCtx.repeatSentIdx.value = target
  __v2nCtx.videoPane.value?.seekTo(list[target].s, true)
}

export function onNextCue(__v2nCtx: PlayerCtx) {
  const list = __v2nCtx.sentences.value
  if (!list.length) return
  const t = __v2nCtx.videoPane.value?.currentTime() ?? 0
  const i = list.findIndex((s: Sentence) => s.s > t + 0.2)
  if (i === -1) return
  __v2nCtx.activeIdx.value = list[i].startIdx
  if (__v2nCtx.sentenceRepeat.value) __v2nCtx.repeatSentIdx.value = i
  __v2nCtx.videoPane.value?.seekTo(list[i].s, true)
}

export function currentSentOrder(__v2nCtx: PlayerCtx): number {
  if (__v2nCtx.activeIdx.value < 0) return -1
  return __v2nCtx.sentOfCueMap.value[__v2nCtx.activeIdx.value] ?? -1
}

function dispatchMediaShortcut(vp: PlayerCtx['videoPane']['value'], action: string): boolean {
  switch (action) {
    case 'playPause':
      vp?.toggle()
      return true
    case 'seekBack':
      vp?.nudge(-5)
      return true
    case 'seekForward':
      vp?.nudge(5)
      return true
    case 'fullscreen':
      vp?.toggleFullscreen()
      return true
    case 'speedCycle':
      vp?.cycleRate()
      return true
    case 'muteToggle':
      vp?.toggleMute()
      return true
    case 'pipToggle':
      void vp?.togglePip()
      return true
    default:
      return false
  }
}

function dispatchLearnShortcut(__v2nCtx: PlayerCtx, action: string): boolean {
  switch (action) {
    case 'sentPrev':
      __v2nCtx.learnPrev()
      return true
    case 'sentNext':
      __v2nCtx.learnNext()
      return true
    case 'repeatOne':
      __v2nCtx.toggleSentenceRepeat()
      return true
    case 'repeatAb':
      __v2nCtx.toggleAb()
      return true
    case 'mask':
      __v2nCtx.toggleMask()
      return true
    default:
      return false
  }
}

function dispatchCurrentShortcut(__v2nCtx: PlayerCtx, action: string): boolean {
  if (action !== 'favCurrent' && action !== 'noteCurrent' && action !== 'explainCurrent') return false
  const si = __v2nCtx.currentSentOrder()
  if (si < 0) {
    ElMessage.warning(tr('player.c8b7a21e'))
    return true
  }
  if (action === 'favCurrent') __v2nCtx.onSentAction('fav', __v2nCtx.sentences.value[si].startIdx)
  else if (action === 'noteCurrent') __v2nCtx.onSentAction('note', __v2nCtx.sentences.value[si].startIdx)
  else __v2nCtx.onSentAction('explain', __v2nCtx.sentences.value[si].startIdx)
  return true
}

function dispatchSubShortcut(__v2nCtx: PlayerCtx, action: string): boolean {
  if (action === 'subToggle') {
    if (subPrefs.sel !== 'off') {
      __v2nCtx.subSelBeforeOff = subPrefs.sel
      if (subPrefs.dual) setVideoDual(false, __v2nCtx.videoLang.value)
      subPrefs.sel = 'off'
    } else {
      subPrefs.sel = __v2nCtx.subSelBeforeOff ?? 'auto'
    }
    return true
  }
  if (action === 'dualToggle') {
    setVideoDual(!subPrefs.dual, __v2nCtx.videoLang.value)
    return true
  }
  return false
}

export function dispatchShortcut(__v2nCtx: PlayerCtx, action: string): boolean {
  const vp = __v2nCtx.videoPane.value
  if (dispatchMediaShortcut(vp, action)) return true
  if (dispatchLearnShortcut(__v2nCtx, action)) return true
  if (dispatchCurrentShortcut(__v2nCtx, action)) return true
  if (dispatchSubShortcut(__v2nCtx, action)) return true
  if (action === 'autoscrollToggle') {
    __v2nCtx.syncScroll.value = !__v2nCtx.syncScroll.value
    return true
  }
  if (action === 'wideMode') {
    __v2nCtx.toggleWideMode()
    return true
  }
  return false
}

export function onKeydown(__v2nCtx: PlayerCtx, e: KeyboardEvent) {
  const target = e.target as HTMLElement | null
  if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable)) {
    return
  }
  // Esc 固定语义：退出讲解选句（弹窗打开时 el-dialog 自己处理 Esc，这里不抢）
  if (e.key === 'Escape') {
    if (__v2nCtx.transPickMode.value && !__v2nCtx.explainVisible.value && !__v2nCtx.noteDialogVisible.value) {
      __v2nCtx.transPickMode.value = false
      __v2nCtx.transPicked.value = new Set()
    }
    return
  }
  // 任意弹窗（AI 讲解/句笔记/AB 面板/PDF/历史/重新生成确认）打开时焦点在弹窗，
  // 播放器快捷键一律让位（2026-11-18 #4：此前 A/B/Q/E/S、空格等会穿透弹窗继续生效）
  if (__v2nCtx.playerModalOpen.value) return
  if (isModifierKey(e)) return
  const action = actionForBinding(eventBinding(e))
  if (!action) return
  if (__v2nCtx.LEARN_ONLY_ACTIONS.has(action) && !__v2nCtx.learnMode.value) return
  if (__v2nCtx.dispatchShortcut(action)) {
    e.preventDefault()
  }
}

export function fmtPublished(__v2nCtx: PlayerCtx, v: string | null | undefined): string {
  if (!v) return '—'
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return v
  const p2 = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())} ${p2(d.getHours())}:${p2(d.getMinutes())}`
}

export function switchTab(__v2nCtx: PlayerCtx, name: 'info' | 'summary' | 'map' | 'quick') {
  __v2nCtx.tab.value = name
  if (name === 'map') __v2nCtx.mapActivated.value = true
}

export function clampLayoutToViewport(__v2nCtx: PlayerCtx) {
  __v2nCtx.onViewportResize()
}

export function onVisChange(__v2nCtx: PlayerCtx) {
  if (document.hidden) {
    __v2nCtx.hiddenWasPlaying = __v2nCtx.videoPane.value?.noteBackgroundStart() ?? false
    if (!__v2nCtx.hiddenWasPlaying) return
    __v2nCtx.hiddenPausedBySetting = learnPrefs.pauseHidden && __v2nCtx.learnMode.value
    if (__v2nCtx.hiddenPausedBySetting) {
      __v2nCtx.videoPane.value?.pauseAll()
    }
  } else {
    if (!__v2nCtx.hiddenWasPlaying) return
    __v2nCtx.hiddenWasPlaying = false
    if (__v2nCtx.hiddenPausedBySetting) {
      __v2nCtx.hiddenPausedBySetting = false
      if (!__v2nCtx.videoPane.value?.isEnded()) __v2nCtx.videoPane.value?.playAll() // 后台期间播完的不从头重放
      return
    }
    __v2nCtx.videoPane.value?.resumeFromBackground()
  }
}

export function onPageFsChange(__v2nCtx: PlayerCtx) {
  __v2nCtx.pageFs.value = document.fullscreenElement != null
  // 2026-12-19：整页全屏状态同步到 html 类（供 CSS 去掉全屏时多余的 body 顶部安全区留白；Android 全屏仍可能上报 env(safe-area-inset-top)）
  document.documentElement.classList.toggle('v2n-page-fs', __v2nCtx.pageFs.value)
}

export function closePlayerMenu(__v2nCtx: PlayerCtx) {
  __v2nCtx.playerMenu.visible = false
}

export async function loadMenuCategories(__v2nCtx: PlayerCtx) {
  try {
    __v2nCtx.menuCategories.value = await listCategories()
  } catch {
    /* 菜单仍可用，失败不打断播放 */
  }
}

export async function refreshTaskMeta(__v2nCtx: PlayerCtx) {
  try {
    __v2nCtx.taskMeta.value = await getTask(__v2nCtx.taskId)
  } catch {
    /* 保留旧值 */
  }
}

export async function onMenuArchive(__v2nCtx: PlayerCtx) {
  const t = __v2nCtx.taskMeta.value
  if (!t) return
  try {
    const next = !t.archived
    await archiveTask(__v2nCtx.taskId, next)
    ElMessage.success(next ? tr('player.46882d89') : tr('player.c59cd6ca'))
    await __v2nCtx.refreshTaskMeta()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
  }
}

export async function onMenuSetCategory(__v2nCtx: PlayerCtx, categoryId: number | null) {
  try {
    await setTaskCategory(__v2nCtx.taskId, categoryId)
    ElMessage.success(categoryId == null ? tr('player.e2a87626') : tr('player.5ffebbe0'))
    await Promise.all([__v2nCtx.refreshTaskMeta(), __v2nCtx.loadMenuCategories()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
  }
}

export async function onMenuNewCategory(__v2nCtx: PlayerCtx) {
  const box = await ElMessageBox.prompt(tr('player.948c0d63'), tr('player.e1b5c0ea'), {
    inputPattern: /\S+/,
    inputErrorMessage: tr('player.6a17f90a'),
    confirmButtonText: tr('player.f0aefd85'),
    cancelButtonText: tr('player.e2700635'),
  }).catch(() => null)
  if (!box) return
  try {
    const c = await createCategory(box.value.trim())
    ElMessage.success(tr('player.0b5fcef4'))
    await __v2nCtx.loadMenuCategories()
    await __v2nCtx.onMenuSetCategory(c.id)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.53d3a367'))
  }
}

export async function onCreateCategoryInline(__v2nCtx: PlayerCtx) {
  const name = __v2nCtx.newCatName.value.trim()
  if (!name) return
  try {
    await createCategory(name)
    __v2nCtx.newCatName.value = ''
    await __v2nCtx.loadMenuCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.53d3a367'))
  }
}

export async function onRenameCategory(__v2nCtx: PlayerCtx, c: CategoryVO) {
  const box = await ElMessageBox.prompt(tr('player.8e4c431b'), tr('player.de5f0b33'), {
    inputValue: c.name,
    inputPattern: /\S+/,
    inputErrorMessage: tr('player.6a17f90a'),
    confirmButtonText: tr('player.4c092f5a'),
    cancelButtonText: tr('player.e2700635'),
  }).catch(() => null)
  if (!box) return
  try {
    await renameCategory(c.id, box.value.trim())
    await __v2nCtx.loadMenuCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.3c2017a0'))
  }
}

export async function onDeleteCategory(__v2nCtx: PlayerCtx, c: CategoryVO) {
  try {
    await ElMessageBox.confirm(
      tr('player.0b3ade08', [c.name]),
      tr('player.52975646'),
      { type: 'warning', confirmButtonText: tr('player.c608b563'), cancelButtonText: tr('player.e2700635') },
    )
  } catch {
    return
  }
  try {
    await deleteCategory(c.id)
    ElMessage.success(tr('player.8c3a6175'))
    await Promise.all([__v2nCtx.loadMenuCategories(), __v2nCtx.refreshTaskMeta()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.6fa03229'))
  }
}

export function toggleMoveExpand(__v2nCtx: PlayerCtx, id: number) {
  const s = new Set(__v2nCtx.moveExpandedIds.value)
  if (s.has(id)) s.delete(id)
  else s.add(id)
  __v2nCtx.moveExpandedIds.value = s
}

export async function openMoveDialog(__v2nCtx: PlayerCtx) {
  __v2nCtx.moveDlg.visible = true
  __v2nCtx.moveDlg.picked = false
  __v2nCtx.moveDlg.target = null
  __v2nCtx.moveDlg.loading = true
  try {
    __v2nCtx.menuGroups.value = await listGroups()
    __v2nCtx.moveExpandedIds.value = new Set(__v2nCtx.menuGroups.value.map((g: GroupVO) => g.id))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.2ed14e9c'))
  } finally {
    __v2nCtx.moveDlg.loading = false
  }
}

export function pickMoveTarget(__v2nCtx: PlayerCtx, id: number | null) {
  if (__v2nCtx.moveCurrentId.value === id) return
  __v2nCtx.moveDlg.target = id
  __v2nCtx.moveDlg.picked = true
}

export async function confirmMove(__v2nCtx: PlayerCtx) {
  if (!__v2nCtx.moveDlg.picked) return
  const target = __v2nCtx.moveDlg.target
  __v2nCtx.moveDlg.visible = false
  try {
    await setTaskGroup(__v2nCtx.taskId, target)
    ElMessage.success(target == null ? tr('player.a5c379b4') : tr('player.852c8495', [__v2nCtx.menuGroups.value.find((g: GroupVO) => g.id === target)?.name ?? tr('player.3aaf60be')]))
    await __v2nCtx.refreshTaskMeta()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.179f6697'))
  }
}

export function onPlayerPointerDown(__v2nCtx: PlayerCtx, e: PointerEvent) {
  __v2nCtx.lastPointerType = e.pointerType || 'mouse'
}

export function onPlayerMenuScroll(__v2nCtx: PlayerCtx, e: Event) {
  if (!__v2nCtx.playerMenu.visible) return
  if (e.target instanceof Element && e.target.closest('.ctx-menu, .ctx-sub')) return
  __v2nCtx.closePlayerMenu()
}

export function onPlayerCtxGlobalClose(__v2nCtx: PlayerCtx, e: Event) {
  if (!__v2nCtx.playerMenu.visible) return
  if (e.target instanceof Element && e.target.closest('.ctx-menu, .ctx-sub')) return
  __v2nCtx.closePlayerMenu()
}

export function onPlayerContextMenu(__v2nCtx: PlayerCtx, e: MouseEvent) {
  __v2nCtx.closePlayerMenu()
  if (__v2nCtx.layoutEditMode.value || __v2nCtx.loading.value || __v2nCtx.loadError.value || !__v2nCtx.note.value) return
  if (__v2nCtx.playerModalOpen.value) return
  if (__v2nCtx.lastPointerType === 'touch') return
  const target = e.target as Element | null
  if (
    target?.closest(
      'input, textarea, select, [contenteditable="true"], button, a, [role="button"], .el-input, .el-textarea, .el-select, .el-switch, .el-checkbox, .el-radio, .el-dropdown, .el-tabs__item, .el-dialog, .el-overlay, .el-message-box, .el-popper, .el-dropdown-menu, .ctx-menu, .ctx-sub, .ai-root, .word-pop, .no-ctx-menu',
    )
  ) {
    return
  }
  // 有文本选区时保留浏览器原生右键（复制/搜索等）
  const sel = window.getSelection()
  if (sel && sel.toString().trim()) return
  e.preventDefault()
  __v2nCtx.playerMenu.x = e.clientX
  __v2nCtx.playerMenu.y = e.clientY
  __v2nCtx.playerMenu.visible = true
  void __v2nCtx.refreshTaskMeta()
  void __v2nCtx.loadMenuCategories()
}
