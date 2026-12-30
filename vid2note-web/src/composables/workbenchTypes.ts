import type { TaskVO } from '@/api/types'
import type { NoteSummaryVO } from '@/api/learn'

/** 工作台卡片混排项（笔记卡 / 分组卡统一模型） */
export interface CardItem {
  key: string
  type: 'task' | 'group'
  id: number
  boardOrder: number | null
  label: string
  task?: TaskVO
  /** 笔记首页（scope=notes）卡片携带的摘要行 */
  row?: NoteSummaryVO
}

export type WorkbenchRegenTarget = 'transcript' | 'summary' | 'mindmap'

/** useTaskDrag 可选配置；省略时保持工作台默认行为 */
export interface TaskDragOptions {
  boardScope?: 'notes'
  refreshAfterChange?: () => Promise<unknown>
  interactiveSelector?: string
  ignoreShowGroupsForTouchPress?: boolean
  blockTaskDragInTimeSort?: boolean
  touchLongPressPending?: () => boolean
  isDragAllowed?: () => boolean
  pressMoveRequiresDragAllowed?: boolean
  preventTouchMoveOutsidePending?: boolean
  dragGroupPrompt?: boolean
  rootLayerLabel?: string
  directDrop?: boolean
  fullSequence?: (layerGroupId: number | null) => CardItem[]
  resolveDropIndex?: (layerGroupId: number | null, seqV: CardItem[], dropIdx: number, movedKey: string) => number
}

/** useTaskSelection 可选配置；省略时保持工作台默认行为 */
export interface TaskSelectionOptions {
  boardScope?: 'notes'
  refreshAfterBoardChange?: () => Promise<unknown>
  refreshAfterCategory?: () => Promise<unknown>
  groupNoteCount?: (doomed: Set<number>) => number
  rootTargetLabel?: string
  noteUnit?: string
  noteFailUnit?: string
}
