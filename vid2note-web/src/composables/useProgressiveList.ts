import { onBeforeUnmount, ref, watch, type Ref } from 'vue'

/**
 * 大列表渐进渲染：首屏只挂 initial 行，随后按 chunk 分块自动补齐到全量。
 * 把 1700+ 行组件的一次性挂载阻塞（0.5~2s）摊薄成多个 ~30ms 小块，点击交互不再卡顿。
 */
export function useProgressiveList(sourceCount: Ref<number>, chunk = 240, initial = 120) {
  const limit = ref(Math.min(initial, sourceCount.value))
  let timer: number | undefined

  function grow() {
    timer = undefined
    if (limit.value >= sourceCount.value) return
    limit.value = Math.min(sourceCount.value, limit.value + chunk)
    if (limit.value < sourceCount.value) {
      timer = window.setTimeout(grow, 120)
    }
  }

  function reset() {
    window.clearTimeout(timer)
    timer = undefined
    limit.value = Math.min(initial, sourceCount.value)
    if (limit.value < sourceCount.value) {
      timer = window.setTimeout(grow, 150)
    }
  }

  watch(sourceCount, reset, { immediate: true })
  onBeforeUnmount(() => window.clearTimeout(timer))

  return { limit }
}
