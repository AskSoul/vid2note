import { onScopeDispose, ref, watch, type Ref } from 'vue'
import { t as tr } from '@/i18n'

export type AutoSaveState = 'idle' | 'dirty' | 'saving' | 'saved' | 'error'

export interface AutoSaveOptions {
  /** 加载期等场景禁用自动保存 */
  enabled: () => boolean
  value: Ref<string>
  saved: Ref<string>
  revision: Ref<string | null>
  save: (content: string, baseRevision: string | null) => Promise<{ content: string; revision: string }>
  debounceMs?: number
  onSaved?: (content: string) => void
  onError?: (message: string) => void
}

interface SaverCtx {
  opts: AutoSaveOptions
  state: Ref<AutoSaveState>
  error: Ref<string>
  lastSavedAt: Ref<number | null>
  timer: ReturnType<typeof setTimeout> | null
  inflight: Promise<void> | null
  pending: boolean
}

function clearTimer(ctx: SaverCtx): void {
  if (ctx.timer) clearTimeout(ctx.timer)
  ctx.timer = null
}

function schedule(ctx: SaverCtx, delay = ctx.opts.debounceMs ?? 1000): void {
  clearTimer(ctx)
  ctx.timer = setTimeout(() => void flushSaver(ctx), delay)
}

async function flushSaver(ctx: SaverCtx): Promise<void> {
  clearTimer(ctx)
  if (!ctx.opts.enabled()) return
  if (ctx.inflight) {
    ctx.pending = true
    return ctx.inflight
  }
  if (ctx.opts.value.value === ctx.opts.saved.value) {
    if (ctx.state.value === 'dirty') ctx.state.value = 'saved'
    return
  }
  const content = ctx.opts.value.value
  ctx.state.value = 'saving'
  ctx.error.value = ''
  ctx.inflight = ctx.opts
    .save(content, ctx.opts.revision.value)
    .then((res) => {
      ctx.opts.revision.value = res.revision
      ctx.opts.saved.value = res.content
      ctx.opts.onSaved?.(res.content)
      if (ctx.opts.value.value === res.content) {
        ctx.state.value = 'saved'
        ctx.lastSavedAt.value = Date.now()
        ctx.error.value = ''
      } else {
        ctx.state.value = 'dirty'
        schedule(ctx)
      }
    })
    .catch((e: unknown) => {
      ctx.state.value = 'error'
      ctx.error.value = e instanceof Error ? e.message : tr('ui.02a6dc83')
      ctx.opts.onError?.(ctx.error.value)
    })
    .finally(() => {
      ctx.inflight = null
      if (ctx.pending) {
        ctx.pending = false
        schedule(ctx, 0)
      }
    })
  return ctx.inflight
}

function createSaver(opts: AutoSaveOptions): SaverCtx {
  return {
    opts,
    state: ref<AutoSaveState>('idle'),
    error: ref(''),
    lastSavedAt: ref<number | null>(null),
    timer: null,
    inflight: null,
    pending: false,
  }
}

/**
 * 自动保存状态机：输入防抖、单请求串行、保存期间的新修改排队、页面隐藏/卸载 flush。
 * 保存失败保留本地内容与错误状态，由调用方展示「重试」；不会把失败内容当作已保存。
 */
export function useAutoSave(opts: AutoSaveOptions) {
  const ctx = createSaver(opts)
  const flush = (): Promise<void> => flushSaver(ctx)

  function flushOnHide(): void {
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') void flush()
  }

  function flushOnPageHide(): void {
    void flush()
  }

  watch(opts.value, () => {
    if (!opts.enabled()) return
    if (opts.value.value === opts.saved.value) {
      if (ctx.state.value !== 'saving') ctx.state.value = 'saved'
      return
    }
    ctx.state.value = 'dirty'
    schedule(ctx)
  })

  if (typeof window !== 'undefined') {
    window.addEventListener('pagehide', flushOnPageHide)
    document.addEventListener('visibilitychange', flushOnHide)
  }

  onScopeDispose(() => {
    clearTimer(ctx)
    if (typeof window !== 'undefined') {
      window.removeEventListener('pagehide', flushOnPageHide)
      document.removeEventListener('visibilitychange', flushOnHide)
    }
    if (opts.enabled() && opts.value.value !== opts.saved.value) void flush()
  })

  return { state: ctx.state, error: ctx.error, lastSavedAt: ctx.lastSavedAt, flush, retry: flush }
}
