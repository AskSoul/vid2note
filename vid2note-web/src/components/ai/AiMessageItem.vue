<script setup lang="ts">
import { t as tr } from '@/i18n'
import { CircleCheck, CollectionTag, Delete, DocumentCopy, EditPen, Warning } from '@element-plus/icons-vue'
import type { ChatMsg, ConfirmCard, WorkItem } from './types'
import { fmtMsgTime } from './time'
import AiWorkTimeline from './AiWorkTimeline.vue'

defineProps<{
  msg: ChatMsg
  index: number
  viewingHistory: boolean
  streaming: boolean
  editingIdx: number
  editText: string
  lastUserIdx: number
  thinkExpanded: boolean
  streamingNow: boolean
  summaryText: string
  bubbleHtml: string
}>()

const emit = defineEmits<{
  (e: 'toggle-think'): void
  (e: 'toggle-work-item', w: WorkItem): void
  (e: 'confirm', c: ConfirmCard, approved: boolean): void
  (e: 'copy', m: ChatMsg): void
  (e: 'remove-assistant', i: number): void
  (e: 'open-image', src: string): void
  (e: 'start-edit', i: number): void
  (e: 'cancel-edit'): void
  (e: 'confirm-edit'): void
  (e: 'edit-keydown', ev: KeyboardEvent): void
  (e: 'update:editText', v: string): void
  (e: 'recall', i: number): void
  (e: 'undo-memo', m: ChatMsg, id: number): void
}>()

function confirmStateText(c: ConfirmCard): string {
  switch (c.status) {
    case 'running':
      return tr('ai.3d4c53c0')
    case 'rejected':
      return tr('ai.ec3eefd6')
    case 'expired':
      return tr('ai.73009bbf')
    case 'done':
      return c.resultText || tr('ai.a0bc347c')
    case 'failed':
      return c.resultText ? tr('ai.511d8a54') + c.resultText : tr('ai.6273b77f')
    case 'approved':
      return tr('ai.3d4c53c0')
    default:
      return tr('ai.1f16ee7f')
  }
}
</script>

<template>
  <div class="ai-msg" :class="msg.role">
    <!-- 工作过程时间线（思考段与检索记录穿插；默认收起为摘要行） -->
    <AiWorkTimeline
      v-if="msg.role === 'assistant' && (msg.reasoning || msg.toolNotes?.length || msg.work?.length)"
      :msg="msg"
      :expanded="thinkExpanded"
      :streaming-now="streamingNow"
      :summary-text="summaryText"
      @toggle="emit('toggle-think')"
      @toggle-item="emit('toggle-work-item', $event)"
    />
    <template v-if="msg.role === 'assistant'">
      <!-- #93：写操作确认卡片（变更前确认/自主模式高风险操作）→ 参数预览 + 确认执行/取消 -->
      <div v-if="msg.confirms?.length" class="ai-confirms">
        <div
          v-for="c in msg.confirms"
          :key="c.id"
          class="ai-confirm"
          :class="['st-' + c.status, c.risk === 'high' ? 'risk-high' : 'risk-low']"
        >
          <div class="ai-confirm-head">
            <el-icon :size="15"><component :is="c.risk === 'high' ? Warning : CircleCheck" /></el-icon>
            <span class="ai-confirm-title">{{ c.title }}</span>
            <span class="ai-confirm-risk">{{ c.risk === 'high' ? $t('ai.0b2c923e') : $t('ai.1d375f0a') }}</span>
          </div>
          <div v-if="c.summary" class="ai-confirm-sum">{{ c.summary }}</div>
          <div v-if="c.fields?.length" class="ai-confirm-fields">
            <div v-for="(f, fi) in c.fields" :key="fi" class="ai-confirm-field">
              <span class="cf-label">{{ f.label }}</span>
              <span class="cf-val">{{ f.value }}</span>
            </div>
          </div>
          <div v-if="c.status === 'pending'" class="ai-confirm-ops">
            <button type="button" class="ai-confirm-cancel" @click="emit('confirm', c, false)">{{ $t('ai.f3dbc0b4') }}</button>
            <button type="button" class="ai-confirm-ok" @click="emit('confirm', c, true)">{{ $t('ai.00c32d2a') }}</button>
          </div>
          <div v-else class="ai-confirm-state" :class="'st-' + c.status">
            {{ confirmStateText(c) }}
          </div>
        </div>
      </div>
      <!-- 2026-12-22：思考中还没正文时先不渲染空气泡与操作行（等正文到达再出现） -->
      <div v-if="msg.content && msg.content.trim()" class="bubble" v-html="bubbleHtml" />
      <div v-if="msg.content && msg.content.trim()" class="msg-acts">
        <button class="msg-act" :title="$t('ai.25277bd7')" @click="emit('copy', msg)">
          <el-icon :size="12"><DocumentCopy /></el-icon>
        </button>
        <button v-if="!viewingHistory" class="msg-act" :title="$t('ai.ae71ce5e')" :disabled="streaming" @click="emit('remove-assistant', index)">
          <el-icon :size="12"><Delete /></el-icon>
        </button>
        <!-- 2026-12-22：回复完成时间（鼠标悬浮 AI 消息时显示，移开隐去） -->
        <span v-if="msg.doneAt" class="msg-time" :title="$t('ai.950302c5') + fmtMsgTime(msg.doneAt)">{{ fmtMsgTime(msg.doneAt) }}</span>
      </div>
    </template>
    <template v-else>
      <div v-if="msg.images?.length" class="msg-imgs">
        <!-- 需求 2026-12-05：点图放大查看（面板内 lightbox，Esc/点遮罩关闭） -->
        <img
          v-for="(src, i) in msg.images"
          :key="i"
          :src="src"
          alt=""
          class="msg-img"
          :title="$t('ai.44eafd79')"
          @click.stop="emit('open-image', src)"
        />
      </div>
      <div v-if="msg.attachments?.length" class="msg-atts">
        <span v-for="(a, i) in msg.attachments" :key="i" class="msg-att">📎 {{ a.name }}{{ $t('ai.64b899c1') }} {{ a.chars }} {{ $t('ai.16431c16') }}</span>
      </div>
      <!-- 2026-12-11：引导消息状态（回复中断后作为下一轮立即发送；排队等待的消息在输入区上方的队列条里） -->
      <div v-if="msg.steer" class="msg-queue-tag">
        <span class="mqt-dot" />
        {{ $t('ai.d621b705') }}
      </div>
      <!-- 修改态：就地编辑，确认后截断其后内容重新生成 -->
      <div v-if="editingIdx === index" class="msg-edit">
        <textarea :value="editText" rows="3" @input="emit('update:editText', ($event.target as HTMLTextAreaElement).value)" @keydown="emit('edit-keydown', $event)" />
        <div class="msg-edit-ops">
          <button class="me-cancel" @click="emit('cancel-edit')">{{ $t('ai.f3dbc0b4') }}</button>
          <button class="me-ok" @click="emit('confirm-edit')">{{ $t('ai.17212e49') }}</button>
        </div>
      </div>
      <div v-else class="bubble">{{ msg.content }}</div>
      <!-- #58（2026-12-04）：操作行只给最新一条用户消息；撤回实为删除 → 垃圾桶图标 -->
      <div v-if="!viewingHistory && editingIdx !== index && index === lastUserIdx" class="msg-acts">
        <button class="msg-act" :title="$t('ai.23b1cf9d')" :disabled="streaming" @click="emit('start-edit', index)">
          <el-icon :size="12"><EditPen /></el-icon>
        </button>
        <button class="msg-act" :title="$t('ai.099200a4')" :disabled="streaming" @click="emit('recall', index)">
          <el-icon :size="12"><Delete /></el-icon>
        </button>
      </div>
    </template>
    <!-- #65：「已记住」胶囊（哨兵协议写入成功；点 × 撤销该条记忆） -->
    <div v-if="msg.role === 'assistant' && msg.memos?.length" class="ai-memos">
      <span v-for="mm in msg.memos" :key="mm.id" class="ai-memo-chip" :title="mm.scope === 'global' ? $t('ai.72c6d251') : $t('ai.21bcf7a2', [mm.scope])">
        <el-icon :size="11"><CollectionTag /></el-icon>{{ $t('ai.853a02b8') }}{{ mm.title }}{{ $t('common.punct.rquote') }}
        <button class="ai-memo-x" :title="$t('ai.814ee668')" @click.stop="emit('undo-memo', msg, mm.id)">×</button>
      </span>
    </div>
    <div v-if="msg.error" class="ai-err">{{ msg.error }}</div>
  </div>
</template>
