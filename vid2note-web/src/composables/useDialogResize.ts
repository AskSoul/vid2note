import { ref, type ComponentPublicInstance } from 'vue'
import { uiPrefs } from '@/stores/uiPrefs'

/**
 * 弹窗拖边缘/四角调整宽高（#22②，2026-11-17，像桌面软件窗口）。
 * 与 DialogMaxBtn 全屏态互斥：进入全屏 clear()（全屏优先），还原窗口态 apply()（记忆开关开=回记忆尺寸）。
 * 持久化口径（已拍板）：设置→常规「记住手动调整的窗口大小」（uiPrefs.dialogResizeRemember）**默认关**=
 * 调整仅当次打开生效不落盘；开=按弹窗 id 记忆各自宽高（localStorage v2n_dlg_sz_<id>）。
 * 用法（每个弹窗 ~4 行接线）：
 *   const rz = useDialogResize('sent-note')
 *   const dlgEl = ref()
 *   <el-dialog ref="dlgEl" ...> <DialogResizeHandles @start="rz.start" v-if="model && !fullPage" />
 *   watch(model, v => { if (v) nextTick(() => rz.attach(dlgEl.value)) })  // 打开时挂载+应用记忆尺寸
 *   DialogMaxBtn toggle: fullPage ? rz.clear() : rz.apply()
 * 实现：直接改 .el-dialog 根元素内联宽高（EP width 走 --el-dialog-width 变量+样式表 width 声明，
 * 内联覆盖安全；Vue 对静态 width prop 不会重打补丁）； sized 类走全局 CSS（main.css）让正文撑满。
 */
export function useDialogResize(id: string, opts: { minW?: number; minH?: number } = {}) {
  const minW = opts.minW ?? 320
  const minH = opts.minH ?? 220
  /** 拖动中（handles 高亮用） */
  const resizing = ref(false)
  let el: HTMLElement | null = null
  /** el-dialog 组件实例：EP 内容惰性挂载（过渡期 dialogContentRef 才就绪），attach 可能拿不到 → start 时惰性重取 */
  let comp: ComponentPublicInstance | null = null

  function storageKey() {
    return 'v2n_dlg_sz_' + id
  }

  function resolveEl(c: ComponentPublicInstance | null): HTMLElement | null {
    const content = (c as unknown as { dialogContentRef?: { $el?: HTMLElement } } | null)?.dialogContentRef
    return content?.$el ?? null
  }

  /** 从 el-dialog 组件实例取 .el-dialog 根元素（EP expose dialogContentRef.$el） */
  function attach(c: ComponentPublicInstance | null) {
    comp = c
    el = resolveEl(c)
    apply()
  }

  /** 应用记忆尺寸（记忆开关关=空操作） */
  function apply() {
    if (!el || !uiPrefs.dialogResizeRemember) return
    try {
      const raw = localStorage.getItem(storageKey())
      if (!raw) return
      const { w, h } = JSON.parse(raw) as { w: number; h: number }
      if (w >= minW && h >= minH) set(w, h)
    } catch {
      /* 记忆损坏忽略，按默认尺寸 */
    }
  }

  function set(w: number, h: number) {
    if (!el) return
    el.style.width = w + 'px'
    el.style.height = h + 'px'
    el.classList.add('v2n-dlg-sized')
  }

  /** 清自定尺寸（回默认尺寸；全屏进入/弹窗重开时调） */
  function clear() {
    if (!el) return
    el.style.width = ''
    el.style.height = ''
    el.classList.remove('v2n-dlg-sized')
  }

  /** 拖动手势入口（DialogResizeHandles 8 方位 pointerdown） */
  function start(zone: string, ev: PointerEvent) {
    if (!el && comp) el = resolveEl(comp) // EP 弹窗内容惰性挂载：attach 期未就绪则拖动首拍补取
    if (!el) return
    ev.preventDefault()
    const rect = el.getBoundingClientRect()
    const sx = ev.clientX
    const sy = ev.clientY
    const sw = rect.width
    const sh = rect.height
    const dirE = zone.includes('e')
    const dirW = zone.includes('w')
    const dirS = zone.includes('s')
    const dirN = zone.includes('n')
    resizing.value = true
    let moved = false
    const move = (m: PointerEvent) => {
      // 上/左锚定口径：宽高变化后弹窗水平自动居中、顶边距不变（不搬 top/left，避免 margin 手术）
      let w = sw + (dirE ? m.clientX - sx : dirW ? sx - m.clientX : 0)
      let h = sh + (dirS ? m.clientY - sy : dirN ? sy - m.clientY : 0)
      w = Math.min(Math.max(w, minW), window.innerWidth - 16)
      // 真全屏 Teleport 场景同样以视口兜底：底缘不出视口（top 锚定+底缘留 8px）
      h = Math.min(Math.max(h, minH), Math.max(minH, window.innerHeight - rect.top - 8))
      set(w, h)
      moved = true
    }
    const up = () => {
      window.removeEventListener('pointermove', move)
      window.removeEventListener('pointerup', up)
      window.removeEventListener('pointercancel', up)
      resizing.value = false
      // 「记住手动调整的窗口大小」开=按弹窗 id 落盘；关=不记录（每次按默认尺寸开，拍板口径）
      if (moved && uiPrefs.dialogResizeRemember && el) {
        try {
          localStorage.setItem(storageKey(), JSON.stringify({ w: el.offsetWidth, h: el.offsetHeight }))
        } catch {
          /* ignore */
        }
      }
    }
    window.addEventListener('pointermove', move)
    window.addEventListener('pointerup', up)
    window.addEventListener('pointercancel', up)
  }

  return { attach, apply, clear, start, resizing }
}
