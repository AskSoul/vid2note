import { computed, onBeforeUnmount, ref, type ComputedRef, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createGroup, moveBoardCard, moveGroup, saveBoardGroupOrder, setTaskGroup } from '@/api/tasks'
import type { GroupVO, TaskVO } from '@/api/types'
import { uiPrefs } from '@/stores/uiPrefs'
import type { CardItem, TaskDragOptions } from '@/composables/workbenchTypes'
import { t as tr } from '@/i18n'

export interface TaskDragStateCtx {
  tasks: Ref<TaskVO[]>
  groups: Ref<GroupVO[]>
  activeGroupId: Ref<number | null>
  activeGroup: ComputedRef<GroupVO | null>
  activeCards: ComputedRef<CardItem[]>
  visibleCards: ComputedRef<CardItem[]>
  mainSequence: ComputedRef<CardItem[]>
  subGroupCards: ComputedRef<CardItem[]>
  groupCardsVisible: ComputedRef<GroupVO[]>
  searching: Ref<boolean>
  sortBy: { value: string }
  canDragSort: ComputedRef<boolean>
  batchMode: Ref<boolean>
  pageScrollEl: Ref<HTMLElement | null>
  pendingOrder: Ref<string[] | null>
}

export interface TaskDragActionsCtx {
  refresh: () => Promise<void>
  loadGroups: () => Promise<void>
  closeGroup: () => void
  autoGroupName: () => string
  cmpCard: (a: CardItem, b: CardItem) => number
  toGroupItem: (g: GroupVO) => CardItem
  /** 长按松手/触屏长按松手打开卡片操作菜单 */
  openCtxMenuAt: (item: CardItem, x: number, y: number) => void
}

export interface TaskDragCtx {
  state: TaskDragStateCtx
  actions: TaskDragActionsCtx
  options?: TaskDragOptions
}

function resolveDragOptions(ctx: TaskDragCtx) {
  const o = ctx.options ?? {}
  return {
    o,
    refreshBoard: o.refreshAfterChange ?? (() => Promise.all([ctx.actions.refresh(), ctx.actions.loadGroups()])),
    isWayDrag: () => !o.directDrop && !ctx.state.searching.value && ctx.state.sortBy.value === 'custom',
    dropAllowed: () => !o.isDragAllowed || o.isDragAllowed(),
    pressCanDrag: () => (o.pressMoveRequiresDragAllowed && o.isDragAllowed ? o.isDragAllowed() : true),
    interactiveSelector:
      o.interactiveSelector ?? 'button, a, input, textarea, .el-dropdown, .el-checkbox, .el-progress',
    rootLabel: o.rootLayerLabel ?? tr('ui.ceb03c11'),
  }
}

/**
 * 工作台长按拖动/让位排序/拖入分组（2026-12-25 从 Workbench.vue 抽出；2026-12-28 NotesHome 复用时通过 options 注入差异）
 */
export function useTaskDrag(ctx: TaskDragCtx) {
  const { tasks, groups, activeGroupId, activeGroup, activeCards, visibleCards, mainSequence,
    subGroupCards, groupCardsVisible, searching, sortBy, canDragSort, batchMode, pageScrollEl, pendingOrder } = ctx.state
  const { closeGroup, autoGroupName, cmpCard, toGroupItem, openCtxMenuAt } = ctx.actions
  const opt = resolveDragOptions(ctx)
  /** 拖拽落位（意图）：把卡片插到「第 index 位」处相邻的锚点卡旁边（前端可见序列受筛选影响，改发锚点由服务端规整） */
  async function moveCardTo(
    layerGroupId: number | null,
    type: 'task' | 'group',
    id: number,
    index: number,
    base?: CardItem[],
  ) {
    const seq = base ?? (opt.o.fullSequence ? opt.o.fullSequence(layerGroupId) : activeCards.value)
    const selfKey = `${type === 'group' ? 'g' : 't'}${id}`
    // 计算锚点：移除自身后，index 位置「前一张」= anchor(before)，没有前一张就用后一张 anchor(after)
    const rest = seq.filter((c) => c.key !== selfKey)
    const i = Math.max(0, Math.min(index, rest.length))
    let anchor: { type: 'task' | 'group'; id: number } | null = null
    let side: 'before' | 'after' = 'after'
    if (i > 0) {
      const prev = rest[i - 1]
      anchor = { type: prev.type, id: prev.id }
      side = 'after' // 插到前一张卡的后面
    } else if (rest.length > 0) {
      const next = rest[0]
      anchor = { type: next.type, id: next.id }
      side = 'before' // 放最前 = 插到第一张卡前面
    }
    try {
      await moveBoardCard(layerGroupId, type, id, anchor, side, opt.o.boardScope)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.126e91c3'))
    }
    await opt.refreshBoard()
  }
  /** 时间排序下的组卡重排落库（意图）：组卡新序由服务端合并进规范混排序列的组卡槽位（槽位保留、笔记卡不动） */
  async function applyGroupOrderMerged(layerGroupId: number | null, orderedIds: number[]) {
    try {
      await saveBoardGroupOrder(layerGroupId, orderedIds, opt.o.boardScope)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.126e91c3'))
    }
    await opt.refreshBoard()
  }

  /* ---------- 长按拖动：长按卡片约半秒进入拖动（桌面/触屏一致），拖到卡片上建组/入组，空白处排序 ---------- */
  const LONG_PRESS_MS = 500
  /* 手机端（≤768px）拖动提示用短文案：拖动的卡片克隆已跟随手指，提示里不重复长标题 */
  const armedKey = ref<string | null>(null)
  const armedLabel = ref('')
  const draggingKey = ref<string | null>(null)
  const dropTargetKey = ref<string | null>(null)
  const overGroupBar = ref(false)
  const gridEl = ref<HTMLElement | null>(null)
  interface DragState {
    key: string
    type: 'task' | 'group'
    id: number
    el: HTMLElement
    clone: HTMLElement
    startX: number
    startY: number
    lastX: number
    lastY: number
    view: 'main' | 'group'
    /** 触屏起手的拖动：指针流被系统长按/滚动接管取消时由触摸事件流继续驱动 */
    touch: boolean
  }
  let drag: DragState | null = null
  /** 拖动中视口边缘自动滚动 */
  const EDGE_ZONE = 64
  const EDGE_MAX_SPEED = 16
  let autoScrollTimer: number | undefined
  /** 按压中（等待长按计时）的卡片；touch=触屏按压（简洁模式下长按松手=弹菜单而非拖动） */
  let press: { item: CardItem; el: HTMLElement; x: number; y: number; touch: boolean } | null = null
  let pressTimer: number | null = null
  /** 长按到点后的「悬而未决」态（仅简洁模式+触屏）：松手=打开操作菜单，移动=转入拖动排序 */
  const pressMenuPending = ref(false)
  /** 最近一次拖动/菜单打开时间戳：松手后浏览器仍会派发 click，350ms 内忽略防误打开 */
  let dragEndedAt = 0
  /** 菜单/激活逻辑读取：拖动刚刚结束（抑制误触 click） */
  function isDragJustEnded(): boolean {
    return Date.now() - dragEndedAt < 350
  }
  /** 右键菜单打开前：终止按压、取消武装并记录防误触时间戳 */
  function prepareOpenCardMenu() {
    cancelPress()
    disarm()
    dragEndedAt = Date.now()
  }
  /** 触屏长按流程中（含悬而未决与拖动中）：原生 contextmenu 需压掉以免打断长按链路 */
  function isDragFlowActive(): boolean {
    return !!(press || pressMenuPending.value || drag)
  }
  /** 是否有进行中的拖动本体（不含仅按压） */
  function isDraggingNow(): boolean {
    return !!drag
  }
  function disarm() {
    armedKey.value = null
  }
  /** Esc 取消进行中的拖拽：清理克隆与监听但不落库 */
  function cancelDrag() {
    if (!drag) return
    dragEndedAt = Date.now()
    document.removeEventListener('pointermove', onDragMove)
    document.removeEventListener('pointerup', onDragUp)
    document.removeEventListener('pointercancel', onDragPointerCancel)
    document.removeEventListener('touchmove', onDragTouchMove)
    document.removeEventListener('touchend', onDragTouchEnd)
    document.removeEventListener('touchcancel', onDragTouchCancel)
    stopAutoScroll()
    clearDragStyle()
    drag = null
    dropTargetKey.value = null
    dropIdx.value = null
    dragGhostSize.value = null
    overGroupBar.value = false
    armedKey.value = null
  }
  function isInteractive(t: EventTarget | null): boolean {
    return !!(t instanceof Element && t.closest(opt.interactiveSelector))
  }
  function pointerDownBlocked(e: PointerEvent, item: CardItem): boolean {
    if (batchMode.value) return true
    if (e.button !== 0) return true // 右键留给卡片菜单（两种模式都可用），不进入长按/拖动流程
    if (isInteractive(e.target) || press) return true
    if (searching.value) return true // 搜索中禁用拖动：对过滤后的子序列落库会打乱整体顺序
    const touch = e.pointerType === 'touch'
    if (!(opt.o.ignoreShowGroupsForTouchPress && touch)) {
      // 取消分组（平铺视图）/ 频道模式固定顺序 / 创建时间序下笔记卡不可拖
      if (!uiPrefs.showGroups) return true
      if (!canDragSort.value) return true
      if (opt.o.blockTaskDragInTimeSort !== false && item.type === 'task' && sortBy.value === 'time') return true
    }
    return false
  }
  /** 按下卡片：批量模式不进入拖动/长按（点击=勾选）；已处于拖动模式则立即拖动，否则启动长按计时（移动超 10px 视为滚动，取消） */
  function onCardPointerDown(e: PointerEvent, item: CardItem) {
    if (pointerDownBlocked(e, item)) return
    const touch = e.pointerType === 'touch'
    if (armedKey.value === item.key) {
      beginDrag(e.currentTarget as HTMLElement, item, e.clientX, e.clientY, touch)
      e.preventDefault()
      return
    }
    press = { item, el: e.currentTarget as HTMLElement, x: e.clientX, y: e.clientY, touch }
    pressTimer = window.setTimeout(fireLongPress, LONG_PRESS_MS)
    document.addEventListener('pointermove', onPressMove)
    document.addEventListener('pointerup', onPressEnd)
    document.addEventListener('pointercancel', onPressPointerCancel)
    if (touch) {
      // 触摸流兜底：Android 长按接管（原生 contextmenu/滚动领取）会 pointercancel 掐断指针流，
      // 触摸事件流不受影响——按压/拖动的后续驱动由触摸监听续命
      document.addEventListener('touchmove', onPressTouchMove, { passive: false })
      document.addEventListener('touchend', onPressTouchEnd)
      document.addEventListener('touchcancel', onPressTouchCancel)
    }
    e.preventDefault() // 阻止长按触发的文字选择起点
  }
  function onPressMove(e: PointerEvent) {
    if (!press) return
    const dx = e.clientX - press.x
    const dy = e.clientY - press.y
    if (Math.hypot(dx, dy) > 12) { // 12px：手指抖动余量（触屏长按易偏移），桌面鼠标不受影响
      if (pressMenuPending.value && press && opt.pressCanDrag()) {
        // 长按后移动：转入拖动排序（菜单不弹），从当前位置开始拖
        const { item, el, touch } = press
        e.preventDefault()
        cancelPress()
        armedKey.value = item.key
        armedLabel.value = item.label
        beginDrag(el, item, e.clientX, e.clientY, touch)
        return
      }
      cancelPress()
      return
    }
    // 悬而未决态不校准原点：阈值必须按「按下点」累计位移——逐事件校准会让慢速拖动永远跨不过阈值
    if (!pressMenuPending.value) {
      press.x = e.clientX
      press.y = e.clientY
    }
  }
  function onPressEnd(e: PointerEvent) {
    if (pressMenuPending.value && press) {
      // 简洁模式触屏长按松手：打开卡片操作菜单（拖动排序见 onPressMove 分流）
      const item = press.item
      const { clientX, clientY } = e
      cancelPress()
      openCtxMenuAt(item, clientX, clientY)
      return
    }
    cancelPress()
  }
  function cancelPress() {
    pressMenuPending.value = false
    if (pressTimer != null) {
      window.clearTimeout(pressTimer)
      pressTimer = null
    }
    press = null
    document.removeEventListener('pointermove', onPressMove)
    document.removeEventListener('pointerup', onPressEnd)
    document.removeEventListener('pointercancel', onPressPointerCancel)
    document.removeEventListener('touchmove', onPressTouchMove)
    document.removeEventListener('touchend', onPressTouchEnd)
    document.removeEventListener('touchcancel', onPressTouchCancel)
  }
  /** 指针流被系统长按/滚动接管取消：绝不当松手处理；悬而未决态保留 press 与 armed 由触摸流继续驱动 */
  function onPressPointerCancel() {
    if (!press) return
    document.removeEventListener('pointermove', onPressMove)
    document.removeEventListener('pointerup', onPressEnd)
    document.removeEventListener('pointercancel', onPressPointerCancel)
    if (!pressMenuPending.value) cancelPress() // 未到长按阈值（滚动意图）：整个按压作废
  }
  function onPressTouchMove(e: TouchEvent) {
    if (!press) return
    const t = e.touches[0]
    if (!t) return
    const dx = t.clientX - press.x
    const dy = t.clientY - press.y
    if (Math.hypot(dx, dy) > 12) {
      if (pressMenuPending.value && press && opt.pressCanDrag()) {
        // 长按后移动：转入拖动排序（与 onPressMove 悬未决分支同款）；过渡这一拍也要 preventDefault
        const { item, el } = press
        if (e.cancelable) e.preventDefault()
        cancelPress()
        armedKey.value = item.key
        armedLabel.value = item.label
        beginDrag(el, item, t.clientX, t.clientY, true)
        return
      }
      cancelPress()
      return
    }
    // 悬而未决态不校准原点（同 onPressMove：按按下点累计位移，慢速拖动也能跨过阈值）
    if (!pressMenuPending.value) {
      press.x = t.clientX
      press.y = t.clientY
    }
    if (e.cancelable && (!opt.o.preventTouchMoveOutsidePending || pressMenuPending.value)) e.preventDefault()
  }
  function onPressTouchEnd(e: TouchEvent) {
    if (!press) return
    if (pressMenuPending.value && press) {
      // 简洁模式触屏长按松手：打开卡片操作菜单（与 onPressEnd 同款）
      const item = press.item
      const t = e.changedTouches[0]
      cancelPress()
      openCtxMenuAt(item, t?.clientX ?? 0, t?.clientY ?? 0)
      return
    }
    cancelPress()
  }
  function onPressTouchCancel() {
    cancelPress() // 系统级接管（来电等）：指针与触摸流都终止，只能整体取消
  }
  /** 长按到点：桌面=立即进入拖动模式；简洁模式+触屏=悬而未决（松手弹操作菜单 / 移动转拖动） */
  function fireLongPress() {
    pressTimer = null
    if (!press) return
    const { item, el, x, y, touch } = press
    if (touch && (opt.o.touchLongPressPending ? opt.o.touchLongPressPending() : uiPrefs.compact)) {
      pressMenuPending.value = true // press 与监听保持，交由 onPressMove/onPressEnd 分流
      // 悬而未决即武装卡片（浮起+提示条）：用户立刻看到「已进入拖动模式」，松手才弹菜单、移动即拖动
      armedKey.value = item.key
      armedLabel.value = item.label
      return
    }
    cancelPress()
    armedKey.value = item.key
    armedLabel.value = item.label
    beginDrag(el, item, x, y, touch)
  }
  function beginDrag(el: HTMLElement, item: CardItem, x: number, y: number, fromTouch = false) {
    // 本体留在网格占位（半透明），用 fixed 克隆跟随指针——fixed 不产生滚动溢出，拖到页面边缘自动滚动时也无需坐标补偿
    const rect = el.getBoundingClientRect()
    const clone = el.cloneNode(true) as HTMLElement
    clone.classList.remove('drag-source', 'drag-armed')
    clone.classList.add('drag-clone')
    clone.style.width = `${rect.width}px`
    clone.style.left = `${rect.left}px`
    clone.style.top = `${rect.top}px`
    document.body.appendChild(clone)
    draggingKey.value = item.key
    dragGhostSize.value = { w: Math.round(rect.width), h: Math.round(rect.height) }
    drag = {
      key: item.key, type: item.type, id: item.id, el, clone,
      startX: x, startY: y, lastX: x, lastY: y,
      view: activeGroupId.value == null ? 'main' : 'group',
      touch: fromTouch,
    }
    document.addEventListener('pointermove', onDragMove)
    document.addEventListener('pointerup', onDragUp)
    document.addEventListener('pointercancel', onDragPointerCancel)
    if (fromTouch) {
      document.addEventListener('touchmove', onDragTouchMove, { passive: false })
      document.addEventListener('touchend', onDragTouchEnd)
      document.addEventListener('touchcancel', onDragTouchCancel)
    }
  }
  /** 拖动中指针流被取消：触屏起手的拖动由触摸流继续驱动，不当作松手落库 */
  function onDragPointerCancel() {
    if (drag?.touch) return
    onDragUp()
  }
  function onDragTouchMove(e: TouchEvent) {
    if (!drag) return
    const t = e.touches[0]
    if (!t) return
    drag.lastX = t.clientX
    drag.lastY = t.clientY
    drag.clone.style.transform = `translate(${t.clientX - drag.startX}px, ${t.clientY - drag.startY}px)`
    updateDropTarget(t.clientX, t.clientY)
    startAutoScroll()
    if (e.cancelable) e.preventDefault()
  }
  function onDragTouchEnd(e: TouchEvent) {
    if (e.touches.length > 0) return
    onDragUp()
  }
  function onDragTouchCancel() {
    if (drag) cancelDrag() // 系统级接管：不落库取消
  }
  function onDragMove(ev: PointerEvent) {
    if (!drag) return
    drag.lastX = ev.clientX
    drag.lastY = ev.clientY
    drag.clone.style.transform = `translate(${ev.clientX - drag.startX}px, ${ev.clientY - drag.startY}px)`
    updateDropTarget(ev.clientX, ev.clientY)
    startAutoScroll()
  }
  /** 分区视图「卡中部=分组目标」判定（列表行=行高中部 32%~68%；图文卡=横纵中部 x 32%~68% 且 y 15%~85%） */
  function isGroupDropZone(el: HTMLElement, x: number, y: number): boolean {
    const r = el.getBoundingClientRect()
    if (!r.height || !r.width) return false
    const rx = (x - r.left) / r.width
    const ry = (y - r.top) / r.height
    if (el.classList.contains('list-row')) return ry > 0.32 && ry < 0.68
    return rx > 0.32 && rx < 0.68 && ry > 0.15 && ry < 0.85
  }
  function updateDropTarget(x: number, y: number) {
    const under = document.elementFromPoint(x, y)
    overGroupBar.value = !!(under && under.closest('.group-back-bar'))
    const hit = (under && under.closest('.task-card:not(.drag-clone)')) as HTMLElement | null
    if (opt.isWayDrag()) {
      // 三视图统一：卡片视图也走让位式——卡中部=分组目标（高亮该卡、不出 ghost）；边缘带/空隙/空白=让位排序
      const groupZone = !!hit && !overGroupBar.value && isGroupDropZone(hit, x, y)
      dropTargetKey.value = groupZone ? (hit!.dataset.key ?? null) : null
      dropIdx.value = overGroupBar.value || groupZone ? null : dropIndexAt(x, y)
      return
    }
    dropTargetKey.value = overGroupBar.value ? null : (hit?.dataset.key ?? null)
    dropIdx.value = null
  }
  /** 指针贴近视口上/下边缘时页面自动滚动（滚到头自然停住） */
  function startAutoScroll() {
    if (autoScrollTimer) return
    autoScrollTimer = window.setInterval(() => {
      if (!drag) {
        stopAutoScroll()
        return
      }
      const vh = window.innerHeight
      let dy = 0
      if (drag.lastY < EDGE_ZONE) {
        dy = -Math.ceil((1 - drag.lastY / EDGE_ZONE) * EDGE_MAX_SPEED)
      } else if (drag.lastY > vh - EDGE_ZONE) {
        dy = Math.ceil((1 - (vh - drag.lastY) / EDGE_ZONE) * EDGE_MAX_SPEED)
      }
      if (dy !== 0) {
        pageScrollEl.value?.scrollBy(0, dy)
        updateDropTarget(drag.lastX, drag.lastY)
      }
    }, 16)
  }
  function stopAutoScroll() {
    if (autoScrollTimer) {
      window.clearInterval(autoScrollTimer)
      autoScrollTimer = undefined
    }
  }
  function clearDragStyle() {
    if (!drag) return
    draggingKey.value = null
    drag.clone.remove()
  }
  async function dropBlank(d: DragState, x: number, y: number, group: boolean) {
    const raw = dropIndexAt(x, y)
    const resolve = opt.o.resolveDropIndex
    const layerId = group ? activeGroupId.value : null
    const vis = group ? visibleCards.value : mainSequence.value
    const idx = resolve ? resolve(layerId, visibleCards.value, raw, d.key) : Math.min(raw, vis.length - 1)
    await moveCardTo(layerId, d.type, d.id, idx, resolve ? undefined : vis)
  }

  async function onDragUp() {
    document.removeEventListener('pointermove', onDragMove)
    document.removeEventListener('pointerup', onDragUp)
    document.removeEventListener('pointercancel', onDragPointerCancel)
    document.removeEventListener('touchmove', onDragTouchMove)
    document.removeEventListener('touchend', onDragTouchEnd)
    document.removeEventListener('touchcancel', onDragTouchCancel)
    stopAutoScroll()
    dragEndedAt = Date.now() // 简洁模式：拖动松手后浏览器仍会在卡片派发 click，短暂窗口内忽略防误打开
    const d = drag
    const targetKey = dropTargetKey.value
    const toBar = overGroupBar.value
    // 空白落点用指针最后位置（本体留在原位占位，不能再用本体坐标）
    const dropX = d?.lastX ?? 0
    const dropY = d?.lastY ?? 0
    clearDragStyle()
    drag = null
    dropTargetKey.value = null
    dropIdx.value = null
    dragGhostSize.value = null
    overGroupBar.value = false
    disarm() // 松开即完成放置
    if (!d) return
    if (!opt.dropAllowed()) return // 拖动中排序/分组偏好被切换：放弃落库

    const target = targetKey ? activeCards.value.find((it) => it.key === targetKey) : undefined

    // 移出分组（拖到顶部返回条）：分区视图与卡片视图同路径
    if (toBar && d.view === 'group') {
      if (d.type === 'group') {
        const to = activeGroup.value?.parentId ?? null
        await moveGroupCard(d.id, to)
        await placeBeforeGroupCard('group', d.id)
      } else {
        await moveOutOfGroup(d.id) // 服务端 setTaskGroup 落上一层/工作台最前
      }
      return
    }

    // 三视图自定义排序：卡中部落点=分组操作（移入分组/新建分组/挂子分组），边缘带/空隙/空白=让位排序
    if (opt.isWayDrag()) {
      if (target) {
        if (target.key === d.key) return
        if (target.type === 'group' && d.type === 'task') {
          await moveIntoGroup(d.id, target.id)
        } else if (target.type === 'task' && d.type === 'task') {
          await mergeIntoNewGroup(d.id, target.id)
        } else if (target.type === 'group' && d.type === 'group') {
          await moveGroupCard(d.id, target.id)
        }
        return // 组卡拖到任务行=取消（与卡片视图一致）
      }
      const idx = Math.max(0, Math.min(dropIdx.value ?? dropIndexAt(dropX, dropY), activeCards.value.length - 1))
      // 乐观顺序：不含被拖卡的原序在 idx 处插回被拖卡 —— 松手瞬间就是最终序，等落库/刷新期间不回闪
      const rest = activeCards.value.filter((c) => c.key !== d.key)
      const keys = rest.map((c) => c.key)
      keys.splice(Math.min(idx, keys.length), 0, d.key)
      pendingOrder.value = keys
      try {
        await moveCardTo(activeGroupId.value, d.type, d.id, idx, activeCards.value)
      } finally {
        pendingOrder.value = null
      }
      return
    }

    if (d.view === 'main') {
      if (!target) {
        if (sortBy.value === 'time') {
          // 按创建时间排序:仅重排分组卡(固定在笔记卡前面),不动笔记顺序
          const ordered = [...groupCardsVisible.value].sort((a, b) => cmpCard(toGroupItem(a), toGroupItem(b)))
          const ids = ordered.filter((g) => g.id !== d.id).map((g) => g.id)
          const idx = Math.min(dropIndexAt(dropX, dropY), ids.length)
          ids.splice(idx, 0, d.id)
          await applyGroupOrderMerged(null, ids)
          return
        }
        // 空白处松开：按落点调整主页混排顺序（意图落位：服务端重读整层稠密落库）
        await dropBlank(d, dropX, dropY, false)
        return
      }
      if (target.key === d.key) return
      if (target.type === 'task' && d.type === 'task' && d.id !== target.id) {
        await mergeIntoNewGroup(d.id, target.id) // 笔记拖到笔记上 → 合并建组
      } else if (target.type === 'group' && d.type === 'task') {
        await moveIntoGroup(d.id, target.id) // 笔记拖到分组卡上 → 移入分组
      } else if (target.type === 'group' && d.type === 'group' && d.id !== target.id) {
        await moveGroupCard(d.id, target.id) // 分组卡拖到分组卡上 → 挂为它的子分组
      }
      return
    }

    // 组内视图
    if (toBar) {
      if (d.type === 'group') {
        // 子分组卡拖到顶部返回条 → 上移一层：挂到当前打开分组的父层（与它的原父分组同层）
        const to = activeGroup.value?.parentId ?? null
        await moveGroupCard(d.id, to)
        await placeBeforeGroupCard('group', d.id) // 落位到上一层序列中当前分组卡之前
      } else {
        await moveOutOfGroup(d.id) // 笔记拖到顶部返回条 → 移到当前分组的上一层
      }
      return
    }
    // 组内笔记拖到笔记上 → 在当前分组内创建子分组并移入（组内继续分组）；列表视图行上=排序（同上）
    if (d.type === 'task' && target && target.type === 'task' && d.id !== target.id) {
      await mergeIntoNewGroup(d.id, target.id)
      return
    }
    // 组内笔记拖到子分组卡上 → 移入该子分组
    if (d.type === 'task' && target && target.type === 'group') {
      await moveIntoGroup(d.id, target.id)
      return
    }
    // 组内子分组卡拖到另一张子分组卡上 → 挂为它的子分组
    if (d.type === 'group' && target && target.type === 'group' && d.id !== target.id) {
      await moveGroupCard(d.id, target.id)
      return
    }
    // 空白处松开：调整组页混排顺序（子分组卡+组内笔记一张序列，交互与主页一致）
    if (!target) {
      if (sortBy.value === 'time') {
        // 按创建时间：笔记位置固定，仅重排子分组卡（组卡固定排笔记前，与主页一致）
        const ordered = subGroupCards.value
        const ids = ordered.filter((it) => it.key !== d.key).map((it) => it.id)
        const idx = Math.min(dropIndexAt(dropX, dropY), ids.length)
        ids.splice(idx, 0, d.id)
        await applyGroupOrderMerged(activeGroupId.value, ids)
        return
      }
      // 自定义排序：任意卡（笔记/子分组卡）落到混排序列的对应位置（意图落位）
      await dropBlank(d, dropX, dropY, true)
      return
    }
    if (d.type === 'group') return // 分组卡拖到笔记卡上等其他落点视为取消
  }

  /** 让位式排序插入位（列表/图文）：拖动中实时计算的 ghost 位置 */
  const dropIdx = ref<number | null>(null)
  /** ghost 占位精确尺寸（拖动起始时源卡 rect）：占位与源卡同尺寸，列表/网格底部高度不因拖动抖动 */
  const dragGhostSize = ref<{ w: number; h: number } | null>(null)
  /** 拖动中分组落点提示（列表/图文卡中部的分组区）：松手会做什么，实时显示 */
  const dragGroupHint = computed(() => {
    if (!draggingKey.value || !dropTargetKey.value) return ''
    const src = activeCards.value.find((c) => c.key === draggingKey.value)
    const t2 = activeCards.value.find((c) => c.key === dropTargetKey.value)
    if (!src || !t2) return ''
    // 名称截断：只保留 10 字，超出省略
    const n = t2.label.length > 10 ? t2.label.slice(0, 10) + '…' : t2.label
    if (src.type === 'task' && t2.type === 'group') return tr('ui.e3af6b17', [n])
    if (src.type === 'task' && t2.type === 'task') return tr('ui.f45ad56f', [n])
    if (src.type === 'group' && t2.type === 'group') return tr('ui.d8f2ebcf', [n])
    return ''
  })

  const dragSeq = computed<(CardItem | null)[]>(() => {
    if (!draggingKey.value || dropIdx.value == null || sortBy.value !== 'custom') return activeCards.value
    const src = activeCards.value.find((c) => c.key === draggingKey.value)
    if (!src) return activeCards.value
    const seq: (CardItem | null)[] = activeCards.value.filter((c) => c.key !== draggingKey.value)
    const idx = Math.max(0, Math.min(dropIdx.value, seq.length))
    seq.splice(idx, 0, null)
    // 触摸流保命：被拖卡以隐藏形态留在序列尾，keyed 复用不卸载，触摸流全程存活；
    // 视觉由 .drag-src-gone 网格类接管，dropIndexAt 按 key+.dragging 双排除、elementFromPoint 对 display:none 不命中。
    seq.push(src)
    return seq
  })
  /** 让位式拖动进行中（隐藏被拖卡本体用；时间排序/搜索态不隐藏） */
  const dragSrcGone = computed(() => !!draggingKey.value && !searching.value && sortBy.value === 'custom')

  /** 计算落点对应的插入位置（列表行高中点判定；网格卡上缘外 6px 或左半=前） */
  function dropIndexAt(cx: number, cy: number): number {
    if (!gridEl.value) return 0
    const cards = [...gridEl.value.querySelectorAll<HTMLElement>('.task-card:not(.dragging)')]
      .filter((el) => el.dataset.key !== draggingKey.value && !el.classList.contains('drag-ghost'))
    const isListGrid = !!gridEl.value.classList.contains('is-list')
    for (let i = 0; i < cards.length; i++) {
      const cr = cards[i].getBoundingClientRect()
      if (isListGrid) {
        if (cy < cr.top + cr.height / 2) return i
        continue
      }
      if (cy < cr.top - 6) return i
      if (cy <= cr.bottom + 6 && cx < cr.left + cr.width / 2) return i
    }
    return cards.length
  }

  async function mergeIntoNewGroup(taskA: number, taskB: number) {
    // #54（默认关）：开=松手弹命名面板；取消=不建组（与批量分组同口径「先命名后创建」）
    let name = autoGroupName()
    if (opt.o.dragGroupPrompt !== false && uiPrefs.dragGroupPrompt) {
      try {
        const r = await ElMessageBox.prompt('', tr('ui.33ff421e'), {
          inputValue: '',
          inputPlaceholder: tr('ui.79931fdb', [name]),
          inputValidator: () => true, // 允许留空（留空=用自动名）
          confirmButtonText: tr('ui.5a1c97cb'),
          cancelButtonText: tr('ui.f2dd4d01'),
        })
        const typed = String(r.value ?? '').trim()
        if (typed) name = typed
      } catch {
        return // 取消/关闭 = 不建组，两卡原位不动
      }
    }
    try {
      // 主页拖拽建顶级组；组内拖拽在当前分组下建子分组
      await createGroup(name, [taskA, taskB], activeGroupId.value, opt.o.boardScope)
      ElMessage.success(activeGroupId.value == null ? tr('ui.61888910', [name]) : tr('ui.6e7bccb4', [name]))
      await opt.refreshBoard()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.b12f1efc'))
    }
  }

  /** 移动分组：toParentId=null 移出到工作台顶层；=某分组 id 则挂为它的子分组 */
  async function moveGroupCard(groupId: number, toParentId: number | null) {
    try {
      const g = groups.value.find((v) => v.id === groupId)
      await moveGroup(groupId, toParentId)
      if (toParentId == null) {
        ElMessage.success(g ? tr('ui.0778f542', [g.name, opt.rootLabel]) : tr('ui.cc9bb1e8', [opt.rootLabel]))
      } else {
        const t = groups.value.find((v) => v.id === toParentId)
        if (activeGroupId.value === groupId) closeGroup() // 分组被移入别的分组后，当前页不再显示它
        ElMessage.success(g && t ? tr('ui.40593331', [g.name, t.name]) : tr('ui.2ce43bcf'))
      }
      await opt.refreshBoard()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.5be933c7'))
    }
  }

  async function moveIntoGroup(taskId: number, groupId: number) {
    try {
      const g = groups.value.find((v) => v.id === groupId)
      await setTaskGroup(taskId, groupId, opt.o.boardScope)
      ElMessage.success(g ? tr('ui.75f8196d', [g.name]) : tr('ui.9d5566ab'))
      await opt.refreshBoard()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.5be933c7'))
    }
  }

  function buildLayer(parent: number | null): CardItem[] {
    const items: CardItem[] = groups.value.filter((g) => (g.parentId ?? null) === parent).map(toGroupItem)
    for (const t of tasks.value) {
      if ((t.groupId ?? null) === parent) {
        items.push({ key: `t${t.id}`, type: 'task', id: t.id, boardOrder: t.boardOrder, label: t.title || tr('ui.02683881'), task: t })
      }
    }
    return items.sort(cmpCard)
  }

  /** 拖出分组后的落位：把该项插入上一层序列中「当前分组卡」之前。 */
  async function placeBeforeGroupCard(type: 'task' | 'group', id: number) {
    const fromGroupId = activeGroupId.value
    if (fromGroupId == null) return
    const parent = groups.value.find((g) => g.id === fromGroupId)?.parentId ?? null
    const items: CardItem[] = opt.o.fullSequence ? opt.o.fullSequence(parent) : buildLayer(parent)
    const item: CardItem =
      type === 'group'
        ? { key: `g${id}`, type: 'group', id, boardOrder: null, label: '' }
        : { key: `t${id}`, type: 'task', id, boardOrder: null, label: '' }
    const seq = items.filter((it) => it.key !== item.key) // 拖出项已在上一层集合里（刚移入），先去重
    const xi = seq.findIndex((it) => it.key === `g${fromGroupId}`)
    if (sortBy.value === 'time') {
      // 按创建时间：笔记位置由 createdAt 决定，仅重排组卡顺序（与主页 time 拖拽同策略）
      const groupIds = seq.filter((it) => it.type === 'group').map((it) => it.id)
      await applyGroupOrderMerged(parent, groupIds)
      return
    }
    await moveCardTo(parent, type, id, xi < 0 ? seq.length : xi, seq)
  }

  /** 笔记拖到顶部返回条 → 移到当前分组的上一层（父分组；顶级分组的上一层是工作台） */
  async function moveOutOfGroup(taskId: number) {
    const parent = activeGroup.value?.parentId ?? null
    try {
      await setTaskGroup(taskId, parent, opt.o.boardScope)
      const t = parent != null ? groups.value.find((v) => v.id === parent) : null
      ElMessage.success(t ? tr('ui.ee59bba2', [t.name]) : tr('ui.cc9bb1e8', [opt.rootLabel]))
      await opt.refreshBoard()
      await placeBeforeGroupCard('task', taskId) // 落位到上一层序列中当前分组卡之前
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.5be933c7'))
    }
  }

  /** 触屏拖动时阻止页面滚动（iOS Safari 必须用非 passive 的 touchmove preventDefault）；长按悬而未决期同样阻止 */
  function onTouchMove(e: TouchEvent) {
    if (drag || pressMenuPending.value) e.preventDefault()
  }

  onBeforeUnmount(() => {
    cancelPress()
    if (drag) {
      clearDragStyle()
      drag = null
    }
    stopAutoScroll()
  })

  return {
    pendingOrder,
    gridEl,
    armedKey,
    armedLabel,
    draggingKey,
    dropTargetKey,
    overGroupBar,
    pressMenuPending,
    dragGhostSize,
    dropIdx,
    dragGroupHint,
    dragSeq,
    dragSrcGone,
    onCardPointerDown,
    isInteractive,
    disarm,
    cancelDrag,
    isDragJustEnded,
    prepareOpenCardMenu,
    isDragFlowActive,
    isDraggingNow,
    onTouchMove,
    moveCardTo,
    applyGroupOrderMerged,
    mergeIntoNewGroup,
    moveGroupCard,
    moveIntoGroup,
    placeBeforeGroupCard,
    moveOutOfGroup,
  }
}

export type TaskDragApi = ReturnType<typeof useTaskDrag>
