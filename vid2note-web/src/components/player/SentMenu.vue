<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ChatDotRound, CopyDocument, Star, StarFilled } from '@element-plus/icons-vue'
import AiTextIcon from './AiTextIcon.vue'

/**
 * 句子功能菜单（共享）：竖三点按钮 → 弹出 AI讲解 / 收藏 / 笔记 / 复制 四个功能图标。
 * 句行（SentRow）与视频 AI 字幕叠加（VideoPane 学习模式）共用；up=true 时优先向上展开（句行默认在按钮上方）。
 * 展开方向按「裁剪容器内可用空间」自动翻转：优先方向放不下（如首行上方、末行下方、面板底部）就换另一侧，
 * 保证功能条始终完整可见。
 * autoClose（视频叠加专用）：按钮+弹层视作一个区域，鼠标离开整块 220ms 后自动收起
 * （跨缝隙进入另一块会取消；与查词悬浮窗同策略，配合父级开→暂停/收起→恢复播放）。
 */
const props = withDefaults(
  defineProps<{
    dark?: boolean
    /** 优先在按钮上方展开（放不下时自动翻到下方） */
    up?: boolean
    /** 收藏高亮（已收藏星标实心金色） */
    fav?: boolean
    /** 区域离开自动收起（视频字幕叠加用） */
    autoClose?: boolean
  }>(),
  { dark: false, up: false, fav: false, autoClose: false },
)
const emit = defineEmits<{
  (e: 'action', name: 'explain' | 'fav' | 'note' | 'copy'): void
  /** 菜单开合（父组件据此切换行的置顶类/暂停恢复播放） */
  (e: 'open', v: boolean): void
}>()

const open = ref(false)
const anchorEl = ref<HTMLElement>()
const btnEl = ref<HTMLElement>()
const popEl = ref<HTMLElement>()
/** 当前实际展开方向（true=按钮上方；打开时先按 up 偏好，测量可用空间后自动翻转） */
const placeUp = ref(props.up)
let closeTimer: number | undefined
function close() {
  window.clearTimeout(closeTimer)
  if (!open.value) return
  open.value = false
  emit('open', false)
}
function toggle() {
  open.value = !open.value
  if (!open.value) window.clearTimeout(closeTimer)
  emit('open', open.value)
}
/** 按最近裁剪容器（滚动面板/视频面板/视口）的上下可用空间决定展开方向：完整展示优先 */
function calcPlacement() {
  if (!open.value || !btnEl.value || !popEl.value) return
  const br = btnEl.value.getBoundingClientRect()
  const mh = popEl.value.getBoundingClientRect().height
  let top = 0
  let bottom = window.innerHeight
  let p: HTMLElement | null = anchorEl.value?.parentElement ?? null
  while (p && p !== document.body && p !== document.documentElement) {
    const cs = getComputedStyle(p)
    if (/(auto|scroll|hidden|clip)/.test(cs.overflowY)) {
      const r = p.getBoundingClientRect()
      top = Math.max(top, r.top)
      bottom = Math.min(bottom, r.bottom)
    }
    p = p.parentElement
  }
  const gapBelow = 2
  const gapAbove = 4
  const spaceAbove = br.top - top - gapAbove
  const spaceBelow = bottom - br.bottom - gapBelow
  if (props.up) {
    if (spaceAbove >= mh) placeUp.value = true
    else if (spaceBelow >= mh) placeUp.value = false
    else placeUp.value = spaceAbove >= spaceBelow
  } else {
    if (spaceBelow >= mh) placeUp.value = false
    else if (spaceAbove >= mh) placeUp.value = true
    else placeUp.value = spaceAbove > spaceBelow
  }
}
function onWinScrollOrResize() {
  if (open.value) calcPlacement()
}
/** 区域离开：autoClose 走 220ms 缓冲（移回按钮/弹层取消），句行维持移出弹层立即收起 */
function armClose() {
  if (!props.autoClose) return
  window.clearTimeout(closeTimer)
  closeTimer = window.setTimeout(close, 220)
}
function cancelClose() {
  window.clearTimeout(closeTimer)
}
function onPopLeave() {
  if (props.autoClose) armClose()
  else close()
}
/** autoClose 触屏无 mouseleave：点区域外收起。仅在菜单打开中注册 document 监听
 *  （文稿 1400+ 句行共用本组件，常驻监听会堆积数千个；打开中的菜单至多一两个） */
function onDocDown(e: MouseEvent) {
  if (!props.autoClose || !open.value) return
  const t = e.target
  if (t instanceof Element && anchorEl.value?.contains(t)) return
  close()
}
function onAction(name: 'explain' | 'fav' | 'note' | 'copy') {
  close()
  emit('action', name)
}
watch(open, (v) => {
  if (props.autoClose && v) document.addEventListener('pointerdown', onDocDown, true)
  else document.removeEventListener('pointerdown', onDocDown, true)
  if (v) {
    placeUp.value = props.up
    window.addEventListener('scroll', onWinScrollOrResize, true)
    window.addEventListener('resize', onWinScrollOrResize)
    nextTick(calcPlacement)
  } else {
    window.removeEventListener('scroll', onWinScrollOrResize, true)
    window.removeEventListener('resize', onWinScrollOrResize)
  }
})
onBeforeUnmount(() => {
  window.clearTimeout(closeTimer)
  document.removeEventListener('pointerdown', onDocDown, true)
  window.removeEventListener('scroll', onWinScrollOrResize, true)
  window.removeEventListener('resize', onWinScrollOrResize)
})
</script>

<template>
  <div ref="anchorEl" class="menu-anchor" @click.stop @mouseenter="cancelClose" @mouseleave="armClose">
    <button
      ref="btnEl"
      class="menu-btn"
      :class="{ open, dark }"
      :title="$t('player.2a7e1fac')"
      @click.stop="toggle"
    >
      <svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true">
        <circle cx="12" cy="5" r="2" />
        <circle cx="12" cy="12" r="2" />
        <circle cx="12" cy="19" r="2" />
      </svg>
    </button>
    <div v-if="open" ref="popEl" class="sent-menu" :class="{ up: placeUp, dark }" @mouseleave="onPopLeave">
      <button class="sm-btn" :title="$t('player.1e2e56f7')" @click.stop="onAction('explain')">
        <AiTextIcon size="15px" />
      </button>
      <button
        class="sm-btn"
        :class="{ on: fav }"
        :title="fav ? $t('player.11762f33') : $t('player.fb055e29')"
        @click.stop="onAction('fav')"
      >
        <el-icon :size="15"><StarFilled v-if="fav" /><Star v-else /></el-icon>
      </button>
      <button class="sm-btn" :title="$t('player.45e64d47')" @click.stop="onAction('note')">
        <el-icon :size="15"><ChatDotRound /></el-icon>
      </button>
      <button class="sm-btn" :title="$t('player.461ed308')" @click.stop="onAction('copy')">
        <el-icon :size="15"><CopyDocument /></el-icon>
      </button>
    </div>
  </div>
</template>

<style scoped>
.menu-anchor {
  position: relative;
  flex-shrink: 0;
}
.menu-btn {
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  opacity: 0.55;
  cursor: pointer;
  padding: 3px 4px;
  border-radius: 6px;
  line-height: 1;
  display: inline-flex;
}
.menu-btn:hover,
.menu-btn.open {
  opacity: 1;
}
.menu-btn:hover {
  color: var(--v2n-accent, #3b82f6);
  background: rgba(91, 140, 255, 0.12);
}
.sent-menu {
  position: absolute;
  left: 0;
  top: calc(100% + 2px);
  z-index: 60;
  display: flex;
  gap: 2px;
  padding: 4px;
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 8px;
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.16);
}
/* 弹层紧贴按钮上方（视频叠加按钮随字幕字号放大，固定 26px 会被高按钮盖住） */
.sent-menu.up {
  top: auto;
  bottom: calc(100% + 4px);
}
.sm-btn {
  width: 28px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: none;
  color: var(--v2n-text, #303133);
  cursor: pointer;
  border-radius: 6px;
}
.sm-btn:hover {
  background: rgba(91, 140, 255, 0.12);
  color: var(--v2n-accent, #3b82f6);
}
.sm-btn.on {
  color: #f59e0b;
}
/* 深色（全屏面板 / 视频字幕叠加内） */
.menu-btn.dark {
  color: #9aa3b5;
}
.menu-btn.dark:hover {
  color: #7ea6ff;
  background: rgba(126, 166, 255, 0.15);
}
.sent-menu.dark {
  background: #23273a;
  border-color: #3a4059;
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.5);
}
.sent-menu.dark .sm-btn {
  color: #d7dbe4;
}
.sent-menu.dark .sm-btn:hover {
  background: rgba(126, 166, 255, 0.18);
  color: #7ea6ff;
}
</style>
