<script setup lang="ts">
import { computed } from 'vue'
import { marked } from 'marked'
import { escapeSingleTildes } from '@/utils/markdown'
import { uiPrefs } from '@/stores/uiPrefs'
import { tsTokenRe, tsFindRe } from '@/utils/timestamp'

/**
 * 内容总结渲染 + 「总结定位」：
 * 生成总结时提示词要求每条要点末尾带时间标记（取自文稿行首时间，见后端 SummaryPrompts），支持两种形式：
 * 单点 [mm:ss] / [h:mm:ss]，以及覆盖一段内容的起止区间 [起-止]（- ~ – — 分隔都认）。
 * 展示格式跟随 设置 → 大模型「总结定位时间戳格式」（tsMode），**切换设置不需要重新生成总结**：
 * - 单点模式：区间只显示前一个点（[0:48-1:05] → [0:48]）；
 * - 时间段模式：存的是区间就原样显示，存的是单点则用下一个时间戳补出终点（最后一个时间戳保持单点）。
 * 点击胶囊 emit('seek', 起始秒) 由播放器跳转到对应位置；seekOn=false（未开启总结定位）时整体隐藏。
 * 时间戳是生成时写进总结正文的，旧总结没有标记 → 开启定位时给一条「重新生成即可补上」的提示。
 */
const props = withDefaults(
  defineProps<{ md: string | null; seekOn?: boolean; tsMode?: 'point' | 'range' }>(),
  { seekOn: false, tsMode: 'point' },
)
const emit = defineEmits<{ (e: 'seek', t: number): void }>()

/** 单个时间点 mm:ss / h:mm:ss */
// #56（2026-12-04）：时间戳正则收敛到 utils/timestamp 单一真源（【】与 [] 双兼容，存量方括号总结照常识别）
const TS_TOKEN = tsTokenRe()
const TS_FIND = tsFindRe()

/** 时间标记数量（0 = 该总结生成时未带时间戳） */
const tsCount = computed(() => (props.md ? (props.md.match(TS_FIND) ?? []).length : 0))
/** 兜底判断：正文里有「像时间」的文字但没被识别成标记（提示更准确，别让人以为总结没时间戳） */
const timeLikeCount = computed(() => (props.md ? (props.md.match(/\d{1,2}:\d{2}/g) ?? []).length : 0))

/** mm:ss / h:mm:ss → 秒 */
function parseTs(s: string): number {
  const parts = s.split(':').map(Number)
  return parts.length === 3 ? parts[0] * 3600 + parts[1] * 60 + parts[2] : parts[0] * 60 + parts[1]
}

/** 秒 → 时间文本，按参考文本的位数形态（2 段 mm:ss / 3 段 h:mm:ss） */
function fmtSec(sec: number, ref: string): string {
  const three = ref.split(':').length === 3
  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  const s = Math.floor(sec % 60)
  const p2 = (n: number) => String(n).padStart(2, '0')
  return three ? `${h}:${p2(m)}:${p2(s)}` : `${m}:${p2(s)}`
}

const html = computed(() => {
  const md = props.md
  if (!md) return ''
  // 单波浪 ~ 先转义（LLM 数字区间 25~35 会误触发删除线），再做时间标记扫描
  const src = escapeSingleTildes(md)
  // 先扫描全部时间标记（含所在位置），再按展示格式逐个改写
  const hits: { start: number; end: number; sText: string; eText: string | null; sSec: number }[] = []
  TS_TOKEN.lastIndex = 0
  let m: RegExpExecArray | null
  while ((m = TS_TOKEN.exec(src)) !== null) {
    hits.push({ start: m.index, end: m.index + m[0].length, sText: m[1], eText: m[2] ?? null, sSec: parseTs(m[1]) })
  }
  if (!hits.length) return marked.parse(src, { async: false, breaks: true }) as string

  let out = ''
  let cursor = 0
  for (let i = 0; i < hits.length; i++) {
    const cur = hits[i]
    out += src.slice(cursor, cur.start)
    let label = cur.sText
    if (props.tsMode === 'range') {
      if (cur.eText) {
        label = `${cur.sText}-${cur.eText}`
      } else {
        const next = hits[i + 1]
        // 单点补终点：用下一个时间戳的起点（视频顺序递增才补，最后一个保持单点）
        if (next && next.sSec > cur.sSec) label = `${cur.sText}-${fmtSec(next.sSec, cur.sText)}`
      }
    }
    out += `<span class="sum-ts" data-t="${cur.sSec}" title="点击跳转到 ${cur.sText}">${label}</span>`
    cursor = cur.end
  }
  out += src.slice(cursor)
  return marked.parse(out, { async: false, breaks: true }) as string
})

function onClick(e: MouseEvent) {
  const el = (e.target as HTMLElement | null)?.closest?.('.sum-ts') as HTMLElement | null
  if (!el) return
  const t = Number(el.dataset.t)
  if (Number.isFinite(t)) emit('seek', t)
}
</script>

<template>
  <div v-if="seekOn && md && !tsCount" class="sum-ts-note">
    <template v-if="timeLikeCount">总结里有时间但格式没认出来（已按普通文字显示），点右上角「重构」可得到标准时间戳</template>
    <template v-else>该总结生成时未含时间戳——点右上角「重构」后即可用定位</template>
  </div>
  <div
    class="summary-prose"
    :class="{ 'sum-ts-off': !seekOn }"
    :style="{ '--sum-text-scale': String(uiPrefs.textScaleSummary) }"
    v-html="html"
    @click="onClick"
  />
</template>

<style scoped>
/* 时间戳胶囊：仅「总结定位」开启时显示（关闭时整体隐藏，正文不留空档） */
.summary-prose.sum-ts-off :deep(.sum-ts) {
  display: none;
}
.summary-prose :deep(.sum-ts) {
  display: inline-block;
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 9px;
  background: rgba(91, 140, 255, 0.14);
  color: var(--v2n-accent, #3b82f6);
  font-size: 0.85em;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}
.summary-prose :deep(.sum-ts:hover) {
  background: var(--v2n-accent, #3b82f6);
  color: #fff;
}
.sum-ts-note {
  margin-bottom: 10px;
  padding: 6px 10px;
  border-radius: 6px;
  background: rgba(245, 158, 11, 0.12);
  color: #b45309;
  font-size: 12px;
}
</style>
