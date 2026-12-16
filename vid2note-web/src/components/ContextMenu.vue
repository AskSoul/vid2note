<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { ContextMenuItem } from './contextMenuTypes'

/**
 * #90（2026-12-15）：通用右键菜单壳。
 * 交互口径对齐工作台现有右键菜单：固定定位 + 视口边缘翻转 + 点外部/Esc 关闭。
 * 页面只负责传 items，不再各写一套定位逻辑。
 */

const props = defineProps<{
  visible: boolean
  x: number
  y: number
  items: ContextMenuItem[]
}>()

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

function onDocDown(e: MouseEvent) {
  if (!props.visible) return
  // 右键本身会先/后触发 mousedown：不能把「用来打开菜单的那次右键」当成点外部关掉
  if (e.button === 2) return
  if (el.value && e.target instanceof Node && el.value.contains(e.target)) return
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
})

async function onItem(it: ContextMenuItem) {
  if (it.disabled) return
  try {
    await it.action()
  } finally {
    emit('close')
  }
}
</script>

<template>
  <Teleport to="body">
    <div
      v-if="visible"
      ref="el"
      class="ctx-menu global-ctx"
      :style="{ left: left + 'px', top: top + 'px' }"
      @contextmenu.prevent.stop
      @click.stop
    >
      <template v-for="it in items" :key="it.key">
        <div v-if="it.divider" class="ctx-sep" />
        <button
          class="ctx-item"
          :class="{ danger: it.danger, disabled: it.disabled }"
          :disabled="it.disabled"
          @click="onItem(it)"
        >
          <span class="ctx-check">{{ it.checked ? '✓' : '' }}</span>
          <span class="ctx-label">{{ it.label }}</span>
        </button>
      </template>
    </div>
  </Teleport>
</template>

<style scoped>
/* 复用 main.css 的 .ctx-menu/.ctx-item 视觉，只补勾选位与禁用态 */
.ctx-check {
  width: 14px;
  flex: none;
  font-size: 12px;
  color: var(--v2n-accent, #3a6ff0);
  text-align: center;
}
.ctx-item.disabled {
  opacity: 0.45;
  cursor: default;
}
.ctx-item.danger .ctx-label {
  color: #e45656;
}
</style>
