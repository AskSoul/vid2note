import { nextTick, reactive, ref, watch, type Ref } from 'vue'
import type { RouteLocationNormalizedLoaded, Router } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { regenTask } from '@/api/tasks'
import type { TaskVO } from '@/api/types'
import { uiPrefs } from '@/stores/uiPrefs'
import { withBack } from '@/utils/nav'
import { useSummaryToggle } from '@/composables/useSummaryToggle'
import type { CardItem, WorkbenchRegenTarget } from '@/composables/workbenchTypes'
import { t as tr } from '@/i18n'

export interface WorkbenchMenuCtx {
  router: Router
  route: RouteLocationNormalizedLoaded
  batchMode: Ref<boolean>
  searching: Ref<boolean>
  /** 按压/拖动流程进行中（原生右键菜单不打断长按链路） */
  drag: {
    active: () => boolean
    /** 打开菜单前：取消按压、取消武装、记录防误触时间戳 */
    prepareOpen: () => void
  }
  refresh: () => Promise<void>
  /** 空白菜单切归档后刷新列表（搜索态/拖动中由调用方决定是否跳过） */
  refreshIfNeeded: () => void
  /** 全局关闭时同时收起回填行右键菜单 */
  closeBacklogCtxOnGlobal?: (e: Event) => void
}

/**
 * 工作台右键菜单（2026-12-25 从 Workbench.vue 抽出）：
 * 卡片操作菜单（含「笔记分类 / 重构」悬浮子菜单）、空白右键工具栏、全局点击收起与视口钳位。
 */
export function useWorkbenchMenu(ctx: WorkbenchMenuCtx) {
  const { router, route, batchMode, searching, drag, refresh, refreshIfNeeded } = ctx

  /* ---------- 简洁模式右键菜单：自绘 fixed 浮层（Teleport 到 body），渲染后钳回视口 ---------- */
  const ctxMenu = reactive({ visible: false, x: 0, y: 0, item: null as CardItem | null })
  const ctxMenuEl = ref<HTMLElement | null>(null)

  function closeCtxMenu() {
    ctxMenu.visible = false
    ctxMenu.item = null
    catSub.visible = false
    regenSub.visible = false
  }

  /** 打开卡片操作菜单（右键 / 触屏长按松手共用），渲染后由 watch 钳回视口 */
  function openCtxMenuAt(item: CardItem, x: number, y: number) {
    drag.prepareOpen()
    ctxMenu.item = item
    ctxMenu.x = x
    ctxMenu.y = y
    ctxMenu.visible = true
  }

  function onCardContextMenu(e: MouseEvent, item: CardItem) {
    if (batchMode.value) return // 批量选择中不弹单卡菜单（操作走底部批量条）
    // 触屏长按流程中 Android 会在 ≈500ms（与长按阈值同拍）派发原生 contextmenu——
    // 此时开菜单会 cancelPress 打断拖动链；菜单由松手（onPressEnd）统一弹出，这里只压掉原生菜单放行长按链路
    if (drag.active()) {
      e.preventDefault()
      return
    }
    e.preventDefault()
    openCtxMenuAt(item, e.clientX, e.clientY)
  }

  /** 菜单打开/内容变化后按实际尺寸钳回视口内（右/下边缘翻转） */
  watch(
    () => ctxMenu.visible,
    async (v) => {
      if (!v) return
      await nextTick()
      const el = ctxMenuEl.value
      if (!el) return
      const r = el.getBoundingClientRect()
      ctxMenu.x = Math.max(8, Math.min(ctxMenu.x, window.innerWidth - r.width - 8))
      ctxMenu.y = Math.max(8, Math.min(ctxMenu.y, window.innerHeight - r.height - 8))
    },
  )

  /** 执行菜单动作并收起菜单 */
  function onCtxCmd(fn: (item: CardItem) => void) {
    const item = ctxMenu.item
    closeCtxMenu()
    if (item) fn(item)
  }

  /** 点击/右键/滚动/缩放时收起菜单（capture 先于卡片自身的 contextmenu 打开逻辑，换卡右键=关旧开新） */
  function onCtxGlobalClose(e: Event) {
    if (ctxMenu.visible) {
      if (e.target instanceof Element && e.target.closest('.ctx-menu, .ctx-sub')) return
      closeCtxMenu()
    }
    if (blankMenu.visible) {
      if (e.target instanceof Element && e.target.closest('.blank-menu')) return
      closeBlankMenu()
    }
    // 回填行菜单（2026-12-08）：同一套全局收起（其本体也是 .ctx-menu，但独立实例单独判断更清晰）
    ctx.closeBacklogCtxOnGlobal?.(e)
  }

  /* ---------- 空白处右键工具栏（正常/简洁模式都有）：显示归档/显示分组开关 + 笔记/生词本入口 ---------- */
  const blankMenu = reactive({ visible: false, x: 0, y: 0 })
  /** #90：空白右键「总结开启/关闭」（=设置→大模型「生成总结」） */
  const { summary, refreshSummary, toggleSummary } = useSummaryToggle()
  const blankMenuEl = ref<HTMLElement | null>(null)

  function closeBlankMenu() {
    blankMenu.visible = false
  }

  function onBlankContextMenu(e: MouseEvent) {
    // 卡片/菜单/交互控件上不走空白菜单（卡片右键=卡片菜单；其余保留浏览器默认）
    // 2026-12-08：回填行 (.wb-backlog-row) 也有自己的右键菜单，必须排除，否则冒泡上来又开一份空白菜单
    const t = e.target as HTMLElement | null
    if (t?.closest('.task-card, .wb-backlog-row, .ctx-menu, .blank-menu, button, input, textarea, a, .el-dialog, .el-select, .el-dropdown, .el-checkbox')) return
    e.preventDefault()
    blankMenu.x = e.clientX
    blankMenu.y = e.clientY
    blankMenu.visible = true
    void refreshSummary()
  }

  async function onToggleSummaryFromMenu() {
    await toggleSummary()
    closeBlankMenu()
  }

  watch(
    () => blankMenu.visible,
    async (v) => {
      if (!v) return
      await nextTick()
      const el = blankMenuEl.value
      if (!el) return
      const r = el.getBoundingClientRect()
      blankMenu.x = Math.max(8, Math.min(blankMenu.x, window.innerWidth - r.width - 8))
      blankMenu.y = Math.max(8, Math.min(blankMenu.y, window.innerHeight - r.height - 8))
    },
  )

  function toggleArchived() {
    uiPrefs.showArchived = !uiPrefs.showArchived
    closeBlankMenu()
    // archived 是服务端查询参数（fetchTasksPage）：切换后必须重新拉取，列表才即时生效。
    // 搜索态的数据源由搜索专用拉取维护（watch searching），refresh 会用普通参数覆盖搜索结果集，跳过
    if (!searching.value) refreshIfNeeded()
  }
  function toggleGroups() {
    uiPrefs.showGroups = !uiPrefs.showGroups
    closeBlankMenu()
  }
  function goBlankPage(p: string) {
    closeBlankMenu()
    // 2026-12-08「从哪进回哪」：空白右键的「笔记页面/生词本页面」也要能返回本页（含频道模式与全部筛选）
    router.push(withBack(p, route.fullPath))
  }

  /* ---------- 笔记分类悬浮子菜单（Windows 桌面式：hover「笔记分类」右侧展开，跨缝隙 220ms 延迟收起） ---------- */
  const catSub = reactive({ visible: false, x: 0, y: 0, parentLeft: 0 })
  const catSubEl = ref<HTMLElement | null>(null)
  let catSubTimer = 0

  /* ---------- 鼠标离开菜单自动收起（卡片菜单/空白工具栏；延迟 300ms 防误滑，滑向子菜单或滑回即取消） ---------- */
  let ctxCloseTimer = 0
  function scheduleCtxClose() {
    window.clearTimeout(ctxCloseTimer)
    ctxCloseTimer = window.setTimeout(() => closeCtxMenu(), 300)
  }
  function cancelCtxClose() {
    window.clearTimeout(ctxCloseTimer)
    window.clearTimeout(catSubTimer) // 滑回菜单/进入子菜单：连子菜单的延迟收起一并取消
  }
  let blankCloseTimer = 0
  function scheduleBlankClose() {
    window.clearTimeout(blankCloseTimer)
    blankCloseTimer = window.setTimeout(() => closeBlankMenu(), 300)
  }
  function cancelBlankClose() {
    window.clearTimeout(blankCloseTimer)
  }

  function openCatSub(e: MouseEvent) {
    window.clearTimeout(catSubTimer)
    regenSub.visible = false // 两个悬浮子菜单互斥
    const r = (e.currentTarget as HTMLElement).getBoundingClientRect()
    catSub.parentLeft = r.left
    catSub.x = r.right - 4
    catSub.y = r.top
    catSub.visible = true
  }
  function scheduleCatSubClose() {
    window.clearTimeout(catSubTimer)
    catSubTimer = window.setTimeout(() => (catSub.visible = false), 220)
  }

  /* ---------- 重构子菜单（与笔记分类同款悬浮模式）：文稿（重新转写）/ 总结 / 导图 三目标 ---------- */
  const regenSub = reactive({ visible: false, x: 0, y: 0, parentLeft: 0 })
  const regenSubEl = ref<HTMLElement | null>(null)
  function openRegenSub(e: MouseEvent) {
    window.clearTimeout(catSubTimer)
    catSub.visible = false // 两个悬浮子菜单互斥
    const r = (e.currentTarget as HTMLElement).getBoundingClientRect()
    regenSub.parentLeft = r.left
    regenSub.x = r.right - 4
    regenSub.y = r.top
    regenSub.visible = true
  }
  function scheduleRegenSubClose() {
    window.clearTimeout(catSubTimer)
    catSubTimer = window.setTimeout(() => (regenSub.visible = false), 220)
  }

  /** 右键菜单「重构」（2026-11-28 用户需求）：按目标重新生成，语义与播放器重构一致（确认文案同源）；
   *  工作台只发任务+本地刷新，进度在任务卡实时徽标/SSE 跟随。仅 DONE 任务显示 */
  const REGEN_CONFIRM_MSG: Record<WorkbenchRegenTarget, string> = {
    transcript: tr('workbench.db0ba2ed'),
    summary: tr('workbench.0315947a'),
    mindmap: tr('workbench.41ba3c56'),
  }
  async function onCtxRegen(task: TaskVO, target: WorkbenchRegenTarget) {
    try {
      await ElMessageBox.confirm(REGEN_CONFIRM_MSG[target], tr('workbench.47638cce'), {
        confirmButtonText: tr('workbench.47638cce'),
        cancelButtonText: tr('workbench.b31c88c1'),
        type: 'warning',
      })
    } catch {
      return // 用户取消
    }
    try {
      await regenTask(task.id, [target])
      ElMessage.success(tr('workbench.13770392'))
      await refresh()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('workbench.d3b21c6a'))
    }
  }

  // 两悬浮子菜单视口钳位（右侧放不下翻到父项左侧，上下贴边收回）
  watch(
    () => catSub.visible,
    async (v) => {
      if (!v) return
      await nextTick()
      const el = catSubEl.value
      if (!el) return
      const r = el.getBoundingClientRect()
      if (catSub.x + r.width > window.innerWidth - 8) {
        catSub.x = Math.max(8, catSub.parentLeft - r.width + 4)
      }
      catSub.y = Math.max(8, Math.min(catSub.y, window.innerHeight - r.height - 8))
    },
  )
  watch(
    () => regenSub.visible,
    async (v) => {
      if (!v) return
      await nextTick()
      const el = regenSubEl.value
      if (!el) return
      const r = el.getBoundingClientRect()
      if (regenSub.x + r.width > window.innerWidth - 8) {
        regenSub.x = Math.max(8, regenSub.parentLeft - r.width + 4)
      }
      regenSub.y = Math.max(8, Math.min(regenSub.y, window.innerHeight - r.height - 8))
    },
  )

  return {
    ctxMenu,
    ctxMenuEl,
    openCtxMenuAt,
    closeCtxMenu,
    onCardContextMenu,
    onCtxCmd,
    onCtxGlobalClose,
    blankMenu,
    blankMenuEl,
    closeBlankMenu,
    onBlankContextMenu,
    onToggleSummaryFromMenu,
    toggleArchived,
    toggleGroups,
    goBlankPage,
    summary,
    refreshSummary,
    toggleSummary,
    catSub,
    catSubEl,
    scheduleCtxClose,
    cancelCtxClose,
    scheduleBlankClose,
    cancelBlankClose,
    openCatSub,
    scheduleCatSubClose,
    regenSub,
    regenSubEl,
    openRegenSub,
    scheduleRegenSubClose,
    REGEN_CONFIRM_MSG,
    onCtxRegen,
  }
}

export type WorkbenchMenuApi = ReturnType<typeof useWorkbenchMenu>
