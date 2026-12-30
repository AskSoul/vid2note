import type { Component } from 'vue'

/** 通用右键菜单项（#90，2026-12-15；2026-12-20 支持图标/子菜单） */
export interface ContextMenuItem {
  key: string
  label: string
  icon?: Component
  checked?: boolean
  disabled?: boolean
  danger?: boolean
  /** 主操作高亮（蓝色，与工作台右键菜单一致） */
  primary?: boolean
  /** 在本题前面画一条分隔线 */
  divider?: boolean
  /** 子菜单项：有 children 时该项作为二级菜单入口（悬停/点击展开），自身不执行 action */
  children?: ContextMenuItem[]
  action?: () => unknown
}
