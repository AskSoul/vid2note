import { Markmap } from 'markmap-view'
import type { MapNode } from '@/api/types'
import { t as tr } from '@/i18n'

/**
 * 导图导出（参考 markmap-cli 的独立重渲染方案）：
 * - 离屏重新渲染一棵全新 SVG，与页面上的缩放/可视状态完全解耦（无需先切到导图页签）；
 * - 去掉 markmap 挂在根 <g> 的 pan/zoom transform，内容布局坐标 == 用户坐标，
 *   viewBox 紧贴内容 bbox，杜绝"内容缩成一团 + 大片空白"；
 * - foreignObject 换成原生 <text>/<tspan>（多数图片查看器/Inkscape 不支持 foreignObject）；
 *   离屏渲染用 CSS 变量注入页面同款字体（300 13px/1.35），换行与基线直接从浏览器
 *   排版结果（Range API）提取，保证导出与页面逐行一致、无行首标点等问题；
 * - PNG 按内容尺寸 3 倍光栅化，上限 10000px 防浏览器画布溢出。
 */

const SVG_NS = 'http://www.w3.org/2000/svg'
const FONT_SIZE = 13
const LINE_HEIGHT_RATIO = 1.35
const BODY_FONT = "-apple-system, 'Segoe UI', Roboto, 'Helvetica Neue', Arial, 'PingFang SC', 'Microsoft YaHei', sans-serif"
/** 与页面 MindmapPane 的覆盖样式保持一致（markmap 默认是 16px/20px，会导致导出布局与页面不符） */
const MARKMAP_FONT = `300 ${FONT_SIZE}px/${LINE_HEIGHT_RATIO} ${BODY_FONT}`

/** markmap 要求 children 必为数组；后端 NON_EMPTY 序列化可能省略该字段 */
interface PureNode {
  content: string
  children: PureNode[]
}

function adapt(tree: MapNode): PureNode {
  return { content: tree.content, children: (tree.children ?? []).map(adapt) }
}

interface ExtractedLine {
  text: string
  /** 行顶的相对坐标（相对 foreignObject 左上角） */
  top: number
}

/**
 * 用 Range API 从浏览器排版结果中提取 div 的实际分行与每行位置。
 * 换行完全由浏览器决定（含 CJK 标点禁则），与页面显示逐行一致。
 */
function extractLines(div: Element): ExtractedLine[] {
  const walker = document.createTreeWalker(div, NodeFilter.SHOW_TEXT)
  const lines: ExtractedLine[] = []
  const range = document.createRange()
  let cur: ExtractedLine | null = null
  let node: Text | null
  while ((node = walker.nextNode() as Text | null)) {
    const data = node.data
    for (let i = 0; i < data.length; i++) {
      const ch = data[i]
      if (ch === '\n') {
        cur = null
        continue
      }
      range.setStart(node, i)
      range.setEnd(node, i + 1)
      const rect = range.getBoundingClientRect()
      if (rect.width === 0 && rect.height === 0) continue // 换行处折叠的空白
      const top = rect.top
      if (!cur || Math.abs(top - cur.top) > 2) {
        cur = { text: ch, top }
        lines.push(cur)
      } else {
        cur.text += ch
      }
    }
    node = walker.nextNode() as Text | null
  }
  return lines.map((l) => ({ ...l, text: l.text.trim() })).filter((l) => l.text)
}

/** 把 foreignObject 替换为原生 <text>（多行 tspan），位置与原 fo 一致 */
function convertForeignObjectsToText(svg: SVGSVGElement, textColor: string) {
  const canvas = document.createElement('canvas')
  const ctx = canvas.getContext('2d')

  for (const fo of Array.from(svg.querySelectorAll('foreignObject'))) {
    const div = fo.querySelector('div')
    const parent = fo.parentNode
    if (!parent) continue
    const foX = parseFloat(fo.getAttribute('x') || '0') || 0
    const foY = parseFloat(fo.getAttribute('y') || '0') || 0

    const textEl = document.createElementNS(SVG_NS, 'text')
    textEl.setAttribute('x', String(foX))
    textEl.setAttribute('y', '0')
    textEl.setAttribute('fill', textColor)
    textEl.setAttribute('font-size', String(FONT_SIZE))
    textEl.setAttribute('font-weight', '300')
    textEl.setAttribute('font-family', BODY_FONT)
    textEl.setAttribute('xml:space', 'preserve')

    if (div && ctx) {
      // 用 div 的实际计算字体量取基线度量，保证与排版一致
      const cs = window.getComputedStyle(div)
      ctx.font = cs.font || `${cs.fontWeight} ${cs.fontSize} ${cs.fontFamily}`
      const m = ctx.measureText(tr('ui.a53ca2b4'))
      const ascent = m.fontBoundingBoxAscent || FONT_SIZE
      const descent = m.fontBoundingBoxDescent || FONT_SIZE * 0.25
      const lineHeight = parseFloat(cs.lineHeight) || ascent + descent
      const halfLeading = (lineHeight - (ascent + descent)) / 2

      const foRect = fo.getBoundingClientRect()
      const lines = extractLines(div)
      let prevBaseline: number | null = null
      for (const line of lines) {
        const baseline = foY + (line.top - foRect.top) + halfLeading + ascent
        const tspan = document.createElementNS(SVG_NS, 'tspan')
        tspan.setAttribute('x', String(foX))
        // 首行 dy 为绝对基线；后续为相邻行基线差（不依赖 dominant-baseline，兼容性最好）
        tspan.setAttribute('dy', String(prevBaseline === null ? baseline : baseline - prevBaseline))
        tspan.textContent = line.text
        textEl.appendChild(tspan)
        prevBaseline = baseline
      }
    }
    if (textEl.childNodes.length) parent.replaceChild(textEl, fo)
  }
}

/**
 * 离屏重渲染一棵独立 SVG 并序列化。
 * @returns 含 XML 声明的序列化结果与内容尺寸
 */
async function renderStandalone(tree: MapNode): Promise<{ xml: string; w: number; h: number }> {
  // 主题生效态统一落在 <html>.dark（见 stores/theme.ts apply），utils 不反向依赖 store
  const isDark = document.documentElement.classList.contains('dark')
  const bg = isDark ? '#171a21' : '#ffffff'
  const textColor = isDark ? '#d7dbe4' : '#2c3345'

  // 离屏宿主：有布局（getBBox 可用）但不可见
  const host = document.createElement('div')
  host.style.cssText =
    'position:fixed;left:-99999px;top:0;width:1600px;height:1000px;overflow:hidden;'
  const svg = document.createElementNS(SVG_NS, 'svg')
  svg.setAttribute('width', '1600')
  svg.setAttribute('height', '1000')
  // 与页面同款字体（13px/1.35），让离屏布局与页面显示一致
  svg.style.setProperty('--markmap-font', MARKMAP_FONT)
  host.appendChild(svg)
  document.body.appendChild(host)

  let mm: ReturnType<typeof Markmap.create> | null = null
  try {
    mm = Markmap.create(
      svg,
      {
        initialExpandLevel: -1,
        duration: 0,
        spacingVertical: 6,
        spacingHorizontal: 90,
        maxWidth: 280,
      },
      adapt(tree),
    )
    // 等布局稳定（duration=0 无动画，仅留渲染余量）
    await new Promise((r) => setTimeout(r, 250))

    const rootG = svg.querySelector('g') as SVGGElement | null
    if (!rootG) throw new Error(tr('ui.80f5d4ad'))
    // 关键：去掉 pan/zoom，内容布局坐标即用户坐标，viewBox 才能与内容对齐
    rootG.removeAttribute('transform')

    const bbox = rootG.getBBox()
    if (bbox.width <= 0 || bbox.height <= 0) throw new Error(tr('ui.80f5d4ad'))
    const pad = 20
    const minX = bbox.x - pad
    const minY = bbox.y - pad
    const w = Math.ceil(bbox.width + pad * 2)
    const h = Math.ceil(bbox.height + pad * 2)

    svg.setAttribute('xmlns', SVG_NS)
    svg.setAttribute('viewBox', `${minX} ${minY} ${w} ${h}`)
    svg.setAttribute('width', String(w))
    svg.setAttribute('height', String(h))
    // 注意：不能移除 svg 的内联 style——其中的 --markmap-max-width(280px) 约束着
    // foreignObject 内 div 的换行宽度，移除后 div 会重新排版成单行，文字提取就全错了

    const bgRect = document.createElementNS(SVG_NS, 'rect')
    bgRect.setAttribute('x', String(minX))
    bgRect.setAttribute('y', String(minY))
    bgRect.setAttribute('width', String(w))
    bgRect.setAttribute('height', String(h))
    bgRect.setAttribute('fill', bg)
    svg.insertBefore(bgRect, svg.firstChild)

    convertForeignObjectsToText(svg, textColor)

    // WPS 图片等简易渲染器不执行 <style> 里的 CSS，也不支持 CSS 变量：
    // 把所有依赖 CSS 的样式内联为表现属性，再移除 <style> 和内联 style，
    // 让导出文件完全自包含（此时尚无 foreignObject，移除 style 不影响布局）。
    for (const p of Array.from(svg.querySelectorAll('path'))) {
      if (!p.getAttribute('fill')) p.setAttribute('fill', 'none')
    }
    for (const c of Array.from(svg.querySelectorAll('circle'))) {
      const f = c.getAttribute('fill') || ''
      if (f.includes('var(')) c.setAttribute('fill', '#ffffff')
    }
    svg.querySelector('style')?.remove()
    svg.removeAttribute('style')

    const xml =
      '<?xml version="1.0" encoding="UTF-8"?>\n' + new XMLSerializer().serializeToString(svg)
    return { xml, w, h }
  } finally {
    try {
      mm?.destroy()
    } catch {
      // 忽略
    }
    host.remove()
  }
}

export type MindmapExportKind = 'png' | 'svg'

/** 渲染导图为 Blob（svg 原样；png 按内容 3 倍光栅化，上限 10000px）：单任务下载与批量打包共用 */
export async function renderMindmapBlob(tree: MapNode, kind: MindmapExportKind): Promise<Blob> {
  const { xml, w, h } = await renderStandalone(tree)

  if (kind === 'svg') {
    return new Blob([xml], { type: 'image/svg+xml;charset=utf-8' })
  }

  const scale = Math.min(3, 10000 / Math.max(w, h))
  const canvas = document.createElement('canvas')
  canvas.width = Math.round(w * scale)
  canvas.height = Math.round(h * scale)
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error(tr('ui.d68349a9'))

  const blobUrl = URL.createObjectURL(new Blob([xml], { type: 'image/svg+xml;charset=utf-8' }))
  try {
    const img = new Image()
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve()
      img.onerror = () => reject(new Error(tr('ui.8e6eeb6f')))
      img.src = blobUrl
    })
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
    const png = await new Promise<Blob | null>((r) => canvas.toBlob(r, 'image/png'))
    if (!png) throw new Error(tr('ui.72a9d177'))
    return png
  } finally {
    URL.revokeObjectURL(blobUrl)
  }
}

/** 下载导图：svg 为矢量原样；png 按内容 3 倍光栅化（上限 10000px） */
export async function exportMindmap(
  tree: MapNode,
  kind: MindmapExportKind,
  filename = tr('ui.b5cca2e4'),
): Promise<void> {
  const blob = await renderMindmapBlob(tree, kind)
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = `${filename}.${kind}`
  a.click()
  URL.revokeObjectURL(a.href)
}
