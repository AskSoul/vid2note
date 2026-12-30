<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, Check, Search } from '@element-plus/icons-vue'
import { presetLogo } from '@/presets/providers'
import type { ChatModelOption, ChatProviderGroup, ThinkingDepth } from './types'
import { thinkDepths, healthDetailOf, healthLabelOf, healthStateOf } from './model'

const props = defineProps<{
  step: 'models' | 'providers'
  search: string
  providerGroup: ChatProviderGroup | null
  models: ChatModelOption[]
  allGroups: ChatProviderGroup[]
  activeModelId: number | null
  depthIndex: number
  thinkingFixedOn: boolean
  popStyle: Record<string, string>
}>()

const emit = defineEmits<{
  (e: 'update:search', v: string): void
  (e: 'open-provider-step'): void
  (e: 'back-to-models'): void
  (e: 'pick-provider', g: ChatProviderGroup): void
  (e: 'pick-model', m: ChatModelOption): void
  (e: 'manage'): void
  (e: 'set-depth', v: ThinkingDepth): void
}>()

const providerLogoOf = (preset: string | null | undefined): string => presetLogo(preset || '')
function providerHasActiveModel(g: ChatProviderGroup): boolean {
  return props.activeModelId != null && g.models.some((m) => m.id === props.activeModelId)
}

/* ---------- 思考深度滑杆（参考图：绿→青→蓝渐变轨道 + 白色圆钮，四档对应 不思考/低/高/最高） ---------- */
const DEPTH_TRACK_INSET = 10
const depthSliderEl = ref<HTMLElement | null>(null)
const depthRatio = computed(() => props.depthIndex / (thinkDepths().length - 1))
const depthKnobStyle = computed(() => ({
  left: `calc(${DEPTH_TRACK_INSET}px + (100% - ${DEPTH_TRACK_INSET * 2}px) * ${depthRatio.value})`,
}))
const depthFillStyle = computed(() => {
  const r = depthRatio.value
  // 填充右缘始终落在圆钮中心正下方（由圆钮遮住），避免圆钮左侧露出填充的圆角/竖边；
  // 最高档铺满整条轨道，避免右侧露出未填充的圆角
  if (r >= 1) return { width: '100%' }
  return { width: `calc(${DEPTH_TRACK_INSET}px + (100% - ${DEPTH_TRACK_INSET * 2}px) * ${r})` }
})
function depthDotStyle(i: number) {
  const ratio = i / (thinkDepths().length - 1)
  return { left: `calc(${DEPTH_TRACK_INSET}px + (100% - ${DEPTH_TRACK_INSET * 2}px) * ${ratio})` }
}
let depthDragging = false
function setDepthFromPointer(clientX: number) {
  const el = depthSliderEl.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const usable = Math.max(1, r.width - DEPTH_TRACK_INSET * 2)
  const ratio = Math.max(0, Math.min(1, (clientX - r.left - DEPTH_TRACK_INSET) / usable))
  let idx = Math.round(ratio * (thinkDepths().length - 1))
  if (idx === 0 && props.thinkingFixedOn) idx = 1
  emit('set-depth', thinkDepths()[idx].value)
}
function onDepthPointerDown(e: PointerEvent) {
  // 阻止默认聚焦迁移：拖动/点击滑杆时保持输入框聚焦状态
  e.preventDefault()
  depthDragging = true
  try { (e.currentTarget as HTMLElement).setPointerCapture?.(e.pointerId) } catch { /* ignore */ }
  setDepthFromPointer(e.clientX)
}
function onDepthPointerMove(e: PointerEvent) {
  if (!depthDragging) return
  setDepthFromPointer(e.clientX)
}
function onDepthPointerUp(e: PointerEvent) {
  depthDragging = false
  try { (e.currentTarget as HTMLElement).releasePointerCapture?.(e.pointerId) } catch { /* ignore */ }
}
</script>

<template>
  <!-- 模型选择浮层（2026-12-22 参考图重新设计）：锚定输入栏上方，默认只列当前使用供应商的模型；
       点顶部供应商头进入「上一步」供应商列表（可切换已配置的语言模型供应商 + 管理模型进设置） -->
  <div
    class="ai-model-pop"
    :class="{ 'is-providers': step === 'providers' }"
    :style="popStyle"
    role="dialog"
    :aria-label="$t('ai.63496f44')"
    @click.stop
  >
    <template v-if="step === 'models'">
      <button
        v-if="providerGroup"
        type="button"
        class="ai-mp-provider-head"
        :title="$t('ai.bc75f181')"
        @mousedown.prevent
        @click="emit('open-provider-step')"
      >
        <span class="ai-mp-logo">
          <img v-if="providerLogoOf(providerGroup.providerPreset)" :src="providerLogoOf(providerGroup.providerPreset)" alt="" />
          <template v-else>{{ (providerGroup.providerName || '?').slice(0, 1) }}</template>
        </span>
        <span class="ai-mp-provider-name">{{ providerGroup.providerName }}</span>
        <span class="ai-mp-badge">API</span>
        <span class="ai-mp-chev" aria-hidden="true">›</span>
      </button>
      <div class="ai-mp-section-head">
        <span class="ai-mp-label">{{ $t('ai.5d03f132') }}</span>
        <label class="ai-mp-search">
          <el-icon :size="14"><Search /></el-icon>
          <input :value="search" type="text" :placeholder="$t('ai.2715cbae')" :aria-label="$t('ai.049f19e6')" @input="emit('update:search', ($event.target as HTMLInputElement).value)" />
        </label>
      </div>
      <div class="ai-mp-list" role="listbox" :aria-label="$t('ai.386c079c')">
        <template v-if="providerGroup">
          <button
            v-for="m in models"
            :key="m.id"
            type="button"
            class="ai-mp-model-row"
            :class="{ on: activeModelId === m.id }"
            role="option"
            :aria-selected="activeModelId === m.id"
            :title="`${m.model} · ${healthLabelOf(healthStateOf(m))}${healthDetailOf(m) ? ' · ' + healthDetailOf(m) : ''}`"
            @mousedown.prevent
            @click="emit('pick-model', m)"
          >
            <span class="ai-mp-model-bar" :class="{ 'is-off': healthStateOf(m) === 'fail', 'is-unknown': healthStateOf(m) === 'unknown', 'is-checking': healthStateOf(m) === 'checking' }" aria-hidden="true" />
            <span class="ai-mp-model-main">
              <span class="ai-mp-model-name">{{ m.model || $t('ai.14fd2833') }}</span>
              <span v-if="m.vision" class="ai-mp-vision" :title="$t('ai.1150b30d')">{{ $t('ai.05f1ee2d') }}</span>
              <span v-if="m.webSearch" class="ai-mp-web" :title="$t('ai.dbaca483')">{{ $t('ai.d28686e1') }}</span>
            </span>
            <span v-if="m.id === activeModelId" class="ai-mp-check" aria-hidden="true">
              <el-icon :size="15"><Check /></el-icon>
            </span>
          </button>
          <div v-if="!models.length" class="ai-mp-empty">{{ $t('ai.09ed1e67') }}</div>
        </template>
        <div v-else class="ai-mp-empty">
          {{ $t('ai.8fea1f1d') }}
          <button type="button" class="ai-mp-empty-link" @click="emit('manage')">{{ $t('ai.614d7f36') }}</button>
        </div>
      </div>
      <div v-if="providerGroup && providerGroup.models.length" class="ai-mp-depth">
        <div class="ai-mp-depth-head">
          <span class="ai-mp-depth-title">{{ $t('ai.b87792a0') }}</span>
          <b class="ai-mp-depth-val">{{ thinkDepths()[depthIndex]?.label }}</b>
        </div>
        <div
          ref="depthSliderEl"
          class="ai-mp-slider"
          :class="{ fixed: thinkingFixedOn }"
          role="slider"
          :aria-label="$t('ai.b87792a0')"
          :aria-valuemin="thinkingFixedOn ? 1 : 0"
          :aria-valuemax="thinkDepths().length - 1"
          :aria-valuenow="depthIndex"
          :aria-valuetext="thinkDepths()[depthIndex]?.label"
          @pointerdown="onDepthPointerDown"
          @pointermove="onDepthPointerMove"
          @pointerup="onDepthPointerUp"
          @pointercancel="onDepthPointerUp"
        >
          <span class="ai-mp-slider-track">
            <span class="ai-mp-slider-fill" :style="depthFillStyle" />
            <span
              v-for="(d, i) in thinkDepths()"
              :key="d.value"
              class="ai-mp-slider-dot"
              :class="{ on: i <= depthIndex }"
              :style="depthDotStyle(i)"
              aria-hidden="true"
            />
          </span>
          <span class="ai-mp-slider-knob" :style="depthKnobStyle" />
        </div>
        <div v-if="thinkingFixedOn" class="ai-mp-depth-note">{{ $t('ai.c7c995c8') }}</div>
      </div>
    </template>
    <template v-else>
      <div class="ai-mp-step-head">
        <button type="button" class="ai-mp-back" @mousedown.prevent @click="emit('back-to-models')">
          <el-icon :size="16"><ArrowLeft /></el-icon>
          <span>{{ $t('ai.6e96756c') }}</span>
        </button>
      </div>
      <div class="ai-mp-provider-list">
        <button
          v-for="g in allGroups"
          :key="g.providerId"
          type="button"
          class="ai-mp-provider-row"
          :class="{ on: providerHasActiveModel(g) }"
          :title="g.providerName"
          @mousedown.prevent
          @click="emit('pick-provider', g)"
        >
          <span class="ai-mp-logo">
            <img v-if="providerLogoOf(g.providerPreset)" :src="providerLogoOf(g.providerPreset)" alt="" />
            <template v-else>{{ (g.providerName || '?').slice(0, 1) }}</template>
          </span>
          <span class="ai-mp-provider-name">{{ g.providerName }}</span>
          <span class="ai-mp-badge">API</span>
          <span v-if="providerHasActiveModel(g)" class="ai-mp-check" aria-hidden="true">
            <el-icon :size="15"><Check /></el-icon>
          </span>
        </button>
        <div v-if="!allGroups.length" class="ai-mp-empty">{{ $t('ai.297497a9') }}</div>
      </div>
      <button type="button" class="ai-mp-manage" @mousedown.prevent @click="emit('manage')">{{ $t('ai.638b4972') }}</button>
    </template>
  </div>
</template>
