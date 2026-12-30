<script setup lang="ts">
import { computed } from 'vue'
import { ArrowLeft, ArrowRight, Bottom } from '@element-plus/icons-vue'
import type { HistoryEntry, HistoryGroup } from './types'
import { fmtHistoryTime } from './time'

const props = defineProps<{
  open: boolean
  loading: boolean
  groups: HistoryGroup[]
  activeKey: string
  currentBaseKey: string
  total: number
  expanded: string[]
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'toggle-group', baseKey: string): void
  (e: 'open-item', h: HistoryEntry): void
}>()

const expandedSet = computed(() => new Set(props.expanded))
function isGroupOpen(baseKey: string): boolean {
  return expandedSet.value.has(baseKey)
}

/** 2026-12-22：历史标题被截断时，鼠标悬浮横向滚动展示完整名称（未截断不滚动；移开复位） */
function onHistoryTitleEnter(e: MouseEvent) {
  const outer = e.currentTarget as HTMLElement | null
  if (!outer) return
  const inner = outer.querySelector<HTMLElement>('.ai-history-title-inner')
  if (!inner) return
  const dist = inner.scrollWidth - outer.clientWidth
  if (dist <= 2) return
  // 循环滚动一轮距离 = 文本宽 + 间距 32px；约 45px/s，限 3~14s
  const travel = inner.scrollWidth + 32
  outer.style.setProperty('--mq-dur', `${Math.min(14, Math.max(3, travel / 45)).toFixed(2)}s`)
  outer.classList.add('is-marquee')
}
function onHistoryTitleLeave(e: MouseEvent) {
  const outer = e.currentTarget as HTMLElement | null
  outer?.classList.remove('is-marquee')
}
</script>

<template>
  <div v-if="open" class="ai-history-mask" @click="emit('close')" />
  <div v-if="open" class="ai-history" @click.stop>
    <div class="ai-history-head">
      <button class="ai-head-btn" :title="$t('ai.fbc69643')" :aria-label="$t('ai.fbc69643')" @click="emit('close')">
        <el-icon :size="18"><ArrowLeft /></el-icon>
      </button>
      <span class="ai-history-title">{{ $t('ai.51e32339') }}</span>
      <span class="ai-history-count">{{ total }}</span>
    </div>
    <div class="ai-history-list">
      <div v-if="loading" class="ai-history-empty">{{ $t('ai.93b3eed4') }}</div>
      <div v-else-if="!groups.length" class="ai-history-empty">{{ $t('ai.08682522') }}</div>
      <template v-else>
      <div
        v-for="g in groups"
        :key="g.baseKey"
        class="ai-history-group"
        :class="{ 'is-current': g.baseKey === currentBaseKey, 'is-open': isGroupOpen(g.baseKey) }"
      >
        <button
          class="ai-history-group-head"
          :aria-expanded="isGroupOpen(g.baseKey)"
          @click="emit('toggle-group', g.baseKey)"
        >
          <el-icon class="ai-history-caret" :size="12">
            <ArrowRight v-if="!isGroupOpen(g.baseKey)" />
            <Bottom v-else />
          </el-icon>
          <span class="ai-history-group-name" @mouseenter="onHistoryTitleEnter" @mouseleave="onHistoryTitleLeave"><span class="ai-history-title-inner" :data-text="g.label"><span class="ai-history-title-text">{{ g.label }}</span></span></span>
          <span class="ai-history-group-count">{{ g.items.length }}</span>
        </button>
        <div v-if="isGroupOpen(g.baseKey)" class="ai-history-group-items">
          <button
            v-for="h in g.items"
            :key="h.pageKey"
            class="ai-history-item"
            :class="{ 'is-current': h.pageKey === activeKey }"
            @click="emit('open-item', h)"
          >
            <span class="ai-history-item-title" @mouseenter="onHistoryTitleEnter" @mouseleave="onHistoryTitleLeave"><span class="ai-history-title-inner" :data-text="h.title || $t('ai.56a517a3')"><span class="ai-history-title-text">{{ h.title || $t('ai.56a517a3') }}</span></span></span>
            <span class="ai-history-item-meta">
              <span v-if="h.pageKey === activeKey" class="ai-history-item-current">{{ $t('ai.18021eab') }}</span>
              <span class="ai-history-item-time">{{ fmtHistoryTime(h.updatedAt) }}</span>
            </span>
          </button>
        </div>
      </div>
      </template>
    </div>
  </div>
</template>
