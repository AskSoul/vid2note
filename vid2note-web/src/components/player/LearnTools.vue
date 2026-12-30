<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, CaretBottom, Coin, EditPen, Headset, Hide, Star } from '@element-plus/icons-vue'
import AiTextIcon from './AiTextIcon.vue'
import { learnPrefs, setSentIpa } from '@/stores/learnPrefs'
import { langCapsOf, type LangCaps } from '@/utils/lang'

/** 开源单用户版：本机即最高权限，字幕可编辑 */
const canEdit = computed(() => true)

/**
 * 学习功能栏（共享）：自动滚动 / 收藏（已收藏句）/ 讲解 / 词汇 / 挖空 / 编辑。
 * 主文稿头部与全屏右侧字幕板块（dark）共用同一组功能与顺序。
 * 讲解=「AI」字样图标（点击后可选择一/多句字幕讲解）；笔记=对话气泡图标。
 * 挖空（P1）：主行按词遮蔽点击揭示（toggle，状态 subPrefs.cloze）。
 * 语言能力矩阵（#38，2026-11-28）：挖空/听写/音标/词汇是英语特化件，按 caps 隐藏
 * （非英文视频上这些功能本就静默空转，隐藏死开关）；自动滚动/收藏/讲解/编辑是通用件恒显。
 * 选句模式（pickMode）：整条功能栏替换为选句条——←返回 / 提示（点选自动补齐中间句 · 最多10句）/ 完成，
 * 完成时由父级校验相邻与数量并开讲（emit explain）；← 返回 emit pickExit 退出选句。
 */
const props = withDefaults(
  defineProps<{
    autoScroll: boolean
    view: 'subs' | 'favs' | 'vocab' | 'dict'
    editMode: boolean
    dark?: boolean
    /** 讲解选句模式进行中（整条功能栏替换为选句条） */
    pickMode?: boolean
    /** 已选句数 */
    pickCount?: number
    /** 挖空模式开（P1） */
    cloze?: boolean
    /** 语言能力矩阵（#38）：视频语言 → 英语特化件支持面；缺省按英语渲染（兜底与旧行为一致） */
    caps?: LangCaps
  }>(),
  { dark: false, pickMode: false, pickCount: 0, cloze: false, caps: () => langCapsOf('en') },
)
const emit = defineEmits<{
  (e: 'toggleAuto'): void
  (e: 'view', v: 'subs' | 'favs' | 'vocab' | 'dict'): void
  (e: 'explain'): void
  (e: 'edit'): void
  /** 挖空模式切换（P1） */
  (e: 'toggleCloze'): void
  /** 退出讲解选句模式（选句条 ← 返回） */
  (e: 'pickExit'): void
}>()

/** 功能栏容器（横向滚动：太窄时左右滑动查看，不换行——2026-12-13 用户需求） */
const barEl = ref<HTMLElement | null>(null)

/**
 * 鼠标滚轮 → 横向滚动（2026-12-13）。
 * 桌面窄面板（如 900px 视口两列布局、文稿面板约 330px）下工具行会溢出；
 * 触摸屏 / 触控板可用滑动手势，但**普通鼠标滚轮只能竖着滚**——用户反馈「要能左右滚动查看」。
 * 只在容器真有横向溢出时接管，且只把竖向滚轮转成横向（deltaX 本来就有值的触控板横滑不拦），
 * 避免在没有溢出时抢走父级列表的竖向滚动。
 */
function onWheel(e: WheelEvent) {
  const el = barEl.value
  if (!el) return
  if (el.scrollWidth <= el.clientWidth + 1) return
  if (Math.abs(e.deltaY) <= Math.abs(e.deltaX)) return
  el.scrollLeft += e.deltaY
  e.preventDefault()
}

</script>

<template>
  <div ref="barEl" class="learn-tools" :class="{ dark }" @wheel="onWheel">
    <!-- 讲解选句条：替换整条功能区 -->
    <div v-if="pickMode" class="pick-bar">
      <button class="pb-back" :title="$t('player.6471f85e')" @click="emit('pickExit')">
        <el-icon :size="15"><ArrowLeft /></el-icon>
      </button>
      <span class="pb-hint">
        {{ $t('player.9825310f') }}<span class="pb-rule">{{ $t('player.2a9587bf') }}</span>
        <b v-if="pickCount" class="pb-count">{{ $t('player.680bfb22') }} {{ pickCount }}/10</b>
      </span>
      <span style="flex: 1" />
      <button class="pb-done" :disabled="!pickCount" :title="$t('player.0bc5fc3f')" @click="emit('explain')">{{ $t('player.8bc20e19') }}</button>
    </div>
    <template v-else>
      <button class="lt" :class="{ on: autoScroll }" :title="$t('player.7f092f0b')" @click="emit('toggleAuto')">
        <el-icon :size="14"><CaretBottom /></el-icon>{{ $t('player.cbbb3669') }}
      </button>
      <button class="lt" :class="{ on: view === 'favs' }" :title="$t('player.174a9d29')" @click="emit('view', 'favs')">
        <el-icon :size="14"><Star /></el-icon>{{ $t('player.18ebd318') }}
      </button>
      <button class="lt" :title="$t('player.824ddee8')" @click="emit('explain')">
        <AiTextIcon size="14px" />{{ $t('player.e190b787') }}
      </button>
      <button v-if="props.caps.vocab" class="lt" :class="{ on: view === 'vocab' }" :title="$t('player.3598a566')" @click="emit('view', 'vocab')">
        <el-icon :size="14"><Coin /></el-icon>{{ $t('player.d3d563ad') }}
      </button>
      <button v-if="props.caps.cloze" class="lt" :class="{ on: cloze }" :title="$t('player.94d473c7')" @click="emit('toggleCloze')">
        <el-icon :size="14"><Hide /></el-icon>{{ $t('player.d7419d5c') }}
      </button>
      <button v-if="props.caps.dictation" class="lt" :class="{ on: view === 'dict' }" :title="$t('player.e5d280f9')" @click="emit('view', 'dict')">
        <el-icon :size="14"><EditPen /></el-icon>{{ $t('player.65b0d5bb') }}
      </button>
      <button v-if="props.caps.sentIpa" class="lt" :class="{ on: learnPrefs.sentIpa }" :title="$t('player.3ac278fb')" @click="setSentIpa(!learnPrefs.sentIpa)">
        <el-icon :size="14"><Headset /></el-icon>{{ $t('player.9e4dac4b') }}
      </button>
      <button v-if="canEdit" class="lt" :class="{ on: editMode }" :title="$t('player.136d393d')" @click="emit('edit')">
        <el-icon :size="14"><EditPen /></el-icon>{{ $t('player.7f5cbad9') }}
      </button>
    </template>
  </div>
</template>

<style scoped>
.learn-tools {
  display: flex;
  align-items: center;
  gap: 4px;
  /* 2026-12-13 用户需求「太窄时功能可以左右滚动查看，而不是被挤得换行」：
     原来只在手机/触屏横屏的媒体查询里单行滑动，**桌面视口 >768 但面板很窄**时
     （900px 视口两列布局、文稿面板约 330px）仍走 flex-wrap:wrap 换成两行。
     现在改为容器级口径：永远单行，放不下就横向滚动（放得下时 scrollWidth==clientWidth，不滚）。
     · nowrap + 按钮 flex-shrink:0 → 溢出而不是压缩/换行
     · 隐藏滚动条（与项目其它滚动区一致），靠滑动/滚轮/触控板查看
     · overscroll-behavior-x: contain → 滑到端点不把滚动传给整页（避免整页横移）
     · 触屏惯性滚动 */
  flex-wrap: nowrap;
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: none;
  min-width: 0;
  overscroll-behavior-x: contain;
  -webkit-overflow-scrolling: touch;
}
.learn-tools::-webkit-scrollbar {
  display: none;
}
.lt {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  font-size: 12px;
  padding: 4px 8px;
  border-radius: 7px;
  cursor: pointer;
  font-family: inherit;
  /* 单行滚动前提：按钮按内容宽、不压缩（否则文字会被挤成两行而不是滚动） */
  flex-shrink: 0;
  white-space: nowrap;
}
.lt:hover {
  color: var(--v2n-accent, #3b82f6);
  background: rgba(91, 140, 255, 0.1);
}
.lt.on {
  color: var(--v2n-accent, #3b82f6);
  background: rgba(91, 140, 255, 0.14);
}
/* 深色（全屏面板内） */
.learn-tools.dark .lt {
  color: #9aa3b5;
}
.learn-tools.dark .lt:hover {
  color: #e6e9f2;
  background: rgba(255, 255, 255, 0.08);
}
.learn-tools.dark .lt.on {
  color: #7ea6ff;
  background: rgba(126, 166, 255, 0.14);
}
/* ---------- 讲解选句条 ---------- */
.pick-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  /* 容器现在是 nowrap 滚动容器：选句条占满可用宽、内部靠 ellipsis 收，而不是撑出横向滚动 */
  flex: 1 1 auto;
}
.pb-back {
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  cursor: pointer;
  padding: 3px 7px;
  border-radius: 6px;
  display: inline-flex;
  flex-shrink: 0;
}
.pb-back:hover {
  color: var(--v2n-accent, #3b82f6);
  background: rgba(91, 140, 255, 0.12);
}
.pb-hint {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--v2n-accent, #3b82f6);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.pb-rule {
  font-weight: 400;
  color: var(--v2n-text-dim, #909399);
}
.pb-count {
  margin-left: 6px;
  color: var(--v2n-accent, #3b82f6);
}
.pb-done {
  border: none;
  background: var(--v2n-accent, #3b82f6);
  color: #fff;
  font-size: 12.5px;
  padding: 4px 16px;
  border-radius: 7px;
  cursor: pointer;
  font-family: inherit;
  flex-shrink: 0;
}
.pb-done:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.pb-done:not(:disabled):hover {
  filter: brightness(1.1);
}
/* 深色（全屏面板内） */
.learn-tools.dark .pb-hint {
  color: #7ea6ff;
}
.learn-tools.dark .pb-rule {
  color: #8b93a5;
}
.learn-tools.dark .pb-count {
  color: #7ea6ff;
}
.learn-tools.dark .pb-back {
  color: #9aa3b5;
}
.learn-tools.dark .pb-back:hover {
  color: #e6e9f2;
  background: rgba(255, 255, 255, 0.08);
}
.learn-tools.dark .pb-done {
  background: #3b82f6;
}

/* ---------- 手机端：五个按钮压内边距挤进一行（「文稿」面板约 330px 可用）。
   单行横向滚动现在已是**基础行为**（窄桌面面板同样适用），这里只保留手机端的紧凑内边距；
   触屏横屏（手机/平板）曾单独加过 nowrap+滑动（2026-11-15 真机反馈），基础样式覆盖后无需重复。 ---------- */
@media (max-width: 768px), (orientation: landscape) and (hover: none), (orientation: landscape) and (pointer: coarse) {
  .learn-tools {
    gap: 2px;
  }
  .lt {
    padding: 4px 5px;
    gap: 3px;
  }
}
</style>
