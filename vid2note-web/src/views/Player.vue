<script lang="ts">
import { defineComponent } from 'vue'
import { createPlayerRuntime } from './PlayerRuntime'
import { Back, Check, Clock, Close, Download, ArrowDown, EditPen, RefreshRight, RefreshLeft, Monitor, FullScreen, Loading, View } from '@element-plus/icons-vue'
import { shortTime } from '@/utils/format'
import HistoryDialog from '@/components/player/HistoryDialog.vue'
import { subPrefs, setTranscriptDual } from '@/stores/subPrefs'
import VideoPane from '@/components/player/VideoPane.vue'
import PlayerTopbar from '@/components/player/PlayerTopbar.vue'
import PlayerPaneGroup from '@/components/player/PlayerPaneGroup.vue'
import PlayerAbDialog from '@/components/player/PlayerAbDialog.vue'
import PlayerDownloadDialogs from '@/components/player/PlayerDownloadDialogs.vue'
import CtlIcon from '@/components/player/CtlIcon.vue'
import TranscriptPane from '@/components/player/TranscriptPane.vue'
import SummaryPane from '@/components/player/SummaryPane.vue'
import SummaryEditPane from '@/components/player/SummaryEditPane.vue'
import QuickNotePane from '@/components/player/QuickNotePane.vue'
import MarkdownFuncButtons from '@/components/editor/MarkdownFuncButtons.vue'
import MarkdownOutline from '@/components/editor/MarkdownOutline.vue'
import VideoInfoPane from '@/components/player/VideoInfoPane.vue'
import MindmapPane from '@/components/player/MindmapPane.vue'
import WordPopup from '@/components/player/WordPopup.vue'
import SentNoteDialog from '@/components/player/SentNoteDialog.vue'
import ExplainDialog from '@/components/player/ExplainDialog.vue'
import LearnTools from '@/components/player/LearnTools.vue'
import ContextMenu from '@/components/ContextMenu.vue'
import RegenOptionsDialog from '@/components/RegenOptionsDialog.vue'
import DialogMaxBtn from '@/components/player/DialogMaxBtn.vue'
import DialogResizeHandles from '@/components/player/DialogResizeHandles.vue'

export default defineComponent({
  components: { ArrowDown, Back, Check, Clock, Close, ContextMenu, CtlIcon, DialogMaxBtn, DialogResizeHandles, ExplainDialog, HistoryDialog, LearnTools, Loading, MarkdownFuncButtons, MarkdownOutline, MindmapPane, PlayerAbDialog, PlayerDownloadDialogs, PlayerPaneGroup, PlayerTopbar, QuickNotePane, RegenOptionsDialog, SentNoteDialog, SummaryEditPane, SummaryPane, TranscriptPane, VideoInfoPane, VideoPane, WordPopup },
  setup() {
    const runtime = createPlayerRuntime()
    return { ...runtime, playerCtx: runtime, ArrowDown, Back, Check, Clock, Close, ContextMenu, CtlIcon, DialogMaxBtn, DialogResizeHandles, Download, EditPen, ExplainDialog, FullScreen, HistoryDialog, LearnTools, Loading, MarkdownFuncButtons, MarkdownOutline, MindmapPane, Monitor, PlayerAbDialog, PlayerDownloadDialogs, PlayerPaneGroup, PlayerTopbar, QuickNotePane, RefreshLeft, RefreshRight, RegenOptionsDialog, SentNoteDialog, SummaryEditPane, SummaryPane, TranscriptPane, VideoInfoPane, VideoPane, View, WordPopup, setTranscriptDual, shortTime, subPrefs }
  },
})
</script>

<template src="./Player.template.html"></template>

<style scoped src="./player.css"></style>
<style scoped src="./player-lang.css"></style>
