import { type CardItem } from '@/composables/workbenchTypes'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteTask, retryTask } from '@/api/tasks'
import { uiPrefs } from '@/stores/uiPrefs'
import { type TaskVO } from '@/api/types'
import { withBack } from '@/utils/nav'
import { loadChannelSnapshot, type WbSnapshot } from '@/composables/wbSession'
import { buildTaskQuickActions, canOpenTask, type QuickAction } from '@/utils/taskQuickActions'
import { copyTaskSummary, continueTask as continueTaskRequest } from '@/composables/useTaskQuickActions'
import type { WorkbenchCtx } from './WorkbenchCtx'
import { t as tr } from '@/i18n'

export function onCardActivate(__v2nCtx: WorkbenchCtx, item: CardItem, e: MouseEvent) {
  if (__v2nCtx.batchMode.value) {
    if (e.target instanceof Element && e.target.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
    __v2nCtx.toggleBatchItem(item)
    return
  }
  if (!uiPrefs.compact) return
  if (__v2nCtx.dragApi.isDragJustEnded()) return
  if (e.target instanceof Element && e.target.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
  if (item.type === 'group') {
    __v2nCtx.openGroup(item.id)
  } else if (item.task) {
    // 只要字幕生成成功（hasCues）就能打开笔记；失败任务无字幕才走重试
    if (item.task.status === 'FAILED' && !canOpenTask(item.task)) __v2nCtx.onRetry(item.task.id)
    else __v2nCtx.open(item.task)
  }
}

/** 右键快捷操作「复制」：复制内容总结（summaryMd） */
export function copySummary(__v2nCtx: WorkbenchCtx, task: TaskVO) {
  void copyTaskSummary(task.id)
}

/** 右键快捷操作「继续」：失败重试 / 已完成缺总结或导图则按缺失目标重新生成 */
export async function onContinueTask(__v2nCtx: WorkbenchCtx, task: TaskVO) {
  if (await continueTaskRequest(task)) await __v2nCtx.refresh()
}

/** 任务卡右键菜单顶部快捷操作条（打开/归档/复制/继续(条件)/删除） */
export function ctxQuickActions(__v2nCtx: WorkbenchCtx): QuickAction[] {
  const task = __v2nCtx.ctxMenu?.item?.task as TaskVO | undefined
  if (!task) return []
  return buildTaskQuickActions(task, {
    open: () => __v2nCtx.open(task),
    remove: () => __v2nCtx.onDelete(task),
    archive: () => __v2nCtx.onArchive(task),
    copySummary: () => __v2nCtx.copySummary(task),
    continue: () => __v2nCtx.onContinueTask(task),
  })
}

export function closeCardMenuForSelection(__v2nCtx: WorkbenchCtx) {
  __v2nCtx.menuApi.closeCtxMenu()
}

export function closeBlankMenuForSelection(__v2nCtx: WorkbenchCtx) {
  __v2nCtx.menuApi.closeBlankMenu()
}

export function refreshAfterMenuToggle(__v2nCtx: WorkbenchCtx) {
  if (!__v2nCtx.searching.value && !__v2nCtx.dragApi.isDraggingNow()) void __v2nCtx.refresh()
}

export function closeBacklogMenuOnGlobal(__v2nCtx: WorkbenchCtx, e: Event) {
  if (__v2nCtx.blCtx.visible) {
    if (e.target instanceof Element && e.target.closest('.ctx-menu')) return
    __v2nCtx.closeBlCtxMenu()
  }
}

export async function onRetry(__v2nCtx: WorkbenchCtx, id: number) {
  try {
    await retryTask(id)
    ElMessage.success(tr('workbench.e6f91e26'))
    __v2nCtx.refresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.680f41d2'))
  }
}

export async function onDelete(__v2nCtx: WorkbenchCtx, task: TaskVO) {
  try {
    await ElMessageBox.confirm(tr('workbench.210180a8', [task.title || tr('workbench.81fa6000')]), tr('workbench.63f8c479'), {
      type: 'warning',
      confirmButtonText: tr('workbench.1ec0c0e5'),
      cancelButtonText: tr('workbench.b31c88c1'),
    })
  } catch {
    return
  }
  try {
    await deleteTask(task.id)
    __v2nCtx.closeStream(task.id)
    __v2nCtx.tasks.value = __v2nCtx.tasks.value.filter((t: TaskVO) => t.id !== task.id) // 总数=shownTasks 派生，随删自动减
    ElMessage.success(tr('workbench.a43952f1'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('workbench.fa23f38a'))
  }
}

export function open(__v2nCtx: WorkbenchCtx, task: TaskVO) {
  // 透传当前视图状态(分组/筛选),播放器返回时完整恢复
  // ★2026-12-08「从哪进回哪」：back=当前页完整 fullPath（频道模式含 channel/uid/name/platform + 全部筛选），
  //   播放器优先按 back 原样返回；旧的 from/subId 参数保留，兜「老链接/直接打开播放器」场景。
  const back = __v2nCtx.route.fullPath
  if (__v2nCtx.channelMode.value) {
    // 频道模式（2026-12-05-18）：按播放器既有的「频道来源」口径传参，
    // 让顶部返回按钮显示创作者名、点击回本频道页
    __v2nCtx.router.push({
      path: `/player/${task.id}`,
      query: {
        back,
        from: 'channel',
        subId: String(__v2nCtx.channelSubId.value),
        name: __v2nCtx.channelName.value,
        platform: __v2nCtx.channelPlatform.value,
        uid: __v2nCtx.channelUid.value,
        // 视图状态仍透传（返回时 Workbench 按 query 恢复），但 channel 参数由 from/subId 重建。
        // ★2026-12-08 修复（用户反馈「从创作者视频页进播放器，返回却去了订阅页」）：
        //   必须把 back 也排除掉——频道页自己的 URL 里就带着 back=/following?tab=channels
        //   （来自身订阅页），不排除的话展开时会覆盖上面刚设好的「回本频道页」的 back，
        //   播放器就按订阅页的 back 返回了。
        ...Object.fromEntries(
          Object.entries(__v2nCtx.route.query).filter(
            ([k]) => !['channel', 'uid', 'name', 'platform', 'back'].includes(k),
          ),
        ),
      },
    })
    return
  }
  __v2nCtx.router.push({ path: `/player/${task.id}`, query: { ...__v2nCtx.route.query, back } })
}

export function onAccountCmd(__v2nCtx: WorkbenchCtx, c: string) {
  // 2026-12-08「从哪进回哪」：全部入口带上 back=本页完整路径（频道模式下即在哪个创作者页进就回到哪）
  const back = __v2nCtx.route.fullPath
  if (c === 'notes') return __v2nCtx.router.push(withBack('/notes', back))
  if (c === 'vocab') return __v2nCtx.router.push(withBack('/vocab', back))
  __v2nCtx.router.push(withBack('/settings?tab=general', back))
}

export function onAiDataChanged(__v2nCtx: WorkbenchCtx, ev: Event) {
  const domain = (ev as CustomEvent<{ domain?: string }>).detail?.domain || 'all'
  if (domain !== 'tasks' && domain !== 'all') return
  if (__v2nCtx.aiDataRefreshTimer) window.clearTimeout(__v2nCtx.aiDataRefreshTimer)
  __v2nCtx.aiDataRefreshTimer = window.setTimeout(() => {
    __v2nCtx.aiDataRefreshTimer = undefined
    void __v2nCtx.refresh()
  }, 150)
}

export function applyWbFilters(__v2nCtx: WorkbenchCtx, s: WbSnapshot | ReturnType<typeof loadChannelSnapshot>) {
  __v2nCtx.statusFilter.value = ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(String(s.status)) ? String(s.status) : 'ALL'
  __v2nCtx.catFilter.value = s.cat === 'none'
    ? 'none'
    : typeof s.cat === 'string' && s.cat !== '' && Number.isFinite(Number(s.cat))
      ? Number(s.cat)
      : 'all'
  __v2nCtx.levelFilter.value = uiPrefs.showLevel && s.level ? s.level : ''
  __v2nCtx.langFilter.value = s.lang && __v2nCtx.LANG_FILTER_KEYS.includes(s.lang) ? s.lang : ''
  __v2nCtx.searchQuery.value = String(s.q || '')
  // 平台筛选：普通模式按快照恢复（缺省=全勾）；频道模式固定全勾（该行已隐藏）
  __v2nCtx.platformFilter.value = !__v2nCtx.channelMode.value && typeof s.platforms === 'string'
    ? __v2nCtx.normalizePlatformFilter(s.platforms.split(','))
    : [...__v2nCtx.PLATFORM_KEYS]
}
