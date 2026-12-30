<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, defineAsyncComponent, defineComponent, h, inject, nextTick, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import { ChatDotRound } from '@element-plus/icons-vue'
import { uiPrefs } from '@/stores/uiPrefs'
import { useDevice } from '@/composables/useDevice'
import { aiPanelOpen } from '@/stores/aiPanel'
import { actionForBinding, eventBinding } from '@/stores/shortcuts'
import { chatHostEl } from '@/composables/chatContext'
import { useAiBallLayout } from './useAiBallLayout'
import { useAiBallMenu } from './useAiBallMenu'
import AiBallMenu from './AiBallMenu.vue'
import {
  AI_BALL_KEY, AI_OPEN_KEY, AI_PANEL_API_KEY, AI_PREVIEW_IMAGE_KEY, AI_ROOT_EL_KEY,
  AI_SHORTCUT_ACTIONS, type AiPanelApi,
} from './aiShellContext'

/**
 * AI 助手同步轻量外壳（阶段 2 懒加载）：
 * - 首屏同步渲染悬浮球 / 子菜单 / 全局快捷键入口 / 开合持久化与刷新恢复最小状态；
 * - 面板主体（AiAssistant.vue，含会话/运行时/布局等重型依赖）改为 defineAsyncComponent 异步块；
 * - 外壳与面板通过 aiShellContext 注入键共享 open/previewImage/rootEl/悬浮球状态，DOM 层级与选择器保持原样。
 */
const { isNarrow } = useDevice()

const AI_OPEN_KEY_LOCAL = 'v2n_ai_open'
const open = ref(false)
let restoreOpenOnMount = false
try {
  restoreOpenOnMount = localStorage.getItem(AI_OPEN_KEY_LOCAL) === '1'
} catch {
  restoreOpenOnMount = false
}
// #61（2026-12-04）：开合状态同步到共享模块，播放器据此暂停/恢复视频
watch(open, (v) => {
  aiPanelOpen.value = v
  try {
    localStorage.setItem(AI_OPEN_KEY_LOCAL, v ? '1' : '0')
  } catch {
    /* ignore */
  }
}, { immediate: true })

const host = computed(() => chatHostEl.value)
const rootEl = ref<HTMLElement | null>(null)
const previewImage = ref<string | null>(null)

/* 悬浮球布局/拖动/贴边/闲置半隐 + 右键/长按子菜单（与面板共享 ball 状态） */
let panelApi: AiPanelApi | null = null
let pendingAction: string | null = null
let pendingJump = false

const ball = useAiBallLayout({
  open,
  toggle: () => toggleOpen(),
  onDragEnd: () => {
    if (open.value) panelApi?.placePanel()
  },
})
const { ballEl, ballPosed, ballOnLeft, ballDragging, ballIdle, ballStyle, resetBallIdle } = ball

const {
  menuOpen: ballMenuOpen, ballRect, connectOpen, connectAnchor, fullscreen: ballFullscreen,
  ballTitle, onPointerDown: ballPointerDown, onClick: ballClick, onContextMenu: ballContextMenu,
  onKeyDown: ballKeyDown, onPointerEnter: ballPointerEnter, fireSubAction: ballSubAction,
} = useAiBallMenu({
  ballEl, open, isNarrow, onBallClick: ball.onBallClick, onBallDown: ball.onBallDown, onBallEnter: ball.onBallEnter,
})

watch(open, (v) => {
  if (v) ballIdle.value = false
  resetBallIdle()
})

provide(AI_OPEN_KEY, open)
provide(AI_PREVIEW_IMAGE_KEY, previewImage)
provide(AI_ROOT_EL_KEY, rootEl)
provide(AI_BALL_KEY, ball)
provide(AI_PANEL_API_KEY, (api: AiPanelApi) => {
  panelApi = api
  if (pendingJump || pendingAction) {
    void nextTick(() => {
      if (pendingJump) {
        pendingJump = false
        api.jumpToBottom()
      }
      if (pendingAction) {
        const action = pendingAction
        pendingAction = null
        api.runShortcut(action)
      }
    })
  }
})

function toggleOpen() {
  open.value = !open.value
  if (open.value) {
    if (panelApi) panelApi.jumpToBottom()
    else pendingJump = true
  }
}

const PanelLoading = defineComponent({
  name: 'AiPanelLoading',
  setup() {
    const openState = inject(AI_OPEN_KEY, ref(false))
    return () => h('div', {
      class: 'ai-panel ai-panel-loading',
      style: openState.value ? 'display:flex;align-items:center;justify-content:center;color:var(--v2n-text-dim)' : 'display:none',
    }, openState.value ? tr('ai.1a124cd9') : '')
  },
})
const AiPanel = defineAsyncComponent({
  loader: () => import('./AiAssistant.vue'),
  loadingComponent: PanelLoading,
  delay: 0,
})
const MobileConnectPopup = defineAsyncComponent(() => import('./MobileConnectPopup.vue'))

/** 确认框打开时忽略 AI 快捷键（避免重复弹新建确认框 / 误关面板） */
function hasOpenConfirmBox(): boolean {
  return !!document.querySelector('.el-overlay.is-message-box, .el-overlay-message-box, .el-message-box')
}

/** 执行 AI 助手快捷键动作；返回 true=已消费（preventDefault + 阻止继续传播） */
function runAiShortcut(action: string): boolean {
  if (action === 'aiToggle') {
    toggleOpen()
    return true
  }
  if (!panelApi) {
    if (action === 'aiStop') return false
    if (action === 'aiNewChat' || action === 'aiFocusInput' || action === 'aiHistory') {
      open.value = true
      pendingAction = action
      return true
    }
    return false
  }
  return panelApi.runShortcut(action)
}

function onKeydown(e: KeyboardEvent) {
  if (e.isComposing) return
  const action = actionForBinding(eventBinding(e))
  if (action && AI_SHORTCUT_ACTIONS.has(action)) {
    if (hasOpenConfirmBox()) return
    if (runAiShortcut(action)) {
      e.preventDefault()
      e.stopPropagation()
    }
    return
  }
  // 面板尚未加载完成时的 Esc 兜底（面板就绪后 Esc 由面板处理弹层/历史/预览优先级）
  if (e.key === 'Escape' && !panelApi && open.value) {
    e.stopPropagation()
    open.value = false
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  // 2026-12-22：刷新页面保持 AI 窗口打开，并恢复进行中的回复（面板加载后重放）
  if (restoreOpenOnMount) {
    open.value = true
    if (panelApi) panelApi.jumpToBottom()
    else pendingJump = true
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  aiPanelOpen.value = false
})
</script>

<template>
  <Teleport :to="host ?? 'body'" :key="host ? 'fs' : 'body'">
    <div ref="rootEl" class="ai-root" :class="{ open, 'no-anim': !uiPrefs.aiPanelAnim }">
      <!-- 悬浮球（#19：真全屏宿主存在即不渲染；网页全屏等由 body 类隐藏；抽屉态打开不渲染球） -->
      <button
        v-if="!host"
        ref="ballEl"
        class="ai-ball"
        :class="{ dragging: ballDragging, idle: ballIdle, onleft: ballOnLeft, posed: ballPosed, 'menu-open': ballMenuOpen }"
        :style="ballStyle"
        :title="ballTitle"
        :aria-label="ballTitle"
        aria-haspopup="menu"
        :aria-expanded="ballMenuOpen"
        @click.stop="ballClick"
        @pointerdown="ballPointerDown"
        @pointerenter="ballPointerEnter"
        @contextmenu.prevent.stop="ballContextMenu"
        @keydown="ballKeyDown"
      >
        <el-icon :size="22"><ChatDotRound /></el-icon>
      </button>
      <AiBallMenu
        v-if="ballMenuOpen && ballRect"
        :ball-rect="ballRect"
        :is-narrow="isNarrow"
        :fullscreen="ballFullscreen"
        @fullscreen="ballSubAction('fullscreen', null)"
        @mobile-connect="(r) => ballSubAction('mobile-connect', r)"
      />
      <MobileConnectPopup
        v-if="connectOpen && connectAnchor && ballRect"
        :anchor-rect="connectAnchor"
        :ball-rect="ballRect"
        @close="ballSubAction('mobile-connect', connectAnchor)"
      />
      <AiPanel />
    </div>
    <!-- 需求 2026-12-05：图片放大查看（点遮罩 / Esc 关闭） -->
    <div v-if="previewImage" class="ai-img-lightbox" @click="previewImage = null">
      <img :src="previewImage" alt="" class="ai-img-zoom" @click.stop />
      <button class="ai-img-zoom-close" :title="$t('ai.6e203f27')" @click="previewImage = null">×</button>
    </div>
  </Teleport>
</template>

<style src="./ai-assistant.css"></style>