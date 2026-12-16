<script setup lang="ts">
import { inject } from 'vue'
import { QUICK_NOTE_KEY, useQuickNote } from '@/composables/useQuickNote'

/**
 * 随手笔记（2026-12-15）：播放器总结区「随记」与字幕页「随手笔记」共用的 Markdown 编辑器。
 * 2026-12-16：播放器内由 Player provide 状态，编辑/预览/取消/保存提升到页签头工具行（与历史/重构同排）；
 * 本组件只在注入不到状态时（字幕页独立使用）渲染自己的工具栏。
 */
const props = defineProps<{ taskId: number }>()
const injected = inject(QUICK_NOTE_KEY, null)
const state = injected ?? useQuickNote(() => props.taskId)
const showBar = !injected
const { content, loading, saving, editing, view, html, hasContent, startEdit, cancelEdit, setView, save } = state
</script>

<template>
  <div class="quick-note" data-select-scope>
    <div v-if="loading" class="qn-state muted">加载中…</div>
    <template v-else>
      <div v-if="showBar" class="qn-bar">
        <template v-if="editing || view === 'edit'">
          <button type="button" class="qn-mode" :class="{ on: view === 'edit' }" @click="setView('edit')">编辑</button>
          <button type="button" class="qn-mode" :class="{ on: view === 'preview' }" @click="setView('preview')">预览</button>
          <span class="qn-hint">Markdown · Ctrl+Enter 保存</span>
          <span class="qn-spacer" />
          <button type="button" class="qn-action" :disabled="saving" @click="cancelEdit">取消</button>
          <button type="button" class="qn-action primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存' }}</button>
        </template>
        <template v-else>
          <span class="qn-title">随手笔记</span>
          <span class="qn-hint" v-if="hasContent">{{ content.length }} 字符</span>
          <span class="qn-spacer" />
          <button type="button" class="qn-action" @click="startEdit">编辑</button>
        </template>
      </div>

      <textarea
        v-if="view === 'edit'"
        v-model="content"
        class="qn-text"
        placeholder="随手记下与本视频相关的想法、结构、摘录…（支持 Markdown：## 标题、- 列表、**加粗**、`代码`）"
        @keydown.ctrl.enter.prevent="save"
        @keydown.meta.enter.prevent="save"
      />
      <div v-else class="qn-preview">
        <div v-if="html" class="summary-prose qn-prose" v-html="html" />
        <div v-else class="qn-state muted">还没有随记，点「编辑」开始写。</div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.quick-note {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  padding: 10px 14px 14px;
  box-sizing: border-box;
}
.qn-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 2px 0 10px;
}
.qn-title {
  font-weight: 600;
}
.qn-mode {
  border: 1px solid var(--el-border-color);
  background: transparent;
  color: var(--v2n-text, var(--el-text-color));
  border-radius: 6px;
  padding: 3px 12px;
  font-size: 13px;
  cursor: pointer;
}
.qn-mode.on {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.qn-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.qn-spacer {
  flex: 1;
}
.qn-action {
  border: 1px solid var(--el-border-color);
  background: transparent;
  color: var(--el-text-color-regular);
  border-radius: 6px;
  padding: 4px 12px;
  font-size: 13px;
  cursor: pointer;
}
.qn-action.primary {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary);
  color: #fff;
}
.qn-action:disabled {
  opacity: 0.6;
  cursor: default;
}
.qn-text {
  flex: 1;
  min-height: 260px;
  width: 100%;
  box-sizing: border-box;
  resize: vertical;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  padding: 12px 14px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace;
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--el-text-color-primary);
  background: var(--el-fill-color-blank);
  outline: none;
}
.qn-text:focus {
  border-color: var(--el-color-primary);
}
.qn-preview {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.qn-state {
  padding: 24px 0;
  font-size: 13px;
}
.qn-prose {
  font-size: 14px;
  line-height: 1.85;
}
.qn-prose :deep(h1),
.qn-prose :deep(h2),
.qn-prose :deep(h3) {
  margin: 0.8em 0 0.4em;
}
.qn-prose :deep(ul),
.qn-prose :deep(ol) {
  padding-left: 1.4em;
}
.qn-prose :deep(code) {
  background: var(--el-fill-color-light);
  border-radius: 4px;
  padding: 1px 5px;
}
.qn-prose :deep(pre) {
  overflow-x: auto;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  padding: 10px 12px;
}
@media (max-width: 768px) {
  .quick-note {
    padding: 8px 10px 12px;
  }
  .qn-text {
    min-height: 200px;
    font-size: 13px;
  }
}
</style>
