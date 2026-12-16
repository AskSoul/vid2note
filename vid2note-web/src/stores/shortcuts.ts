import { reactive, watch } from 'vue'

/**
 * 播放器快捷键（2026-11-04，设置→快捷键）：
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
  group: '播放控制' | '学习模式' | '句子功能' | '字幕与界面'
  /** 默认快捷键（规范化串）；null=默认不绑 */
  defaultKey: string | null
}

export const SHORTCUT_DEFS: ShortcutDef[] = [
  // 播放控制
  { id: 'playPause', label: '播放 / 暂停', group: '播放控制', defaultKey: 'Space' },
  { id: 'seekBack', label: '快退 5 秒', group: '播放控制', defaultKey: 'ArrowLeft' },
  { id: 'seekForward', label: '快进 5 秒', group: '播放控制', defaultKey: 'ArrowRight' },
  { id: 'fullscreen', label: '系统全屏', group: '播放控制', defaultKey: 'F' },
  { id: 'speedCycle', label: '循环切换倍速', desc: '2x → 1.5x → 1.25x → 1x → 0.75x → 0.5x 循环', group: '播放控制', defaultKey: null },
  { id: 'muteToggle', label: '静音 / 取消静音', group: '播放控制', defaultKey: null },
  { id: 'pipToggle', label: '画中画小窗', group: '播放控制', defaultKey: null },
  // 学习模式（仅在播放器学习模式开启时生效）
  { id: 'sentPrev', label: '上一句', desc: '学习模式开启时生效（原默认键 A）', group: '学习模式', defaultKey: null },
  { id: 'sentNext', label: '下一句', desc: '学习模式开启时生效（原默认键 D）', group: '学习模式', defaultKey: null },
  { id: 'repeatOne', label: '单句复读开 / 关', desc: '学习模式开启时生效', group: '学习模式', defaultKey: 'Q' },
  { id: 'repeatAb', label: 'AB 复读开 / 关', desc: '学习模式开启时生效', group: '学习模式', defaultKey: 'E' },
  { id: 'mask', label: '遮挡板开 / 关', desc: '学习模式开启时生效', group: '学习模式', defaultKey: 'S' },
  // 句子功能（作用于当前播放到的句子）
  { id: 'favCurrent', label: '收藏当前句', desc: '再按一次取消收藏', group: '句子功能', defaultKey: null },
  { id: 'noteCurrent', label: '打开当前句笔记', group: '句子功能', defaultKey: null },
  { id: 'explainCurrent', label: 'AI 讲解当前句', group: '句子功能', defaultKey: null },
  // 字幕与界面
  { id: 'subToggle', label: '字幕显示开 / 关', desc: '关闭前记住主字幕语言，再次按恢复', group: '字幕与界面', defaultKey: null },
  { id: 'dualToggle', label: '双语字幕开 / 关', group: '字幕与界面', defaultKey: null },
  { id: 'autoscrollToggle', label: '自动滚动开 / 关', desc: '播放时文稿跟随滚动到当前句', group: '字幕与界面', defaultKey: null },
  { id: 'wideMode', label: '宽屏模式开 / 关', group: '字幕与界面', defaultKey: null },
]

const DEF_MAP = new Map(SHORTCUT_DEFS.map((d) => [d.id, d]))

/** 按键显示名（绑定串 → 界面文案） */
const KEY_LABELS: Record<string, string> = {
  Space: '空格',
  ArrowLeft: '←',
  ArrowRight: '→',
  ArrowUp: '↑',
  ArrowDown: '↓',
  Enter: '回车',
  Backspace: '退格',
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

/** 绑定串 → 显示文案（'Space'→空格、'Shift+ArrowLeft'→Shift+←、'KeyJ' 类已存为字母不需要转） */
export function bindingLabel(key: string | null): string {
  if (!key) return '未设置'
  return key
    .split('+')
    .map((p) => KEY_LABELS[p] ?? p)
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
    for (const d of SHORTCUT_DEFS) {
      const v = obj[d.id]
      if (v === null || typeof v === 'string') out[d.id] = v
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
    for (const d of SHORTCUT_DEFS) {
      if (d.id !== id && bindingOf(d.id) === key) shortcuts.custom[d.id] = null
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
  for (const d of SHORTCUT_DEFS) {
    if (bindingOf(d.id) === key) return d.id
  }
  return null
}

// 记录绑定变化（设置页即时生效，无需刷新播放器——keydown 每次都读 bindingOf）
watch(
  () => shortcuts.custom,
  () => persist(),
  { deep: true },
)
