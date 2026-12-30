import { reactive, watch } from 'vue'
import { t as tr } from '@/i18n'

/**
 * 快捷键注册表（2026-11-04，设置→快捷键；2026-12-18 增 AI 助手分组）：
 * - 动作注册表 SHORTCUT_DEFS：id/名称/分组/默认键（defaultKey=null=未设默认，用户可在设置里录制）；
 * - 自定义绑定持久化 localStorage v2n-shortcuts-v1（仅覆盖与默认不同的项，恢复默认=删除覆盖）；
 * - 按键规范化 eventBinding()：Ctrl/Alt/Shift/Meta 修饰 + 主键（字母/数字取 e.code 保布局稳定，
 *   其余取 e.key）；Player.onKeydown 每次按键算出绑定串 → actionForBinding 反查动作分发；
 * - Esc 不进注册表（取消语义固定：退全屏/宽屏/选句模式）；编辑器内 Ctrl+Enter 等输入框场景固定。
 */

export interface ShortcutDef {
  id: string
  label: string
  desc?: string
  group: string
  /** 默认快捷键（规范化串）；null=默认不绑 */
  defaultKey: string | null
}

export function shortcutDefs(): ShortcutDef[] {
  return [
    // 播放控制
    { id: 'playPause', label: tr('ui.fbd6d25b'), group: tr('ui.19c44f12'), defaultKey: 'Space' },
    { id: 'seekBack', label: tr('ui.7e4cb333'), group: tr('ui.19c44f12'), defaultKey: 'ArrowLeft' },
    { id: 'seekForward', label: tr('ui.e6dd23a8'), group: tr('ui.19c44f12'), defaultKey: 'ArrowRight' },
    { id: 'fullscreen', label: tr('ui.5e0cff2f'), group: tr('ui.19c44f12'), defaultKey: 'F' },
    { id: 'speedCycle', label: tr('ui.c0f1deaa'), desc: tr('ui.0032c86f'), group: tr('ui.19c44f12'), defaultKey: null },
    { id: 'muteToggle', label: tr('ui.72f15cc8'), group: tr('ui.19c44f12'), defaultKey: null },
    { id: 'pipToggle', label: tr('ui.b21abc07'), group: tr('ui.19c44f12'), defaultKey: null },
    // 学习模式（仅在播放器学习模式开启时生效）
    { id: 'sentPrev', label: tr('ui.2a92e2dc'), desc: tr('ui.fe8e11a1'), group: tr('ui.328f40fe'), defaultKey: null },
    { id: 'sentNext', label: tr('ui.3ba7ba8f'), desc: tr('ui.769ae4bc'), group: tr('ui.328f40fe'), defaultKey: null },
    { id: 'repeatOne', label: tr('ui.eae0264d'), desc: tr('ui.0c1468a0'), group: tr('ui.328f40fe'), defaultKey: 'Q' },
    { id: 'repeatAb', label: tr('ui.adbdc922'), desc: tr('ui.0c1468a0'), group: tr('ui.328f40fe'), defaultKey: 'E' },
    { id: 'mask', label: tr('ui.a0f6e590'), desc: tr('ui.0c1468a0'), group: tr('ui.328f40fe'), defaultKey: 'S' },
    // 句子功能（作用于当前播放到的句子）
    { id: 'favCurrent', label: tr('ui.99224816'), desc: tr('ui.d4f6c937'), group: tr('ui.b3dee679'), defaultKey: null },
    { id: 'noteCurrent', label: tr('ui.afeb7071'), group: tr('ui.b3dee679'), defaultKey: null },
    { id: 'explainCurrent', label: tr('ui.c6aab134'), group: tr('ui.b3dee679'), defaultKey: null },
    // 字幕与界面
    { id: 'subToggle', label: tr('ui.8fc17fe6'), desc: tr('ui.c51f47d8'), group: tr('ui.fd9bc14b'), defaultKey: null },
    { id: 'dualToggle', label: tr('ui.c03c1ccd'), group: tr('ui.fd9bc14b'), defaultKey: null },
    { id: 'autoscrollToggle', label: tr('ui.987a120c'), desc: tr('ui.b155855c'), group: tr('ui.fd9bc14b'), defaultKey: null },
    { id: 'wideMode', label: tr('ui.03c6b2be'), group: tr('ui.fd9bc14b'), defaultKey: null },
    // AI 助手（2026-12-18 用户需求：全局与面板操作快捷键；仅 AiAssistant 分发，Player 对未知动作放行）
    { id: 'aiToggle', label: tr('ui.89637b9b'), desc: tr('ui.602c31f9'), group: tr('ui.b0b89983'), defaultKey: 'Alt+Shift+A' },
    { id: 'aiNewChat', label: tr('ui.5d497131'), desc: tr('ui.8109bb33'), group: tr('ui.b0b89983'), defaultKey: 'Alt+Shift+N' },
    { id: 'aiFocusInput', label: tr('ui.9d50fd79'), desc: tr('ui.b0f5d832'), group: tr('ui.b0b89983'), defaultKey: 'Alt+Shift+I' },
    { id: 'aiStop', label: tr('ui.7bddaa18'), desc: tr('ui.509c5536'), group: tr('ui.b0b89983'), defaultKey: 'Alt+Shift+S' },
    { id: 'aiHistory', label: tr('ui.e2b86ffa'), desc: tr('ui.3cb7a99b'), group: tr('ui.b0b89983'), defaultKey: 'Alt+Shift+H' },
  ]
}

const DEF_IDS: string[] = shortcutDefs().map((d) => d.id)
const DEF_MAP = new Map(shortcutDefs().map((d) => [d.id, d]))

/** 按键显示名（绑定串 → 界面文案） */
function keyLabels(): Record<string, string> {
  return {
    Space: tr('ui.0d762924'),
    ArrowLeft: '←',
    ArrowRight: '→',
    ArrowUp: '↑',
    ArrowDown: '↓',
    Enter: tr('ui.dd8df06d'),
    Backspace: tr('ui.ae6f45e6'),
    Tab: 'Tab',
    Comma: ',',
    Period: '.',
    Slash: '/',
    Semicolon: ';',
    Quote: "'",
    BracketLeft: '[',
    BracketRight: ']',
    Minus: '-',
    Equal: '=',
    Backquote: '`',
  }
}

/** 绑定串 → 显示文案（'Space'→空格、'Shift+ArrowLeft'→Shift+←、'KeyJ' 类已存为字母不需要转） */
export function bindingLabel(key: string | null): string {
  if (!key) return tr('ui.ad3f0a03')
  const labels = keyLabels()
  return key
    .split('+')
    .map((p) => labels[p] ?? p)
    .join(' + ')
}

/** KeyboardEvent → 规范化绑定串（如 'Ctrl+Shift+A'、'Space'、'ArrowLeft'） */
export function eventBinding(e: KeyboardEvent): string {
  const parts: string[] = []
  if (e.ctrlKey) parts.push('Ctrl')
  if (e.altKey) parts.push('Alt')
  if (e.shiftKey) parts.push('Shift')
  if (e.metaKey) parts.push('Meta')
  const code = e.code
  if (code.startsWith('Key') && code.length === 4) parts.push(code.slice(3))
  else if (code.startsWith('Digit') && code.length === 6) parts.push(code.slice(5))
  else if (code === 'Space') parts.push('Space')
  else parts.push(e.key.length === 1 ? e.key.toUpperCase() : e.key)
  return parts.join('+')
}

/** 修饰键单按不作为快捷键（录制时也不收） */
export function isModifierKey(e: KeyboardEvent): boolean {
  return ['Control', 'Alt', 'Shift', 'Meta'].includes(e.key)
}

const LS_KEY = 'v2n-shortcuts-v1'

function loadCustom(): Record<string, string | null> {
  try {
    const raw = localStorage.getItem(LS_KEY)
    if (!raw) return {}
    const obj = JSON.parse(raw) as Record<string, unknown>
    const out: Record<string, string | null> = {}
    for (const d of DEF_IDS) {
      const v = obj[d]
      if (v === null || typeof v === 'string') out[d] = v
    }
    return out
  } catch {
    return {}
  }
}

export const shortcuts = reactive({
  custom: loadCustom(),
})

function persist() {
  try {
    localStorage.setItem(LS_KEY, JSON.stringify(shortcuts.custom))
  } catch {
    /* 隐私模式等写入失败静默（仅本次会话生效） */
  }
}

/** 动作当前生效的快捷键：自定义覆盖优先，否则默认（未注册动作返回 null） */
export function bindingOf(id: string): string | null {
  if (id in shortcuts.custom) return shortcuts.custom[id]
  return DEF_MAP.get(id)?.defaultKey ?? null
}

/** 设置动作快捷键（null=不绑）；同键的其他动作自动让位（置空） */
export function setBinding(id: string, key: string | null) {
  if (!DEF_MAP.has(id)) return
  if (key) {
    for (const did of DEF_IDS) {
      if (did !== id && bindingOf(did) === key) shortcuts.custom[did] = null
    }
  }
  shortcuts.custom[id] = key
  persist()
}

/** 恢复单个动作默认（删除自定义覆盖） */
export function resetBinding(id: string) {
  delete shortcuts.custom[id]
  persist()
}

/** 恢复全部默认 */
export function resetAllBindings() {
  shortcuts.custom = {}
  persist()
}

/** 反查：绑定串 → 动作 id（无则 null） */
export function actionForBinding(key: string): string | null {
  if (!key) return null
  for (const did of DEF_IDS) {
    if (bindingOf(did) === key) return did
  }
  return null
}

// 记录绑定变化（设置页即时生效，无需刷新播放器——keydown 每次都读 bindingOf）
watch(
  () => shortcuts.custom,
  () => persist(),
  { deep: true },
)
