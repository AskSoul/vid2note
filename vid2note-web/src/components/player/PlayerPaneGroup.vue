<script lang="ts">
import { defineComponent, getCurrentInstance, type ComponentPublicInstance, type PropType } from 'vue'
import { Check, Clock, EditPen, FullScreen, Loading, Monitor, RefreshLeft, RefreshRight } from '@element-plus/icons-vue'
import { subPrefs, setTranscriptDual } from '@/stores/subPrefs'
import { learnPrefs } from '@/stores/learnPrefs'
import { useUiLang } from '@/i18n'
import type { SlotKey } from '@/composables/playerTypes'
import VideoPane from '@/components/player/VideoPane.vue'
import TranscriptPane from '@/components/player/TranscriptPane.vue'
import SummaryPane from '@/components/player/SummaryPane.vue'
import SummaryEditPane from '@/components/player/SummaryEditPane.vue'
import QuickNotePane from '@/components/player/QuickNotePane.vue'
import MarkdownFuncButtons from '@/components/editor/MarkdownFuncButtons.vue'
import MarkdownOutline from '@/components/editor/MarkdownOutline.vue'
import VideoInfoPane from '@/components/player/VideoInfoPane.vue'
import MindmapPane from '@/components/player/MindmapPane.vue'
import SummarySyncButton from '@/components/player/SummarySyncButton.vue'
import SummarySyncConflictDialog from '@/components/player/SummarySyncConflictDialog.vue'
import LearnTools from '@/components/player/LearnTools.vue'
import { langBadgeOf, langFullName } from '@/utils/translationUi'
import type { PlayerCtx } from './PlayerTypes'

/**
 * 播放器槽位面板（top/bottom/right 三段合一）：每个槽位保留完整 VideoPane / 总结导图 / 文稿 DOM；
 * 按 pos 注入槽位名，运行时通过 ctx props 复用 Player 运行时绑定（含 ref 绑定与事件）。
 * Player.vue 的 player.css 为 scoped 样式：给子组件复用父组件 __scopeId，保证槽位内 DOM 命中同一作用域样式。
 */
export default defineComponent({
  name: 'PlayerPaneGroup',
  components: {
    LearnTools, Loading, MarkdownFuncButtons, MarkdownOutline, MindmapPane, QuickNotePane,
    SummaryEditPane, SummaryPane, SummarySyncButton, SummarySyncConflictDialog, TranscriptPane, VideoInfoPane, VideoPane,
  },
  props: {
    pos: { type: String as PropType<SlotKey>, required: true },
    ctx: { type: Object as PropType<PlayerCtx>, required: true },
  },
  setup(props) {
    const inst = getCurrentInstance()
    const parentScope = (inst?.parent?.type as { __scopeId?: string } | undefined)?.__scopeId
    const selfType = inst?.type as { __scopeId?: string } | undefined
    if (parentScope && selfType) selfType.__scopeId = parentScope
    const topTouchListeners = {
      touchstart: props.ctx.onVfUpStart,
      touchmove: props.ctx.onVfUpMove,
      touchend: props.ctx.onVfUpEnd,
      touchcancel: props.ctx.onVfUpEnd,
    }
    const setSumEditApiRef = (el: Element | ComponentPublicInstance | null) => {
      props.ctx.setSumEditApi(el as Parameters<PlayerCtx['setSumEditApi']>[0])
    }
    const setSumReaderApiRef = (el: Element | ComponentPublicInstance | null) => {
      props.ctx.setSumReaderApi(el as Parameters<PlayerCtx['setSumReaderApi']>[0])
    }
    const setQuickNoteApiRef = (el: Element | ComponentPublicInstance | null) => {
      props.ctx.setQuickNoteApi(el as Parameters<PlayerCtx['setQuickNoteApi']>[0])
    }
    const onTabChange = (n: string | number) => {
      props.ctx.switchTab(n as unknown as 'info' | 'summary' | 'map' | 'quick')
    }
    const onTranscriptDualChange = (v: string | number | boolean) => setTranscriptDual(!!v)
    const uiLang = useUiLang()
    return {
      ...props.ctx,
      uiLang,
      Check, Clock, EditPen, FullScreen, Loading, Monitor, RefreshLeft, RefreshRight,
      subPrefs, learnPrefs, langBadgeOf, langFullName, setTranscriptDual, topTouchListeners,
      setSumEditApiRef, setSumReaderApiRef, setQuickNoteApiRef, onTabChange, onTranscriptDualChange,
    }
  },
})
</script>

<template>
      <section
        v-if="note"
        :ref="pos === 'top' ? 'panelVideoEl' : undefined"
        class="pane-slot"
        :class="[`slot-${pos}`, slots[pos] === 'video' ? 'panel-video' : slots[pos] === 'summary' ? 'panel-summary' : 'panel-transcript', { 'drag-over': isDropTarget(pos), 'pip-video-off': pipOn && slots[pos] === 'video' }]"
        :style="pos === 'top' ? [topVideoMaxH ? { '--video-max-h': topVideoMaxH } : undefined, slots[pos] === 'video' ? vfPaneStyle : undefined] : undefined"
        @dragover.prevent="dropTarget = pos"
        @dragleave="dropTarget === pos && (dropTarget = null)"
        @drop.prevent="onDropTo(pos)"
        v-on="pos === 'top' ? topTouchListeners : undefined"
      >
        <div class="slot-grip" draggable="true" @dragstart="onDragStart(pos, $event)" @dragend="onDragEnd">
          <span class="grip-dots">⠿</span>{{ panelLabels[slots[pos]] }}
        </div>
        <div class="slot-body">
          <VideoPane
            v-if="slots[pos] === 'video'"
            ref="videoPane"
            :src="mediaUrl"
            :stream-video-src="note.streamVideoUrl"
            :poster="note.coverFileUrl || coverSrcFor(note.coverUrl, taskId)"
            :expected-duration="note.duration"
            :subtitle="subMainText"
            :subtitle-sec="subSecText"
            :video-lang="videoLang"
            :caps="langCaps"
            :sub-translating="subTranslating"
            :wide="wideMode"
            :learn-mode="learnMode"
            :learn-state="{ repeat: sentenceRepeat, abActive: ab.active, maskOn }"
            :repeat-sent-idx="sentenceRepeat ? repeatSentIdx : -1"
            :mask-on="maskOn"
            :mask-key="taskId"
            :ab-start="ab.a"
            :ab-end="ab.b"
            @timeupdate="onTimeUpdate"
            @seek="onPanelSeek"
            :page-title="note?.title || $t('player.462c6304')"
            :video-full="videoFull"
            v-model:sync-scroll="syncScroll"
            @back="onVcBack"
            @learnmode="learnMode = !learnMode"
            @pause="onWatchPause"
            @ended="onWatchEnded"
            @prev="onPrevCue"
            @next="onNextCue"
            @lookup="onLookup"
            @learnrepeat="toggleSentenceRepeat"
            @learnab="toggleAb"
            @learnabpanel="openAbPanel"
            @learnabclear="clearAbRange"
            @learnmask="toggleMask"
            @update:wide="onWide"
            :task-id="taskId"
            :cues="cues"
            :sent-notes="sentNotes"
            :sent-favs="sentFavs"
            :learn-active="learnActiveInfo"
            :panel-sec-texts="sentSecMap"
            :panel-main-texts="sentMainMap"
            :panel-ipa-texts="sentIpaMap"
            :panel-cloze="clozeOn"
            :panel-vocab-freq="vocabFreqMap"
            :panel-chunk-items="sentChunkMap"
            @dict-play="onDictPlay"
            @sentaction="onOverlayAction"
            @cues="(c) => (cues = c)"
            @mediapause="onMediaPause"
            @notesaved="onNoteSaved"
            @favtoggled="onFavToggled"
            @pip="pipOn = $event"
            @edittranslation="onEditTranslation"
          />
          <div v-else-if="slots[pos] === 'summary'" :ref="setSumPanelRef" class="tabs-panel" :class="[`sum-head-${sumHeadMode}`, { 'sum-head-en': uiLang === 'en' }]">
            <div class="tabs-regen">
              <span v-if="!(tab === 'summary' && note.summaryMd && !sumEditing)" class="tabs-regen-spacer" />
              <label
                v-if="tab === 'summary' && note.summaryMd && !sumEditing"
                class="sum-loc"
                :title="$t('player.4115d395')"
              >
                <el-switch v-model="sumSeekOn" size="small" />
                <span>{{ $t('player.7972003b') }}</span>
              </label>
              <span v-if="regenState" class="regen-chip">
                <el-icon class="is-loading"><Loading /></el-icon>{{ regenState.detail || $t('player.e7fd759e') }}
              </span>
              <template v-else-if="sumEditing && tab === 'summary'">
                <MarkdownFuncButtons
                  :mode="sumEditMode"
                  :outline-available="true"
                  :tools-available="sumEditMode !== 'read'"
                  :tools-open="sumToolsOpen"
                  :outline-open="sumOutlineOpen"
                  @cycle-mode="cycleSumEditMode()"
                  @open-outline="sumOutlineOpen = !sumOutlineOpen"
                  @toggle-tools="toggleSumTools()"
                />
                <el-button
                  text
                  size="small"
                  :icon="Check"
                  :disabled="!sumEditApi"
                  :title="$t('player.1800e1fd')"
                  @click="onSumEditDone()"
                >{{ $t('player.8bc20e19') }}</el-button>
              </template>
              <template v-else-if="tab === 'quick'">
                <MarkdownFuncButtons
                  :mode="quickMode"
                  :outline-available="quickHasContent"
                  :tools-available="quickMode !== 'read'"
                  :tools-open="quickToolsOpen"
                  :outline-open="quickOutlineOpen"
                  @cycle-mode="quickCycleMode()"
                  @open-outline="quickOutlineOpen = !quickOutlineOpen"
                  @toggle-tools="quickToggleTools()"
                />
                <el-button text size="small" :icon="Monitor" :title="quickNoteApi?.expanded ? $t('player.e7294624') : $t('player.f0823f2e')" @click="quickNoteApi?.toggleExpanded()">{{ quickNoteApi?.expanded ? $t('player.e7294624') : $t('player.f0823f2e') }}</el-button>
                <el-button text size="small" :icon="FullScreen" :title="$t('player.9ebc5039')" @click="quickNoteApi?.toggleFullscreen()">{{ $t('player.9ebc5039') }}</el-button>
              </template>
              <template v-else>
                <MarkdownFuncButtons
                  v-if="tab === 'summary' && note.summaryMd"
                  :mode="null"
                  :outline-available="sumReadHasOutline"
                  :outline-open="sumReadOutlineOpen"
                  :tools-available="false"
                  @open-outline="sumReadOutlineOpen = !sumReadOutlineOpen"
                />
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="Clock"
                  :disabled="!!regenState"
                  :title="$t('player.8268c73d')"
                  @click="histVisible = true"
                >{{ $t('player.5ba766de') }}</el-button>
                <el-button
                  v-if="canEdit && tab === 'summary'"
                  text
                  size="small"
                  :icon="EditPen"
                  :title="sumShownVersion ? $t('player.5eca3743', [langFullName(sumShownLang)]) : $t('player.cfdb4056')"
                  @click="startSumEdit"
                >{{ $t('player.7f5cbad9') }}</el-button>
                <button
                  v-if="canEdit && tab === 'summary'"
                  type="button"
                  class="sum-lang-btn is-active"
                  :class="{ 'is-loading': sumTranslating }"
                  data-lang-btn="summary-toggle"
                  :disabled="sumTranslating"
                  :aria-busy="sumTranslating"
                  :aria-label="sumToggleTip"
                  :title="sumToggleTip"
                  @click="onSummaryLangClick()"
                >
                  <el-icon v-if="sumTranslating" class="is-loading"><Loading /></el-icon>
                  <span v-else class="lang-badge">{{ sumToggleBadge || $t('player.ff8195a9') }}</span>
                </button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  :title="$t('player.8507138b')"
                  @click="askRegen(tab === 'map' ? 'mindmap' : 'summary')"
                >{{ $t('player.8507138b') }}</el-button>
                <template v-if="tab === 'map'">
                  <button
                    v-if="canEdit"
                    type="button"
                    class="sum-lang-btn is-active"
                    :class="{ 'is-loading': mapTranslating }"
                    data-lang-btn="map-toggle"
                    :disabled="mapTranslating"
                    :aria-busy="mapTranslating"
                    :aria-label="mapToggleTip"
                    :title="mapToggleTip"
                    @click="onMapLangClick()"
                  >
                    <el-icon v-if="mapTranslating" class="is-loading"><Loading /></el-icon>
                    <span v-else class="lang-badge">{{ mapToggleBadge || $t('player.ff8195a9') }}</span>
                  </button>
                  <el-button text size="small" :icon="RefreshLeft" :title="$t('player.f4da0baf')" @click="mapPane?.resetView()">{{ $t('player.39d711f9') }}</el-button>
                  <el-button text size="small" :icon="Monitor" :title="mapPane?.expanded ? $t('player.e7294624') : $t('player.f0823f2e')" @click="mapPane?.toggleExpanded()">{{ mapPane?.expanded ? $t('player.e7294624') : $t('player.f0823f2e') }}</el-button>
                  <el-button text size="small" :icon="FullScreen" :title="$t('player.9ebc5039')" @click="mapPane?.toggleFullscreen()">{{ $t('player.9ebc5039') }}</el-button>
                </template>
              </template>
            </div>
            <el-tabs v-model="tab" @tab-change="onTabChange">
              <!-- #60（2026-12-04）：简介（全名称/作者/发布时间/订阅/简介）；排在内容总结左侧 -->
              <el-tab-pane :label="$t('player.e153ec09')" name="info">
                <VideoInfoPane :note="note" :fmt-published="fmtPublished" />
              </el-tab-pane>
              <el-tab-pane :label="$t('player.9f9010cf')" name="summary">
                <div class="tab-pane-wrap">
                  <div class="tab-scroll" data-select-scope>
                    <SummaryEditPane
                      v-if="sumEditing"
                      :ref="setSumEditApiRef"
                      :task-id="note.taskId"
                      :initial-md="sumEditText"
                      :base-revision="sumEditTarget === 'source' ? note.summaryRevision : note.translation?.summaryVersions?.[sumEditTarget]?.revision"
                      :mode="sumEditMode"
                      :tools-open="sumToolsOpen"
                      :target="sumEditTarget === 'source' ? 'source' : 'translation'"
                      :lang="sumEditTarget === 'source' ? null : sumEditTarget"
                      @update:tools-open="sumToolsOpen = $event"
                      @outline-change="onSumEditOutline"
                      @saved="onSumEditSaved"
                      @done="finishSumEdit"
                    />
                    <SummaryPane
                      v-else-if="sumDisplayMd"
                      :ref="setSumReaderApiRef"
                      :md="sumDisplayMd"
                      :seek-on="sumSeekOn"
                      :ts-mode="sumTsMode"
                      :stale="!!note.summaryStale"
                      :fallback-reason="note.summaryFallbackReason"
                      @seek="onSumSeek"
                    />
                    <el-empty
                      v-else
                      :description="$t('player.05bb364d')"
                      :image-size="80"
                    >
                      <el-button v-if="canEdit" :disabled="!!regenState" @click="startSumEdit">{{ $t('player.de001f55') }}</el-button>
                      <el-button v-if="canEdit && cues.length" type="primary" :disabled="!!regenState" @click="startRegen(['summary'])">{{ $t('player.413dedda') }}</el-button>
                    </el-empty>
                  </div>
                  <SummarySyncButton
                    v-if="!sumEditing && sumSyncVisible"
                    :busy="sumSyncBusy"
                    :lang-label="sumShownVersion?.langLabel ?? ''"
                    @sync="syncSummaryTranslate()"
                  />
                  <MarkdownOutline
                    v-if="tab === 'summary'"
                    :open="sumEditing ? sumOutlineOpen : sumReadOutlineOpen"
                    :headings="sumOutlineHeadings"
                    @update:open="onSumOutlineOpen"
                    @select="onSumOutlineSelect"
                  />
                </div>
              </el-tab-pane>
              <el-tab-pane :label="$t('player.8c28124f')" name="map">
                <div class="tab-scroll map-scroll" data-select-scope>
                  <MindmapPane v-if="mapActivated" ref="mapPane" :tree="mapDisplayTree" :stale="!!note.mapStale" :map-error="note.mapError" @seek="onSumSeek" />
                  <span v-else class="muted">{{ $t('player.6a6dd472') }}</span>
                </div>
              </el-tab-pane>
              <el-tab-pane :label="$t('player.61aa10b5')" name="quick">
                <div class="tab-pane-wrap">
                  <div class="tab-scroll quick-scroll" data-select-scope>
                    <QuickNotePane :ref="setQuickNoteApiRef" :task-id="note.taskId" :external-controls="true" />
                  </div>
                  <MarkdownOutline
                    v-if="tab === 'quick'"
                    :open="quickOutlineOpen"
                    :headings="quickOutlineHeadings"
                    @update:open="quickOutlineOpen = $event"
                    @select="onQuickOutlineSelect"
                  />
                </div>
              </el-tab-pane>
            </el-tabs>
          </div>
          <div v-else class="transcript-panel">
            <div class="transcript-header">
              <span>{{ $t('player.4337700c') }}</span>
              <div class="transcript-tools">
                <span v-if="regenerating('transcript')" class="regen-chip">
                  <el-icon class="is-loading"><Loading /></el-icon>{{ regenState?.detail || $t('player.e7fd759e') }}
                </span>
                <el-radio-group v-model="transcriptMode" size="small" class="mode-toggle" :title="$t('player.dc75c171')">
                  <el-radio-button value="subtitle">{{ $t('player.fc9d61f9') }}</el-radio-button>
                  <el-radio-button value="article">{{ $t('player.debf4810') }}</el-radio-button>
                </el-radio-group>
                <div
                  class="dual-toggle"
                  :title="$t('player.6f8ef250')"
                  @click="onDualToggleClick($event)"
                >
                  <span>{{ $t('player.f9a55b25') }}</span>
                  <el-switch
                    size="small"
                    :model-value="subPrefs.transcriptDual"
                    @change="onTranscriptDualChange"
                  />
                </div>
                <el-button
                  v-if="canEdit && !learnMode"
                  text
                  size="small"
                  class="regen-btn"
                  :type="editMode ? 'primary' : 'default'"
                  :icon="editMode ? Check : EditPen"
                  @click="editMode = !editMode"
                >{{ editMode ? $t('player.f083bd38') : $t('player.7f5cbad9') }}</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  class="regen-btn"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen('transcript')"
                >{{ $t('player.8507138b') }}</el-button>
              </div>
            </div>
            <!-- 学习功能栏（与全屏字幕板块同款）：自动滚动/已收藏句/讲解/词汇/编辑 -->
            <div v-if="learnMode" class="learn-tools-row">
              <LearnTools
                :auto-scroll="syncScroll"
                :view="transView"
                :edit-mode="editMode"
                :caps="langCaps"
                :pick-mode="transPickMode"
                :pick-count="transPicked.size"
                @toggle-auto="syncScroll = !syncScroll"
                @view="onToolView"
                @explain="onToolExplain"
                @edit="onToolEdit"
                @pick-exit="exitTransPick"
                :cloze="clozeOn"
                @toggle-cloze="subPrefs.cloze = !subPrefs.cloze"
              />
            </div>
            <TranscriptPane
              :cues="cues"
              :sentences="sentences"
              :active-idx="activeIdx"
              :sync-scroll="syncScroll"
              :mode="transcriptMode"
              :learn-mode="learnMode"
              :favs="sentFavs"
              :notes="sentNotes"
              :edit-mode="editMode"
              :view="transView"
              :vocab-words="vocabWords"
              :task-id="taskId"
              :sec-texts="sentSecMap"
              :main-texts="sentMainMap"
              :ipa-texts="sentIpaMap"
              :cloze="clozeOn"
              :vocab-freq="vocabFreqMap"
              :chunk-items="sentChunkMap"
              @dict-play="onDictPlay"
              :video-lang="videoLang"
              :main-lang="mainLang"
              :sec-lang="transcriptSecLang"
              :pick-mode="transPickMode"
              :picked="transPicked"
              @select="onSelect"
              @lookup="onLookup"
              @action="onSentAction"
              @edit-sentence="onEditSentence"
              @edit-translation="onEditTranslation"
              @gen-vocab="genVocab"
              @pick="onTransPick"
              @mediapause="onMediaPause"
            />
          </div>
        </div>
        <SummarySyncConflictDialog
          v-model="sumSyncConflictVisible"
          :source-updated-at="sumSyncConflictLang ? note.translation?.summaryVersions?.[sumSyncConflictLang]?.sourceUpdatedAt : null"
          :trans-updated-at="sumSyncConflictLang ? note.translation?.summaryVersions?.[sumSyncConflictLang]?.transUpdatedAt : null"
          :lang-label="sumSyncConflictLangLabel"
          @confirm="onSyncConflictConfirm"
        />
      </section>

</template>
