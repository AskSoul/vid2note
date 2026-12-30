import { ElMessage, ElMessageBox } from 'element-plus'

import { archiveTask, setTaskCategory, listCategories, createCategory, renameCategory, deleteCategory, fetchCategoryCounts } from '@/api/tasks'
import { uiPrefs } from '@/stores/uiPrefs'
import { type CategoryVO, type TaskVO } from '@/api/types'
import { readBack } from '@/utils/nav'
import { workbenchTemplateId } from '@/utils/template'
import { levelStar } from '@/utils/level'
import { saveWbSnapshot, saveChannelSnapshot } from '@/composables/wbSession'
import { followBadge, checkFollowDue, listFollowBacklog, createTaskFromFollowVideo, setFollowVideoState, type FollowVideo } from '@/api/follow'
import { checkCollectionsDue } from '@/api/followCollections'
import type { WorkbenchCtx } from './WorkbenchCtx'
import { t as tr } from '@/i18n'

async function recordFollowBackgroundHit(__v2nCtx: WorkbenchCtx, added: number) {
  // 2026-12-11 用户口径：非订阅页保持静默，但「发现 N 个新视频」的提示不能丢——
  // ① sessionStorage 交接（订阅页后挂载时补气泡）；② 事件通知（订阅页已打开时即时收到）。
  try {
    const key = 'v2n_follow_bg_new'
    const prev = Number(sessionStorage.getItem(key) || 0)
    sessionStorage.setItem(key, String((Number.isFinite(prev) ? Math.max(0, prev) : 0) + added))
  } catch {
    /* 隐私模式/存储满：事件仍可送达 */
  }
  try {
    window.dispatchEvent(new CustomEvent('v2n-follow-bg-check', { detail: { added } }))
  } catch {
    /* ignore */
  }
  // 有新内容 → 更新角标（用户点到「订阅」即看到收件箱）
  try {
    const b = await followBadge(uiPrefs.showCollectionInFollow)
    __v2nCtx.followBadgeCount.value = (b?.newCount || 0) + (b?.collectionNewCount || 0)
  } catch {
    __v2nCtx.followBadgeCount.value += added
  }
}

export async function autoCheckFollowInBackground(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.auth.isBuyer || __v2nCtx.followChecking.value || !uiPrefs.autoCheckFollow) return
  if (__v2nCtx.route.query.channel != null) return
  __v2nCtx.followChecking.value = true
  try {
    const [cr, clr] = await Promise.allSettled([checkFollowDue(), checkCollectionsDue()])
    const a1 = cr.status === 'fulfilled' ? cr.value?.added || 0 : 0
    const a2 = clr.status === 'fulfilled' ? clr.value?.added || 0 : 0
    if (a1 + a2 > 0) await recordFollowBackgroundHit(__v2nCtx, a1 + a2)
  } finally {
    __v2nCtx.followChecking.value = false
  }
}

export function goChanBack(__v2nCtx: WorkbenchCtx) {
  const b = readBack(__v2nCtx.route.query)
  __v2nCtx.router.push(b || '/following?tab=channels')
}

export async function loadChannelBacklog(__v2nCtx: WorkbenchCtx) {
  if (!__v2nCtx.channelMode.value || !__v2nCtx.channelSubId.value) {
    __v2nCtx.channelBacklog.value = []
    __v2nCtx.channelBacklogLoaded.value = false
    __v2nCtx.backlogTitleRefresh.stop()
    return
  }
  __v2nCtx.channelBacklogLoaded.value = false
  try {
    __v2nCtx.channelBacklog.value = await listFollowBacklog(__v2nCtx.channelSubId.value, 200)
    // #86：有待校正标题的 YouTube 条目 → 隔几秒静默刷新，让换好的原始标题当场出现
    __v2nCtx.backlogTitleRefresh.start()
  } catch {
    __v2nCtx.channelBacklog.value = []
  } finally {
    __v2nCtx.channelBacklogLoaded.value = true
  }
}

export async function onBlTplPickConfirm(__v2nCtx: WorkbenchCtx, templateId: number) {
  const fn = __v2nCtx.blTplPickAction.value
  __v2nCtx.blTplPickAction.value = null
  if (fn) await fn(templateId)
}

export async function genFromBacklog(__v2nCtx: WorkbenchCtx, v: FollowVideo) {
  // 2026-12-08：设置「生成时选择总结模板」开时先弹窗（与订阅页动态同一套开关）
  if (uiPrefs.followTemplatePick) {
    __v2nCtx.blTplPickCount.value = 1
    __v2nCtx.blTplPickVisible.value = true
    __v2nCtx.blTplPickAction.value = async (templateId: number | null) => {
      __v2nCtx.backlogCreatingId.value = v.id
      try {
        await createTaskFromFollowVideo(v.id, templateId)
        ElMessage.success(tr('workbench.69f2ae12'))
        await __v2nCtx.loadChannelBacklog()
        await __v2nCtx.refresh()
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : tr('workbench.c23def03'))
      } finally {
        __v2nCtx.backlogCreatingId.value = null
      }
    }
    return
  }
  __v2nCtx.backlogCreatingId.value = v.id
  try {
    // 开关关：跟随工作台左侧已选模板（2026-12-09 用户口径）
    await createTaskFromFollowVideo(v.id, workbenchTemplateId())
    ElMessage.success(tr('workbench.69f2ae12'))
    // 刷新两处：回填区该条变「已生成」，任务网格出现新卡
    await __v2nCtx.loadChannelBacklog()
    await __v2nCtx.refresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.c23def03'))
  } finally {
    __v2nCtx.backlogCreatingId.value = null
  }
}

export async function skipBacklog(__v2nCtx: WorkbenchCtx, v: FollowVideo) {
  try {
    await setFollowVideoState(v.id, 'skipped')
    await __v2nCtx.loadChannelBacklog()
    ElMessage.success(tr('workbench.4311ac30'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.246a8d38'))
  }
}

export function blFmtTime(__v2nCtx: WorkbenchCtx, v: FollowVideo): string {
  const t = uiPrefs.cardTimeModeFollow === 'published' && v.publishedAt ? v.publishedAt : v.createdAt
  return t ? t.slice(0, 10) : ''
}

export function enterBlBatch(__v2nCtx: WorkbenchCtx, preselect?: FollowVideo) {
  __v2nCtx.closeBlCtxMenu()
  // 与任务卡批量互斥：进入回填批量先退出任务卡批量（两套勾选语义不同，混用会误操作）
  if (__v2nCtx.batchMode.value) __v2nCtx.exitBatch()
  __v2nCtx.blBatchMode.value = true
  __v2nCtx.blBatchKeys.value = preselect ? [preselect.id] : []
}

export function exitBlBatch(__v2nCtx: WorkbenchCtx) {
  __v2nCtx.blBatchMode.value = false
  __v2nCtx.blBatchKeys.value = []
  __v2nCtx.blBatchMsg.value = ''
}

export function toggleBlItem(__v2nCtx: WorkbenchCtx, v: FollowVideo) {
  if (__v2nCtx.blBatchBusy.value) return
  const i = __v2nCtx.blBatchKeys.value.indexOf(v.id)
  if (i >= 0) __v2nCtx.blBatchKeys.value.splice(i, 1)
  else __v2nCtx.blBatchKeys.value.push(v.id)
}

export function toggleBlBatchAll(__v2nCtx: WorkbenchCtx, checked: boolean) {
  if (__v2nCtx.blBatchBusy.value) return
  __v2nCtx.blBatchKeys.value = checked ? __v2nCtx.channelBacklog.value.map((v: FollowVideo) => v.id) : []
}

export async function blBatchGenerate(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.blBatchBusy.value || !__v2nCtx.blBatchKeys.value.length) return
  // 2026-12-08：设置「生成时选择总结模板」开时先弹窗（弹一次，对整批生效）
  if (uiPrefs.followTemplatePick) {
    __v2nCtx.blTplPickCount.value = __v2nCtx.blBatchKeys.value.length
    __v2nCtx.blTplPickVisible.value = true
    __v2nCtx.blTplPickAction.value = async (templateId: number | null) => __v2nCtx.blBatchGenerateWith(templateId)
    return
  }
  // 关：跟随工作台左侧已选模板（2026-12-09 用户口径）
  await __v2nCtx.blBatchGenerateWith(workbenchTemplateId())
}

export async function blBatchGenerateWith(__v2nCtx: WorkbenchCtx, templateId: number | null) {
  if (__v2nCtx.blBatchBusy.value || !__v2nCtx.blBatchKeys.value.length) return
  const ids = new Set(__v2nCtx.blBatchKeys.value)
  const targets = __v2nCtx.channelBacklog.value.filter((v: FollowVideo) => ids.has(v.id))
  if (!targets.length) return
  __v2nCtx.blBatchBusy.value = true
  let ok = 0
  let fail = 0
  const queue = [...targets]
  const worker = async () => {
    for (;;) {
      const v = queue.shift()
      if (!v) return
      __v2nCtx.blBatchMsg.value = tr('workbench.acb2e596', [ok + fail + 1, targets.length])
      try {
        await createTaskFromFollowVideo(v.id, templateId)
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all([worker(), worker(), worker()])
    if (fail === 0) ElMessage.success(tr('workbench.2d824edb', [ok]))
    else ElMessage.warning(tr('workbench.3d925ddd', [ok, fail]))
    __v2nCtx.exitBlBatch()
    await __v2nCtx.loadChannelBacklog()
    await __v2nCtx.refresh()
  } finally {
    __v2nCtx.blBatchBusy.value = false
    __v2nCtx.blBatchMsg.value = ''
  }
}

export async function blBatchSkip(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.blBatchBusy.value || !__v2nCtx.blBatchKeys.value.length) return
  const ids = new Set(__v2nCtx.blBatchKeys.value)
  const targets = __v2nCtx.channelBacklog.value.filter((v: FollowVideo) => ids.has(v.id))
  if (!targets.length) return
  __v2nCtx.blBatchBusy.value = true
  let ok = 0
  let fail = 0
  const queue = [...targets]
  const worker = async () => {
    for (;;) {
      const v = queue.shift()
      if (!v) return
      __v2nCtx.blBatchMsg.value = tr('workbench.01cf3d11', [ok + fail + 1, targets.length])
      try {
        await setFollowVideoState(v.id, 'skipped')
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all([worker(), worker(), worker()])
    if (fail === 0) ElMessage.success(tr('workbench.30c324d1', [ok]))
    else ElMessage.warning(tr('workbench.3c1ae4cd', [ok, fail]))
    __v2nCtx.exitBlBatch()
    await __v2nCtx.loadChannelBacklog()
  } finally {
    __v2nCtx.blBatchBusy.value = false
    __v2nCtx.blBatchMsg.value = ''
  }
}

export function onBlRowClick(__v2nCtx: WorkbenchCtx, e: MouseEvent, v: FollowVideo) {
  if (!__v2nCtx.blBatchMode.value || __v2nCtx.blBatchBusy.value) return
  const t = e.target as HTMLElement | null
  if (t?.closest('a, button')) return
  __v2nCtx.toggleBlItem(v)
}

export function closeBlCtxMenu(__v2nCtx: WorkbenchCtx) {
  __v2nCtx.blCtx.visible = false
  __v2nCtx.blCtx.item = null
}

export function onBlRowContextMenu(__v2nCtx: WorkbenchCtx, e: MouseEvent, v: FollowVideo) {
  // 批量选择中不弹单行菜单（操作走底部批量条，与任务卡批量同口径）
  if (__v2nCtx.blBatchMode.value) return
  e.preventDefault()
  e.stopPropagation()
  __v2nCtx.blCtx.item = v
  __v2nCtx.blCtx.x = e.clientX
  __v2nCtx.blCtx.y = e.clientY
  __v2nCtx.blCtx.visible = true
}

export function onBlCtxCmd(__v2nCtx: WorkbenchCtx, fn: (v: FollowVideo) => void) {
  const v = __v2nCtx.blCtx.item
  __v2nCtx.closeBlCtxMenu()
  if (v) fn(v)
}

export function normalizePlatformFilter(__v2nCtx: WorkbenchCtx, keys: string[]): string[] {
  const sel = keys.filter((k) => __v2nCtx.PLATFORM_KEYS.includes(k))
  if (sel.length === __v2nCtx.PLATFORM_KEYS.length - 1 && !sel.includes('netdisk')) return [...__v2nCtx.PLATFORM_KEYS]
  return sel
}

export function refocusTrigger(__v2nCtx: WorkbenchCtx) {
  setTimeout(() => (document.querySelector('.wb-filter-trigger') as HTMLElement | null)?.focus(), 60)
}

export function initWbKbd(__v2nCtx: WorkbenchCtx) {
  const menu = document.querySelector('.wb-filter-menu')
  if (!menu) return
  const items = [...menu.querySelectorAll<HTMLElement>('.wb-filter-item')]
  const act = items.findIndex((el) => el.classList.contains('active'))
  __v2nCtx.wbKbdIdx.value = act
  if (act >= 0) {
    items[act].classList.add('kbd-active')
    items[act].scrollIntoView({ block: 'nearest' })
  }
}

export function onWbFilterKeyCapture(__v2nCtx: WorkbenchCtx, e: KeyboardEvent) {
  if (!__v2nCtx.statusDdOpen.value) return
  const menu = document.querySelector('.wb-filter-menu')
  if (!menu) return
  const items = [...menu.querySelectorAll<HTMLElement>('.wb-filter-item')]
  if (!items.length) return
  const cur = __v2nCtx.wbKbdIdx.value >= 0 && __v2nCtx.wbKbdIdx.value < items.length
    ? __v2nCtx.wbKbdIdx.value
    : Math.max(0, items.findIndex((el) => el.classList.contains('active')))
  const go = (n: number) => {
    e.preventDefault()
    e.stopPropagation()
    __v2nCtx.wbKbdIdx.value = n
    menu.querySelectorAll('.wb-filter-item.kbd-active').forEach((el) => el.classList.remove('kbd-active'))
    items[n].classList.add('kbd-active')
    items[n].scrollIntoView({ block: 'nearest' })
  }
  switch (e.key) {
    case 'ArrowDown': return go((cur + 1) % items.length)
    case 'ArrowUp': return go((cur - 1 + items.length) % items.length)
    case 'PageDown':
    case 'End': return go(items.length - 1)
    case 'PageUp':
    case 'Home': return go(0)
    case 'Enter':
    case ' ':
      e.preventDefault()
      e.stopPropagation()
      items[cur].click() // 状态项→pickStatus（选完关菜单；2026-12-14 起菜单只剩状态项）
      __v2nCtx.refocusTrigger()
      return
    case 'Escape':
      e.preventDefault()
      e.stopPropagation()
      __v2nCtx.closeStatusDd()
      __v2nCtx.refocusTrigger()
      return
    default:
      return
  }
}

export function onWbTriggerKeydown(__v2nCtx: WorkbenchCtx, e: KeyboardEvent) {
  if (__v2nCtx.statusDdOpen.value || (e.key !== 'Enter' && e.key !== ' ')) return
  e.preventDefault()
  ;(e.currentTarget as HTMLElement).dispatchEvent(new MouseEvent('click', { bubbles: true }))
}

export function closeStatusDd(__v2nCtx: WorkbenchCtx) {
  // 用 setTimeout 而非 rAF：页面被遮挡时 rAF 永不执行（IAB 后台实测），宏任务不受影响
  setTimeout(() => {
    // clickoutside 监听 document 的按下/抬起对：补齐完整序列才会关菜单
    const o = { bubbles: true, cancelable: true }
    ;(['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'] as const).forEach((type) =>
      document.body.dispatchEvent(new MouseEvent(type, o)),
    )
  }, 0)
}

export function pickStatus(__v2nCtx: WorkbenchCtx, key: string) {
  __v2nCtx.statusFilter.value = key
  __v2nCtx.closeStatusDd()
}

export function onCoverError(__v2nCtx: WorkbenchCtx, taskId: number) {
  __v2nCtx.coverFailed.value = { ...__v2nCtx.coverFailed.value, [taskId]: true }
}

export async function loadCategories(__v2nCtx: WorkbenchCtx) {
  try {
    __v2nCtx.categories.value = await listCategories()
  } catch (e) {
    if (e instanceof Error && e.message) ElMessage.error(e.message)
  }
}

export async function onArchive(__v2nCtx: WorkbenchCtx, t: TaskVO) {
  try {
    await archiveTask(t.id, !t.archived)
    ElMessage.success(t.archived ? tr('workbench.ad9c2eaf') : tr('workbench.7a52af1e'))
    await Promise.all([__v2nCtx.refresh(), __v2nCtx.loadCategories()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.246a8d38'))
  }
}

export async function onMoveCategory(__v2nCtx: WorkbenchCtx, t: TaskVO, categoryId: number | null) {
  try {
    await setTaskCategory(t.id, categoryId)
    ElMessage.success(categoryId === null ? tr('workbench.dd766aed') : tr('workbench.bcc5ceb5'))
    await Promise.all([__v2nCtx.refresh(), __v2nCtx.loadCategories()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.246a8d38'))
  }
}

export async function onCatCommand(__v2nCtx: WorkbenchCtx, t: TaskVO, cmd: string | number | object) {
  if (cmd === '__new') {
    const box = await ElMessageBox.prompt(tr('workbench.865b9bcd'), tr('workbench.7afdcbaf'), {
      inputPattern: /\S+/,
      inputErrorMessage: tr('workbench.782a52d1'),
      confirmButtonText: tr('workbench.7e406b0e'),
      cancelButtonText: tr('workbench.b31c88c1'),
    }).catch(() => null)
    if (!box) return
    const { value } = box
    try {
      const c = await createCategory(value.trim())
      ElMessage.success(tr('workbench.561dd9cd'))
      await __v2nCtx.loadCategories()
      await __v2nCtx.onMoveCategory(t, c.id) // 创建后直接移入
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('workbench.b27c8638'))
    }
    return
  }
  await __v2nCtx.onMoveCategory(t, Number(cmd) === -1 ? null : Number(cmd))
}

export async function onCreateCategoryInline(__v2nCtx: WorkbenchCtx) {
  const name = __v2nCtx.newCatName.value.trim()
  if (!name) return
  try {
    await createCategory(name)
    __v2nCtx.newCatName.value = ''
    await __v2nCtx.loadCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.b27c8638'))
  }
}

export async function onRenameCategory(__v2nCtx: WorkbenchCtx, c: CategoryVO) {
  const box = await ElMessageBox.prompt(tr('workbench.a935b06f'), tr('workbench.ad049e03'), {
    inputValue: c.name,
    inputPattern: /\S+/,
    inputErrorMessage: tr('workbench.782a52d1'),
    confirmButtonText: tr('workbench.f2f8b1f7'),
    cancelButtonText: tr('workbench.b31c88c1'),
  }).catch(() => null)
  if (!box) return
  const { value } = box
  try {
    await renameCategory(c.id, value.trim())
    await __v2nCtx.loadCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.eb78a9f7'))
  }
}

export async function onDeleteCategory(__v2nCtx: WorkbenchCtx, c: CategoryVO) {
  try {
    await ElMessageBox.confirm(
      tr('workbench.2adc37a4', [c.name]),
      tr('workbench.b53ac7cc'),
      { type: 'warning', confirmButtonText: tr('workbench.1ec0c0e5'), cancelButtonText: tr('workbench.b31c88c1') },
    )
  } catch {
    return
  }
  try {
    await deleteCategory(c.id)
    if (__v2nCtx.catFilter.value === c.id) __v2nCtx.catFilter.value = 'all'
    ElMessage.success(tr('workbench.18342191'))
    await Promise.all([__v2nCtx.loadCategories(), __v2nCtx.refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.fa23f38a'))
  }
}

export async function loadCategoryCounts(__v2nCtx: WorkbenchCtx) {
  try {
    const platforms = !__v2nCtx.channelMode.value && __v2nCtx.platformFilter.value.length > 0 && __v2nCtx.platformFilter.value.length < __v2nCtx.PLATFORM_KEYS.length
      ? __v2nCtx.platformFilter.value.join(',') : undefined
    const r = await fetchCategoryCounts({
      status: __v2nCtx.statusFilter.value !== 'ALL' ? __v2nCtx.statusFilter.value : undefined,
      archived: uiPrefs.showArchived,
      platforms,
      authorId: __v2nCtx.channelMode.value && __v2nCtx.channelUid.value ? __v2nCtx.channelUid.value : undefined,
      // 2026-12-26：工作台普通列表固定只统计普通任务（manual）；频道模式按 authorId 不过滤来源
      taskOrigin: !__v2nCtx.channelMode.value ? 'manual' : undefined,
    })
    const out: Record<number, number> = {}
    for (const [k, v] of Object.entries(r.counts || {})) out[Number(k)] = Number(v) || 0
    __v2nCtx.catCounts.value = out
    __v2nCtx.catCountNone.value = Number(r.none) || 0
  } catch { /* 计数失败不影响列表（选项降级 0） */ }
}

export function queryStateOf(__v2nCtx: WorkbenchCtx, src: Record<string, unknown>): string {
  const out: Record<string, string> = {}
  for (const k of __v2nCtx.QUERY_STATE_KEYS) {
    const v = src[k]
    if (typeof v === 'string' && v !== '') out[k] = v
  }
  return JSON.stringify(Object.fromEntries(Object.entries(out).sort(([a], [b]) => a.localeCompare(b))))
}

function appendChannelQuery(__v2nCtx: WorkbenchCtx, q: Record<string, string>) {
  // 频道模式（2026-12-05-18）：channel/uid/name/platform 必须原样保留，
  // 否则任一筛选/搜索动作都会把频道身份从 URL 冲掉（变成「工作台只剩这个创作者的任务」的怪状态）
  q.channel = String(__v2nCtx.channelSubId.value)
  if (__v2nCtx.channelUid.value) q.uid = __v2nCtx.channelUid.value
  if (__v2nCtx.channelName.value) q.name = __v2nCtx.channelName.value
  if (__v2nCtx.channelPlatform.value) q.platform = __v2nCtx.channelPlatform.value
  // 2026-12-08「从哪进回哪」：back 也一起保留，否则任何筛选动作都会让「← 订阅」失去来源
  const b = readBack(__v2nCtx.route.query)
  if (b) q.back = b
}

export function syncQuery(__v2nCtx: WorkbenchCtx) {
  const q: Record<string, string> = {}
  // 频道模式不往 URL 写 sort（2026-12-07）：排序控件在频道模式隐藏、固定按创建时间，
  // 写进去只会让「回工作台」时带上一个用户没主动选的排序值，污染工作台偏好。
  if (!__v2nCtx.channelMode.value && __v2nCtx.sortBy.value !== 'custom') q.sort = __v2nCtx.sortBy.value
  if (__v2nCtx.activeGroupId.value) q.group = String(__v2nCtx.activeGroupId.value)
  if (__v2nCtx.statusFilter.value !== 'ALL') q.status = __v2nCtx.statusFilter.value
  // 频道模式平台筛选隐藏且固定全勾：永不写 platforms（残留值会让「不限平台」变成隐身过滤）
  if (!__v2nCtx.channelMode.value && __v2nCtx.platformFilter.value.length > 0 && __v2nCtx.platformFilter.value.length < __v2nCtx.PLATFORM_KEYS.length) {
    q.platforms = __v2nCtx.platformFilter.value.join(',') // 全勾/全不勾=不限平台，不进 URL
  }
  if (__v2nCtx.catFilter.value !== 'all') q.cat = String(__v2nCtx.catFilter.value)
  if (__v2nCtx.levelFilter.value) q.level = __v2nCtx.levelFilter.value
  if (__v2nCtx.langFilter.value) q.lang = __v2nCtx.langFilter.value
  if (__v2nCtx.searchQuery.value.trim()) q.q = __v2nCtx.searchQuery.value.trim()
  if (__v2nCtx.channelMode.value) appendChannelQuery(__v2nCtx, q)
  __v2nCtx.lastSelfQueryState = __v2nCtx.queryStateOf(q)
  __v2nCtx.router.replace({ query: q })
  __v2nCtx.saveWbState()
}

function buildChannelSnapshot(__v2nCtx: WorkbenchCtx) {
  return {
    status: __v2nCtx.statusFilter.value !== 'ALL' ? __v2nCtx.statusFilter.value : undefined,
    cat: __v2nCtx.catFilter.value !== 'all' ? String(__v2nCtx.catFilter.value) : undefined,
    level: __v2nCtx.levelFilter.value || undefined,
    lang: __v2nCtx.langFilter.value || undefined,
    q: __v2nCtx.searchQuery.value.trim() || undefined,
    // 频道模式平台筛选隐藏且固定全勾 → 永不落 platforms
    scrollY: __v2nCtx.lastScrollY > 0 ? __v2nCtx.lastScrollY : undefined,
  }
}

function buildWorkbenchSnapshot(__v2nCtx: WorkbenchCtx) {
  return {
    status: __v2nCtx.statusFilter.value !== 'ALL' ? __v2nCtx.statusFilter.value : undefined,
    sort: __v2nCtx.sortBy.value !== 'custom' ? __v2nCtx.sortBy.value : undefined,
    cat: __v2nCtx.catFilter.value !== 'all' ? String(__v2nCtx.catFilter.value) : undefined,
    level: __v2nCtx.levelFilter.value || undefined,
    lang: __v2nCtx.langFilter.value || undefined,
    q: __v2nCtx.searchQuery.value.trim() || undefined,
    platforms:
      __v2nCtx.platformFilter.value.length > 0 && __v2nCtx.platformFilter.value.length < __v2nCtx.PLATFORM_KEYS.length
        ? __v2nCtx.platformFilter.value.join(',')
        : undefined,
    group: __v2nCtx.activeGroupId.value ? String(__v2nCtx.activeGroupId.value) : undefined,
    tpl: __v2nCtx.templateId.value !== 0 ? __v2nCtx.templateId.value : undefined,
    scrollY: __v2nCtx.lastScrollY > 0 ? __v2nCtx.lastScrollY : undefined,
  }
}

export function saveWbState(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.ownedChannelSubId) {
    saveChannelSnapshot(__v2nCtx.ownedChannelSubId, buildChannelSnapshot(__v2nCtx))
    return
  }
  saveWbSnapshot(buildWorkbenchSnapshot(__v2nCtx))
}

function parseLevelQuery(lv: unknown, showLevel: boolean): string {
  if (!showLevel) return ''
  if (typeof lv === 'string' && lv && lv !== 'all') {
    if (['star1', 'star2', 'star3', 'star4', 'star5', 'none'].includes(lv)) return lv
    const s = levelStar(lv)
    return s ? `star${s}` : ''
  }
  return ''
}

function applyPlatformQuery(__v2nCtx: WorkbenchCtx, rq: Record<string, unknown>): boolean {
  if (__v2nCtx.channelMode.value) {
    const next = [...__v2nCtx.PLATFORM_KEYS]
    if (__v2nCtx.platformFilter.value !== next) {
      __v2nCtx.platformFilter.value = next
      return true
    }
    return false
  }
  const nextPlatforms = typeof rq.platforms === 'string'
    ? __v2nCtx.normalizePlatformFilter(rq.platforms.split(','))
    : [...__v2nCtx.PLATFORM_KEYS]
  if (nextPlatforms.join(',') !== __v2nCtx.platformFilter.value.join(',')) {
    __v2nCtx.platformFilter.value = nextPlatforms
    return true
  }
  return false
}

function parseGroupQuery(__v2nCtx: WorkbenchCtx, rq: Record<string, unknown>): number | null {
  const qg = Number(rq.group)
  return !__v2nCtx.channelMode.value && uiPrefs.showGroups && Number.isFinite(qg) && qg > 0 ? qg : null
}

export function applyQueryFiltersFromUrl(__v2nCtx: WorkbenchCtx): boolean {
  let changed = false
  const setRef = <T>(r: { value: T }, v: T) => {
    if (r.value !== v) {
      r.value = v
      changed = true
    }
  }
  const rq = __v2nCtx.route.query
  setRef(__v2nCtx.statusFilter, typeof rq.status === 'string' && ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(rq.status) ? rq.status : 'ALL')
  setRef(__v2nCtx.sortBy, rq.sort === 'time' ? 'time' : 'custom')
  const c = rq.cat
  setRef(
    __v2nCtx.catFilter,
    c === 'none' ? 'none' : typeof c === 'string' && c !== '' && Number.isFinite(Number(c)) ? Number(c) : 'all',
  )
  setRef(__v2nCtx.levelFilter, parseLevelQuery(rq.level, uiPrefs.showLevel))
  setRef(__v2nCtx.langFilter, typeof rq.lang === 'string' && __v2nCtx.LANG_FILTER_KEYS.includes(rq.lang) ? rq.lang : '')
  if (applyPlatformQuery(__v2nCtx, rq)) changed = true
  setRef(__v2nCtx.searchQuery, typeof rq.q === 'string' ? rq.q : '')
  setRef(__v2nCtx.activeGroupId, parseGroupQuery(__v2nCtx, rq))
  return changed
}
