<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, ref } from 'vue'
import { escapeSingleTildes, renderReaderMd, stripOptionalHeadingMarkers } from '@/utils/markdown'
import { uiPrefs } from '@/stores/uiPrefs'
import { tsTokenRe, tsFindRe } from '@/utils/timestamp'
import { summaryFallbackNote } from '@/utils/summaryMode'
import MarkdownReader from '@/components/editor/MarkdownReader.vue'

/**
 * 内容总结渲染 + 「总结定位」+ 目录/标题折叠：
 * 生成总结时提示词要求每条要点末尾带时间标记（取自文稿行首时间，见后端 SummaryPrompts），支持两种形式：
 * 单点 [mm:ss] / [h:mm:ss]，以及覆盖一段内容的起止区间 [起-止]（- ~ – — 分隔都认）。
 * 展示格式跟随 设置 → 大模型「总结定位时间戳格式」（tsMode），切换设置无需重新生成总结：
 * - 单点模式：区间只显示前一个点（[0:48-1:05] → [0:48]）；
 * - 时间段模式：存的是区间就原样显示，存的是单点则用下一个时间戳补出终点（最后一个时间戳保持单点）。
 * 点击胶囊 emit('seek', 起始秒)；seekOn=false 时整体隐藏时间戳。标题折叠/目录由 MarkdownReader 提供。
 */
const props = withDefaults(
  defineProps<{ md: string | null; seekOn?: boolean; tsMode?: 'point' | 'range'; stale?: boolean; fallbackReason?: string | null }>(),
  { seekOn: false, tsMode: 'point', stale: false, fallbackReason: null },
)
const emit = defineEmits<{ (e: 'seek', t: number): void }>()

/** 全文单次自动降级为分段摘要时的一行提示（summary.meta.json fallbackReason 下发） */
const fallbackNote = computed(() => summaryFallbackNote(props.fallbackReason))

const TS_TOKEN = tsTokenRe()
const TS_FIND = tsFindRe()
const readerRef = ref<{ revealHeading: (index: number) => boolean } | null>(null)

/** 时间标记数量（0 = 该总结生成时未带时间戳） */
const tsCount = computed(() => (props.md ? (props.md.match(TS_FIND) ?? []).length : 0))
/** 兜底判断：正文里有「像时间」的文字但没被识别成标记 */
const timeLikeCount = computed(() => (props.md ? (props.md.match(/\d{1,2}:\d{2}/g) ?? []).length : 0))

function parseTs(s: string): number {
  const parts = s.split(':').map(Number)
  return parts.length === 3 ? parts[0] * 3600 + parts[1] * 60 + parts[2] : parts[0] * 60 + parts[1]
}

function fmtSec(sec: number, refText: string): string {
  const three = refText.split(':').length === 3
  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  const s = Math.floor(sec % 60)
  const p2 = (n: number) => String(n).padStart(2, '0')
  return three ? `${h}:${p2(m)}:${p2(s)}` : `${m}:${p2(s)}`
}

const html = computed(() => {
  const md = props.md
  if (!md) return ''
  const src = escapeSingleTildes(stripOptionalHeadingMarkers(md))
  const hits: { start: number; end: number; sText: string; eText: string | null; sSec: number }[] = []
  for (const m of src.matchAll(TS_TOKEN)) {
    const start = m.index ?? 0
    hits.push({ start, end: start + m[0].length, sText: m[1], eText: m[2] ?? null, sSec: parseTs(m[1]) })
  }
  if (!hits.length) return renderReaderMd(src, { interactiveTasks: false }).html

  let out = ''
  let cursor = 0
  for (let i = 0; i < hits.length; i++) {
    const cur = hits[i]
    out += src.slice(cursor, cur.start)
    let label = cur.sText
    if (props.tsMode === 'range') {
      if (cur.eText) label = `${cur.sText}-${cur.eText}`
      else {
        const next = hits[i + 1]
        if (next && next.sSec > cur.sSec) label = `${cur.sText}-${fmtSec(next.sSec, cur.sText)}`
      }
    }
    out += tr('player.51878b96', [cur.sSec, cur.sText, label])
    cursor = cur.end
  }
  out += src.slice(cursor)
  return renderReaderMd(out, { interactiveTasks: false }).html
})

function onClick(e: MouseEvent): void {
  const el = (e.target as HTMLElement | null)?.closest?.('.sum-ts') as HTMLElement | null
  if (!el) return
  const t = Number(el.dataset.t)
  if (Number.isFinite(t)) emit('seek', t)
}

function revealHeading(index: number): void {
  readerRef.value?.revealHeading(index)
}

defineExpose({ revealHeading })
</script>

<template>
  <div class="sum-pane">
    <div v-if="stale" class="sum-stale-note">{{ $t('player.94287545') }}</div>
    <div v-if="fallbackNote" class="sum-fallback-note">{{ fallbackNote }}</div>
    <div v-if="seekOn && md && !tsCount" class="sum-ts-note">
      <template v-if="timeLikeCount">{{ $t('player.1bf7a750') }}</template>
      <template v-else>{{ $t('player.dfd502dd') }}</template>
    </div>
    <MarkdownReader
      v-if="md"
      ref="readerRef"
      :html="html"
      :interactive-tasks="false"
      :class="{ 'sum-ts-off': !seekOn }"
      :style="{ '--sum-text-scale': String(uiPrefs.textScaleSummary) }"
      @click="onClick"
    />
  </div>
</template>

<style scoped>
.sum-pane {
  min-width: 0;
}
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
.sum-stale-note,
.sum-fallback-note {
  margin-bottom: 10px;
  padding: 6px 10px;
  border-radius: 6px;
  background: rgba(245, 158, 11, 0.12);
  color: #b45309;
  font-size: 12px;
}
</style>
