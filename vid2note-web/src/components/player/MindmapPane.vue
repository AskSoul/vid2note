<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Markmap } from 'markmap-view'
import { zoomIdentity, type ZoomTransform } from 'd3'
import type { MapNode } from '@/api/types'

/**
 * 思维导图（F7 + 增强）：
 * - markmap-view 本地打包渲染，暗色适配，阶梯式 fit + ResizeObserver/IntersectionObserver 自动重适配；
 * - 全网页（页面内铺满）/ 全屏（系统全屏）查看；
 * - 导出由 utils/mindmapExport.ts 独立离屏重渲染完成，与页面缩放状态解耦。
 */
const props = defineProps<{ tree: MapNode | null }>()

const svgEl = ref<SVGSVGElement>()
const wrapEl = ref<HTMLElement>()
const expanded = ref(false)
/** 本容器是否处于系统全屏（fullscreenchange 驱动）：map-tools 全屏态显示「退出全屏」入口 */
const fullscreen = ref(false)
let mm: ReturnType<typeof Markmap.create> | null = null
let timers: number[] = []
let ro: ResizeObserver | undefined
let io: IntersectionObserver | undefined
let fitTimer: number | undefined
/** 最近一次成功 fit 时容器尺寸；重新显示时尺寸没变就不动视口（保留用户缩放/平移/折叠） */
let lastFitW = 0
let lastFitH = 0

const onWinResize = () => {
  const w = wrapEl.value?.clientWidth ?? 0
  const h = wrapEl.value?.clientHeight ?? 0
  if (Math.abs(w - lastFitW) > 1 || Math.abs(h - lastFitH) > 1) fitSoon()
}

const onFsChange = () => {
  fullscreen.value = document.fullscreenElement === wrapEl.value
}

/** markmap 要求 children 必为数组；后端 NON_EMPTY 序列化可能省略该字段 */
interface PureNode {
  content: string
  children: PureNode[]
}

function adapt(tree: MapNode): PureNode {
  return { content: tree.content, children: (tree.children ?? []).map(adapt) }
}

/** 容器可见且有实际尺寸才允许 fit；隐藏（0 尺寸）时 fit 会把缩放钳到 maxZoom，回来只剩根节点 */
function canFit(): boolean {
  return (wrapEl.value?.clientWidth ?? 0) > 50 && (wrapEl.value?.clientHeight ?? 0) > 50
}

/** 大树（数百叶子）在容器 fit 后 scale 会低到 0.01~0.05——节点挤成一条竖线、文字不可读；
 *  手机没有滚轮放大，fit 完成后钳到可读下限，并把视口对到内容左侧的根部（横向树的阅读起点；
 *  fit 的全图居中会把视口留在树中部的大片空白处）。全貌由用户捏合/平移探索（d3-zoom 支持触屏）。
 *  不限窄屏：手机竖屏/手机横屏/桌面宽容器对超大树都会算出不可读的 fit scale，钳制同样受益，
 *  桌面滚轮缩放行为不受影响（钳的只是自动 fit 的初始视口） */
const MIN_FIT_SCALE = 0.28

function currentScale(): number {
  const z = (svgEl.value as unknown as { __zoom?: { k?: number } } | undefined)?.__zoom
  return z?.k ?? 0
}

function doFit() {
  if (!mm || !canFit()) return
  try {
    const svg = svgEl.value
    const rect = (mm as unknown as { state?: { rect?: { x1: number; y1: number; x2: number; y2: number } } }).state?.rect
    const n = svg?.clientWidth ?? 0
    const s = svg?.clientHeight ?? 0
    const d = rect ? rect.x2 - rect.x1 : 0
    const p = rect ? rect.y2 - rect.y1 : 0
    // 预判 fit 目标（与 markmap fit 同公式：min(n/d, s/p)*fitRatio，上限 maxInitialScale），
    // 目标与当前视口几乎一致时直接跳过——steppedFit 长尾定时器、字体晚加载、ResizeObserver
    // 反复触发的连续 fit 不再对视口来回推拉（真机导图左右抖动一会儿的根因），所有 fit 调用幂等收敛
    if (rect && d > 0 && p > 0 && n > 0 && s > 0) {
      const kFit = Math.min((n / d) * mm.options.fitRatio, (s / p) * mm.options.fitRatio, mm.options.maxInitialScale)
      const pad = 16
      const rootY = (rect.y1 + rect.y2) / 2 // 根节点在内容垂直中部
      let t: ZoomTransform
      if (kFit < MIN_FIT_SCALE) {
        // 大树：钳到可读下限。横向——内容渲染宽不足视口时居中（桌面宽容器贴左会显得整棵树偏左，
        // 2026-11-04 真机反馈），超出视口时贴左 pad（手机窄屏内容≈满宽，从根部读起）
        const contentW = d * MIN_FIT_SCALE
        const tx = contentW + 2 * pad <= n ? (n - contentW) / 2 - MIN_FIT_SCALE * rect.x1 : pad - MIN_FIT_SCALE * rect.x1
        t = zoomIdentity.translate(tx, s / 2 - MIN_FIT_SCALE * rootY).scale(MIN_FIT_SCALE)
      } else {
        t = zoomIdentity.translate((n - d * kFit) / 2 - rect.x1 * kFit, (s - p * kFit) / 2 - rect.y1 * kFit).scale(kFit)
      }
      const z = (svg as unknown as { __zoom?: { k: number; x: number; y: number } } | null)?.__zoom
      if (z && Math.abs(z.k - t.k) < 0.01 && Math.abs(z.x - t.x) < 1 && Math.abs(z.y - t.y) < 1) {
        lastFitW = n
        lastFitH = s
        return // 已在目标视口（±1px），跳过本次 fit——长尾定时器/字体晚加载反复 fit 不再推拉视口（防抖动）
      }
      if (kFit < MIN_FIT_SCALE) {
        mm.zoom.transform(mm.svg, t) // 大树直接设视口：无「fit 动画到全图居中→钳制动画到根部」的两段推拉
      } else {
        void mm.fit()
      }
      lastFitW = n
      lastFitH = s
      return
    }
    // 内容框未就绪（rect 缺失/0 尺寸）：走原生 fit，完成后仍做钳制兜底
    void mm.fit().then(() => {
      if (!mm) return
      const k = currentScale()
      if (!(k > 0 && k < MIN_FIT_SCALE)) return
      const h = wrapEl.value?.clientHeight ?? 0
      const r = (mm as unknown as { state?: { rect?: { x1?: number; y1?: number; y2?: number } } }).state?.rect
      if (r?.x1 == null || r.y1 == null || r.y2 == null || !h) {
        void mm.rescale(MIN_FIT_SCALE / k) // 拿不到内容框就只钳缩放（视口中心锚点）
        return
      }
      const pad = 16
      const rootY = (r.y1 + r.y2) / 2 // 根节点在内容垂直中部
      const t = zoomIdentity.translate(pad - MIN_FIT_SCALE * r.x1, h / 2 - MIN_FIT_SCALE * rootY).scale(MIN_FIT_SCALE)
      mm.transition(mm.svg).call(mm.zoom.transform, t).end().catch(() => {})
    }).catch(() => {})
    lastFitW = wrapEl.value?.clientWidth ?? 0
    lastFitH = wrapEl.value?.clientHeight ?? 0
  } catch {
    // 忽略销毁后的 fit
  }
}

function fitSoon(delay = 120) {
  window.clearTimeout(fitTimer)
  fitTimer = window.setTimeout(doFit, delay)
}

function steppedFit() {
  timers.forEach(clearTimeout)
  // 长尾多次 fit：覆盖慢环境下页签过渡、字体加载、视频区动画等晚布局
  timers = [400, 1100, 1800, 2600, 4200, 6000].map((t) => window.setTimeout(doFit, t))
}

/** 用户手动操作视口（滚轮缩放/拖拽平移/触摸）后，取消尚未执行的自动 fit——
 *  steppedFit 长尾定时器最长 6s，期间用户缩放会被它拉回初始视口 */
function cancelPendingAutoFit() {
  if (!timers.length && fitTimer == null) return
  timers.forEach(clearTimeout)
  timers = []
  window.clearTimeout(fitTimer)
  fitTimer = undefined
}

function onSvgInteract() {
  // 首次 fit 前不取消：地图还没有基准视口，仍需完成初始适配
  if (lastFitW > 0) cancelPendingAutoFit()
}

function init() {
  if (!svgEl.value || !props.tree) return
  mm = Markmap.create(
    svgEl.value,
    {
      initialExpandLevel: -1,
      duration: 200,
      spacingVertical: 6,
      spacingHorizontal: 90,
      maxWidth: 280,
    },
    adapt(props.tree),
  )
  steppedFit()
  fitSoon()
}

/** 重置导图：用原始数据重渲染（清除缩放/平移/手动折叠），并重新适配视口 */
function resetView() {
  if (!mm || !props.tree) return
  try {
    mm.setData(adapt(props.tree))
    steppedFit()
    fitSoon()
  } catch {
    // 忽略销毁后的操作
  }
}

function toggleExpanded() {
  expanded.value = !expanded.value
  fitSoon(300)
}

async function toggleFullscreen() {
  const el = wrapEl.value
  if (!el) return
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else await el.requestFullscreen()
  } catch {
    // 某些内嵌环境不支持全屏
  }
  fitSoon(400)
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && expanded.value) expanded.value = false
}


onMounted(() => {
  init()
  // 容器尺寸变化（视频区高度过渡、全屏/全网页、拖分隔条）后重新适配；
  // 尺寸没变化（页签 v-show 切换）就不动视口，保留用户上次的缩放/平移/折叠状态
  if (wrapEl.value) {
    ro = new ResizeObserver(() => {
      const w = wrapEl.value?.clientWidth ?? 0
      const h = wrapEl.value?.clientHeight ?? 0
      if (w > 50 && h > 50 && mm && (Math.abs(w - lastFitW) > 1 || Math.abs(h - lastFitH) > 1)) fitSoon()
    })
    ro.observe(wrapEl.value)
  }
  // el-tabs 用 v-show 切换页签：重新可见时，仅当尺寸与上次 fit 不同才重新适配
  if (svgEl.value) {
    io = new IntersectionObserver(
      (entries) => {
        if (!entries.some((e) => e.isIntersecting) || !mm) return
        const w = wrapEl.value?.clientWidth ?? 0
        const h = wrapEl.value?.clientHeight ?? 0
        if (w > 50 && h > 50 && (Math.abs(w - lastFitW) > 1 || Math.abs(h - lastFitH) > 1)) fitSoon(60)
      },
      { threshold: 0.1 },
    )
    io.observe(svgEl.value)
  }
  // 用户手动操作视口（滚轮缩放/拖拽平移/触摸）即取消待执行的自动 fit，保住用户的缩放/平移；
  // capture 捕获节点内部的滚轮/按下，passive 不影响 markmap 自身的缩放与平移
  svgEl.value?.addEventListener('wheel', onSvgInteract, { capture: true, passive: true })
  svgEl.value?.addEventListener('mousedown', onSvgInteract, { capture: true })
  svgEl.value?.addEventListener('touchstart', onSvgInteract, { capture: true, passive: true })
  window.addEventListener('resize', onWinResize)
  window.addEventListener('keydown', onKeydown)
  document.addEventListener('fullscreenchange', onFsChange)
})

watch(
  () => props.tree,
  (t) => {
    if (mm && t) {
      mm.setData(adapt(t))
      steppedFit()
      fitSoon()
    } else if (!mm && t) {
      init()
    }
  },
)

onBeforeUnmount(() => {
  timers.forEach(clearTimeout)
  window.clearTimeout(fitTimer)
  ro?.disconnect()
  io?.disconnect()
  svgEl.value?.removeEventListener('wheel', onSvgInteract, { capture: true })
  svgEl.value?.removeEventListener('mousedown', onSvgInteract, { capture: true })
  svgEl.value?.removeEventListener('touchstart', onSvgInteract, { capture: true })
  window.removeEventListener('resize', onWinResize)
  window.removeEventListener('keydown', onKeydown)
  document.removeEventListener('fullscreenchange', onFsChange)
  try {
    mm?.destroy()
  } catch {
    // 忽略
  }
  mm = null
})
defineExpose({ resetView, toggleExpanded, toggleFullscreen, expanded })

</script>

<template>
  <div ref="wrapEl" class="mindmap-wrap" :class="{ expanded }">
    <svg ref="svgEl" class="mindmap-svg" />
    <div class="map-tools">
      <button class="map-btn" title="恢复初始展开状态与视口位置" @click="resetView">↺ 重置</button>
      <!-- 全网页按钮在全屏态隐藏（fixed 覆盖层在 top layer 下不显示，避免误触）；
           全屏态按钮变「退出全屏」——全网页/全屏态 tabs-regen 不可见，本行是唯一退出入口 -->
      <button v-if="!fullscreen" class="map-btn" :title="expanded ? '退出全网页' : '全网页查看'" @click="toggleExpanded">
        {{ expanded ? '⤡ 退出全网页' : '⤢ 全网页' }}
      </button>
      <button class="map-btn" :title="fullscreen ? '退出全屏（Esc 同效）' : '全屏'" @click="toggleFullscreen">
        {{ fullscreen ? '⤡ 退出全屏' : '⛶ 全屏' }}
      </button>
    </div>
    <div v-if="!tree" class="muted" style="position: absolute; inset: 0; display: flex; align-items: center; justify-content: center">
      暂无思维导图（未生成总结时不会产出导图）
    </div>
  </div>
</template>

<style scoped>
.mindmap-wrap {
  height: 100%;
  width: 100%;
  overflow: hidden;
  position: relative;
}
.mindmap-wrap.expanded {
  position: fixed;
  inset: 0;
  z-index: 3000;
  height: 100vh !important; /* fallback：旧浏览器无 dvh */
  height: 100dvh !important; /* 手机地址栏收展时以动态视口为准 */
  width: 100vw;
  border-radius: 0;
  background: var(--v2n-bg);
}
.mindmap-wrap:fullscreen {
  background: var(--v2n-bg);
}
.mindmap-wrap svg {
  width: 100%;
  height: 100%;
}
.mindmap-wrap foreignObject div {
  color: var(--v2n-text) !important; /* 跟随主题：暗色浅字 / 亮色深字 */
  font-size: 13px;
  line-height: 1.35;
}
.map-tools {
  position: absolute;
  top: 10px;
  right: 12px;
  display: flex;
  gap: 8px;
  z-index: 5;
}
.map-btn {
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
  border: 1px solid var(--v2n-border);
  border-radius: 6px;
  font-size: 12px;
  padding: 4px 10px;
  cursor: pointer;
}
.map-btn:hover {
  border-color: var(--v2n-accent);
  color: var(--v2n-accent);
}
</style>
