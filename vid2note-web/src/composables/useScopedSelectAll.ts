/**
 * Ctrl+A 板块级局部全选（2026-11-28 用户需求）：
 * - 光标悬停所在的 [data-select-scope] 板块 = 全选目标（鼠标在文稿区→只全选文稿；在总结区→只全选总结）；
 * - 光标不在任何内容板块（悬停在 UI 上）→ 不产生全页全选（preventDefault，页面 UI 文字本就 user-select:none）；
 * - 焦点在输入控件（input/textarea/contenteditable）→ 不拦截，输入框内原生全选（如总结编辑框）。
 * 仅安装页生效（Player.vue onMounted 安装/onBeforeUnmount 卸载），其他页面行为不变。
 * CSS 侧配套：.v2n-no-select 禁 UI 拖选、[data-select-scope] 恢复内容可选（main.css）。
 */
let lastHoverEl: Element | null = null

function onMouseMove(e: MouseEvent) {
  lastHoverEl = e.target instanceof Element ? e.target : null
}

function onKeyDown(e: KeyboardEvent) {
  if (!(e.ctrlKey || e.metaKey) || e.key.toLowerCase() !== 'a') return
  const ae = document.activeElement as HTMLElement | null
  if (ae && (ae.tagName === 'INPUT' || ae.tagName === 'TEXTAREA' || ae.isContentEditable)) return
  const scope = lastHoverEl?.closest('[data-select-scope]') ?? null
  e.preventDefault()
  if (!scope) return // 光标不在内容板块：不选任何东西
  const sel = window.getSelection()
  if (!sel) return
  sel.removeAllRanges()
  const range = document.createRange()
  range.selectNodeContents(scope)
  sel.addRange(range)
}

/** 安装 Ctrl+A 局部全选（window 捕获阶段），返回卸载函数 */
export function installScopedSelectAll(): () => void {
  window.addEventListener('keydown', onKeyDown, true)
  window.addEventListener('mousemove', onMouseMove, { passive: true })
  return () => {
    window.removeEventListener('keydown', onKeyDown, true)
    window.removeEventListener('mousemove', onMouseMove)
  }
}
