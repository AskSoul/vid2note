<script setup lang="ts">
import { ArrowDown } from '@element-plus/icons-vue'
import CtlIcon from './CtlIcon.vue'
import { subPrefs } from '@/stores/subPrefs'
import { learnPrefs } from '@/stores/learnPrefs'

/**
 * VideoPane 手机端 overlay（2026-12-25 从 VideoPane.vue 拆出）：
 * 顶部行（⌄ 返回/收起 + ⚙更多，不再显示视频标题）+ ⚙更多底部弹层（画质/倍速/字幕/音量/上一句下一句/设置开关）。
 * 复用与桌面控制条相同的状态与回调（由 VideoPane 传入），DOM 结构与 class 名保持不变。
 */
defineProps<{
  mobileCtl: boolean
  controlsVisible: boolean
  dual: boolean
  videoFull: boolean
  moreTarget: string | HTMLElement
  qualityOptions: { h: number; label: string }[]
  qualityPref: number
  autoLabel: string
  rate: number
  subTranslating?: { zh: boolean; en: boolean } | null
  muted: boolean
  volume: number
  pip: boolean
  isWkPipEnv: boolean
  caps?: { chunkHints?: boolean } | null
}>()

const emit = defineEmits<{
  (e: 'back'): void
  (e: 'set-quality', h: number): void
  (e: 'set-rate', r: number): void
  (e: 'pick-sub', sel: 'off' | 'zh' | 'en' | 'auto'): void
  (e: 'dual-toggle', ev: Event): void
  (e: 'toggle-mute'): void
  (e: 'prev'): void
  (e: 'next'): void
  (e: 'toggle-pip'): void
  (e: 'set-chunk-hints'): void
}>()

const moreOpen = defineModel<boolean>('moreOpen', { required: true })
const mirror = defineModel<boolean>('mirror', { required: true })
const loopOne = defineModel<boolean>('loopOne', { required: true })
const autoStart = defineModel<boolean>('autoStart', { required: true })
const pipStay = defineModel<boolean>('pipStay', { required: true })
const pipAutoLeave = defineModel<boolean>('pipAutoLeave', { required: true })
const sliderVol = defineModel<number>('sliderVol', { required: true })
</script>

<template>
  <!-- 手机端 overlay 顶部行：⌄ 返回/收起；显隐与控制条同生命周期（2026-12-22 起手机端不再显示视频标题） -->
  <div v-if="mobileCtl" class="vc-top" :class="{ 'controls-hidden': !controlsVisible }" @click.stop>
    <button class="vc-back" :title="videoFull ? $t('player.2ace5a31') : $t('player.4fbcedbf')" @click.stop="emit('back')">
      <el-icon :size="22" :style="{ transform: videoFull ? 'rotate(180deg)' : 'none' }"><ArrowDown /></el-icon>
    </button>
    <!-- ⚙更多 移到视频右上角：弹层面板入口，显隐随控制条同生命周期 -->
    <span class="vc-spacer" />
    <button class="bar-btn bar-icon vc-more" :class="{ active: moreOpen }" :data-tip="$t('common.more')" @click.stop="moreOpen = true">
      <CtlIcon name="settings" />
    </button>
  </div>

  <!-- ⚙更多 = 底部弹层面板：B站式点选列表 -->
  <Teleport :to="moreTarget">
    <div v-if="moreOpen" class="more-mask" @click.stop="moreOpen = false" />
    <div v-if="moreOpen" class="more-sheet" @click.stop>
      <div class="ms-handle" />
      <div class="ms-scroll">
        <div v-if="dual" class="ms-group">
          <div class="ms-title">{{ $t('player.72c7aed5') }}</div>
          <div class="ms-opts">
            <button
              v-for="o in qualityOptions"
              :key="o.h"
              class="ms-opt"
              :class="{ active: qualityPref === o.h }"
              @click="emit('set-quality', o.h)"
            >{{ o.label }}</button>
            <button class="ms-opt" :class="{ active: qualityPref === 0 }" @click="emit('set-quality', 0)">
              {{ $t('player.60d551b8') }}{{ autoLabel }})
            </button>
          </div>
        </div>
        <div class="ms-group">
          <div class="ms-title">{{ $t('player.14995bb0') }}</div>
          <div class="ms-opts">
            <button
              v-for="r in [2, 1.5, 1.25, 1, 0.75, 0.5]"
              :key="r"
              class="ms-opt"
              :class="{ active: r === rate }"
              @click="emit('set-rate', r)"
            >{{ r }}x</button>
          </div>
        </div>
        <div class="ms-group">
          <div class="ms-title">{{ $t('player.fc9d61f9') }}</div>
          <div class="ms-opts">
            <button class="ms-opt" :class="{ active: subPrefs.sel === 'off' }" @click="emit('pick-sub', 'off')">{{ $t('player.88664e28') }}</button>
            <button class="ms-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="emit('pick-sub', 'zh')">
              {{ $t('player.75b68401') }}<span v-if="subTranslating?.zh">{{ $t('player.6325634e') }}</span>
            </button>
            <button class="ms-opt" :class="{ active: subPrefs.sel === 'en' }" @click="emit('pick-sub', 'en')">
              {{ $t('player.9cf91d55') }}<span v-if="subTranslating?.en">{{ $t('player.6325634e') }}</span>
            </button>
          </div>
          <label
            class="ms-row"
            :title="$t('player.772562d5')"
          >
            <span>{{ $t('player.9b6d4e9a') }}</span>
            <input type="checkbox" :checked="subPrefs.dual" @change="emit('dual-toggle', $event)" />
          </label>
          <template v-if="subPrefs.dual">
            <div class="ms-sub-row">
              <span>{{ $t('player.b689cbf3') }}</span>
              <button class="ms-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="subPrefs.sel = 'zh'">{{ $t('player.75b68401') }}</button>
              <button class="ms-opt" :class="{ active: subPrefs.sel === 'en' }" @click="subPrefs.sel = 'en'">{{ $t('player.9cf91d55') }}</button>
            </div>
            <div class="ms-sub-row">
              <span>{{ $t('player.9cc5d356') }}</span>
              <button class="ms-opt" :class="{ active: subPrefs.sec === 'zh' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'zh'">{{ $t('player.75b68401') }}</button>
              <button class="ms-opt" :class="{ active: subPrefs.sec === 'en' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'en'">{{ $t('player.9cf91d55') }}</button>
            </div>
          </template>
        </div>
        <div class="ms-group">
          <div class="ms-title">{{ $t('player.623311d4') }}</div>
          <div class="ms-opts ms-vol-line">
            <button class="ms-opt" :class="{ active: muted || volume === 0 }" @click="emit('toggle-mute')">
              {{ muted || volume === 0 ? $t('player.676b26a8') : $t('player.1896b44f') }}
            </button>
            <input v-model.number="sliderVol" class="ms-vol-range" type="range" min="0" max="100" />
          </div>
        </div>
        <div class="ms-group ms-actions">
          <button class="ms-opt" @click="emit('prev'); moreOpen = false">{{ $t('player.2b28785a') }}</button>
          <button class="ms-opt" @click="emit('next'); moreOpen = false">{{ $t('player.999f2644') }}</button>
          <button class="ms-opt" :class="{ active: pip }" @click="emit('toggle-pip'); moreOpen = false">
            {{ pip ? $t('player.05ab0738') : $t('player.8f9ea993') }}
          </button>
        </div>
        <div class="ms-group">
          <label class="ms-row"><span>{{ $t('player.c9b037ed') }}</span><input v-model="mirror" type="checkbox" /></label>
          <label class="ms-row"><span>{{ $t('player.dc22d72d') }}</span><input v-model="loopOne" type="checkbox" /></label>
          <label class="ms-row"><span>{{ $t('player.ea3dc998') }}</span><input v-model="autoStart" type="checkbox" /></label>
          <!-- #33 画中画常驻+离开自动开启（仅标准 Document PiP 环境；iOS 维持离开即关不渲染） -->
          <template v-if="!isWkPipEnv">
            <label class="ms-row" :title="$t('player.40b06365')">
              <span>{{ $t('player.bc649f64') }}</span><input v-model="pipStay" type="checkbox" />
            </label>
            <label class="ms-row" :class="{ 'ms-row-disabled': !pipStay }" :title="$t('player.1d91f454')">
              <span>{{ $t('player.9c88ff73') }}</span><input v-model="pipAutoLeave" type="checkbox" :disabled="!pipStay" />
            </label>
          </template>
          <label
            v-if="caps?.chunkHints ?? true"
            class="ms-row"
            :title="$t('player.002964c5')"
          >
            <span>{{ $t('player.b9290c44') }}</span>
            <input v-model="learnPrefs.chunkHints" type="checkbox" @change="emit('set-chunk-hints')" />
          </label>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
/* 顶部行：⌄ 返回/收起 + ⚙更多；显隐与控制条同生命周期 */
.vc-top {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  z-index: 6;
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 8px 12px 22px;
  background: linear-gradient(rgba(0, 0, 0, 0.6), transparent);
  transition: opacity 0.2s ease;
}
.vc-top.controls-hidden {
  opacity: 0;
  pointer-events: none;
}
.vc-back {
  border: none;
  background: transparent;
  color: #fff;
  display: inline-flex;
  padding: 4px;
  cursor: pointer;
}
.vc-spacer {
  flex: 1;
}
.vc-more {
  flex: none;
}
.bar-btn {
  background: none;
  border: none;
  color: #d7dbe4;
  font-size: 1em;
  padding: 0.3em 0.6em;
  cursor: pointer;
  white-space: nowrap;
  border-radius: 4px;
  line-height: 1;
}
.bar-btn:hover {
  color: #fff;
  background: rgba(255, 255, 255, 0.12);
}
.bar-icon {
  font-size: 1.2em;
  text-align: center;
  letter-spacing: 0;
}
.vc-more.bar-icon {
  font-size: 1.45em;
  padding: 0.3em 0.35em;
}
.bar-btn.active {
  color: var(--v2n-accent, #3b82f6);
}
.ctl-svg {
  display: block;
  transition: transform 0.25s cubic-bezier(0.34, 1.56, 0.64, 1);
}
/* ⚙更多底部弹层：遮罩 + 面板 */
.more-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: rgba(0, 0, 0, 0.45);
}
.more-sheet {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 3001;
  max-height: 72%;
  display: flex;
  flex-direction: column;
  background: #1d2027;
  color: #e5e9f2;
  border-radius: 14px 14px 0 0;
  box-shadow: 0 -8px 30px rgba(0, 0, 0, 0.4);
  padding-bottom: env(safe-area-inset-bottom, 0px);
}
.ms-handle {
  flex: none;
  width: 44px;
  height: 4px;
  border-radius: 2px;
  background: rgba(255, 255, 255, 0.3);
  margin: 8px auto 2px;
}
.ms-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 6px 16px 14px;
}
.ms-group {
  padding: 8px 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}
.ms-group:last-child {
  border-bottom: none;
}
.ms-title {
  font-size: 13px;
  color: #9aa3b5;
  margin-bottom: 8px;
}
.ms-opts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.ms-opt {
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: transparent;
  color: #e5e9f2;
  border-radius: 16px;
  padding: 6px 14px;
  font-size: 13px;
  cursor: pointer;
}
.ms-opt.active {
  background: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
  color: #fff;
  font-weight: 600;
}
.ms-opt:disabled {
  opacity: 0.4;
}
.ms-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 0;
  font-size: 14px;
  cursor: pointer;
}
.ms-sub-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  font-size: 13px;
  color: #9aa3b5;
}
.ms-sub-row .ms-opt {
  padding: 4px 12px;
  font-size: 12px;
}
.ms-vol-line {
  align-items: center;
}
.ms-vol-range {
  flex: 1;
  min-width: 0;
  accent-color: var(--v2n-accent, #3b82f6);
}
.ms-actions .ms-opt {
  flex: 1;
  text-align: center;
}
.ms-row-disabled {
  opacity: 0.45;
}
</style>
