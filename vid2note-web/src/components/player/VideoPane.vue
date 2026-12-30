<script setup lang="ts">
import { QUALITY_OPTIONS, labelOfTier } from './videoQuality'
import { ArrowLeft, ArrowRight, ChatDotRound, Close, RefreshLeft } from '@element-plus/icons-vue'
import { shortTime } from '@/utils/format'
import { splitWords } from '@/utils/words'
import { type LangCaps, type SubLang, type VideoLang } from '@/utils/lang'
import { type Cue, type ChunkItem } from '@/api/types'
import { subPrefs } from '@/stores/subPrefs'
import { learnPrefs, setChunkHints } from '@/stores/learnPrefs'
import CtlIcon from './CtlIcon.vue'
import VideoPaneMobileOverlay from './VideoPaneMobileOverlay.vue'
import LearnPanel from './LearnPanel.vue'
import SentMenu from './SentMenu.vue'
import { createVideoPaneRuntime } from './VideoPaneRuntime'

const props = defineProps<{
  src: string | null
  streamVideoSrc: string | null
  poster: string | null
  expectedDuration: number | null
  /** 当前句文本（AI 字幕叠加显示，随播放同步） */
  subtitle: string
  /** 双语副字幕当前句文本（''=不显示副字幕行；主副语言相同或译文未就绪时为空） */
  subtitleSec?: string
  /** 视频语言（字幕「自动」档的实际取向，菜单展示用；#38 四向化 ja/ko 只作原文语言标记） */
  videoLang?: VideoLang
  /** 语言能力矩阵（#38）：英语特化件（词块/音标/挖空/听写/词汇）按语种支持面，非英文隐藏；
   *  转发给全屏字幕板块（LearnPanel→LearnTools）并门控设置弹层「词块标注」行 */
  caps?: LangCaps
  /** 字幕译文翻译中标志（字幕菜单对应语言行提示「翻译中…」） */
  subTranslating?: { zh: boolean; en: boolean }
  /** 语言学习模式：字幕单词可点击查词；控制条功能区切换为学习功能 */
  learnMode?: boolean
  /** 学习功能开关状态（控制条按钮高亮同步） */
  learnState?: { repeat?: boolean; abActive?: boolean; maskOn?: boolean }
  /** 遮挡板开关（语言学习模式 S 键） */
  maskOn?: boolean
  /** 遮挡板几何持久化键（笔记 taskId） */
  maskKey?: string | number
  /** AB 复读区间（秒，null=未设置），进度条渲染高亮带 */
  abStart?: number | null
  abEnd?: number | null
  /** 语言学习模式全屏字幕板块：任务 id + 完整 cue（面板自持收藏/笔记/词汇数据） */
  taskId?: number
  cues?: Cue[]
  /** 学习模式字幕叠加的当前句信息（句号/笔记/收藏态，null=尚未进入句子） */
  learnActive?: { no: number; note: string; fav: boolean } | null
  /** 文稿双语同步（字幕菜单「文稿双语」，与文稿字幕始终同状态）：全屏字幕板块句行的副字幕文本（sentIdx → 译文，null=不显示） */
  panelSecTexts?: Map<number, string> | null
  panelMainTexts?: Map<number, string> | null
  /** 整句 IPA（P1）：全屏板块句卡音标行（sent.startIdx → 音标串） */
  panelIpaTexts?: Map<number, string> | null
  /** 挖空模式（P1）：全屏板块主行遮词 */
  panelCloze?: boolean
  /** 视频词频（挖空加权） */
  panelVocabFreq?: Map<string, number> | null
  /** 词块高亮（P1）：句内短语（sent.startIdx → items；null=关闭/未生成） */
  panelChunkItems?: Map<number, ChunkItem[] | null> | null
  /** 句子笔记（sentIdx → 内容）与收藏集合：文稿区与全屏字幕板块共用同一份（父级 Player 持有） */
  sentNotes?: Map<number, string>
  sentFavs?: Set<number>
  /** 单句复读锁定的句下标（sentences 序，-1=未复读）：转发给全屏字幕板块，把高亮/自动滚动钉在复读句 */
  repeatSentIdx?: number
  /** 需求5（2026-11-13）：手机端 overlay 顶部行标题；2026-12-22 起视频上方不再显示标题（保留 prop 兼容调用方） */
  pageTitle?: string
  /** 竖屏全屏态（Player 管理的手势/吸附）：⌄ 顶部钮=收起还原；控制条全屏钮=切换该态 */
  videoFull?: boolean
  /** 同步滚动（文稿/字幕列表跟随播放进度）：顶栏复选框移除后收进控制条设置菜单（2026-11-15） */
  syncScroll?: boolean
}>()
const emit = defineEmits<{
  (e: 'timeupdate', t: number): void
  (e: 'ended'): void
  /** 真实暂停事件（视频轨 pause；观看历史在暂停时立即上报用，2026-11-13） */
  (e: 'pause'): void
  /** 需求5 手机端：overlay ⌄（Player 侧判定：全屏态=收起还原，普通态=返回上一页） */
  (e: 'back'): void
  /** 学习模式开关（控制条常驻按钮，Player 持有状态） */
  (e: 'learnmode'): void
  (e: 'prev'): void
  (e: 'next'): void
  (e: 'update:wide', v: boolean): void
  /** 面板内（学习字幕板块）点句跳转上报：父级按主文稿同语义重钉复读句 */
  (e: 'seek', t: number): void
  /** 听写（P1）：转发全屏板块的播句事件（父级登记句尾自动暂停） */
  (e: 'dictPlay', sent: { s: number; e: number; startIdx: number }): void
  (e: 'lookup', word: string, ev: MouseEvent, context?: string): void
  (e: 'learnrepeat'): void
  (e: 'learnab'): void
  (e: 'learnabpanel'): void
  (e: 'learnabclear'): void
  (e: 'learnmask'): void
  /** 全屏字幕板块内编辑字幕落库后的 cue 整表（父级同步本地状态） */
  (e: 'cues', cues: Cue[]): void
  /** 视频字幕叠加的句子功能动作（AI讲解/收藏/笔记/复制，作用于当前句） */
  (e: 'sentaction', name: 'explain' | 'fav' | 'note' | 'copy'): void
  /** 句菜单（视频叠加/全屏板块）开合上报父级登记暂停租约：true=打开（暂停），false=关闭（可恢复） */
  (e: 'mediapause', v: boolean, id: string): void
  /** 全屏字幕板块内笔记保存 / 收藏切换上报（父级同步文稿区数据，全屏做完立即生效不必刷新） */
  (e: 'notesaved', sentIdx: number, content: string): void
  (e: 'favtoggled', sentIdx: number, fav: boolean): void
  /** 画中画开合上报（canvas 流与回退两条路径都汇到 pip ref）：父级收起视频槽位让其余面板占满 */
  (e: 'pip', v: boolean): void
  /** 全屏板块译文行编辑转发（Player 统一 i18n 整表保存） */
  (e: 'edittranslation', sentIdx: number, lang: SubLang, text: string): void
  /** 同步滚动开关（控制条设置菜单）：Player 持有状态（文稿区三处绑定共用） */
  (e: 'update:syncScroll', v: boolean): void
}>()
const runtime = createVideoPaneRuntime(props, emit)
const { abActive, abMenuOpen, abRangeSet, abStyle, audioRef, autoH, autoStart, blockAutoResume, bufferedPct, buffering } = runtime
const { canLookup, controlsVisible, cur, currentTime, cycleRate, dual, endedState, expanded, fullscreen } = runtime
const { hoverT, hoverX, inImmersive, isEnded, isPlaying, isSuppressing, isWideAspect, isWkPipEnv, loopOne, lpMainLang } = runtime
const { lpSecLang, maskStageEl, maskStageStyle, maskStyle, mediaError, mediaRetry, mirror, mobileCtl, moreOpen, moreTarget } = runtime
const { muted, noteBackgroundStart, nudge, onAudioMeta, onBufferDone, onCanplay, onDualToggle, onEnded, onMainVolChange, onMediaError } = runtime
const { onMeta, onPaneHover, onPaneLeave, onPipLeave, onPipMediaPause, onPipMediaPlay, onPlayState, onProgress, onSeekHover, onSeekLeave } = runtime
const { onSubClickCapture, onSubPointerDown, onSubPointerMove, onSubPointerUp, onSyncScrollToggle, onTimeUpdate, onVideoTap, onVideoWaiting, onWkPipMode, ovNoteHtml } = runtime
const { ovNoteOpen, overlayEl, paneEl, paneVarsStyle, panelBottom, panelEverOpened, panelOpen, pauseAll, pickSub, pip } = runtime
const { pipAutoLeave, pipStay, pipVideoRef, playAll, playedPct, popToggle, qualityLabel, qualityOpen, qualityPref, rate } = runtime
const { rateOpen, replay, resetMask, resumeFromBackground, seekTo, seekWrapEl, setMoreOpen, setOpen, setQuality, setRate } = runtime
const { shortQualityLabel, showControls, sliderVol, startMaskDrag, startMaskResize, startPanelResize, startSeekDrag, streamSrc, subDragging, subOn } = runtime
const { subStyle, toggle, toggleCcSub, toggleFullscreen, toggleLearnPanel, toggleMute, togglePip, total, touchMode, videoAspect } = runtime
const { videoRef, volOpen, volume, widescreen } = runtime
defineExpose({ seekTo, nudge, toggle, isSuppressing, currentTime, isPlaying, pauseAll, playAll, replay, blockAutoResume, fullscreen, toggleFullscreen, expanded, paneEl, noteBackgroundStart, resumeFromBackground, isEnded, cycleRate, toggleMute, togglePip, videoAspect })
</script>

<template>
  <div
    ref="paneEl"
    class="video-pane"
    :class="{ expanded, wide: widescreen && !expanded, mirrored: mirror, 'controls-hidden': !controlsVisible, 'panel-open': panelOpen && inImmersive, 'panel-bottom': panelOpen && inImmersive && panelBottom, 'mobile-ctl': mobileCtl, 'video-full-mode': videoFull, 'is-wide': isWideAspect }"
    :style="{ '--video-aspect': videoAspect, ...paneVarsStyle }"
    @mousemove="onPaneHover"
    @mouseenter="onPaneHover"
    @mouseleave="onPaneLeave"
  >
    <!-- 双流：无声视频（在线代理）+ 本地音轨 -->
    <template v-if="dual && src">
      <video
        ref="videoRef"
        :src="streamSrc!"
        muted
        playsinline
        preload="auto"
        :poster="poster ?? undefined"
        @volumechange="onMainVolChange"
        @timeupdate="onTimeUpdate"
        @ended="onEnded"
        @play="onPlayState"
        @pause="onPlayState"
        @waiting="onVideoWaiting"
        @playing="onBufferDone"
        @canplay="onBufferDone"
        @seeking="buffering = true"
        @seeked="onBufferDone"
        @loadedmetadata="onMeta"
        @loadeddata="onCanplay"
        @progress="onProgress"
        @enterpictureinpicture="pip = true"
        @leavepictureinpicture="pip = false"
        @webkitpresentationmodechanged="onWkPipMode"
        @error="onMediaError"
        @click="onVideoTap"
      />
      <audio ref="audioRef" :src="src" preload="auto" @ended="onEnded" @loadedmetadata="onAudioMeta" @error="onMediaError" />
      <!-- 烧字幕画中画的 canvas 流载体（双流）：藏在面板内 -->
      <video
        ref="pipVideoRef"
        class="pip-stream-video"
        muted
        playsinline
        @enterpictureinpicture="pip = true"
        @leavepictureinpicture="onPipLeave"
        @pause="onPipMediaPause"
        @play="onPipMediaPlay"
      />
    </template>

    <!-- 单媒体：同一套自定义控制条 -->
    <video
      v-else-if="src"
      ref="videoRef"
      :src="src"
      playsinline
      preload="auto"
      :poster="poster ?? undefined"
      @timeupdate="onTimeUpdate"
      @ended="onEnded"
      @play="onPlayState"
      @pause="onPlayState"
      @waiting="buffering = true"
      @playing="buffering = false"
      @seeking="buffering = true"
      @seeked="buffering = false"
      @loadedmetadata="onMeta"
      @loadeddata="onCanplay"
      @progress="onProgress"
      @enterpictureinpicture="pip = true"
      @leavepictureinpicture="pip = false"
      @webkitpresentationmodechanged="onWkPipMode"
      @error="onMediaError"
      @click="onVideoTap"
    />
    <!-- 烧字幕画中画的 canvas 流载体（单流）：藏在面板内（!dual 防止双流任务两分支载体重复渲染） -->
    <video
      v-if="src && !dual"
      ref="pipVideoRef"
      class="pip-stream-video"
      muted
      playsinline
      @enterpictureinpicture="pip = true"
      @leavepictureinpicture="onPipLeave"
      @pause="onPipMediaPause"
      @play="onPipMediaPlay"
    />
    <template v-if="src">
      <div v-if="mediaError" class="buffering">{{ $t('player.9c4c3aeb') }}<span style="cursor:pointer;text-decoration:underline;margin-left:8px" @click="mediaRetry">{{ $t('player.5aade599') }}</span></div>
      <div v-else-if="buffering" class="buffering">{{ $t('player.6a6dd472') }}</div>

      <!-- 播完重播：中央重播按钮（单集循环开启时不会进入播完态）；点按钮或视频任意处重播 -->
      <div v-if="endedState" class="replay-overlay" @click="replay">
        <div class="replay-btn">
          <CtlIcon name="replay" size="2em" />
          <span>{{ $t('player.f1368ebe') }}</span>
        </div>
      </div>

      <!-- 遮挡板（语言学习模式 S 键）：舞台默认铺满面板；字幕板块展开时按视频实际显示区定位，拖动/缩放以舞台为基准 -->
      <div v-if="maskOn" ref="maskStageEl" class="mask-stage" :style="maskStageStyle">
        <div
          class="learn-mask"
          :style="maskStyle"
          :title="$t('player.644d2131')"
          @pointerdown.stop="startMaskDrag"
          @dblclick.stop="resetMask"
        >
          <div class="mask-resize" :title="$t('player.afa6e1fe')" @pointerdown.stop.prevent="startMaskResize" />
          <!-- 触屏小工具钮：双击复位在触屏不可靠、S 键无键盘，常显复位/关闭入口（桌面隐藏仍走原交互） -->
          <div class="mask-tools">
            <button class="mask-tool" :title="$t('player.e0b2e79c')" @pointerdown.stop.prevent @click.stop="resetMask">
              <el-icon><RefreshLeft /></el-icon>
            </button>
            <button class="mask-tool" :title="$t('player.a632685b')" @pointerdown.stop.prevent @click.stop="emit('learnmask')">
              <el-icon><Close /></el-icon>
            </button>
          </div>
        </div>
      </div>

      <!-- AI 字幕叠加（主字幕语言开启时显示当前句）；双语时同一气泡内下方叠加副字幕行（与非学习模式格式一致）；
           学习模式：左侧竖点菜单（打开暂停/收起恢复）+ 上方句号/笔记预览（默认展开），单词可点击查词；
           整个气泡可在视频范围内自由拖动（2D，localStorage 持久化，拖完一拍吞掉幽灵点击防误触查词）；
           贴近进度条时随控制条隐/显沉浮，拖高后位置固定（--sub-sink，见样式与 subLow） -->
      <div
        v-if="subOn && (subtitle || subtitleSec)"
        ref="overlayEl"
        class="subtitle-overlay"
        :class="{ clickable: learnMode, learn: learnMode, dragging: subDragging }"
        :style="subStyle"
        @click.stop
        @click.capture="onSubClickCapture"
        @pointerdown.stop="onSubPointerDown"
        @pointermove.stop="onSubPointerMove"
        @pointerup.stop="onSubPointerUp"
        @pointercancel.stop="onSubPointerUp"
      >
        <template v-if="learnMode">
          <div v-if="learnActive" class="ov-top">
            <!-- 槽位列与竖三点同宽同位：笔记图标/× 在竖三点正上方，数字与字幕条左缘对齐 -->
            <template v-if="learnActive.note">
              <button v-if="ovNoteOpen" class="ov-slot ov-note-close" :title="$t('player.24c7a24a')" @click.stop="ovNoteOpen = false">
                <el-icon><Close /></el-icon>
              </button>
              <button v-else class="ov-slot ov-note-chip" :title="$t('player.3cd3bc5d')" @click.stop="ovNoteOpen = true">
                <el-icon><ChatDotRound /></el-icon>
              </button>
            </template>
            <span v-else class="ov-slot ov-slot-empty" />
            <template v-if="learnActive.note && ovNoteOpen">
              <div class="ov-note-part" :title="$t('player.7c4db9f5')" @click.stop="emit('sentaction', 'note')">
                <div class="note-md" v-html="ovNoteHtml" />
              </div>
            </template>
            <template v-else>
              <span class="ov-no">{{ learnActive.no }}</span>
            </template>
          </div>
          <div class="ov-main">
            <SentMenu
              v-if="learnActive"
              up dark auto-close
              :fav="learnActive?.fav ?? false"
              @open="(v) => emit('mediapause', v, 'ov-menu')"
              @action="(n) => emit('sentaction', n)"
            />
            <div class="ov-text-pill">
              <span
                v-for="(tk, ti) in splitWords(subtitle)"
                :key="ti"
                :class="{ 'w-token': canLookup(tk.text) }"
                @click.stop="canLookup(tk.text) && emit('lookup', tk.text, $event, subtitle)"
              >{{ tk.text }}</span>
              <div v-if="subtitleSec" class="ov-sec">{{ subtitleSec }}</div>
            </div>
          </div>
        </template>
        <template v-else>
          <div class="sub-main">{{ subtitle }}</div>
          <div v-if="subtitleSec" class="sub-sec">{{ subtitleSec }}</div>
        </template>
      </div>

      <!-- 手机端 overlay 顶部行 + ⚙更多底部弹层（2026-12-25 拆到 VideoPaneMobileOverlay） -->
      <VideoPaneMobileOverlay
        v-model:more-open="moreOpen"
        v-model:mirror="mirror"
        v-model:loop-one="loopOne"
        v-model:auto-start="autoStart"
        v-model:pip-stay="pipStay"
        v-model:pip-auto-leave="pipAutoLeave"
        v-model:slider-vol="sliderVol"
        :mobile-ctl="mobileCtl"
        :controls-visible="controlsVisible"
        :dual="dual"
        :video-full="!!videoFull"
        :more-target="moreTarget"
        :quality-options="QUALITY_OPTIONS"
        :quality-pref="qualityPref"
        :auto-label="labelOfTier(autoH)"
        :rate="rate"
        :sub-translating="subTranslating"
        :muted="muted"
        :volume="volume"
        :pip="pip"
        :is-wk-pip-env="isWkPipEnv"
        :caps="caps"
        @back="emit('back')"
        @set-quality="setQuality"
        @set-rate="setRate"
        @pick-sub="pickSub"
        @dual-toggle="onDualToggle"
        @toggle-mute="toggleMute"
        @prev="emit('prev')"
        @next="emit('next')"
        @toggle-pip="togglePip"
        @set-chunk-hints="setChunkHints(learnPrefs.chunkHints)"
      />

      <!-- B 站式控制条：顶部进度条 + 一行操作 -->
      <div class="custom-controls" @click.stop>
        <div
          v-if="!mobileCtl"
          ref="seekWrapEl"
          class="seek-wrap"
          @mousemove="onSeekHover"
          @mouseleave="onSeekLeave"
          @pointerdown.prevent="startSeekDrag"
        >
          <div class="seek-track">
            <div class="seek-buffered" :style="{ width: bufferedPct + '%' }" />
            <div class="seek-played" :style="{ width: playedPct + '%' }" />
            <div v-if="abActive" class="seek-ab" :style="abStyle" :title="$t('player.051f7ab8')" />
            <div class="seek-knob" :style="{ left: playedPct + '%' }" />
          </div>
          <div v-if="hoverT != null" class="seek-tip" :style="{ left: hoverX + 'px' }">
            {{ shortTime(hoverT) }}
          </div>
        </div>


        <div class="ctl-row">
          <!-- 2026-12-05 用户要求：控制条移除上一句/下一句图标（功能保留：快捷键与句菜单仍可用） -->
          <button v-show="false" class="ctl-btn" :data-tip="$t('player.2b28785a')" @click="emit('prev')"><CtlIcon name="prev" size="1.3em" /></button>
          <button class="ctl-btn play-btn" :data-tip="isPlaying ? $t('player.ac6949b1') : $t('player.f8827566')" @click="toggle">
            <CtlIcon :name="isPlaying ? 'pause' : 'play'" size="1.5em" />
          </button>
          <button v-show="false" class="ctl-btn" :data-tip="$t('player.999f2644')" @click="emit('next')"><CtlIcon name="next" size="1.3em" /></button>
          <span class="time">{{ shortTime(cur) }}<span class="time-dur"> / {{ shortTime(total) }}</span></span>
          <span class="bar-spacer" />

          <!-- 清晰度：双流在线模式弹出选档（默认 720P 准高清；自动=按网络状况），单媒体仅展示实际分辨率；
               触屏/板块态用短标签保控制条单行（弹窗内仍是完整档位名） -->
          <div v-if="dual" class="pop-wrap quality-pop">
            <button class="bar-btn" :class="{ active: qualityOpen }" @click.stop="popToggle('quality', $event)">{{ touchMode || panelOpen ? shortQualityLabel : qualityLabel }}</button>
            <div v-if="qualityOpen" class="pop-menu" @click.stop>
              <button
                v-for="o in QUALITY_OPTIONS"
                :key="o.h"
                class="pop-item"
                :class="{ active: qualityPref === o.h }"
                @click="setQuality(o.h)"
              >
                {{ o.label }}
              </button>
              <button class="pop-item" :class="{ active: qualityPref === 0 }" @click="setQuality(0)">
                {{ $t('player.60d551b8') }}{{ labelOfTier(autoH) }})
              </button>
            </div>
          </div>
          <span v-else class="quality-label">{{ touchMode || panelOpen ? shortQualityLabel : qualityLabel }}</span>

          <!-- 倍速 -->
          <div class="pop-wrap ctl-rate">
            <button class="bar-btn" :class="{ active: rateOpen }" @click.stop="popToggle('rate', $event)">{{ rate === 1 ? '1x' : rate + 'x' }}</button>
            <div v-if="rateOpen" class="pop-menu rate-menu" @click.stop>
              <button
                v-for="r in [2, 1.5, 1.25, 1, 0.75, 0.5]"
                :key="r"
                class="pop-item"
                :class="{ active: r === rate }"
                @click="setRate(r)"
              >
                {{ r }}x
              </button>
            </div>
          </div>

              <!-- 字幕弹层已移除（2026-11-15 用户需求：桌面与手机统一用 CC 图标开关）——
                   主/副字幕语言与双语设置收进「设置」弹层字幕组（下方 set-menu 顶部） -->
          <!-- 功能区（2026-11-15 重排，参考手机端 ⚙更多 收纳口径）：CC 字幕快捷开关（两端通用，开=视频语言单语，
               主/副/双语设置在 ⚙更多（手机）/设置弹层字幕组（桌面））；学习模式时追加单句复读/AB/遮挡板；
               音量/设置常驻——同步滚动/镜像/单集循环/自动开播/词块标注/画中画/宽屏/网页全屏收进设置弹层；
               学习模式开关常驻；全屏恒驻 -->
          <button
            class="bar-btn bar-icon btn-cc"
            :class="{ active: subPrefs.sel !== 'off' }"
            :data-tip="subPrefs.sel === 'off' ? $t('player.a97a8ae7') : $t('player.4a129d7b')"
            @click.stop="toggleCcSub"
          >
            <CtlIcon name="cc" />
          </button>
          <template v-if="learnMode">
            <button
              class="bar-btn bar-icon learn-ctl"
              :class="{ active: learnState?.repeat }"
              :data-tip="$t('common.playerTip.repeatOne')"
              @click.stop="emit('learnrepeat')"
            >
              <CtlIcon name="repeatOne" />
            </button>
            <div class="pop-wrap">
              <button
                class="bar-btn bar-icon learn-ctl"
                :class="{ active: learnState?.abActive || abMenuOpen }"
                :data-tip="learnState?.abActive ? $t('player.856924cc') : $t('player.d575a524')"
                @click.stop="popToggle('abmenu', $event)"
              >
                <CtlIcon name="abLoop" />
              </button>
              <!-- AB 复读 hover 菜单（触屏点击开合）：当前区间 / 开始停止 / 选取 / 清除 -->
              <div v-if="abMenuOpen" class="pop-menu ab-menu" @click.stop>
                <span class="ab-menu-range">
                  {{ abRangeSet ? $t('player.8dacaa4a', [shortTime(props.abStart!), shortTime(props.abEnd!)]) : $t('player.fe8cd222') }}
                </span>
                <button
                  v-if="abRangeSet"
                  class="pop-item"
                  :class="{ active: learnState?.abActive }"
                  @click="emit('learnab'); abMenuOpen = false"
                >{{ learnState?.abActive ? $t('player.80677320') : $t('player.e524c6be') }}</button>
                <button class="pop-item" @click="emit('learnabpanel'); abMenuOpen = false">{{ $t('player.c10c7468') }}</button>
                <button v-if="abRangeSet" class="pop-item" @click="emit('learnabclear'); abMenuOpen = false">{{ $t('player.d0325d16') }}</button>
              </div>
            </div>
            <button
              class="bar-btn bar-icon learn-ctl"
              :class="{ active: learnState?.maskOn }"
              :data-tip="$t('common.playerTip.mask')"
              @click.stop="emit('learnmask')"
            >
              <CtlIcon name="mask" />
            </button>
          </template>
          <!-- 画中画（#44/#59 2026-12-04 用户拍板：桌面控制条也放入口，与手机同口径；active 跟随 pip 状态） -->
          <button
            class="bar-btn bar-icon btn-pip desktop-pip"
            :class="{ active: pip }"
            :data-tip="pip ? $t('player.05ab0738') : $t('player.8f9ea993')"
            @click.stop="togglePip()"
          >
            <CtlIcon name="pip" />
          </button>
          <!-- 音量：悬浮竖向滑条，点击图标静音（手机端隐藏，音量在 ⚙更多弹层） -->
          <div class="pop-wrap ctl-vol">
            <button
              class="bar-btn bar-icon btn-vol"
              :class="{ active: muted || volume === 0 || volOpen }"
              :data-tip="muted ? $t('player.676b26a8') : $t('player.1896b44f')"
              @click.stop="popToggle('vol', $event)"
            >
              <CtlIcon :name="muted || volume === 0 ? 'volumeOff' : 'volume'" />
            </button>
            <div v-if="volOpen" class="pop-menu vol-pop" @click.stop>
              <button class="vol-mute" :class="{ active: muted || volume === 0 }" @click.stop="toggleMute()">
                {{ muted || volume === 0 ? $t('player.676b26a8') : $t('player.1896b44f') }}
              </button>
              <span class="vol-num">{{ muted ? 0 : volume }}</span>
              <input v-model.number="sliderVol" class="vol-range" type="range" min="0" max="100" />
            </div>
          </div>

          <!-- 设置面板（2026-11-15 扩容）：同步滚动（顶栏复选框移入）/ 镜像 / 单集循环 / 自动开播 +
               画中画 / 宽屏 / 网页全屏（原行内按钮移入，与手机端 ⚙更多 同口径） -->
          <div class="pop-wrap ctl-set">
            <button class="bar-btn bar-icon" :class="{ active: setOpen }" :data-tip="$t('player.57e797cc')" @click.stop="popToggle('set', $event)"><CtlIcon name="settings" /></button>
            <div v-if="setOpen" class="pop-menu set-menu" @click.stop>
            <template v-if="!setMoreOpen">
              <!-- 常用项第一页：字幕组 + 同步滚动/自动开播/词块标注（2026-11-15 用户需求：不常用项移入「更多选项」二级页） -->
              <div class="set-title">{{ $t('player.fc9d61f9') }}</div>
              <div class="sub-lang-row">
                <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'off' }" @click="pickSub('off')">{{ $t('player.88664e28') }}</button>
                <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="pickSub('zh')">
                  {{ $t('player.75b68401') }}<span v-if="subTranslating?.zh" class="sub-busy">{{ $t('player.6325634e') }}</span>
                </button>
                <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'en' }" @click="pickSub('en')">
                  {{ $t('player.9cf91d55') }}<span v-if="subTranslating?.en" class="sub-busy">{{ $t('player.6325634e') }}</span>
                </button>
              </div>
              <label
                class="set-row sub-dual-row"
                :title="$t('player.ddcd4e84')"
              >
                <span>{{ $t('player.9b6d4e9a') }}</span>
                <input type="checkbox" :checked="subPrefs.dual" @change="onDualToggle($event)" />
              </label>
              <template v-if="subPrefs.dual">
                <div class="sub-lang-row">
                  <span class="sub-lang-label">{{ $t('player.b689cbf3') }}</span>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="subPrefs.sel = 'zh'">{{ $t('player.75b68401') }}</button>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'en' }" @click="subPrefs.sel = 'en'">{{ $t('player.9cf91d55') }}</button>
                </div>
                <div class="sub-lang-row">
                  <span class="sub-lang-label">{{ $t('player.9cc5d356') }}</span>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sec === 'zh' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'zh'">{{ $t('player.75b68401') }}</button>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sec === 'en' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'en'">{{ $t('player.9cf91d55') }}</button>
                </div>
              </template>
              <div class="set-sep" />
              <label class="set-row" :title="$t('player.694711c9')">
                <span>{{ $t('player.ba07577e') }}</span>
                <input type="checkbox" :checked="syncScroll" @change="onSyncScrollToggle($event)" />
              </label>
              <label class="set-row"><span>{{ $t('player.ea3dc998') }}</span><input v-model="autoStart" type="checkbox" /></label>
              <!-- #38：词块标注是英语特化件，非英文视频隐藏（caps 由 Player 按视频语言下发） -->
              <label v-if="caps?.chunkHints ?? true" class="set-row" :title="$t('player.002964c5')">
                <span>{{ $t('player.b9290c44') }}</span>
                <input v-model="learnPrefs.chunkHints" type="checkbox" @change="setChunkHints(learnPrefs.chunkHints)" />
              </label>
              <div class="set-sep" />
              <button class="set-row more-row" @click="setMoreOpen = true">
                <span>{{ $t('player.1063e51b') }}</span>
                <el-icon class="more-arrow"><ArrowRight /></el-icon>
              </button>
            </template>
            <template v-else>
              <!-- 更多选项二级页：不常用功能（2026-11-15 用户需求），顶部返回钮回常用项 -->
              <button class="set-row more-row back-row" @click="setMoreOpen = false">
                <el-icon class="more-arrow"><ArrowLeft /></el-icon>
                <span>{{ $t('player.b16ad8f8') }}</span>
              </button>
              <div class="set-sep" />
              <label class="set-row"><span>{{ $t('player.c9b037ed') }}</span><input v-model="mirror" type="checkbox" /></label>
              <label class="set-row"><span>{{ $t('player.dc22d72d') }}</span><input v-model="loopOne" type="checkbox" /></label>
              <!-- 2026-12-05 用户要求：控制条已有小窗图标入口，设置弹层里的画中画行删除 -->
              <!-- #33 画中画常驻+离开自动开启（仅标准 Document PiP 环境；iOS webkit 通道维持离开即关不渲染） -->
              <template v-if="!isWkPipEnv">
                <label
                  class="set-row"
                  :title="$t('player.48df6c38')"
                ><span>{{ $t('player.bc649f64') }}</span><input v-model="pipStay" type="checkbox" /></label>
                <label
                  class="set-row"
                  :class="{ 'set-row-disabled': !pipStay }"
                  :title="$t('player.93d93afc')"
                ><span>{{ $t('player.9c88ff73') }}</span><input v-model="pipAutoLeave" type="checkbox" :disabled="!pipStay" /></label>
              </template>
            </template>
            </div>
          </div>

          <!-- 学习模式开关（2026-11-15 重绘学士帽图标；手机顶栏移除后的唯一入口，桌面顶栏按钮同步收进此处） -->
          <button
            class="bar-btn bar-icon btn-learn"
            :class="{ active: learnMode }"
            :data-tip="$t('common.playerTip.learnMode')"
            @click.stop="emit('learnmode')"
          >
            <CtlIcon name="learn" />
          </button>
          <!-- ⚙更多 入口已移至 vc-top 右上角（2026-11-14）；画质/倍速/字幕/音量/画中画/上一句下一句/设置开关仍全部收纳于底部弹层 -->
          <!-- 画中画（#44 2026-12-04）：手机控制条功能行直接入口（B 站小窗按钮贴全屏组） -->
          <button
            class="bar-btn bar-icon btn-pip pip-mobile"
            :class="{ active: pip }"
            :data-tip="pip ? $t('player.05ab0738') : $t('player.8f9ea993')"
            @click.stop="togglePip()"
          >
            <CtlIcon name="pip" />
          </button>
          <!-- 全屏：手机端 = 竖屏全屏模式切换（videoFull，非系统全屏）；桌面 = 系统全屏 -->
          <button
            class="bar-btn bar-icon"
            :class="{ active: fullscreen }"
            :data-tip="fullscreen ? $t('player.01c524d7') : $t('player.1622cd55')"
            @click.stop="toggleFullscreen"
          >
            <CtlIcon :name="fullscreen ? 'fullExit' : 'full'" />
          </button>
        </div>
      </div>

      <!-- 手机端恒显细进度条（需求5 二轮，YouTube 式）：贴视频底缘=视频与字幕/总结 sheet 之间，
           控制条隐藏时仍显示；桌面进度条仍在控制条顶部（seek-wrap 二选一渲染，共享拖动逻辑） -->
      <div
        v-if="mobileCtl"
        ref="seekWrapEl"
        class="m-seek"
        @pointerdown.prevent="startSeekDrag"
      >
        <div class="seek-track">
          <div class="seek-buffered" :style="{ width: bufferedPct + '%' }" />
          <div class="seek-played" :style="{ width: playedPct + '%' }" />
          <div v-if="abActive" class="seek-ab" :style="abStyle" :title="$t('player.051f7ab8')" />
          <div class="seek-knob" :style="{ left: playedPct + '%' }" />
        </div>
      </div>

      <!-- 学习模式全屏字幕板块：右侧控制图标（显隐跟随控制条），点击在视频右侧展开字幕板块；
           板块已打开时隐藏（2026-11-04 真机反馈：图标与板块并存显得多余，板块内自带关闭） -->
      <button
        v-if="learnMode && inImmersive && !panelOpen"
        class="learn-side-btn"
        :title="$t('player.fe98b279')"
        @click.stop="toggleLearnPanel"
      >
        <CtlIcon name="transcript" size="1.35em" />
      </button>
      <!-- 底部抽屉（竖屏窄屏）顶部拖动条：调整抽屉高度 30–80vh，松手持久化 -->
      <div
        v-if="panelOpen && inImmersive && panelBottom"
        class="lp-drag-bar"
        :title="$t('player.00d77e9f')"
        @pointerdown.stop="startPanelResize"
      />
      <!-- 面板打开过一次后常驻（v-show 显隐）：反复开关零重建；退出学习模式即刻销毁释放 -->
      <LearnPanel
        v-if="learnMode && inImmersive && panelEverOpened && taskId"
        v-show="panelOpen"
        :task-id="taskId"
        :cues="cues ?? []"
        :cur="cur"
        :pin-sent-idx="repeatSentIdx ?? -1"
        :sec-texts="panelSecTexts ?? null"
        :main-texts="panelMainTexts ?? null"
        :ipa-texts="panelIpaTexts ?? null"
        :cloze="panelCloze ?? false"
        :vocab-freq="panelVocabFreq ?? null"
        :chunk-items="panelChunkItems"
        :notes="sentNotes"
        :favs="sentFavs"
        :dialog-teleport="paneEl ?? null"
        :video-lang="videoLang ?? null"
        :main-lang="lpMainLang"
        :sec-lang="lpSecLang"
        :caps="caps"
        @close="panelOpen = false"
        @seek="(t: number) => { seekTo(t, true); showControls(); emit('seek', t) }"
        @dict-play="(s) => emit('dictPlay', s)"
        @cues="(c: Cue[]) => emit('cues', c)"
        @edit-translation="(i: number, lang: SubLang, t: string) => emit('edittranslation', i, lang, t)"
        @lookup="(w: string, ev: MouseEvent, ctx?: string) => emit('lookup', w, ev, ctx)"
        @mediapause="(v: boolean, id: string) => emit('mediapause', v, id)"
        @notesaved="(i: number, c: string) => emit('notesaved', i, c)"
        @favtoggled="(i: number, f: boolean) => emit('favtoggled', i, f)"
      />
    </template>

    <div v-else class="video-empty muted">{{ $t('player.a7fc8138') }}</div>
  </div>
</template>

<style scoped src="./videopane-1.css"></style>
<style scoped src="./videopane-2.css"></style>
