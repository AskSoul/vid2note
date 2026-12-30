<script setup lang="ts">
import { Cpu, Loading, Search } from '@element-plus/icons-vue'
import type { ChatMsg, WorkItem } from './types'
import { hasWorkToolBody, toolNoteText, workToolLabel, workToolSummary } from './work'

defineProps<{
  msg: ChatMsg
  expanded: boolean
  streamingNow: boolean
  summaryText: string
}>()

const emit = defineEmits<{
  (e: 'toggle'): void
  (e: 'toggle-item', w: WorkItem): void
}>()
</script>

<template>
  <!-- 2026-12-18 参考 ZCode 优化工作过程：默认收起为一行弱化摘要（流式仅显示正在思考…/正在处理…），
       不把原始「正在检索文稿」胶囊直接暴露在回复上方；点摘要行展开查看思考过程与检索记录 -->
  <div class="ai-think">
    <button class="ai-work-head" type="button" :aria-expanded="expanded" @click="emit('toggle')">
      <el-icon v-if="streamingNow" class="is-loading ai-work-ico" :size="13"><Loading /></el-icon>
      <el-icon v-else class="ai-work-ico" :size="13"><Cpu /></el-icon>
      <span class="ai-work-sum">{{ summaryText }}</span>
      <span class="ai-work-chev" :class="{ open: expanded }" aria-hidden="true">›</span>
    </button>
    <div v-show="expanded" class="ai-work-body">
      <!-- 2026-12-20 时间线：思考段与检索记录按发生顺序穿插；思考段/检索记录可各自收起展开，
           检索记录可展开查看参数与返回的任务列表/任务内容 -->
      <template v-if="msg.work?.length">
        <div
          v-for="(w, wi) in msg.work"
          :key="w.id || 'w' + wi"
          class="ai-work-item"
          :class="[w.kind, { 'is-running': w.status === 'running' }]"
        >
          <template v-if="w.kind === 'reasoning'">
            <button
              type="button"
              class="ai-work-sec-head"
              :aria-expanded="w.expanded !== false"
              @click="emit('toggle-item', w)"
            >
              <span class="ai-work-sec-title">{{ $t('ai.4225111b') }}</span>
              <span class="ai-work-chev" :class="{ open: w.expanded !== false }" aria-hidden="true">›</span>
            </button>
            <div v-show="w.expanded !== false" class="ai-think-body">{{ w.text }}</div>
          </template>
          <template v-else>
            <button
              type="button"
              class="ai-work-tool-head"
              :class="{ expandable: hasWorkToolBody(w), open: !!w.expanded }"
              :disabled="!hasWorkToolBody(w)"
              :aria-expanded="hasWorkToolBody(w) ? !!w.expanded : undefined"
              @click="hasWorkToolBody(w) && emit('toggle-item', w)"
            >
              <el-icon v-if="w.status === 'running'" class="is-loading ai-work-tool-ico" :size="12"><Loading /></el-icon>
              <el-icon v-else class="ai-work-tool-ico" :size="12"><Search /></el-icon>
              <span class="ai-work-tool-label">{{ workToolLabel(w) }}</span>
              <span v-if="workToolSummary(w)" class="ai-work-tool-sum">{{ workToolSummary(w) }}</span>
              <span v-if="hasWorkToolBody(w)" class="ai-work-chev" :class="{ open: !!w.expanded }" aria-hidden="true">›</span>
            </button>
            <div v-show="!!w.expanded" class="ai-work-tool-body">
              <div v-if="w.detail" class="ai-work-tool-detail">{{ $t('ai.0001be1b') }}{{ w.detail }}</div>
              <pre v-if="w.result" class="ai-work-result">{{ w.result }}</pre>
              <div v-else-if="w.status === 'running'" class="ai-work-tool-wait">{{ $t('ai.47d1b3bd') }}</div>
              <div v-else class="ai-work-tool-wait">{{ $t('ai.0979c08a') }}</div>
            </div>
          </template>
        </div>
      </template>
      <!-- 旧历史消息（仅持久化 reasoning / toolNotes，无 work 时间线）兼容展示 -->
      <template v-else>
        <div v-if="msg.reasoning" class="ai-work-sec">
          <div class="ai-work-sec-title">{{ $t('ai.4225111b') }}</div>
          <div class="ai-think-body">{{ msg.reasoning }}</div>
        </div>
        <div v-if="msg.toolNotes?.length" class="ai-work-sec">
          <div class="ai-work-sec-title">{{ $t('ai.84b8c52a') }}</div>
          <div v-for="(t, ti) in msg.toolNotes" :key="ti" class="ai-work-tool">
            <el-icon :size="12"><Search /></el-icon>
            <span>{{ toolNoteText(t) }}</span>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>
