<script setup lang="ts">
import type { Cue, NoteVO } from '@/api/types'
import type { Sentence } from '@/utils/transcript'
import ExportPdfDialog from './ExportPdfDialog.vue'
import { injectPlayerDownloads } from '@/composables/usePlayerDownloads'

/**
 * 播放器导出弹层容器（2026-12-25 从 Player.vue 拆出）：
 * 文稿 / 文章 / 字幕 / 总结 / 导图 / 视频 / 音频 下载选项弹窗 + 字幕 PDF 导出弹窗（#102：PDF 入口整合进字幕弹窗）。
 * 弹窗状态与确认逻辑由 usePlayerDownloads 统一持有（Player 提供），这里只负责渲染。
 */
defineProps<{
  taskId: number
  note: NoteVO | null
  sentences: Sentence[]
  cues: Cue[]
  favs: Set<number>
  notes: Map<number, string>
}>()

const dl = injectPlayerDownloads()
const pdfVisible = dl.pdfVisible
</script>

<template>
  <!-- 下载选项弹窗：预填 dlPrefs（设置→下载设置），确认后写回；「下载时弹出选择窗口」关闭时按默认直接下载 -->
  <el-dialog v-model="dl.dlgTxt.visible" :title="$t('player.8a3dd45c')" width="420px" :persistent="false">
    <div class="dl-opt-row"><el-checkbox v-model="dl.dlgTxt.ts">{{ $t('player.44d6a9ff') }}</el-checkbox></div>
    <div class="dl-opt-row">
      <el-checkbox v-model="dl.dlgTxt.spk" :disabled="!dl.dlMultiSpk">{{ $t('player.de9fd685') }}</el-checkbox>
      <span class="dl-opt-hint">{{ dl.dlMultiSpk ? $t('player.97bdc257') : $t('player.106f4aa2') }}</span>
    </div>
    <div class="dl-opt-row">
      <el-checkbox v-model="dl.dlgTxt.bi">{{ $t('player.d5351f4c') }}</el-checkbox>
      <span class="dl-opt-hint">{{ $t('player.200e36ed') }}</span>
    </div>
    <div v-if="dl.dlTxtDual" class="dl-opt-hint">{{ $t('player.f0b65970') }}</div>
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgTxt.fmt">
        <el-radio value="txt">{{ $t('player.c060a3c2') }}</el-radio>
        <el-radio value="docx">{{ $t('player.0761789c') }}</el-radio>
      </el-radio-group>
    </div>
    <template #footer>
      <el-button @click="dl.dlgTxt.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmTxt">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>
  <el-dialog v-model="dl.dlgArticle.visible" :title="$t('player.0c4e6bcd')" width="420px" :persistent="false">
    <div class="dl-opt-row">
      <el-checkbox v-model="dl.dlgArticle.bi">{{ $t('player.53450862') }}</el-checkbox>
      <span class="dl-opt-hint">{{ $t('player.b98885a3') }}</span>
    </div>
    <div class="dl-opt-hint">{{ $t('player.241acc70') }}</div>
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgArticle.fmt">
        <el-radio value="txt">{{ $t('player.c060a3c2') }}</el-radio>
        <el-radio value="docx">{{ $t('player.0761789c') }}</el-radio>
      </el-radio-group>
    </div>
    <template #footer>
      <el-button @click="dl.dlgArticle.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmArticle">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>
  <el-dialog v-model="dl.dlgSrt.visible" :title="$t('player.73c3dcb2')" width="420px" :persistent="false">
    <div class="dl-opt-row">
      <el-checkbox v-model="dl.dlgSrt.bi">{{ $t('player.e4f3b0fe') }}</el-checkbox>
      <span class="dl-opt-hint">{{ $t('player.ae1f8366') }}</span>
    </div>
    <div class="dl-opt-hint">{{ $t('player.56e9a744') }}</div>
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgSrt.fmt">
        <el-radio value="txt">{{ $t('player.f4827f4f') }}</el-radio>
        <el-radio value="docx">{{ $t('player.0761789c') }}</el-radio>
      </el-radio-group>
    </div>
    <template #footer>
      <el-button @click="dl.openSrtPdf">{{ $t('player.50a02acb') }}</el-button>
      <el-button @click="dl.dlgSrt.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmSrt">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>
  <el-dialog v-model="dl.dlgMd.visible" :title="$t('player.c8946f74')" width="420px" :persistent="false">
    <div class="dl-opt-row">
      <el-checkbox v-model="dl.dlgMd.trans" :disabled="!dl.sumDlTrans.value">{{ $t('player.f1b46d34') }}</el-checkbox>
      <span class="dl-opt-hint">{{ dl.sumDlTrans.value ? $t('player.6d476af9', [dl.sumDlTrans.value.langLabel]) : $t('player.80026a08') }}</span>
    </div>
    <div class="dl-opt-row"><el-checkbox v-model="dl.dlgMd.keepTs">{{ $t('player.ff7dab49') }}</el-checkbox></div>
    <div class="dl-opt-hint">{{ $t('player.b7bd34f2') }}</div>
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgMd.fmt">
        <el-radio value="txt">Markdown</el-radio>
        <el-radio value="docx">{{ $t('player.0761789c') }}</el-radio>
      </el-radio-group>
    </div>
    <template #footer>
      <el-button @click="dl.dlgMd.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmMd">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>
  <el-dialog v-model="dl.dlgMap.visible" :title="$t('player.b0b844fa')" width="420px" :persistent="false">
    <div class="dl-opt-row">
      <el-checkbox v-model="dl.dlgMap.trans" :disabled="!dl.mapDlTrans.value">{{ $t('player.f1b46d34') }}</el-checkbox>
      <span class="dl-opt-hint">{{ dl.mapDlTrans.value ? $t('player.6d476af9', [dl.mapDlTrans.value.langLabel]) : $t('player.80026a08') }}</span>
    </div>
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgMap.fmt">
        <el-radio value="png">{{ $t('player.64ea5954') }}</el-radio>
        <el-radio value="svg">{{ $t('player.efd26b11') }}</el-radio>
      </el-radio-group>
    </div>
    <template #footer>
      <el-button @click="dl.dlgMap.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmMap">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>
  <el-dialog v-model="dl.dlgVideo.visible" :title="$t('player.3b9fa2da')" width="420px" :persistent="false">
    <div class="dl-opt-row">
      <el-select v-model="dl.dlgVideo.q" style="width: 100%">
        <el-option :value="0" :label="$t('player.a33ccb34')" />
        <el-option :value="1080" :label="$t('player.9e9378c8')" />
        <el-option :value="720" :label="$t('player.79400faa')" />
        <el-option :value="480" :label="$t('player.8add1488')" />
        <el-option :value="360" :label="$t('player.6bcd9616')" />
      </el-select>
    </div>
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgVideo.fmt">
        <el-radio value="mp4">MP4</el-radio>
        <el-radio value="mkv">MKV</el-radio>
        <el-radio value="ts">TS</el-radio>
      </el-radio-group>
    </div>
    <div class="dl-opt-hint">{{ $t('player.8efe6488') }}</div>
    <template #footer>
      <el-button @click="dl.dlgVideo.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmVideo">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>

  <!-- #63（2026-12-04）：音频格式（原样/M4A/MP3/WAV）；默认取设置值，确认后写回设置 -->
  <el-dialog v-model="dl.dlgAudio.visible" :title="$t('player.8cb4762f')" width="420px" :persistent="false">
    <div class="dl-opt-row">
      <el-radio-group v-model="dl.dlgAudio.fmt" class="audio-fmt-group">
        <el-radio value="source">{{ $t('player.2d95d3f4') }}</el-radio>
        <el-radio value="m4a">{{ $t('player.efcf3cd8') }}</el-radio>
        <el-radio value="mp3">{{ $t('player.bf8e7dff') }}</el-radio>
        <el-radio value="wav">{{ $t('player.d6437c5d') }}</el-radio>
      </el-radio-group>
    </div>
    <div class="dl-opt-hint">{{ $t('player.f2ab799a') }}</div>
    <template #footer>
      <el-button @click="dl.dlgAudio.visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="dl.confirmAudio">{{ $t('player.8b3fe4a9') }}</el-button>
    </template>
  </el-dialog>

  <!-- 字幕 PDF：与学习中心「导出 PDF」同款（样式/范围可调并自动记住，见设置→下载设置） -->
  <ExportPdfDialog
    v-if="note"
    v-model="pdfVisible"
    :task-id="taskId"
    :title="note.title || $t('player.462c6304')"
    :cover-url="note.coverUrl"
    :source-url="note.sourceUrl"
    :sentences="sentences"
    :cues="cues"
    :favs="favs"
    :notes="notes"
  />
</template>

<style scoped>
/* ---------- 下载选项弹窗 ---------- */
.dl-opt-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 8px 0;
}
.dl-opt-hint {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  line-height: 1.5;
}
</style>
