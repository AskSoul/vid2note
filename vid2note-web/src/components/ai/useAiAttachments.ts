import { computed, ref, type ComputedRef, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { AiChatConfig } from '@/api/aiChat'
import type { PendAttach } from './types'
import { t as tr } from '@/i18n'

export interface AiAttachmentsCtx {
  visionOffReason: ComputedRef<string>
  chatCfg: Ref<AiChatConfig | null>
  closeSheet: () => void
}

export function useAiAttachments(ctx: AiAttachmentsCtx) {
  const MAX_ATTACH = 8
  /** 2026-12-05 用户反馈「上传一个文件就用光」：原 8000 字对齐的是后端**非豁免**用户单条上限，
   *  过窄（一张 PDF 就是两三万字符）。参考主流 AI 助手（Claude 单文件即 200k 上下文、GPT 128k），
   *  这里放宽到后端**豁免档**的单条上限 32000 字符，仍留足余量给对话历史与页面上下文。 */
  const ATTACH_TEXT_BUDGET = 32000
  /** 单文档抽取上限（原 20000 → 放宽到 30000，与总预算 32000 匹配） */
  const ATTACH_ONE_FILE_CAP = 30000
  const pendingAttaches = ref<PendAttach[]>([])
  const attachInput = ref<HTMLInputElement | null>(null)

  const pendingTextChars = computed(() =>
    pendingAttaches.value.reduce((n, a) => n + (a.kind === 'doc' ? a.chars || 0 : 0), 0),
  )

  /** 附件选择器（2026-12-21：「+」面板拆成图片 / 文档两个快捷入口；默认仍可全选） */
  const attachAccept = ref('image/*,.txt,.md,.pdf,.docx')
  function pickAttach(mode: 'all' | 'image' | 'doc' = 'all') {
    if (mode === 'image' && ctx.visionOffReason.value) {
      ElMessage.warning(ctx.visionOffReason.value)
      return
    }
    attachAccept.value =
      mode === 'image' ? 'image/*' : mode === 'doc' ? '.txt,.md,.pdf,.docx' : 'image/*,.txt,.md,.pdf,.docx'
    ctx.closeSheet()
    attachInput.value?.click()
  }

  /** 本地压缩：最长边 1600px / JPEG q0.85 → dataURL（内存直传，不落盘） */
  async function compressImage(file: File): Promise<string> {
    const dataUrl = await new Promise<string>((resolve, reject) => {
      const fr = new FileReader()
      fr.onload = () => resolve(String(fr.result))
      fr.onerror = () => reject(new Error(tr('ai.45f9a843')))
      fr.readAsDataURL(file)
    })
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const im = new Image()
      im.onload = () => resolve(im)
      im.onerror = () => reject(new Error(tr('ai.fcaeac10')))
      im.src = dataUrl
    })
    const max = 1600
    const scale = Math.min(1, max / Math.max(img.width, img.height))
    const w = Math.max(1, Math.round(img.width * scale))
    const h = Math.max(1, Math.round(img.height * scale))
    const canvas = document.createElement('canvas')
    canvas.width = w
    canvas.height = h
    canvas.getContext('2d')!.drawImage(img, 0, 0, w, h)
    return canvas.toDataURL('image/jpeg', 0.85)
  }

  /**
   * ★2026-12-08 #8①：把 PDF 逐页渲染成 JPEG dataURL（扫描版 PDF → 视觉模型可读的图片）。
   * - 只取前 PDF_IMG_MAX_PAGES 页（受单条消息 ≤8 附件与请求体 ≤16MB 双重约束）
   * - 目标宽度 1400px：扫描页文字在 1400px/JPEG q0.82 下足够 OCR，且单页约 150~400KB
   * - 用 pdfjs 的 viewport 渲染到 canvas → toDataURL（不依赖 DOM 挂载，屏幕外也能画）
   */
  const PDF_IMG_MAX_PAGES = 6
  const PDF_IMG_WIDTH = 1400
  async function renderPdfToImages(
    doc: Awaited<ReturnType<typeof import('pdfjs-dist')['getDocument']>['promise']>,
  ): Promise<string[]> {
    const out: string[] = []
    const total = Math.min(doc.numPages, PDF_IMG_MAX_PAGES)
    for (let p = 1; p <= total; p++) {
      try {
        const page = await doc.getPage(p)
        // 先按 1 倍拿到原始宽度，再算出「目标宽度」对应的缩放比
        const base = page.getViewport({ scale: 1 })
        const scale = Math.min(2, PDF_IMG_WIDTH / base.width)
        const viewport = page.getViewport({ scale })
        const canvas = document.createElement('canvas')
        canvas.width = Math.max(1, Math.round(viewport.width))
        canvas.height = Math.max(1, Math.round(viewport.height))
        const c = canvas.getContext('2d')
        if (!c) continue
        // 白底：PDF 页面本身透明，直接转 JPEG 会变黑
        c.fillStyle = '#fff'
        c.fillRect(0, 0, canvas.width, canvas.height)
        // pdfjs 5.x RenderParameters：新版本要求 canvas 字段与 canvasContext 同给
        await page.render({ canvas, canvasContext: c, viewport } as Parameters<typeof page.render>[0]).promise
        out.push(canvas.toDataURL('image/jpeg', 0.82))
      } catch {
        // 单页失败跳过（加密页/字体缺失），其余页仍可用
      }
    }
    return out
  }

  /** 加入附件（统一上限/预算/vision 校验；返回是否加入） */
  function addAttach(a: PendAttach): boolean {
    if (a.kind === 'image' && ctx.visionOffReason.value) {
      ElMessage.warning(ctx.visionOffReason.value)
      return false
    }
    if (pendingAttaches.value.length >= MAX_ATTACH) {
      ElMessage.info(tr('ai.9963f18f', [MAX_ATTACH]))
      return false
    }
    if (a.kind === 'doc') {
      const next = pendingTextChars.value + (a.chars || 0)
      if (next > ATTACH_TEXT_BUDGET) {
        ElMessage.warning(
          tr('ai.11fe564c', [ATTACH_TEXT_BUDGET, next]),
        )
        return false
      }
    }
    pendingAttaches.value.push(a)
    return true
  }

  /** 一个入口同时接图片与文档；按 MIME/扩展名分流 */
  function onAttachChosen(ev: Event) {
    const files = (ev.target as HTMLInputElement).files
    if (!files?.length) return
    void (async () => {
      try {
        for (const f of Array.from(files)) {
          if (pendingAttaches.value.length >= MAX_ATTACH) {
            ElMessage.info(tr('ai.9963f18f', [MAX_ATTACH]))
            break
          }
          if (f.type.startsWith('image/')) {
            addAttach({ kind: 'image', name: f.name, dataUrl: await compressImage(f) })
          } else {
            const r = await extractFile(f)
            if (r.warning) ElMessage.warning(r.warning)
            if (r.images?.length) {
              // ★2026-12-08 #8① 扫描版 PDF：抽不出文字 → 已渲染成页面图片，按图片附件逐个加入
              let added = 0
              for (let i = 0; i < r.images.length; i++) {
                if (!addAttach({ kind: 'image', name: tr('ai.c9576bcc', [r.name, i + 1]), dataUrl: r.images[i] })) break
                added++
              }
              if (added) {
                ElMessage.success(tr('ai.a954e22a', [added]))
              }
            } else {
              addAttach({ kind: 'doc', name: r.name, text: r.text, chars: r.chars })
            }
          }
        }
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : tr('ai.82068fea'))
      } finally {
        if (attachInput.value) attachInput.value.value = ''
      }
    })()
  }

  /** #57 粘贴图片：只有剪贴板里确实含图片时才拦截默认行为（纯文本粘贴不受影响） */
  function onPaste(ev: ClipboardEvent) {
    const items = ev.clipboardData?.items
    if (!items?.length) return
    const imgs: File[] = []
    for (const it of Array.from(items)) {
      if (it.kind === 'file' && it.type.startsWith('image/')) {
        const f = it.getAsFile()
        if (f) imgs.push(f)
      }
    }
    if (!imgs.length) return
    ev.preventDefault()
    if (ctx.visionOffReason.value) {
      ElMessage.warning(ctx.visionOffReason.value)
      return
    }
    void (async () => {
      for (const f of imgs) {
        if (pendingAttaches.value.length >= MAX_ATTACH) {
          ElMessage.info(tr('ai.9963f18f', [MAX_ATTACH]))
          break
        }
        try {
          addAttach({ kind: 'image', name: f.name || tr('ai.b4a650d9'), dataUrl: await compressImage(f) })
        } catch (e) {
          ElMessage.error(e instanceof Error ? e.message : tr('ai.cc49fffe'))
        }
      }
    })()
  }

  /**
   * 附件抽取：txt/md 直读；PDF=pdfjs-dist（懒加载）；docx=mammoth（懒加载）；单文件 20k 字符封顶。
   *
   * ★2026-12-08 #8① 视觉型 PDF：扫描版 PDF 抽不出文字时**不再只是提示「请改截图」**，
   * 而是逐页渲染成图片交给视觉模型（vision 支持的卡才走这条路，否则仍给提示）。
   * 返回的 images 由调用方按 vision 能力决定是否采用——抽不出文字又无视觉能力时，
   * 把 warning 上抛给用户（行为与改造前一致，不会静默丢内容）。
   */
  async function extractFile(
    file: File,
  ): Promise<{ name: string; text: string; chars: number; warning?: string; images?: string[] }> {
    const ext = (file.name.split('.').pop() || '').toLowerCase()
    const cap = (t: string) => {
      const clipped = t.length > 20000 ? t.slice(0, 20000) + tr('ai.f7382aa8') : t
      return { name: file.name, text: clipped, chars: clipped.length }
    }
    if (ext === 'txt' || ext === 'md') {
      return cap(await file.text())
    }
    if (ext === 'pdf') {
      const pdfjs = await import('pdfjs-dist')
      pdfjs.GlobalWorkerOptions.workerSrc = new URL('pdfjs-dist/build/pdf.worker.min.mjs', import.meta.url).href
      const doc = await pdfjs.getDocument({ data: await file.arrayBuffer() }).promise
      let text = ''
      for (let p = 1; p <= doc.numPages && text.length < ATTACH_ONE_FILE_CAP + 1000; p++) {
        const page = await doc.getPage(p)
        const tc = await page.getTextContent()
        text += tc.items.map((i) => ('str' in i ? i.str : '')).join(' ') + '\n'
      }
      if (text.replace(/\s/g, '').length >= 20) {
        return cap(text)
      }
      // ★2026-12-08 #8①：扫描版（抽不出文字）→ 逐页渲染成图片，交给视觉模型
      if (!ctx.chatCfg.value?.visionSupported) {
        // 没有视觉能力：保持旧行为，明确告知不能处理（不静默丢内容）
        return {
          ...cap(text),
          warning: tr('ai.63bb4340'),
        }
      }
      const imgs = await renderPdfToImages(doc)
      if (!imgs.length) {
        return { ...cap(text), warning: tr('ai.292e8688') }
      }
      return {
        name: file.name,
        text: tr('ai.d1d90b38', [imgs.length]),
        chars: 0, // 图片不占文本预算（走图片通道，有独立护栏）
        images: imgs,
        warning:
          imgs.length < doc.numPages ? tr('ai.2f60f701', [imgs.length, doc.numPages]) : undefined,
      }
    }
    if (ext === 'docx') {
      const mammoth = await import('mammoth')
      const { value } = await mammoth.extractRawText({ arrayBuffer: await file.arrayBuffer() })
      return cap(value)
    }
    throw new Error(tr('ai.97f455a3'))
  }

  function removeAttach(i: number) {
    pendingAttaches.value.splice(i, 1)
  }

  return {
    MAX_ATTACH,
    pendingAttaches,
    attachInput,
    attachAccept,
    pickAttach,
    onAttachChosen,
    onPaste,
    removeAttach,
  }
}
