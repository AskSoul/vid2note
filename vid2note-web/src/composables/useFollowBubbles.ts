import { onBeforeUnmount, ref } from 'vue'
import { t as tr } from '@/i18n'

/**
 * 订阅页左下角操作气泡栈（2026-12-06 用户需求，2026-12-26 从 Following.vue 抽出供复用）：
 * 检查/回填/生成等结果统一在左下角堆叠显示，进行中 spinner，完成/失败自动消失。
 */
export interface OpBubble {
  id: number
  text: string
  state: 'running' | 'done' | 'error'
}

export function useFollowBubbles() {
  const opBubbles = ref<OpBubble[]>([])
  let bubbleSeq = 0
  const bubbleTimers = new Map<number, number>()

  function removeBubble(id: number) {
    const t = bubbleTimers.get(id)
    if (t) {
      window.clearTimeout(t)
      bubbleTimers.delete(id)
    }
    opBubbles.value = opBubbles.value.filter((x) => x.id !== id)
  }

  /** 开一个气泡，返回 id（用于后续更新状态） */
  function pushBubble(text: string): number {
    const id = ++bubbleSeq
    opBubbles.value.push({ id, text, state: 'running' })
    return id
  }

  /** 更新气泡文案/状态；state 为 done/error 时安排自动移除 */
  function settleBubble(id: number, text: string, state: 'done' | 'error') {
    const b = opBubbles.value.find((x) => x.id === id)
    if (!b) return
    b.text = text
    b.state = state
    const t = window.setTimeout(() => removeBubble(id), state === 'error' ? 6000 : 3500)
    bubbleTimers.set(id, t)
  }

  function showNewVideosBubble(n: number) {
    if (n <= 0) return
    const bid = pushBubble(tr('follow.8cb3eb37', [n]))
    settleBubble(bid, tr('follow.8cb3eb37', [n]), 'done')
  }

  /** 批量检查结果气泡（#106 手动 force 与自动共用）：新增 > 失败 > 暂无更新 > 冷却内已是最新 */
  function showCheckResult(r: { checked?: number }, added: number, failed: number, firstError: string, manual: boolean) {
    if (added > 0) {
      showNewVideosBubble(added)
    } else if (failed > 0) {
      const msg = tr('follow.e22112a4', [(firstError || tr('follow.b43932e5')).slice(0, 100)])
      settleBubble(pushBubble(msg), msg, 'error')
    } else if ((r.checked || 0) > 0 || manual) {
      const msg = tr('follow.9316ea22')
      settleBubble(pushBubble(msg), msg, 'done')
    } else {
      const msg = tr('follow.6fdd970a')
      settleBubble(pushBubble(msg), msg, 'done')
    }
  }

  onBeforeUnmount(() => {
    for (const t of bubbleTimers.values()) window.clearTimeout(t)
    bubbleTimers.clear()
  })

  return { opBubbles, pushBubble, settleBubble, removeBubble, showNewVideosBubble, showCheckResult }
}
