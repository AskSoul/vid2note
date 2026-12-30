import { extractUrlsFromText, detectCreatorUrl } from '@/components/workbench/workbenchHelpers'
import { nextTick } from 'vue'
import { type CardItem } from '@/composables/workbenchTypes'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createTask, listTasks, moveGroup, openAllTaskEvents, listGroups, createGroup, renameGroup, deleteGroup } from '@/api/tasks'
import { uiPrefs } from '@/stores/uiPrefs'
import { PROCESSING_STATUSES, type GroupVO, type TaskVO } from '@/api/types'
import { dateLabel } from '@/utils/format'
import { addFollowSub } from '@/api/follow'
import { canOpenTask } from '@/utils/taskQuickActions'
import { saveWbTasksCache, wbTaskQuerySig, wbTasksFingerprint } from '@/composables/wbSession'
import type { WorkbenchCtx } from './WorkbenchCtx'
import { t as tr } from '@/i18n'

export function restoreWbScroll(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.pendingScrollY <= 0) return
  let tries = 0
  const step = () => {
    const el = __v2nCtx.pageScrollEl.value
    if (!el || __v2nCtx.pendingScrollY <= 0) return
    el.scrollTop = __v2nCtx.pendingScrollY
    if (el.scrollTop + 4 < __v2nCtx.pendingScrollY && tries++ < 120) {
      requestAnimationFrame(step)
      return
    }
    __v2nCtx.pendingScrollY = 0
    __v2nCtx.lastScrollY = Math.round(el.scrollTop)
  }
  nextTick(() => requestAnimationFrame(step))
}

export function onWbScroll(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.wbScrollTimer) return
  __v2nCtx.wbScrollTimer = window.setTimeout(() => {
    __v2nCtx.wbScrollTimer = undefined
    if (__v2nCtx.pageScrollEl.value) __v2nCtx.lastScrollY = Math.round(__v2nCtx.pageScrollEl.value.scrollTop)
    __v2nCtx.saveWbState()
  }, 400)
}

export function openGroup(__v2nCtx: WorkbenchCtx, id: number) {
  __v2nCtx.disarm()
  __v2nCtx.activeGroupId.value = id // watch 统一同步 URL
}

export function closeGroup(__v2nCtx: WorkbenchCtx) {
  __v2nCtx.disarm()
  // 嵌套分组：从子分组返回上一层（父分组）；顶级分组的上一层是工作台
  const parent = __v2nCtx.groups.value.find((g: GroupVO) => g.id === __v2nCtx.activeGroupId.value)?.parentId ?? null
  __v2nCtx.activeGroupId.value = parent
}

export async function loadGroups(__v2nCtx: WorkbenchCtx) {
  try {
    __v2nCtx.groups.value = await listGroups()
    if (!__v2nCtx.groupTreeInitDone) {
      __v2nCtx.groupTreeInitDone = true
      __v2nCtx.expandedIds.value = new Set(__v2nCtx.groups.value.map((g: GroupVO) => g.id)) // 首次默认全部展开
    }
  } catch (e) {
    if (e instanceof Error && e.message) ElMessage.error(e.message)
  }
}

export function onSelectManageRow(__v2nCtx: WorkbenchCtx, g: GroupVO) {
  __v2nCtx.selectedManageGroupId.value = __v2nCtx.selectedManageGroupId.value === g.id ? null : g.id
}

export function cardsOfLayer(__v2nCtx: WorkbenchCtx, layerGroupId: number | null): CardItem[] {
  const items: CardItem[] = __v2nCtx.groups.value
    .filter((g: GroupVO) => (g.parentId ?? null) === layerGroupId && __v2nCtx.visibleCountOf(g.id) > 0)
    .map(__v2nCtx.toGroupItem)
  for (const t of __v2nCtx.shownTasks.value) {
    if ((t.groupId ?? null) === layerGroupId) items.push(__v2nCtx.toTaskItem(t))
  }
  return items.sort(__v2nCtx.cmpCard)
}

export function onCreateGroupInline(__v2nCtx: WorkbenchCtx) {
  const name = __v2nCtx.newGroupName.value.trim()
  if (!name) return
  const source = __v2nCtx.cardsOfLayer(__v2nCtx.createSourceGroupId.value)
  if (!source.length) {
    ElMessage.warning(
      __v2nCtx.createSourceGroupId.value == null
        ? tr('workbench.d124a6a8')
        : tr('workbench.dd9b6b6b', [__v2nCtx.selectedManageGroup.value?.name]),
    )
    return
  }
  __v2nCtx.pickerCandidates.value = source
  __v2nCtx.pickerChecked.value = []
  __v2nCtx.managePickerVisible.value = true
}

export async function confirmManageCreate(__v2nCtx: WorkbenchCtx) {
  const name = __v2nCtx.newGroupName.value.trim()
  const picks = __v2nCtx.pickerCandidates.value.filter((c: CardItem) => __v2nCtx.pickerChecked.value.includes(c.key))
  if (!name || !picks.length) return
  const parentGid = __v2nCtx.selectedManageGroupId.value
  try {
    const created = await createGroup(name, picks.filter((c: CardItem) => c.type === 'task').map((c: CardItem) => c.id), parentGid)
    const failedGroups: string[] = []
    for (const c of picks) {
      if (c.type === 'group') {
        try {
          await moveGroup(c.id, created.id)
        } catch {
          failedGroups.push(c.label)
        }
      }
    }
    // 组内顺序由后端 createGroup 的 taskIds 循环落（0..n-1），无需前端再保存
    // 无论子分组挂载是否全部成功都收尾弹窗并清空名称：旧实现中途失败后弹窗残留旧名，
    // 用户再点「创建」会建出同名重复分组
    if (failedGroups.length) {
      ElMessage.warning(tr('workbench.f4f5cc49', [name, failedGroups.length, failedGroups.join(tr('common.listSep'))]))
    } else {
      ElMessage.success(tr('workbench.0a13f1d6', [name, picks.length]))
    }
    __v2nCtx.managePickerVisible.value = false
    __v2nCtx.newGroupName.value = ''
    const next = new Set(__v2nCtx.expandedIds.value)
    if (parentGid != null) next.add(parentGid)
    next.add(created.id)
    __v2nCtx.expandedIds.value = next
    await Promise.all([__v2nCtx.loadGroups(), __v2nCtx.refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.b27c8638'))
  }
}

export async function onRenameGroup(__v2nCtx: WorkbenchCtx, g: GroupVO) {
  const box = await ElMessageBox.prompt(tr('workbench.026b99cd'), tr('workbench.ad049e03'), {
    inputValue: g.name,
    inputPattern: /\S+/,
    inputErrorMessage: tr('workbench.782a52d1'),
    confirmButtonText: tr('workbench.f2f8b1f7'),
    cancelButtonText: tr('workbench.b31c88c1'),
  }).catch(() => null)
  if (!box) return
  const { value } = box
  try {
    await renameGroup(g.id, value.trim())
    await __v2nCtx.loadGroups()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.eb78a9f7'))
  }
}

export function doomedGroupIds(__v2nCtx: WorkbenchCtx, g: GroupVO): number[] {
  const out = [g.id]
  const walk = (pid: number) => {
    for (const c of __v2nCtx.groups.value) {
      if ((c.parentId ?? null) === pid) {
        out.push(c.id)
        walk(c.id)
      }
    }
  }
  walk(g.id)
  return out
}

export function noteCountWithin(__v2nCtx: WorkbenchCtx, g: GroupVO): number {
  const ids = new Set(__v2nCtx.doomedGroupIds(g))
  return __v2nCtx.tasks.value.filter((t: TaskVO) => t.groupId != null && ids.has(t.groupId)).length
}

export async function execGroupRemoval(__v2nCtx: WorkbenchCtx, g: GroupVO, deleteTasks: boolean) {
  try {
    const doomed = new Set(__v2nCtx.doomedGroupIds(g))
    await deleteGroup(g.id, deleteTasks || undefined)
    // 当前打开的组页若是被删组（或其后代）则回主页
    if (__v2nCtx.activeGroupId.value != null && doomed.has(__v2nCtx.activeGroupId.value)) __v2nCtx.closeGroup()
    ElMessage.success(deleteTasks ? tr('workbench.0d595319') : tr('workbench.246dfc81'))
    await Promise.all([__v2nCtx.loadGroups(), __v2nCtx.refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : deleteTasks ? tr('workbench.fa23f38a') : tr('workbench.73ead6e1'))
  }
}

export async function onDisbandGroup(__v2nCtx: WorkbenchCtx, g: GroupVO) {
  if (uiPrefs.groupDisbandConfirm) {
    try {
      const subCount = __v2nCtx.doomedGroupIds(g).length - 1
      const noteCount = __v2nCtx.noteCountWithin(g)
      const tip = subCount > 0
        ? tr('workbench.13aff60b', [g.name, subCount, noteCount])
        : tr('workbench.fe04ceff', [g.name, noteCount])
      await ElMessageBox.confirm(tip, tr('workbench.1aa36eaa'), {
        type: 'warning',
        confirmButtonText: tr('workbench.bb561760'),
        cancelButtonText: tr('workbench.b31c88c1'),
      })
    } catch {
      return
    }
  }
  await __v2nCtx.execGroupRemoval(g, false)
}

export async function onDeleteGroup(__v2nCtx: WorkbenchCtx, g: GroupVO) {
  if (uiPrefs.groupDeleteConfirm) {
    try {
      const subCount = __v2nCtx.doomedGroupIds(g).length - 1
      const noteCount = __v2nCtx.noteCountWithin(g)
      const tip = subCount > 0
        ? tr('workbench.d5c5f0b5', [g.name, subCount, noteCount])
        : tr('workbench.326bf911', [g.name, noteCount])
      await ElMessageBox.confirm(tip, tr('workbench.ed51bceb'), {
        type: 'error',
        confirmButtonText: tr('workbench.3c13b4ac'),
        cancelButtonText: tr('workbench.b31c88c1'),
      })
    } catch {
      return
    }
  }
  await __v2nCtx.execGroupRemoval(g, true)
}

export function autoGroupName(__v2nCtx: WorkbenchCtx): string {
  const names = new Set(__v2nCtx.groups.value.map((g: GroupVO) => g.name))
  let name = tr('workbench.cdeda6e3')
  for (let i = 2; names.has(name); i++) name = tr('workbench.013affa0', [i])
  return name
}

export function toggleExpand(__v2nCtx: WorkbenchCtx, id: number) {
  const s = new Set(__v2nCtx.expandedIds.value)
  if (s.has(id)) s.delete(id)
  else s.add(id)
  __v2nCtx.expandedIds.value = s
}

export function groupCountLabel(__v2nCtx: WorkbenchCtx, g: GroupVO): string {
  const subs = __v2nCtx.subGroupCountOf(g.id)
  return subs > 0 ? tr('workbench.bc3669eb', [subs, g.noteCount]) : tr('workbench.59849a2f', [g.noteCount])
}

export function visibleCountOf(__v2nCtx: WorkbenchCtx, groupId: number): number {
  let n = __v2nCtx.visibleNotesByGroup.value.get(groupId)?.length ?? 0
  for (const g of __v2nCtx.groups.value) {
    if (g.parentId === groupId) n += __v2nCtx.visibleCountOf(g.id)
  }
  return n
}

export function subGroupCountOf(__v2nCtx: WorkbenchCtx, groupId: number): number {
  return __v2nCtx.groups.value.filter((g: GroupVO) => g.parentId === groupId).length
}

export function cmpCard(__v2nCtx: WorkbenchCtx, a: CardItem, b: CardItem): number {
  // 用 effectiveSortBy：频道模式固定走「按创建时间」分支（排序控件已隐藏，不可再切）
  if (__v2nCtx.effectiveSortBy.value === 'time') {
    // 按时间排序:分组卡固定排最前(组卡间保持自定义顺序),笔记按时间新在前
    if (a.type !== b.type) return a.type === 'group' ? -1 : 1
    if (a.type === 'group') {
      const oa = a.boardOrder ?? -1
      const ob = b.boardOrder ?? -1
      if (oa !== ob) return oa - ob
      return b.id - a.id
    }
    // ★2026-12-08：排序键跟随「卡片时间」设置（发布时间 / 创建时间），与卡片上显示的同一个值——
    //   否则会出现「卡片显示 11-01、顺序却按 12-07 排」的错位。publishedAt 缺失时 cardTime() 已回退 createdAt。
    // id 倒序做稳定 tie-breaker：同一时间的多张卡不会因排序不稳定而跳位
    return new Date(__v2nCtx.cardTime(b.task!)).getTime() - new Date(__v2nCtx.cardTime(a.task!)).getTime() || b.id - a.id
  }
  // 自定义排序
  const oa = a.boardOrder ?? -1
  const ob = b.boardOrder ?? -1
  if (oa !== ob) return oa - ob
  // 未排过序的：分组卡在前，同类型按新建在前（与列表「时间 desc」习惯一致）
  if (a.type !== b.type) return a.type === 'group' ? -1 : 1
  if (a.type === 'group') return b.id - a.id
  return new Date(__v2nCtx.cardTime(b.task!)).getTime() - new Date(__v2nCtx.cardTime(a.task!)).getTime()
}

export function groupWithDescendantIds(__v2nCtx: WorkbenchCtx, rootId: number): Set<number> {
  const ids = new Set<number>([rootId])
  let grew = true
  while (grew) {
    grew = false
    for (const g of __v2nCtx.groups.value) {
      if (g.parentId != null && ids.has(g.parentId) && !ids.has(g.id)) {
        ids.add(g.id)
        grew = true
      }
    }
  }
  return ids
}

export function openCardMenuFromDrag(__v2nCtx: WorkbenchCtx, item: CardItem, x: number, y: number) {
  __v2nCtx.menuApi.openCtxMenuAt(item, x, y)
}

export function onKeydown(__v2nCtx: WorkbenchCtx, e: KeyboardEvent) {
  if (e.key === 'Escape') {
    if (__v2nCtx.ctxMenu.visible || __v2nCtx.blankMenu.visible || __v2nCtx.blCtx.visible) {
      __v2nCtx.closeCtxMenu()
      __v2nCtx.closeBlankMenu()
      __v2nCtx.closeBlCtxMenu()
      return // 菜单开着先只关菜单（再按 Esc 才退出批量）
    }
    if (__v2nCtx.blBatchMode.value) {
      __v2nCtx.exitBlBatch()
      return
    }
    if (__v2nCtx.batchMode.value) {
      __v2nCtx.exitBatch()
      return
    }
    __v2nCtx.cancelDrag()
    __v2nCtx.disarm()
  }
}

export function subscribe(__v2nCtx: WorkbenchCtx, task: TaskVO) {
  if (__v2nCtx.watching.has(task.id) || !PROCESSING_STATUSES.includes(task.status) || !__v2nCtx.auth.accessToken) return
  __v2nCtx.watching.add(task.id)
  __v2nCtx.openAgg()
}

export function openAgg(__v2nCtx: WorkbenchCtx) {
  if (__v2nCtx.aggEs || !__v2nCtx.auth.accessToken) return
  __v2nCtx.aggEs = openAllTaskEvents(__v2nCtx.auth.accessToken, __v2nCtx.onAggProgress, () => __v2nCtx.closeAgg())
}

export function onAggProgress(__v2nCtx: WorkbenchCtx, taskId: number, status: string, progress: number, stepDetail: string | null) {
  const t = __v2nCtx.tasks.value.find((x: TaskVO) => x.id === taskId)
  if (t) {
    t.status = status as TaskVO['status']
    t.progress = progress
    t.stepDetail = stepDetail
    if (status === 'DONE' || status === 'FAILED') {
      __v2nCtx.watching.delete(taskId)
      if (__v2nCtx.watching.size === 0) __v2nCtx.closeAgg()
      if (status === 'DONE') ElMessage.success(tr('workbench.18d9d9d1', [t.title || tr('workbench.73494b6b')]))
    }
  }
}

export function closeAgg(__v2nCtx: WorkbenchCtx) {
  __v2nCtx.aggEs?.close()
  __v2nCtx.aggEs = null
}

export function closeStream(__v2nCtx: WorkbenchCtx, id: number) {
  __v2nCtx.watching.delete(id)
  if (__v2nCtx.watching.size === 0) __v2nCtx.closeAgg()
}

export async function fetchTasksPage(__v2nCtx: WorkbenchCtx, pageNo: number, size: number) {
  const params: {
    status?: string
    categoryId?: number
    archived?: boolean
    page: number
    size: number
    authorId?: string
    taskOrigin?: string
  } = {
    status: 'ALL',
    // 归档与未归档分开显示（用户明确语义）：关=仅未归档、开=仅归档（独立视图），切换后 refresh 即时生效
    archived: uiPrefs.showArchived,
    page: pageNo,
    size,
  }
  if (__v2nCtx.catFilter.value !== 'all') {
    params.categoryId = __v2nCtx.catFilter.value === 'none' ? -1 : (__v2nCtx.catFilter.value as number)
  }
  // 频道模式（2026-12-05-18）：只拉该创作者的任务，不套 manual-only 来源过滤
  if (__v2nCtx.channelMode.value) {
    if (__v2nCtx.channelUid.value) params.authorId = __v2nCtx.channelUid.value
  } else {
    // 2026-12-26：工作台普通列表固定只显示普通任务（task_origin=manual）
    params.taskOrigin = 'manual'
  }
  return listTasks(params)
}

export async function fetchAllTasks(__v2nCtx: WorkbenchCtx) {
  const first = await __v2nCtx.fetchTasksPage(1, __v2nCtx.TASK_PAGE_SIZE)
  const records = [...first.records]
  const pages = Math.min(Math.ceil(first.total / __v2nCtx.TASK_PAGE_SIZE), __v2nCtx.TASK_MAX_PAGES)
  const rest = await Promise.all(
    Array.from({ length: pages - 1 }, (_, i) => __v2nCtx.fetchTasksPage(i + 2, __v2nCtx.TASK_PAGE_SIZE)),
  )
  for (const p of rest) records.push(...p.records)
  return { records, truncated: first.total > pages * __v2nCtx.TASK_PAGE_SIZE }
}

export async function refresh(__v2nCtx: WorkbenchCtx) {
  const seq = ++__v2nCtx.refreshSeq
  if (!__v2nCtx.tasksLoaded.value) __v2nCtx.tasksLoadError.value = false
  const cacheSig = wbTaskQuerySig(__v2nCtx.taskQueryFields())
  try {
    // 分组必须与任务同步拉全：heal 按渲染序全量落库时若 groups 是旧列表（缺刚建的组卡，
    // 如另一页签/本页批量建组后），会把新组卡排除在序列外——新组卡保留后端写的 0 与既有卡撞号，
    // 其余卡片整体重排（「创建任务后卡片后移」跨页签版根因）
    // 频道模式不显示分组体系（分组是账号级的，没有创作者维度）→ 不拉分组、不做序号 heal
    const jobs: Promise<unknown>[] = [__v2nCtx.fetchAllTasks(), __v2nCtx.loadCategoryCounts()]
    if (!__v2nCtx.channelMode.value) jobs.push(__v2nCtx.loadGroups())
    const [{ records, truncated }] = (await Promise.all(jobs)).slice(0, 1) as [
      { records: TaskVO[]; truncated: boolean },
    ]
    if (seq !== __v2nCtx.refreshSeq) return // 并发 refresh（轮询/操作）只认最后一次，防旧响应覆盖新列表
    __v2nCtx.tasks.value = records
    __v2nCtx.listTruncated.value = truncated
    __v2nCtx.tasksLoaded.value = true
    __v2nCtx.tasksLoadError.value = false
    __v2nCtx.tasks.value.forEach(__v2nCtx.subscribe)
    const groups = __v2nCtx.channelMode.value ? [] : __v2nCtx.groups.value
    const fp = wbTasksFingerprint(records, groups)
    if (fp !== __v2nCtx.tasksCacheFp) {
      saveWbTasksCache(cacheSig, records, groups)
      __v2nCtx.tasksCacheFp = fp
    }
  } catch (e) {
    if (seq !== __v2nCtx.refreshSeq) return
    if (!__v2nCtx.tasksLoaded.value) __v2nCtx.tasksLoadError.value = true
    if (e instanceof Error && e.message) ElMessage.error(e.message)
  }
}

export async function onUrlInputClick(__v2nCtx: WorkbenchCtx) {
  // 设置「点击链接输入框自动粘贴」关（2026-12-14，默认开）：点击只聚焦，不读剪贴板；手动粘贴不受影响
  if (!uiPrefs.autoPasteLink || !navigator.clipboard?.readText) return
  try {
    const urls = extractUrlsFromText(await navigator.clipboard.readText())
    const joined = urls.join(' ')
    if (!joined || __v2nCtx.urlInput.value.trim() === joined) return
    __v2nCtx.urlInput.value = joined
  } catch {
    /* 剪贴板读取被拒绝时忽略，不打扰用户 */
  }
}

export function onUrlInputPaste(__v2nCtx: WorkbenchCtx, e: ClipboardEvent) {
  const urls = extractUrlsFromText(e.clipboardData?.getData('text') ?? '')
  if (!urls.length) return
  e.preventDefault()
  __v2nCtx.urlInput.value = urls.join(' ')
}

export async function onCreate(__v2nCtx: WorkbenchCtx) {
  const raw = __v2nCtx.urlInput.value.trim()
  if (!raw) {
    ElMessage.warning(tr('workbench.9acb3dfc'))
    return
  }
  // #47：创作者主页链接 → 弹订阅确认（不再静默走建任务逐集覆盖）
  const creator = detectCreatorUrl(raw)
  if (creator) {
    __v2nCtx.followDlg.platform = creator.platform
    __v2nCtx.followDlg.uid = creator.uid
    __v2nCtx.followDlg.backfill = 10
    __v2nCtx.followDlg.visible = true
    return
  }
  const urls = extractUrlsFromText(raw)
  if (!urls.length) {
    ElMessage.error(tr('workbench.e66c56e1'))
    return
  }
  __v2nCtx.creating.value = true
  try {
    if (urls.length === 1) {
      // 组页内创建：任务直接归入当前分组
      const task = await createTask(urls[0], __v2nCtx.templateId.value, __v2nCtx.activeGroupId.value)
      ElMessage.success(task.title ? tr('workbench.086e9ea6', [task.title]) : tr('workbench.931ba166'))
    } else {
      await __v2nCtx.createMany(urls)
    }
    __v2nCtx.urlInput.value = ''
    // 序号已由后端创建时单行落库（顶层=层内最小-1 永远置顶 / 组内=组尾），
    // 刷新即得正确位置；不再按渲染序全量固化——层内序号有历史撞号时固化会把新任务焊死在中间（「创建后移」根因）
    await __v2nCtx.refresh()
  } catch (e) {
    const msg = e instanceof Error ? e.message : tr('workbench.b27c8638')
    if (msg.includes('视频号')) {
      // 视频号引导文案较长，用弹窗展示（toast 3 秒读不完）
      ElMessageBox.alert(msg, tr('workbench.a8e27b51'), { confirmButtonText: tr('workbench.62ae62e3') }).catch(() => {})
    } else {
      ElMessage.error(msg)
    }
  } finally {
    __v2nCtx.creating.value = false
  }
}

export async function confirmFollow(__v2nCtx: WorkbenchCtx, mode: 'only' | 'backfill') {
  __v2nCtx.followSubmitting.value = true
  try {
    const sub = await addFollowSub({
      platform: __v2nCtx.followDlg.platform,
      creatorUid: __v2nCtx.followDlg.uid,
      backfill: mode === 'backfill' ? __v2nCtx.followDlg.backfill : 0,
    })
    ElMessage.success(
      mode === 'backfill'
        ? tr('workbench.99d34461', [__v2nCtx.followDlg.backfill])
        : tr('workbench.3d83d914'),
    )
    __v2nCtx.followDlg.visible = false
    __v2nCtx.urlInput.value = ''
    await __v2nCtx.refresh()
    __v2nCtx.router.push('/following')
    return sub
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.8c32fd44'))
  } finally {
    __v2nCtx.followSubmitting.value = false
  }
}

async function resolveCreateManyGroup(__v2nCtx: WorkbenchCtx) {
  let targetGroupId = __v2nCtx.activeGroupId.value
  let groupName = ''
  let createdGroupId = 0
  if (targetGroupId == null) {
    // 先建组再建任务：组卡先出现，任务依次进组。建组彻底失败则中止批量（任务不散落顶层）
    for (let attempt = 1; attempt <= 3; attempt++) {
      const name = attempt === 1 ? tr('workbench.91ec6268', [dateLabel()]) : tr('workbench.3ede47de', [dateLabel(), attempt])
      try {
        const g = await createGroup(name, [])
        groupName = g.name
        createdGroupId = g.id
        targetGroupId = g.id
        break
      } catch (e) {
        const msg = e instanceof Error ? e.message : ''
        // 同一分钟内批量两次等重名场景自动换名重试；其余错误直接中止
        if (!msg.includes('已存在') || attempt === 3) {
          throw new Error(msg || tr('workbench.7cb64c93'))
        }
      }
    }
    await __v2nCtx.loadGroups() // 组卡立即可用（首条任务进组后出现在工作台）
  }
  return { targetGroupId, groupName, createdGroupId }
}

async function createManyTasks(__v2nCtx: WorkbenchCtx, urls: string[], targetGroupId: number | null) {
  const ids: number[] = []
  const errors = new Map<string, number>() // 错误信息 → 条数（同类报错聚合）
  for (const u of urls) {
    try {
      const t = await createTask(u, __v2nCtx.templateId.value, targetGroupId)
      ids.push(t.id)
      __v2nCtx.tasks.value.push(t) // 立即上屏：board_order=组尾，组内顺序=创建顺序
      __v2nCtx.subscribe(t)
    } catch (e) {
      const msg = e instanceof Error ? e.message : tr('workbench.b27c8638')
      errors.set(msg, (errors.get(msg) ?? 0) + 1)
    }
  }
  return { ids, errors }
}

export async function createMany(__v2nCtx: WorkbenchCtx, urls: string[]) {
  const { targetGroupId, groupName, createdGroupId } = await resolveCreateManyGroup(__v2nCtx)
  const { ids, errors } = await createManyTasks(__v2nCtx, urls, targetGroupId)
  if (createdGroupId && !ids.length) {
    // 一条都没建成：撤掉空组，不留空壳
    await deleteGroup(createdGroupId).catch(() => {})
    await __v2nCtx.loadGroups()
  }
  const where = groupName
    ? tr('workbench.29c5efe1', [groupName])
    : __v2nCtx.activeGroupId.value != null && ids.length
      ? tr('workbench.6fdb1f82')
      : ''
  const failParts = [...errors.entries()].map(([msg, n]) => `${msg}×${n}`)
  if (errors.size) {
    ElMessage.warning(tr('workbench.a7dabb65', [ids.length, where, urls.length - ids.length, failParts.join(tr('common.punct.semi'))]))
  } else {
    ElMessage.success(tr('workbench.8b3cde3b', [ids.length, where]))
  }
  if (createdGroupId) {
    __v2nCtx.expandedIds.value = new Set([...__v2nCtx.expandedIds.value, createdGroupId])
    // 新组卡置顶已由后端 createGroup 落库（新组=0、同层既有卡整体+1），无需前端再固化
  }
}

export function onRowActivate(__v2nCtx: WorkbenchCtx, item: CardItem, e: MouseEvent) {
  if (e.target instanceof Element && e.target.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
  if (__v2nCtx.batchMode.value) {
    __v2nCtx.toggleBatchItem(item)
    return
  }
  if (__v2nCtx.dragApi.isDragJustEnded()) return
  if (item.type === 'group') {
    __v2nCtx.openGroup(item.id)
  } else if (item.task) {
    // 只要字幕生成成功（hasCues）就能打开笔记；失败任务无字幕才走重试
    if (item.task.status === 'FAILED' && !canOpenTask(item.task)) __v2nCtx.onRetry(item.task.id)
    else __v2nCtx.open(item.task)
  }
}
