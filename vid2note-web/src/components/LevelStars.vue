<script setup lang="ts">
import { computed } from 'vue'
import { levelLabel, levelStar, levelTier, starsOf, isJlptLevel, type LevelFull } from '@/utils/level'

/**
 * 难度徽标共享组件（2026-11-16 三态化，2026-11-19 加 cefr）：star=纯星级（只星无人话）/ plain=纯人话 / cefr=CEFR 原档 / full=星+人话完整展示。
 * 素材库卡片按 uiPrefs.levelDisplay 三态传入（off 由调用方 v-if 不渲染）；
 * 筛选弹层 2026-11-20 #26c 起跟随设置四态（旧固定 full 口径废除）；full 现仅作为兜底/未定级场景。
 * 工作台卡片徽标行内纯文本 levelBadge（不用本组件）。
 * 档位配色：1-2 绿=入门 / 3 蓝=进阶 / 4 橙=中高 / 5 红=挑战 / 未分级灰（levelTier 单点口径）。
 */
const props = withDefaults(
  defineProps<{ level: string | null | undefined; mode?: LevelFull; compact?: boolean }>(),
  { mode: 'full', compact: false },
)

const tier = computed(() => levelTier(props.level))
const stars = computed(() => {
  const s = levelStar(props.level)
  return s ? starsOf(s) : ''
})
const label = computed(() => levelLabel(props.level))
/** cefr 模式文本=后端原档（CEFR A1~C2；日语 JLPT N5~N1，均不合并档位） */
const cefr = computed(() => (levelStar(props.level) ? (isJlptLevel(props.level) ? `JLPT ${props.level}` : (props.level as string)) : ''))
/** 未定级（null/非法）不渲染；三态模式总有一个非空 span */
const visible = computed(() => !!stars.value || !!label.value)
</script>

<template>
  <span v-if="visible" class="lv-tier" :class="[`tier-${tier}`, { compact }]" :title="isJlptLevel(level) ? levelLabel(level) : level ?? undefined">
    <template v-if="mode === 'star'">
      <span class="stars">{{ stars }}</span>
    </template>
    <template v-else-if="mode === 'plain'">
      <span class="lv-label">{{ label }}</span>
    </template>
    <template v-else-if="mode === 'cefr'">
      <span class="lv-label">{{ cefr }}</span>
    </template>
    <template v-else>
      <span class="stars">{{ stars }}</span>
      <span class="lv-label">{{ label }}</span>
    </template>
  </span>
</template>

<style scoped>
.lv-tier {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border-radius: 4px;
  padding: 0 6px;
  font-size: 11px;
  line-height: 18px;
  font-weight: 600;
  white-space: nowrap;
  vertical-align: baseline;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.lv-tier.compact {
  padding: 0 4px;
  font-size: 10px;
  line-height: 16px;
}
.stars {
  letter-spacing: -1px; /* 五槽星紧凑排布（卡片小字号下省宽） */
}
/* 分档配色：1-2 绿=入门 / 3 蓝=进阶 / 4 橙=中高 / 5 红=挑战 / 未分级灰 */
.tier-basic {
  background: var(--el-color-success-light-9);
  color: var(--el-color-success);
}
.tier-mid {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}
.tier-upper {
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
}
.tier-high {
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
}
.tier-none {
  background: var(--el-color-info-light-9);
  color: var(--el-color-info);
}
</style>
