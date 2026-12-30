import { inject, ref, type InjectionKey, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { t as tr } from '@/i18n'

export type CardListKind = 'prov' | 'tpl'

export interface CardDragCtx {
  lists: { prov: Ref<{ id: number }[]>; tpl: Ref<{ id: number }[]> }
  persist: (kind: CardListKind, ids: number[]) => Promise<void>
  onError: (kind: CardListKind) => Promise<void>
}

/** 卡片拖拽排序（供应商卡片 / 总结模板卡片通用）：把手按下 → 移动 4px 起拖 → 卡片悬浮跟随、占位条实时预览落点 → 松手落库 */
export function useCardDrag(ctx: CardDragCtx) {
  /** 拖动中的卡片（kind + 数组下标），供悬浮样式响应式绑定 */
  const cardDrag = ref<{ kind: CardListKind; index: number } | null>(null)

  function cardsOf(kind: CardListKind) {
    return ctx.lists[kind]
  }

  async function persistCardOrder(kind: CardListKind) {
    const ids = cardsOf(kind).value.map((x) => x.id)
    try {
      await ctx.persist(kind, ids)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.126e91c3'))
      await ctx.onError(kind)
    }
  }

  /** 指针事件拖拽（桌面 + 触屏）：把手按下 → 移动 4px 起拖 → 卡片悬浮跟随、占位条实时预览落点 → 松手落库 */
  function onGrabDown(e: PointerEvent, kind: CardListKind, index: number) {
    if (e.pointerType === 'mouse' && e.button !== 0) return
    e.preventDefault()
    const target = e.currentTarget as HTMLElement | null
    const card = (target?.closest('.prov-card') ?? (e.target as HTMLElement | null)?.closest('.prov-card')) as HTMLElement | null
    if (!card) return
    const startY = e.clientY
    let active = false
    let baseTop = 0
    let placeholder: HTMLElement | null = null

    const restCards = () =>
      Array.from(card.parentElement!.querySelectorAll(':scope > .prov-card'))
        // 内置模板卡片固定在前、不参与拖拽排序，排除出落点计算（否则自定义卡片的落库下标会被算错）
        .filter((c) => c !== card && !c.classList.contains('prov-builtin')) as HTMLElement[]

    const startDrag = () => {
      active = true
      cardDrag.value = { kind, index }
      const rect = card.getBoundingClientRect()
      baseTop = rect.top
      placeholder = document.createElement('div')
      placeholder.className = 'prov-drop-slot'
      placeholder.style.height = `${rect.height}px`
      card.parentElement!.insertBefore(placeholder, card)
      card.style.left = `${rect.left}px`
      card.style.width = `${rect.width}px`
      card.style.top = `${rect.top}px`
    }

    const move = (ev: PointerEvent) => {
      if (!active) {
        if (Math.abs(ev.clientY - startY) < 4) return
        startDrag()
      }
      ev.preventDefault()
      card.style.top = `${baseTop + (ev.clientY - startY)}px`
      // 拖到滚动容器边缘时自动滚动
      const scroller = card.closest('.page-scroll') as HTMLElement | null
      if (scroller) {
        const sr = scroller.getBoundingClientRect()
        if (ev.clientY < sr.top + 56) scroller.scrollTop -= 10
        else if (ev.clientY > sr.bottom - 56) scroller.scrollTop += 10
      }
      // 落点预览：指针越过哪张剩余卡片的中点，占位条就移到它前面（越过最后一张中点则移到末尾）
      const rest = restCards()
      let drop = rest.length
      for (let i = 0; i < rest.length; i++) {
        const r = rest[i].getBoundingClientRect()
        if (ev.clientY < r.top + r.height / 2) {
          drop = i
          break
        }
      }
      const before = rest[drop]
      if (before) {
        if (placeholder!.nextElementSibling !== before) card.parentElement!.insertBefore(placeholder!, before)
      } else if (rest.length && placeholder!.previousElementSibling !== rest[rest.length - 1]) {
        rest[rest.length - 1].after(placeholder!)
      }
    }

    const finish = (commit: boolean) => {
      window.removeEventListener('pointermove', move)
      window.removeEventListener('pointerup', onUp)
      window.removeEventListener('pointercancel', onCancel)
      if (active) {
        // 落库下标 = 占位条之前剩余卡片的张数
        const rest = restCards()
        let toIdx = rest.length
        for (let i = 0; i < rest.length; i++) {
          if (rest[i].compareDocumentPosition(placeholder!) & Node.DOCUMENT_POSITION_PRECEDING) {
            toIdx = i
            break
          }
        }
        card.style.left = card.style.top = card.style.width = ''
        placeholder?.remove()
        placeholder = null
        if (commit && toIdx !== index) {
          // 同一响应式数组，仅按公共字段视图操作以通过联合类型检查
          const arr = cardsOf(kind).value as unknown as { id: number }[]
          const [item] = arr.splice(index, 1)
          arr.splice(toIdx, 0, item)
          void persistCardOrder(kind)
        }
      }
      cardDrag.value = null
    }
    const onUp = () => finish(true)
    const onCancel = () => finish(false)
    window.addEventListener('pointermove', move)
    window.addEventListener('pointerup', onUp)
    window.addEventListener('pointercancel', onCancel)
  }

  return { cardDrag, onGrabDown }
}

export type CardDragApi = ReturnType<typeof useCardDrag>
export const CARD_DRAG_KEY: InjectionKey<CardDragApi> = Symbol('cardDrag')

export function injectCardDrag(): CardDragApi {
  const api = inject(CARD_DRAG_KEY)
  if (!api) throw new Error(tr('ui.536f6f24'))
  return api
}
