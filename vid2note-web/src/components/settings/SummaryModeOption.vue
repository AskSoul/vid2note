<script setup lang="ts">
import { injectTaskPrefs } from '@/composables/useTaskPrefs'
import { summaryModeOptions } from '@/utils/summaryMode'

/**
 * 设置 → 供应商 → 任务行为开关「总结方式」行（2026-12-28）：
 * full=全文单次（默认）/ chunked=分段摘要，切换即保存并 toast「已保存」；独立成行组件避免 ProviderPane 继续膨胀。
 */
const { pref, setSummaryMode } = injectTaskPrefs()
</script>

<template>
  <div class="opt-row summary-mode-row">
    <div class="opt-text">
      <div class="opt-title">{{ $t('settings.d88f0129') }}</div>
      <div class="opt-desc">
        {{ $t('settings.79bf540c') }}
      </div>
    </div>
    <el-radio-group :model-value="pref.summaryMode" class="summary-mode-radio" @change="setSummaryMode">
      <el-radio v-for="o in summaryModeOptions" :key="o.value" :value="o.value">{{ o.label }}</el-radio>
    </el-radio-group>
  </div>
</template>

<style scoped>
.summary-mode-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 0;
  border-top: 1px solid var(--el-border-color-lighter);
}
.opt-text {
  flex: 1;
  min-width: 0;
}
.opt-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.opt-desc {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-text-color-secondary);
}
.summary-mode-radio {
  flex-shrink: 0;
  flex-wrap: wrap;
}
@media (max-width: 768px) {
  .summary-mode-row {
    flex-wrap: wrap;
    gap: 8px 12px;
    padding: 11px 0;
  }
  .opt-text {
    flex: 1 1 100%;
  }
  .opt-title {
    font-size: 13.5px;
  }
  .opt-desc {
    font-size: 11.5px;
  }
  .summary-mode-radio {
    width: 100%;
  }
}
</style>
