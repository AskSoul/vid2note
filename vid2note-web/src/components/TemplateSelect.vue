<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { listTemplates } from '@/api/templates'
import type { SummaryTemplateVO } from '@/api/types'

/**
 * 总结模板选择器（创建任务/上传共用）：
 * 0=标准总结，-1=内置灵活总结，>0=自定义模板。
 * ★2026-12-25 用户指令：下线「内容总结」(-2)，内置模板只留 标准总结 → 灵活总结。
 * 选择持久化到 localStorage（v2n-template-id），刷新后保持上次选择；
 * 所选模板已不存在时回退标准总结（含 -2/-3 这类已下线 id）。模板列表加载失败不阻塞任务创建。
 */
const STORAGE_KEY = 'v2n-template-id'

const model = defineModel<number>({ default: 0 })
const templates = ref<SummaryTemplateVO[]>([])

onMounted(async () => {
  const saved = Number(localStorage.getItem(STORAGE_KEY))
  if (Number.isFinite(saved)) {
    model.value = saved
  }
  try {
    templates.value = await listTemplates()
    // 回退：自定义模板被删（>0 且不在列表）或 id 已下线（-2 内容总结、-3 精简速览）
    const known = model.value === 0 || model.value === -1
    if (!known && !templates.value.some((t) => t.id === model.value)) {
      model.value = 0
    }
  } catch {
    templates.value = []
  }
})

watch(model, (v) => {
  localStorage.setItem(STORAGE_KEY, String(v ?? 0))
})
</script>

<template>
  <!-- size=large：与创建行两侧的 el-button size="large" 等高对齐 -->
  <el-select v-model="model" size="large" style="width: 168px" :title="$t('ui.e3ee54ce')">
    <el-option :label="$t('ui.15aaacea')" :value="0" />
    <el-option :label="$t('ui.c02e8938')" :value="-1" />
    <el-option v-for="t in templates" :key="t.id" :label="t.name" :value="t.id" />
  </el-select>
</template>
