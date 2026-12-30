import type { InjectionKey, Ref } from 'vue'
import type { AiBallShared } from './useAiBallLayout'

/** AI 助手同步外壳与异步面板之间的共享注入键（避免大 props/事件透传，保持面板 DOM/行为不变） */
export const AI_OPEN_KEY: InjectionKey<Ref<boolean>> = Symbol('v2n-ai-open')
export const AI_PREVIEW_IMAGE_KEY: InjectionKey<Ref<string | null>> = Symbol('v2n-ai-preview-image')
export const AI_ROOT_EL_KEY: InjectionKey<Ref<HTMLElement | null>> = Symbol('v2n-ai-root-el')
export const AI_BALL_KEY: InjectionKey<AiBallShared> = Symbol('v2n-ai-ball')
export const AI_PANEL_API_KEY: InjectionKey<(api: AiPanelApi) => void> = Symbol('v2n-ai-panel-api')

export const AI_SHORTCUT_ACTIONS = new Set(['aiToggle', 'aiNewChat', 'aiFocusInput', 'aiStop', 'aiHistory'])

/** 异步面板向同步外壳暴露的最小动作集 */
export interface AiPanelApi {
  runShortcut: (action: string) => boolean
  jumpToBottom: () => void
  placePanel: () => void
}