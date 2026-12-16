import type { Component } from 'vue'

/** 通用右键菜单项（#90，2026-12-15） */
export interface ContextMenuItem {
  key: string
  label: string
  icon?: Component
  checked?: boolean
  disabled?: boolean
  danger?: boolean
  /** 在本题前面画一条分隔线 */
  divider?: boolean
  action: () => void | Promise<void>
}
