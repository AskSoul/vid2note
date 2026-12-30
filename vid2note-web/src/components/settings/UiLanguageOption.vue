<script setup lang="ts">
import { uiPrefs } from '@/stores/uiPrefs'
</script>

<template>
  <div class="pref-row">
    <div class="pref-text">
      <div class="pref-title">{{ $t('common.settings.systemLang.title') }}</div>
      <div class="pref-desc">{{ $t('common.settings.systemLang.desc') }}</div>
    </div>
    <el-select v-model="uiPrefs.uiLang" class="ui-lang-select" style="width: 150px; flex: none" :aria-label="$t('common.settings.systemLang.title')">
      <el-option label="中文" value="zh" />
      <el-option label="English" value="en" />
    </el-select>
  </div>
</template>

<style scoped>
/* 子组件内部元素不继承 Settings 页父作用域样式：自行补齐文本区伸缩与标题/说明样式，
   并禁止下拉框被 flex 压缩（否则 150px 被挤到 ~131px，「English」被截成「Eng...」） */
.pref-text {
  flex: 1;
  min-width: 0;
}
.pref-title {
  font-weight: 600;
  font-size: 14px;
  color: var(--v2n-text, #303133);
}
.pref-desc {
  margin-top: 3px;
  color: var(--v2n-text-dim, #8b93a5);
  font-size: 12px;
  line-height: 1.6;
}
@media (max-width: 768px) {
  .pref-row {
    flex-wrap: wrap;
    align-items: stretch;
    gap: 10px;
  }
  .pref-text {
    flex: 1 1 100%;
  }
  .ui-lang-select {
    width: 100% !important;
  }
  .pref-title {
    font-size: 13.5px;
  }
  .pref-desc {
    font-size: 11.5px;
    line-height: 1.5;
  }
}
</style>
