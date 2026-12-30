<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed } from 'vue'
import { FullScreen, Iphone, SwitchButton } from '@element-plus/icons-vue'
import { placeSubMenu, type RectLike } from './ballMenuPosition'

/**
 * AI 悬浮球子功能菜单（#99 2026-12-26）：
 * 桌面右键 / 手机长按悬浮球展开；首期两项：整页全屏（全局）、手机连接（仅桌面端）。
 * 围绕主球朝屏幕内侧竖排展开并钳制在视口内；按钮 ≥44px 触控目标、图标 + 短标签 + title/aria-label。
 */
const props = defineProps<{
  ballRect: RectLike | null
  isNarrow: boolean
  fullscreen: boolean
}>()

const emit = defineEmits<{
  (e: 'fullscreen'): void
  (e: 'mobile-connect', anchor: RectLike): void
}>()

interface SubItem {
  key: 'fullscreen' | 'mobile-connect'
  label: string
  title: string
  icon: typeof FullScreen
}

const items = computed<SubItem[]>(() => {
  const list: SubItem[] = [
    {
      key: 'fullscreen',
      label: props.fullscreen ? tr('ai.ed6f5d70') : tr('ai.5f26e70b'),
      title: props.fullscreen ? tr('ai.19794e29') : tr('ai.d0c14537'),
      icon: props.fullscreen ? SwitchButton : FullScreen,
    },
  ]
  if (!props.isNarrow) {
    list.push({ key: 'mobile-connect', label: tr('ai.f6ef1549'), title: tr('ai.3ae461d6'), icon: Iphone })
  }
  return list
})

const placement = computed(() =>
  props.ballRect ? placeSubMenu(props.ballRect, items.value.length, window.innerWidth, window.innerHeight) : null,
)
const menuStyle = computed(() =>
  placement.value
    ? { left: `${placement.value.left}px`, top: `${placement.value.top}px`, width: `${placement.value.width}px` }
    : undefined,
)

function onSubClick(it: SubItem, ev: MouseEvent) {
  if (it.key === 'fullscreen') {
    emit('fullscreen')
    return
  }
  const el = ev.currentTarget as HTMLElement | null
  const r = el?.getBoundingClientRect()
  if (!r) return
  emit('mobile-connect', { left: r.left, top: r.top, right: r.right, bottom: r.bottom, width: r.width, height: r.height })
}
</script>

<template>
  <div v-if="ballRect && placement" class="ai-ball-menu" role="menu" :aria-label="$t('ai.9abc7bf5')" :style="menuStyle">
    <button
      v-for="it in items"
      :key="it.key"
      type="button"
      class="ai-sub-ball"
      :data-action="it.key"
      :title="it.title"
      :aria-label="it.title"
      role="menuitem"
      @pointerdown.stop
      @click.stop="onSubClick(it, $event)"
    >
      <el-icon :size="18"><component :is="it.icon" /></el-icon>
      <span class="ai-sub-ball-label">{{ it.label }}</span>
    </button>
  </div>
</template>

<style scoped>
.ai-ball-menu {
  position: fixed;
  z-index: 3000;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.ai-sub-ball {
  box-sizing: border-box;
  width: 56px;
  min-width: 44px;
  height: 56px;
  min-height: 44px;
  padding: 4px 2px;
  border-radius: 14px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--v2n-text);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  cursor: pointer;
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.18);
  transition: transform 0.12s, border-color 0.12s, color 0.12s;
  touch-action: manipulation;
  user-select: none;
  -webkit-user-select: none;
}
.ai-sub-ball:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
  transform: translateY(-1px);
}
.ai-sub-ball:active {
  transform: scale(0.96);
}
.ai-sub-ball-label {
  font-size: 10px;
  line-height: 1.15;
  white-space: nowrap;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>
