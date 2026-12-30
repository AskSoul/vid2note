import { ref, type Ref } from 'vue'
import type { FollowSub } from '@/api/follow'
import { movePinnedWithin } from '@/utils/follow'

export interface FollowDragOptions {
  subs: Ref<FollowSub[]>
  persistOrder: () => Promise<void>
}

/** 订阅页频道拖拽排序（2026-12-27 从 Following.vue 抽出；置顶区/普通区各自独立拖动，互不跨越）。 */
export function useFollowDrag(opts: FollowDragOptions) {
  const dragId = ref<number | null>(null)
  const dropTargetId = ref<number | null>(null)

  function onDragStart(s: FollowSub): void {
    dragId.value = s.id
  }

  function onDragOver(s: FollowSub, e: DragEvent): void {
    if (dragId.value == null || dragId.value === s.id) return
    const from = opts.subs.value.find((x) => x.id === dragId.value)
    if (!from) return
    // 只在同区（同为置顶或同为普通）之间允许放置
    if ((from.pinned === 1) !== (s.pinned === 1)) return
    e.preventDefault()
    dropTargetId.value = s.id
  }

  async function onDrop(s: FollowSub): Promise<void> {
    const fromId = dragId.value
    dragId.value = null
    dropTargetId.value = null
    if (fromId == null || fromId === s.id) return
    const list = opts.subs.value.filter((x) => (x.pinned === 1) === (s.pinned === 1))
    const next = movePinnedWithin(list, fromId, s.id)
    if (!next) return
    opts.subs.value = next
    await opts.persistOrder()
  }

  function onDragEnd(): void {
    dragId.value = null
    dropTargetId.value = null
  }

  return { dragId, dropTargetId, onDragStart, onDragOver, onDrop, onDragEnd }
}
