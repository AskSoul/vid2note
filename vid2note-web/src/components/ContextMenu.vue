<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import type { ContextMenuItem } from './contextMenuTypes'
import ContextQuickBar from './ContextQuickBar.vue'
import type { QuickAction } from '@/utils/taskQuickActions'

/**
 * #90（2026-12-15）：通用右键菜单壳。
 * 交互口径对齐工作台现有右键菜单：固定定位 + 视口边缘翻转 + 点外部/Esc 关闭。
 * 页面只负责传 items，不再各写一套定位逻辑。
 * 2026-12-20：支持图标、二级子菜单（children，悬停/点击展开）与自定义 Teleport 目标（全屏/网页全屏时挂进视频面板）。
 */

const props = withDefaults(defineProps<{
  visible: boolean
  x: number
  y: number
  items: ContextMenuItem[]
  /** 顶部快捷操作条（2026-12-28：任务卡菜单使用；参考 Windows 11 顶部图标行） */
  quickActions?: QuickAction[]
  teleportTo?: string | HTMLElement
}>(), { teleportTo: 'body', quickActions: () => [] })

const emit = defineEmits<{ close: [] }>()
const el = ref<HTMLElement | null>(null)
const left = ref(0)
const top = ref(0)

watch(
  () => [props.visible, props.x, props.y] as const,
  async ([v]) => {
    if (!v) return
    left.value = props.x
    top.value = props.y
    await nextTick()
    const r = el.value?.getBoundingClientRect()
    if (!r) return
    left.value = Math.max(8, Math.min(props.x, window.innerWidth - r.width - 8))
    top.value = Math.max(8, Math.min(props.y, window.innerHeight - r.height - 8))
  },
  { immediate: true },
)

/* ---------- 二级子菜单（悬停展开，点击可切换；离开 220ms 延迟收起） ---------- */
const sub = reactive({ open: false, parentKey: '', x: 0, y: 0, parentLeft: 0 })
const subEl = ref<HTMLElement | null>(null)
const subItems = computed<ContextMenuItem[]>(() => {
  const p = props.items.find((it) => it.key === sub.parentKey)
  return p?.children ?? []
})
let subTimer = 0
function clearSubTimer() {
  window.clearTimeout(subTimer)
}
function openSub(it: ContextMenuItem, e: Event) {
  if (it.disabled || !it.children?.length) return
  clearSubTimer()
  const target = e.currentTarget as HTMLElement | null
  if (!target) return
  const r = target.getBoundingClientRect()
  sub.parentLeft = r.left
  sub.parentKey = it.key
  sub.x = r.right - 4
  sub.y = r.top
  sub.open = true
}
function toggleSub(it: ContextMenuItem, e: Event) {
  if (sub.open && sub.parentKey === it.key) {
    sub.open = false
    return
  }
  openSub(it, e)
}
function scheduleSubClose() {
  clearSubTimer()
  subTimer = window.setTimeout(() => (sub.open = false), 220)
}
function cancelSubClose() {
  clearSubTimer()
}
watch(
  () => [sub.open, sub.x, sub.y, sub.parentKey] as const,
  async ([open]) => {
    if (!open) return
    await nextTick()
    const r = subEl.value?.getBoundingClientRect()
    if (!r) return
    // 右侧放不下翻到父项左侧，再钳回视口
    if (sub.x + r.width > window.innerWidth - 8) sub.x = Math.max(8, sub.parentLeft - r.width + 4)
    sub.y = Math.max(8, Math.min(sub.y, window.innerHeight - r.height - 8))
  },
)
watch(
  () => props.visible,
  (v) => {
    if (!v) sub.open = false
  },
)

function onDocDown(e: MouseEvent) {
  if (!props.visible) return
  // 右键本身会先/后触发 mousedown：不能把「用来打开菜单的那次右键」当成点外部关掉
  if (e.button === 2) return
  if (el.value && e.target instanceof Node && el.value.contains(e.target)) return
  if (subEl.value && e.target instanceof Node && subEl.value.contains(e.target)) return
  emit('close')
}
function onKey(e: KeyboardEvent) {
  if (props.visible && e.key === 'Escape') emit('close')
}
onMounted(() => {
  document.addEventListener('mousedown', onDocDown, true)
  window.addEventListener('keydown', onKey)
})
onBeforeUnmount(() => {
  document.removeEventListener('mousedown', onDocDown, true)
  window.removeEventListener('keydown', onKey)
  clearSubTimer()
})

async function onItem(it: ContextMenuItem) {
  if (it.disabled) return
  try {
    await it.action?.()
  } finally {
    sub.open = false
    emit('close')
  }
}
async function onSubItem(it: ContextMenuItem) {
  if (it.disabled) return
  try {
    await it.action?.()
  } finally {
    sub.open = false
    emit('close')
  }
}
</script>

<template>
  <Teleport :to="teleportTo || 'body'">
    <div
      v-if="visible"
      ref="el"
      class="ctx-menu global-ctx"
      :style="{ left: left + 'px', top: top + 'px' }"
      @contextmenu.prevent.stop
      @click.stop
    >
      <ContextQuickBar v-if="props.quickActions.length" :actions="props.quickActions" @done="emit('close')" />
      <template v-for="it in items" :key="it.key">
        <!-- divider 表示「在本题前面画分隔线」：有 label/children 的项仍要渲染项本体，纯分隔项只画线 -->
        <div v-if="it.divider" class="ctx-sep" />
        <div
          v-if="it.children?.length"
          class="ctx-item has-sub"
          :class="{ disabled: it.disabled, primary: it.primary }"
          @mouseenter="openSub(it, $event)"
          @mouseleave="scheduleSubClose"
          @click.stop="toggleSub(it, $event)"
        >
          <span v-if="it.checked !== undefined" class="ctx-check">{{ it.checked ? '✓' : '' }}</span>
          <el-icon v-if="it.icon" class="ctx-ico"><component :is="it.icon" /></el-icon>
          <span class="ctx-label">{{ it.label }}</span>
          <span class="ctx-arrow">▶</span>
        </div>
        <button
          v-else-if="it.label"
          class="ctx-item"
          :class="{ danger: it.danger, disabled: it.disabled, primary: it.primary, 'is-active': it.checked }"
          :disabled="it.disabled"
          @click="onItem(it)"
        >
          <span v-if="it.checked !== undefined" class="ctx-check">{{ it.checked ? '✓' : '' }}</span>
          <el-icon v-if="it.icon" class="ctx-ico"><component :is="it.icon" /></el-icon>
          <span class="ctx-label">{{ it.label }}</span>
        </button>
      </template>
    </div>

    <!-- 二级子菜单（挂同一 Teleport 目标，fixed 定位与主菜单同一坐标空间） -->
    <div
      v-if="visible && sub.open && subItems.length"
      ref="subEl"
      class="ctx-sub global-ctx-sub"
      :style="{ left: sub.x + 'px', top: sub.y + 'px' }"
      @mouseenter="cancelSubClose"
      @mouseleave="scheduleSubClose"
      @contextmenu.prevent.stop
      @click.stop
    >
      <template v-for="it in subItems" :key="it.key">
        <div v-if="it.divider" class="ctx-sep" />
        <button
          v-if="it.label"
          class="ctx-item"
          :class="{ danger: it.danger, disabled: it.disabled, primary: it.primary, 'is-active': it.checked }"
          :disabled="it.disabled"
          @click="onSubItem(it)"
        >
          <span v-if="it.checked !== undefined" class="ctx-check">{{ it.checked ? '✓' : '' }}</span>
          <el-icon v-if="it.icon" class="ctx-ico"><component :is="it.icon" /></el-icon>
          <span class="ctx-label">{{ it.label }}</span>
        </button>
      </template>
    </div>
  </Teleport>
</template>

<style scoped>
/* 复用 main.css 的 .ctx-menu/.ctx-item 视觉，只补勾选位、图标与禁用态 */
.ctx-check {
  width: 14px;
  flex: none;
  font-size: 12px;
  color: var(--v2n-accent, #3a6ff0);
  text-align: center;
}
.ctx-ico {
  flex: none;
  font-size: 15px;
}
.ctx-label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.ctx-item.disabled {
  opacity: 0.45;
  cursor: default;
}
.ctx-item.danger .ctx-label {
  color: #e45656;
}
</style>
