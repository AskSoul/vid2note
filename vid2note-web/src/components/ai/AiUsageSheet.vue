<script setup lang="ts">
import { computed, onBeforeUnmount, ref, type Component } from 'vue'
import { ArrowLeft, Close, Document, Picture } from '@element-plus/icons-vue'
import type { AiChatConfig, AiChatUsageLast, AiChatUsageVO } from '@/api/aiChat'
import { USAGE_WINDOW_TOKENS, fmtTok } from './usage'

interface UsageBreakdown {
  inputTok: number
  outputTok: number
  imageTok: number
  totalTok: number
  sysTok: number
  historyTok: number
  memoryTok: number
  runtimeTok: number
  requestTotal: number
}
interface UsageSeg {
  key: string
  label: string
  tok: number
  color: string
}
interface PermOption {
  value: string
  title: string
  desc: string
  short: string
  icon: Component
}

defineProps<{
  sheetKind: 'usage' | 'plus'
  plusView: 'main' | 'perm'
  usageTotalText: string
  usageTotalTitle: string
  usageInputText: string
  usageOutputText: string
  usageCacheRateText: string
  usageCacheRateTitle: string
  usageReported: boolean
  usageReal: AiChatUsageVO | null
  usageRealLoading: boolean
  usageLast: AiChatUsageLast | null
  usageModelLabel: string
  usageProviderLabel: string
  chatCfg: AiChatConfig | null
  usage: UsageBreakdown
  usageSegments: UsageSeg[]
  usagePct: (tok: number) => number
  visionOffReason: string
  ctxUsedPct: number
  permMode: string
  permCurrent: { title: string }
  permOptions: PermOption[]
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'update:plusView', v: 'main' | 'perm'): void
  (e: 'open-usage'): void
  (e: 'pick-attach', mode: 'all' | 'image' | 'doc'): void
  (e: 'pick-perm', v: 'confirm' | 'auto' | 'full'): void
}>()

/* ---------- 按住顶部把手杆/标题栏往下拖动或往下划拉，弹层跟手动态下移、松手收起或回弹 ---------- */
const usageSheetEl = ref<HTMLElement | null>(null)
const usageDragY = ref(0)
const usageDragging = ref(false)
const usageClosing = ref(false)
let usageDragStartY = 0
let usageDragLastY = 0
let usageDragLastT = 0
let usageDragVelocity = 0
let usageCloseTimer: number | undefined

function resetUsageDrag() {
  if (usageCloseTimer) {
    window.clearTimeout(usageCloseTimer)
    usageCloseTimer = undefined
  }
  usageDragging.value = false
  usageClosing.value = false
  usageDragY.value = 0
  usageDragVelocity = 0
}
function onUsageDragStart(clientY: number) {
  if (usageClosing.value) return
  usageDragging.value = true
  usageDragStartY = clientY
  usageDragLastY = clientY
  usageDragLastT = performance.now()
  usageDragVelocity = 0
}
function onUsageDragMove(clientY: number) {
  if (!usageDragging.value) return
  usageDragY.value = Math.max(0, clientY - usageDragStartY)
  const now = performance.now()
  const dt = now - usageDragLastT
  if (dt > 0) {
    const v = (clientY - usageDragLastY) / dt
    usageDragVelocity = usageDragVelocity * 0.3 + v * 0.7
    usageDragLastY = clientY
    usageDragLastT = now
  }
}
function onUsageDragEnd() {
  if (!usageDragging.value) return
  usageDragging.value = false
  const h = usageSheetEl.value?.offsetHeight || 420
  const dy = usageDragY.value
  const threshold = Math.min(80, h * 0.2)
  // 停住再松手不算快速划拉（避免拖一小段后停顿仍按旧速度收起）
  const velocity = performance.now() - usageDragLastT > 120 ? 0 : usageDragVelocity
  const dismiss = dy >= threshold || (dy > 18 && velocity > 0.45)
  if (!dismiss) {
    usageDragY.value = 0
    usageDragVelocity = 0
    return
  }
  usageClosing.value = true
  usageDragY.value = Math.max(h + 40, window.innerHeight * 0.7)
  usageCloseTimer = window.setTimeout(() => {
    usageCloseTimer = undefined
    resetUsageDrag()
    emit('close')
  }, 240)
}
function onUsageTouchStart(e: TouchEvent) {
  if (e.touches.length !== 1) return
  if ((e.target as HTMLElement | null)?.closest('button')) return
  const t = e.touches[0]
  if (t) onUsageDragStart(t.clientY)
}
function onUsageTouchMove(e: TouchEvent) {
  if (!usageDragging.value) return
  const t = e.touches[0]
  if (!t) return
  if (e.cancelable) e.preventDefault()
  onUsageDragMove(t.clientY)
}
function onUsageTouchEnd() {
  onUsageDragEnd()
}
function onUsageMouseDown(e: MouseEvent) {
  if (e.button !== 0) return
  if ((e.target as HTMLElement | null)?.closest('button')) return
  e.preventDefault()
  onUsageDragStart(e.clientY)
  const onMove = (ev: MouseEvent) => onUsageDragMove(ev.clientY)
  const onUp = () => {
    document.removeEventListener('mousemove', onMove)
    document.removeEventListener('mouseup', onUp)
    onUsageDragEnd()
  }
  document.addEventListener('mousemove', onMove)
  document.addEventListener('mouseup', onUp)
}
const usageDragProgress = computed(() => {
  const h = usageSheetEl.value?.offsetHeight || 420
  return Math.min(1, usageDragY.value / Math.max(h, 1))
})
const usageSheetStyle = computed(() => ({
  transform: `translateY(${usageDragY.value}px)`,
  transition: usageDragging.value ? 'none' : 'transform 0.24s cubic-bezier(0.22, 0.8, 0.3, 1)',
}))
const usageMaskStyle = computed(() => ({
  opacity: String(1 - usageDragProgress.value * 0.85),
  transition: usageDragging.value ? 'none' : 'opacity 0.24s ease',
}))
onBeforeUnmount(() => {
  if (usageCloseTimer) window.clearTimeout(usageCloseTimer)
})

defineExpose({ resetDrag: resetUsageDrag })
</script>

<template>
  <div class="ai-usage-mask" :style="usageMaskStyle" @click="emit('close')" />
  <div
    ref="usageSheetEl"
    class="ai-usage-sheet"
    :class="['sheet-' + sheetKind, { 'is-dragging': usageDragging, 'is-closing': usageClosing }]"
    :style="usageSheetStyle"
    @click.stop
  >
    <div
      class="ai-usage-drag"
      :title="$t('ai.f04447f6')"
      @touchstart="onUsageTouchStart"
      @touchmove.prevent="onUsageTouchMove"
      @touchend="onUsageTouchEnd"
      @touchcancel="onUsageTouchEnd"
      @mousedown="onUsageMouseDown"
    >
      <div class="ai-usage-handle" />
      <div v-if="sheetKind === 'usage'" class="ai-usage-head">
        <span class="ai-usage-title">{{ $t('ai.a0dede64') }}</span>
        <button class="ai-usage-close" :aria-label="$t('ai.6e203f27')" @click="emit('close')">
          <el-icon :size="18"><Close /></el-icon>
        </button>
      </div>
      <div v-else-if="sheetKind === 'plus'" class="ai-usage-head" :class="{ 'is-sub': plusView === 'perm' }">
        <button v-if="plusView === 'perm'" class="ai-usage-close ai-sheet-back" :aria-label="$t('ai.fbc69643')" @click="emit('update:plusView', 'main')">
          <el-icon :size="18"><ArrowLeft /></el-icon>
        </button>
        <span class="ai-usage-title">{{ plusView === 'perm' ? $t('ai.5a4b268d') : $t('ai.54d2b7c1') }}</span>
        <button v-if="plusView !== 'perm'" class="ai-usage-close" :aria-label="$t('ai.6e203f27')" @click="emit('close')">
          <el-icon :size="18"><Close /></el-icon>
        </button>
        <span v-else class="ai-sheet-head-pad" aria-hidden="true" />
      </div>
    </div>
    <div v-if="sheetKind === 'usage'" class="ai-usage-body">
      <div class="ai-usage-total" :title="usageTotalTitle">{{ usageTotalText }}</div>
      <div class="ai-usage-rows">
        <div><span>{{ $t('ai.4093701d') }}</span><b :title="usageReported && usageReal ? $t('ai.021e3fa3', [usageReal.summary.promptTokens.toLocaleString()]) : ''">{{ usageInputText }}</b></div>
        <div><span>{{ $t('ai.24b4f6d1') }}</span><b :title="usageReported && usageReal ? $t('ai.021e3fa3', [usageReal.summary.completionTokens.toLocaleString()]) : ''">{{ usageOutputText }}</b></div>
        <div><span>{{ $t('ai.55c92a06') }}</span><b>{{ fmtTok(chatCfg?.ctxBudget ?? 16000) }} {{ $t('ai.fe8373ea') }}</b></div>
        <div><span>{{ $t('ai.4bbd639d') }}</span><b :title="usageCacheRateTitle">{{ usageCacheRateText }}</b></div>
      </div>
      <div class="ai-usage-sub">{{ $t('ai.d57c573a') }}</div>
      <div class="ai-usage-model">{{ usageModelLabel }}</div>
      <div class="ai-usage-provider">{{ usageProviderLabel }}</div>
      <div class="ai-usage-sub">{{ $t('ai.ed62f318') }}</div>
      <template v-if="usageLast">
        <div v-if="usageLast.reported" class="ai-usage-reqline">
          {{ usageLast.model || chatCfg?.model || $t('ai.5d03f132') }} {{ $t('ai.d6316bac') }} {{ fmtTok(usageLast.promptTokens) }} {{ $t('ai.90393dff') }} {{ fmtTok(usageLast.completionTokens) }} {{ $t('ai.6ef66cfb') }} {{ fmtTok(usageLast.cacheHitTokens) }} {{ $t('ai.835b0c13') }} {{ fmtTok(usageLast.totalTokens) }} Token
        </div>
        <div v-else class="ai-usage-reqline">
          {{ usageLast.model || chatCfg?.model || $t('ai.5d03f132') }} {{ $t('ai.68b501ea') }}
        </div>
        <div v-if="usageLast.createdAt" class="ai-usage-provider">
          {{ usageLast.createdAt }} {{ $t('ai.494c4eb3') }} {{ usageLast.providerName || '—' }}
        </div>
      </template>
      <div v-else class="ai-usage-reqline">
        {{ usageRealLoading ? $t('ai.df4a557f') : $t('ai.8421270c') }}
      </div>
      <div v-if="usageReal && usageReal.summary.unreportedCalls > 0" class="ai-usage-provider">
        {{ $t('ai.91d6fd84') }} {{ usageReal.summary.unreportedCalls }} {{ $t('ai.d9c67491') }}
      </div>
      <div class="ai-usage-sub">{{ $t('ai.d120a0af') }}</div>
      <div class="ai-usage-reqline">
        {{ chatCfg?.model || $t('ai.5d03f132') }} {{ $t('ai.5484f235') }} {{ fmtTok(usage.requestTotal) }} / {{ fmtTok(USAGE_WINDOW_TOKENS) }} Token
      </div>
      <div class="ai-usage-bar">
        <span v-for="sg in usageSegments" :key="sg.key" :style="{ flex: Math.max(sg.tok, 0.01), background: sg.color }" />
      </div>
      <div class="ai-usage-legend">
        <div v-for="sg in usageSegments" :key="sg.key" class="ai-usage-leg">
          <span class="dot" :style="{ background: sg.color }" />
          <span class="lab">{{ sg.label }}</span>
          <span class="val">{{ fmtTok(sg.tok) }} · {{ usagePct(sg.tok) }}%</span>
        </div>
      </div>
      <div class="ai-usage-note">{{ $t('ai.238de085') }}</div>
    </div>
    <!-- 输入框「+」面板（2026-12-21 用户需求，图三/图六）：顶部附件入口 + 本对话（上下文 / 权限） -->
    <div v-else-if="sheetKind === 'plus'" class="ai-usage-body ai-plus-body">
      <template v-if="plusView === 'main'">
        <div class="ai-plus-actions">
          <button
            type="button"
            class="ai-plus-tile tile-image"
            :disabled="!!visionOffReason"
            :title="visionOffReason || $t('ai.efcf09c2')"
            @click="emit('pick-attach', 'image')"
          >
            <span class="ai-plus-tile-ico"><el-icon :size="22"><Picture /></el-icon></span>
            <span class="ai-plus-tile-label">{{ $t('ai.927a3b22') }}</span>
          </button>
          <button type="button" class="ai-plus-tile tile-doc" :title="$t('ai.d60aebaa')" @click="emit('pick-attach', 'doc')">
            <span class="ai-plus-tile-ico"><el-icon :size="22"><Document /></el-icon></span>
            <span class="ai-plus-tile-label">{{ $t('ai.05e548b9') }}</span>
          </button>
        </div>
        <div class="ai-plus-sec">{{ $t('ai.88a28d5e') }}</div>
        <div class="ai-plus-card">
          <button type="button" class="ai-plus-row ai-plus-ctx-row" :title="$t('ai.cc5c1f12')" @click="emit('open-usage')">
            <span class="ai-plus-row-top">
              <span class="ai-plus-row-label">{{ $t('ai.a15090e7') }}</span>
              <span class="ai-plus-row-meta">
                <b>{{ ctxUsedPct }}%</b>
                <span>{{ fmtTok(usage.requestTotal) }} / {{ fmtTok(USAGE_WINDOW_TOKENS) }}</span>
              </span>
            </span>
            <span class="ai-plus-ctx-bar"><span :style="{ width: ctxUsedPct + '%' }" /></span>
          </button>
          <button type="button" class="ai-plus-row ai-plus-perm-row" @click="emit('update:plusView', 'perm')">
            <span class="ai-plus-row-label">{{ $t('ai.0e181e6b') }}</span>
            <span class="ai-plus-row-right">
              <span class="ai-plus-perm-val" :class="'mode-' + permMode">{{ permCurrent.title }}</span>
              <span class="ai-plus-chev" aria-hidden="true">›</span>
            </span>
          </button>
        </div>
        <div class="ai-plus-note">{{ $t('ai.7f3d2abd') }}</div>
      </template>
      <template v-else>
        <div class="ai-perm-list">
          <button
            v-for="opt in permOptions"
            :key="opt.value"
            type="button"
            class="ai-perm-opt"
            :class="['opt-' + opt.value, { on: opt.value === permMode }]"
            role="menuitemradio"
            :aria-checked="opt.value === permMode"
            @click="emit('pick-perm', opt.value as 'confirm' | 'auto' | 'full')"
          >
            <el-icon :size="18" class="ai-perm-ico"><component :is="opt.icon" /></el-icon>
            <span class="ai-perm-txt">
              <b>{{ opt.title }}</b>
              <small>{{ opt.desc }}</small>
            </span>
            <span v-if="opt.value === permMode" class="ai-perm-check">✓</span>
          </button>
        </div>
        <div class="ai-plus-note">{{ $t('ai.cbd974c7') }}</div>
      </template>
    </div>
  </div>
</template>
