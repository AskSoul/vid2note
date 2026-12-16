<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { ChatDotRound, CopyDocument, Star, StarFilled } from '@element-plus/icons-vue'
import AiTextIcon from './AiTextIcon.vue'

/**
 * 句子功能菜单（共享）：竖三点按钮 → 弹出 AI讲解 / 收藏 / 笔记 / 复制 四个功能图标。
 * 句行（SentRow）与视频 AI 字幕叠加（VideoPane 学习模式）共用；up=true 时弹层向上展开（视频底部）。
 * autoClose（视频叠加专用）：按钮+弹层视作一个区域，鼠标离开整块 220ms 后自动收起
 * （跨缝隙进入另一块会取消；与查词悬浮窗同策略，配合父级开→暂停/收起→恢复播放）。
 */
const props = withDefaults(
  defineProps<{
    dark?: boolean
    /** 弹层向上展开（字幕叠加位于视频底部） */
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
})
onBeforeUnmount(() => {
  window.clearTimeout(closeTimer)
  document.removeEventListener('pointerdown', onDocDown, true)
})
</script>

<template>
  <div ref="anchorEl" class="menu-anchor" @click.stop @mouseenter="cancelClose" @mouseleave="armClose">
    <button
      class="menu-btn"
      :class="{ open, dark }"
      title="句子功能：AI讲解 / 收藏 / 笔记 / 复制"
      @click.stop="toggle"
    >
      <svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true">
        <circle cx="12" cy="5" r="2" />
        <circle cx="12" cy="12" r="2" />
        <circle cx="12" cy="19" r="2" />
      </svg>
    </button>
    <div v-if="open" class="sent-menu" :class="{ up, dark }" @mouseleave="onPopLeave">
      <button class="sm-btn" title="AI 讲解（可选择句子，可提问，保存后存为笔记）" @click.stop="onAction('explain')">
        <AiTextIcon size="15px" />
      </button>
      <button
        class="sm-btn"
        :class="{ on: fav }"
        :title="fav ? '取消收藏' : '收藏这个句子'"
        @click.stop="onAction('fav')"
      >
        <el-icon :size="15"><StarFilled v-if="fav" /><Star v-else /></el-icon>
      </button>
      <button class="sm-btn" title="查看/编辑笔记" @click.stop="onAction('note')">
        <el-icon :size="15"><ChatDotRound /></el-icon>
      </button>
      <button class="sm-btn" title="复制这个句子" @click.stop="onAction('copy')">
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
