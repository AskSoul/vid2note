import { computed, reactive, ref, type ComputedRef, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  archiveTask, createCategory, createGroup, deleteGroup, deleteTask, moveGroup, setTaskCategory, setTaskGroup,
} from '@/api/tasks'
import type { CategoryVO, GroupVO, TaskVO } from '@/api/types'
import type { CardItem, TaskSelectionOptions } from '@/composables/workbenchTypes'
import { t as tr } from '@/i18n'

export interface TaskSelectionStateCtx {
  activeCards: ComputedRef<CardItem[]>
  visibleCards: ComputedRef<CardItem[]>
  tasks: Ref<TaskVO[]>
  groups: Ref<GroupVO[]>
  categories: Ref<CategoryVO[]>
  activeGroupId: Ref<number | null>
  expandedIds: Ref<Set<number>>
  blBatchMode?: Ref<boolean>
  batchMode: Ref<boolean>
  batchKeys: Ref<string[]>
  batchBusy: Ref<boolean>
}

export interface TaskSelectionActionsCtx {
  refresh: () => Promise<void>
  loadGroups: () => Promise<void>
  loadCategories: () => Promise<void>
  closeGroup: () => void
  autoGroupName: () => string
  doomedGroupIds: (g: GroupVO) => number[]
  closeStream?: (id: number) => void
  exitBlBatch?: () => void
  closeCtxMenu: () => void
  closeBlankMenu: () => void
}

export interface TaskSelectionCtx {
  state: TaskSelectionStateCtx
  actions: TaskSelectionActionsCtx
  options?: TaskSelectionOptions
}

function resolveSelOptions(ctx: TaskSelectionCtx) {
  const o = ctx.options ?? {}
  return {
    scope: o.boardScope,
    refreshBoard: o.refreshAfterBoardChange ?? (() => Promise.all([ctx.actions.refresh(), ctx.actions.loadGroups()])),
    refreshCategory: o.refreshAfterCategory ?? (() => Promise.all([ctx.actions.refresh(), ctx.actions.loadCategories()])),
    groupNoteCount: o.groupNoteCount
      ?? ((doomed: Set<number>) => ctx.state.tasks.value.filter((t) => t.groupId != null && doomed.has(t.groupId)).length),
    rootLabel: o.rootTargetLabel ?? tr('ui.ceb03c11'),
    noteUnit: o.noteUnit ?? tr('ui.17e61434'),
    noteFailUnit: o.noteFailUnit ?? tr('ui.a6b82c33'),
  }
}

const isNoteCard = (it: CardItem) => it.type === 'task' && !!(it.task || it.row)
const noteCat = (it: CardItem) => (it.task ? it.task.categoryId : it.row?.categoryId) ?? null
const noteGroup = (it: CardItem) => it.task?.groupId ?? it.row?.notesGroupId ?? null

/**
 * 工作台任务选择与批量操作（2026-12-25 从 Workbench.vue 抽出；2026-12-28 NotesHome 复用时通过 options 注入差异）
 */
export function useTaskSelection(ctx: TaskSelectionCtx) {
  const { activeCards, visibleCards, tasks, groups, categories, activeGroupId, expandedIds, blBatchMode,
    batchMode, batchKeys, batchBusy } = ctx.state
  const { refresh, loadCategories, closeGroup, autoGroupName, doomedGroupIds, closeStream, exitBlBatch,
    closeCtxMenu, closeBlankMenu } = ctx.actions
  const opt = resolveSelOptions(ctx)
  /* ---------- 批量管理（卡片/空白右键菜单进入）：多选卡片后批量移动/分组/解散/删除 ---------- */

  const batchSelItems = computed<CardItem[]>(() => activeCards.value.filter((it) => batchKeys.value.includes(it.key)))
  const batchSelGroups = computed(() => batchSelItems.value.filter((it) => it.type === 'group'))
  /** 选中的笔记（批量分类只作用于笔记，分组项自动忽略） */
  const batchSelNotes = computed(() => batchSelItems.value.filter(isNoteCard))
  /** 选中笔记的共同分类（全部一致才高亮对应项；undefined=混合或未选笔记） */
  const batchCommonCat = computed<number | null | undefined>(() => {
    const ns = batchSelNotes.value
    if (!ns.length) return undefined
    const first = noteCat(ns[0])
    return ns.every((it) => noteCat(it) === first) ? first : undefined
  })
  const batchAllSelected = computed(() => visibleCards.value.length > 0 && batchKeys.value.length >= visibleCards.value.length)
  const batchSomeSelected = computed(() => batchKeys.value.length > 0 && !batchAllSelected.value)

  function enterBatch(preselect?: CardItem) {
    closeCtxMenu()
    closeBlankMenu()
    // 与回填批量互斥（2026-12-08）：两套批量勾选语义不同，同时开着点卡片会勾错对象
    if (blBatchMode?.value) exitBlBatch?.()
    batchMode.value = true
    batchKeys.value = preselect ? [preselect.key] : [] // 右键哪张卡进入就预选它
  }
  function exitBatch() {
    batchMode.value = false
    batchKeys.value = []
  }
  function toggleBatchItem(item: CardItem) {
    const i = batchKeys.value.indexOf(item.key)
    if (i >= 0) batchKeys.value.splice(i, 1)
    else batchKeys.value.push(item.key)
  }
  function toggleBatchAll(checked: string | number | boolean) {
    // #13：分区视图（列表/图文）下全选=当前渲染序列（含分段内的笔记行），与卡片视图同用 activeCards 单点
    batchKeys.value = checked ? activeCards.value.map((it) => it.key) : []
  }

  /* ---------- 移动到…（单卡/批量共用）：分组树选目标层（工作台顶层或任一深度分组） ---------- */
  const moveDlg = reactive({
    visible: false,
    targets: [] as CardItem[], // 待移动项（单卡 1 项 / 批量 N 项）
    target: null as number | null, // 选中的目标层；null=工作台顶层
    picked: false,
  })
  /** 目标树：深度优先、分支可折叠（与分组管理同一套展开交互）；排序与工作台一致 */
  const moveExpandedIds = ref<Set<number>>(new Set())
  let moveTreeInitDone = false

  function toggleMoveExpand(id: number) {
    const s = new Set(moveExpandedIds.value)
    if (s.has(id)) s.delete(id)
    else s.add(id)
    moveExpandedIds.value = s
  }

  const moveTreeRows = computed(() => {
    const byParent = new Map<number | null, GroupVO[]>()
    for (const g of groups.value) {
      const key = g.parentId ?? null // 后端 NON_NULL 序列化省略 null
      const arr = byParent.get(key)
      if (arr) arr.push(g)
      else byParent.set(key, [g])
    }
    for (const arr of byParent.values()) {
      arr.sort((a, b) => (a.boardOrder ?? -1) - (b.boardOrder ?? -1) || b.id - a.id)
    }
    const rows: { g: GroupVO; depth: number }[] = []
    const walk = (parent: number | null, depth: number) => {
      for (const g of byParent.get(parent) ?? []) {
        rows.push({ g, depth })
        if (moveExpandedIds.value.has(g.id)) walk(g.id, depth + 1)
      }
    }
    walk(null, 0)
    return rows
  })

  /** 分组自身 + 全部后代组 id（防环：这些行不可选为目标） */
  function selfAndDescIds(groupId: number): Set<number> {
    const g = groups.value.find((v) => v.id === groupId)
    return new Set(g ? doomedGroupIds(g) : [groupId])
  }

  /** 移动对话格里被禁用的分组行：任一待移分组自身/后代（移进去会成环） */
  const moveDisabledIds = computed(() => {
    const s = new Set<number>()
    for (const it of moveDlg.targets) {
      if (it.type === 'group') for (const id of selfAndDescIds(it.id)) s.add(id)
    }
    return s
  })

  /** 单项移动时标注「当前」所在层（批量不标注：各项位置可能不同）；undefined=批量 */
  const moveCurrentId = computed<number | null | undefined>(() => {
    if (moveDlg.targets.length !== 1) return undefined
    const t = moveDlg.targets[0]
    if (t.type === 'group') return groups.value.find((g) => g.id === t.id)?.parentId ?? null
    return noteGroup(t)
  })

  function isMoveRowDisabled(id: number | null): boolean {
    if (id != null && moveDisabledIds.value.has(id)) return true
    return moveCurrentId.value !== undefined && moveCurrentId.value === id // 已在目标层，移了等于没移
  }

  function openMoveDialog(items: CardItem[]) {
    if (!items.length) return
    moveDlg.targets = items
    moveDlg.target = null
    moveDlg.picked = false
    if (!moveTreeInitDone) {
      moveTreeInitDone = true
      moveExpandedIds.value = new Set(groups.value.map((g) => g.id)) // 首次默认全部展开，此后记住折叠选择
    }
    moveDlg.visible = true
  }

  function pickMoveTarget(id: number | null) {
    if (isMoveRowDisabled(id)) return
    moveDlg.target = id
    moveDlg.picked = true
  }

  async function confirmMove() {
    const target = moveDlg.target
    // 双保险（行禁用已拦截）：剔除会成环的分组项
    const items = moveDlg.targets.filter(
      (it) => !(it.type === 'group' && target != null && selfAndDescIds(it.id).has(target)),
    )
    moveDlg.visible = false
    if (!items.length) return
    const wasBatch = batchMode.value
    await execMove(items, target)
    if (wasBatch) exitBatch()
  }

  /** 逐项执行移动（笔记=移入分组/移出到顶层；分组=挂为目标子分组/升顶级），失败项聚合提示。 */
  async function execMove(items: CardItem[], target: number | null) {
    if (batchBusy.value) return
    batchBusy.value = true
    const targetName = target == null ? opt.rootLabel : groups.value.find((g) => g.id === target)?.name ?? tr('ui.2d19f376')
    const failed: string[] = []
    let ok = 0
    for (const it of [...items].reverse()) {
      try {
        if (it.type === 'task') await setTaskGroup(it.id, target, opt.scope)
        else await moveGroup(it.id, target)
        ok++
      } catch {
        failed.push(it.label)
      }
    }
    // 被移走的分组若正开着组页（或其祖先被移走导致本层失效）则回主页
    if (activeGroupId.value != null && items.some((it) => it.type === 'group' && selfAndDescIds(it.id).has(activeGroupId.value!))) {
      closeGroup()
    }
    await opt.refreshBoard()
    batchBusy.value = false
    if (failed.length) {
      ElMessage.warning(tr('ui.71d19fd2', [ok, targetName, failed.length, failed.join(tr('common.listSep'))]))
    } else if (items.length === 1) {
      ElMessage.success(target == null ? tr('ui.cc9bb1e8', [opt.rootLabel]) : tr('ui.368739af', [targetName]))
    } else {
      ElMessage.success(tr('ui.81a14848', [ok, targetName]))
    }
  }

  /* ---------- 批量操作 ---------- */
  function onBatchMove() {
    openMoveDialog(batchSelItems.value)
  }

  /** 批量归档按钮文案：选中笔记全部已归档→取消归档；混合或全未归档→归档（统一置为归档） */
  const batchAllArchived = computed(
    () => batchSelNotes.value.length > 0 && batchSelNotes.value.every((it) => it.task?.archived),
  )

  /** 批量归档：选中笔记统一归档/取消归档（分组卡忽略，仅笔记生效） */
  async function onBatchArchive() {
    const notes = batchSelNotes.value
    if (!notes.length || batchBusy.value) return
    const target = !batchAllArchived.value
    batchBusy.value = true
    const failed: string[] = []
    let ok = 0
    for (const it of notes) {
      try {
        await archiveTask(it.id, target)
        ok++
      } catch {
        failed.push(it.label)
      }
    }
    await refresh()
    exitBatch()
    batchBusy.value = false
    if (failed.length) {
      ElMessage.warning(tr('ui.f668fbe4', [target ? tr('ui.b72691f5') : tr('ui.c2fbfa4a'), ok, failed.length, failed.join(tr('common.listSep'))]))
    } else {
      ElMessage.success(
        target ? tr('ui.93ccbbec', [ok]) : tr('ui.9a9f01ff', [ok]),
      )
    }
  }

  /** 批量分类：选中笔记统一移入某分类（-1/未分类=移出）；「新建分类…」创建后直接移入。分组项自动忽略 */
  async function onBatchCategory(cmd: string | number | object) {
    const notes = batchSelNotes.value
    if (!notes.length || batchBusy.value) return
    let target: number | null
    if (cmd === '__new') {
      const box = await ElMessageBox.prompt(tr('ui.ff7a0a5e'), tr('ui.c858b448'), {
        inputPattern: /\S+/,
        inputErrorMessage: tr('ui.76b1cc58'),
        confirmButtonText: tr('ui.5a1c97cb'),
        cancelButtonText: tr('ui.f2dd4d01'),
      }).catch(() => null)
      if (!box) return
      try {
        const c = await createCategory(box.value.trim())
        ElMessage.success(tr('ui.35be490e'))
        await loadCategories()
        target = c.id
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : tr('ui.350b1449'))
        return
      }
    } else {
      const n = Number(cmd)
      target = n === -1 ? null : n
    }
    const catName = target == null ? tr('ui.1296f7c0') : categories.value.find((c) => c.id === target)?.name ?? tr('ui.23f3307a')
    batchBusy.value = true
    const failed: string[] = []
    let ok = 0
    for (const it of notes) {
      try {
        await setTaskCategory(it.id, target)
        ok++
      } catch {
        failed.push(it.label)
      }
    }
    await opt.refreshCategory()
    exitBatch()
    batchBusy.value = false
    if (failed.length) ElMessage.warning(tr('ui.561c6932', [ok, opt.noteUnit, catName, failed.length, opt.noteFailUnit, failed.join(tr('common.listSep'))]))
    else if (target == null) ElMessage.success(tr('ui.b37fee8a', [ok, opt.noteUnit]))
    else ElMessage.success(tr('ui.66a7a336', [ok, opt.noteUnit, catName]))
  }

  /** 批量分组：选中的笔记+分组合并成一个新分组（建在当前层，选中分组挂为其子分组） */
  async function onBatchGroup() {
    const items = batchSelItems.value
    if (!items.length) return
    const box = await ElMessageBox.prompt(
      tr('ui.f9959b43', [items.length]),
      tr('ui.eb630836'),
      {
        inputValue: autoGroupName(),
        inputPattern: /\S+/,
        inputErrorMessage: tr('ui.76b1cc58'),
        confirmButtonText: tr('ui.5a1c97cb'),
        cancelButtonText: tr('ui.f2dd4d01'),
      },
    ).catch(() => null)
    if (!box) return
    const name = box.value.trim()
    batchBusy.value = true
    try {
      const created = await createGroup(name, items.filter((it) => it.type === 'task').map((it) => it.id), activeGroupId.value, opt.scope)
      const failed: string[] = []
      for (const it of items) {
        if (it.type === 'group') {
          try {
            await moveGroup(it.id, created.id)
          } catch {
            failed.push(it.label)
          }
        }
      }
      // 组内顺序由后端 createGroup 的 taskIds 循环落（0..n-1）
      if (failed.length) {
        ElMessage.warning(tr('ui.4a114613', [name, failed.length, failed.join(tr('common.listSep'))]))
      } else {
        ElMessage.success(tr('ui.b0091761', [name, items.length]))
      }
      exitBatch()
      expandedIds.value = new Set([...expandedIds.value, created.id])
      await opt.refreshBoard()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.350b1449'))
    } finally {
      batchBusy.value = false
    }
  }

  /** 批量解散：选中分组及其子分组全部解散，笔记移出到各自上一层（笔记本身不受影响） */
  async function onBatchDisband() {
    const gs = batchSelGroups.value
    if (!gs.length) return
    const doomed = new Set<number>()
    for (const it of gs) for (const id of selfAndDescIds(it.id)) doomed.add(id)
    const noteCount = opt.groupNoteCount(doomed)
    try {
      await ElMessageBox.confirm(
        tr('ui.10c623a2', [gs.length, doomed.size, noteCount]),
        tr('ui.4d5fddba'),
        { type: 'warning', confirmButtonText: tr('ui.49d30d58'), cancelButtonText: tr('ui.f2dd4d01') },
      )
    } catch {
      return
    }
    batchBusy.value = true
    const failed: string[] = []
    for (const it of gs) {
      try {
        await deleteGroup(it.id, false)
      } catch {
        failed.push(it.label)
      }
    }
    if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
    await opt.refreshBoard()
    exitBatch()
    batchBusy.value = false
    if (failed.length) ElMessage.warning(tr('ui.d9ebabe0', [gs.length - failed.length, failed.length, failed.join(tr('common.listSep'))]))
    else ElMessage.success(tr('ui.83e0c618', [gs.length]))
  }

  /** 批量删除：选中笔记永久删除；选中分组连同全部子分组与组内笔记永久删除（不可恢复） */
  async function onBatchDelete() {
    const items = batchSelItems.value
    if (!items.length) return
    const doomed = new Set<number>()
    for (const it of items) {
      if (it.type === 'group') for (const id of selfAndDescIds(it.id)) doomed.add(id)
    }
    const noteInGroups = opt.groupNoteCount(doomed)
    const nT = items.filter((it) => it.type === 'task').length
    const nG = items.length - nT
    try {
      await ElMessageBox.confirm(
        tr('ui.219c96fa', [nT, opt.noteUnit, nG, noteInGroups]),
        tr('ui.2068b560'),
        { type: 'error', confirmButtonText: tr('ui.a8988ebc'), cancelButtonText: tr('ui.f2dd4d01') },
      )
    } catch {
      return
    }
    batchBusy.value = true
    const failed: string[] = []
    for (const it of items) {
      try {
        if (it.type === 'task') {
          await deleteTask(it.id)
          closeStream?.(it.id)
        } else {
          await deleteGroup(it.id, true)
        }
      } catch {
        failed.push(it.label)
      }
    }
    if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
    await opt.refreshBoard()
    exitBatch()
    batchBusy.value = false
    if (failed.length) ElMessage.warning(tr('ui.572ed9d0', [items.length - failed.length, failed.length, failed.join(tr('common.listSep'))]))
    else ElMessage.success(tr('ui.a18f4c39', [items.length]))
  }

  /* ---------- 批量下载（共享组件 BatchDownloadDialog）：只保留工作台专属「选中项 → 任务列表」展开口径 ---------- */
  const dlDlg = reactive({ visible: false })

  /** 批量下载目标：选中任务卡 + 选中分组卡内的全部笔记（递归含子分组），按 id 去重 */
  const dlTargets = computed<{ id: number; label: string }[]>(() => {
    const seen = new Set<number>()
    const out: { id: number; label: string }[] = []
    const pushTask = (t: TaskVO) => {
      if (seen.has(t.id)) return
      seen.add(t.id)
      out.push({ id: t.id, label: t.title || tr('ui.2dab6701', [t.id]) })
    }
    for (const it of batchSelItems.value) {
      if (it.type === 'task' && it.task) pushTask(it.task)
    }
    for (const g of batchSelGroups.value) {
      const layerIds = selfAndDescIds(g.id)
      for (const t of tasks.value) {
        if (t.groupId != null && layerIds.has(t.groupId)) pushTask(t)
      }
    }
    return out
  })

  /** 批量下载弹窗关闭后退出批量模式（组件 done 事件） */
  function onBatchDownloadDone() {
    exitBatch()
  }

  return {
    batchMode,
    batchKeys,
    batchBusy,
    batchSelItems,
    batchSelGroups,
    batchSelNotes,
    batchCommonCat,
    batchAllSelected,
    batchSomeSelected,
    enterBatch,
    exitBatch,
    toggleBatchItem,
    toggleBatchAll,
    moveDlg,
    moveExpandedIds,
    toggleMoveExpand,
    moveTreeRows,
    selfAndDescIds,
    moveDisabledIds,
    moveCurrentId,
    isMoveRowDisabled,
    openMoveDialog,
    pickMoveTarget,
    confirmMove,
    execMove,
    onBatchMove,
    batchAllArchived,
    onBatchArchive,
    onBatchCategory,
    onBatchGroup,
    onBatchDisband,
    onBatchDelete,
    dlDlg,
    dlTargets,
    onBatchDownloadDone,
  }
}

export type TaskSelectionApi = ReturnType<typeof useTaskSelection>
