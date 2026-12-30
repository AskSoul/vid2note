<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed } from 'vue'
import { Delete, Plus, Search } from '@element-plus/icons-vue'
import { injectProviderSettings } from '@/composables/useProviderSettings'

/**
 * 添加供应商弹层（预设目录可搜索/按能力筛选 + 可添加多个模型）：
 * 状态由 useProviderSettings 提供；DOM 结构与 class 保持不变（.el-dialog .preset-grid / .preset-tile 等）。
 */
const ps = injectProviderSettings()
const {
  provDialog,
  dialogPreset,
  dialogPresets,
  provTitle,
  apiKeyPlaceholder,
  baseUrlPlaceholder,
  pickPreset,
  addFormModel,
  removeFormModel,
  onFormKindChange,
  saveProv,
  testProv,
  provSaving,
  provTesting,
  provTestResult,
} = ps
const visible = computed({
  get: () => provDialog.visible && !provDialog.editing,
  set: (v: boolean) => {
    if (!v) provDialog.visible = false
  },
})
const isVolcano = computed(() => dialogPreset.value?.key === 'volcano')
const baseUrlLabel = computed(() => {
  if (isVolcano.value) return tr('settings.9136d6ca')
  if (dialogPreset.value?.key === 'qwen' || dialogPreset.value?.key === 'bailian') return tr('settings.d469ce56')
  return tr('settings.6c2aab7a')
})
const baseUrlHint = computed(() =>
  isVolcano.value ? tr('settings.e147b39b') : baseUrlPlaceholder.value,
)
</script>

<template>
  <el-dialog v-model="visible" :title="provTitle" width="680px" destroy-on-close :persistent="false">
    <template v-if="!provDialog.editing">
      <div class="dlg-label">{{ $t('settings.7fb7b936') }}</div>
      <div class="prov-dir-tools">
        <el-input v-model="provDialog.search" :prefix-icon="Search" clearable :placeholder="$t('settings.bc8a034a')" size="small" style="max-width: 220px" />
        <div class="prov-dir-filters">
          <button type="button" class="dir-chip" :class="{ on: provDialog.filter === 'all' }" @click="provDialog.filter = 'all'">{{ $t('settings.6eeacc18') }}</button>
          <button type="button" class="dir-chip" :class="{ on: provDialog.filter === 'llm' }" @click="provDialog.filter = 'llm'">{{ $t('settings.23b366c2') }}</button>
          <button type="button" class="dir-chip" :class="{ on: provDialog.filter === 'asr' }" @click="provDialog.filter = 'asr'">{{ $t('settings.e574e523') }}</button>
        </div>
      </div>
      <div class="preset-grid">
        <div
          v-for="ps in dialogPresets"
          :key="ps.key"
          class="preset-tile"
          :class="{ active: provDialog.presetKey === ps.key }"
          @click="pickPreset(ps)"
        >
          <div class="preset-logo" :class="{ 'has-logo': !!ps.logo }" :style="ps.logo ? undefined : { background: `${ps.color}1A`, color: ps.color, border: `1px solid ${ps.color}40` }">
            <img v-if="ps.logo" :src="ps.logo" :alt="ps.label" />
            <span v-else>{{ ps.glyph }}</span>
          </div>
          <div class="preset-tile-body">
            <span class="tile-name">{{ ps.label }}</span>
            <span class="tile-kinds">{{ ps.kinds.map((k) => (k === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523'))).join(' · ') }}</span>
          </div>
        </div>
        <div v-if="!dialogPresets.length" class="muted" style="grid-column: 1 / -1; padding: 12px 0">{{ $t('settings.01695c2f') }}</div>
      </div>
    </template>
    <template v-if="!provDialog.editing && provDialog.presetKey && dialogPreset">
      <div class="dlg-label" style="margin-top: 18px">{{ $t('settings.d34ed377') }}</div>
      <!-- #36 autocomplete="off"：弹窗表单含文本框+password 框，浏览器登录启发式会把它当登录表单回填邮箱/密码 -->
      <el-form label-position="top" @submit.prevent autocomplete="off">
        <el-form-item :label="$t('settings.c74d38cd')">
          <el-input v-model="provDialog.form.name" maxlength="32" :placeholder="$t('settings.5f1d2d80')" autocomplete="off" />
        </el-form-item>

        <el-form-item :label="baseUrlLabel">
          <el-input v-model="provDialog.form.baseUrl" :placeholder="baseUrlHint" autocomplete="off" />
        </el-form-item>
        <el-form-item label="API Key">
          <el-input v-model="provDialog.form.apiKey" type="password" show-password :placeholder="apiKeyPlaceholder" autocomplete="new-password" />
          <div class="muted">{{ $t('settings.4b8199e3') }}</div>
        </el-form-item>

        <div class="dlg-label" style="margin-top: 6px">{{ $t('settings.5a5035f6') }}</div>
        <div class="form-model-list">
          <div v-for="(m, i) in provDialog.form.models" :key="i" class="form-model-row">
            <el-select v-if="dialogPreset.kinds.length > 1" v-model="m.kind" style="width: 112px" @change="onFormKindChange(m)">
              <el-option :label="$t('settings.23b366c2')" value="llm" />
              <el-option :label="$t('settings.e574e523')" value="asr" />
            </el-select>
            <el-tag v-else size="small" effect="plain" style="flex-shrink: 0">{{ m.kind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}</el-tag>
            <el-input v-model="m.model" :placeholder="$t('settings.bafe150e')" autocomplete="off" />
            <el-button circle text :icon="Delete" :disabled="provDialog.form.models.length <= 1" :title="$t('settings.6475c893')" @click="removeFormModel(i)" />
          </div>
          <el-button round :icon="Plus" size="small" @click="addFormModel">{{ $t('settings.004224e4') }}</el-button>
        </div>

        <div v-if="dialogPreset.hint" class="muted" style="font-size: 12px; margin-bottom: 10px">
          {{ dialogPreset.hint }}
        </div>

        <div style="display: flex; gap: 10px">
          <el-button type="primary" :loading="provSaving" @click="saveProv">
            {{ provDialog.editing ? $t('settings.26a6641a') : $t('settings.07adf759') }}
          </el-button>
          <el-button :loading="provTesting" @click="testProv">{{ $t('settings.f3ca7c1b') }}</el-button>
        </div>
        <el-alert
          v-if="provTestResult"
          :type="provTestResult.ok ? 'success' : 'error'"
          :title="provTestResult.ok ? $t('settings.fb7e02f1', [provTestResult.latencyMs]) : $t('settings.0ce42991')"
          :description="provTestResult.message"
          show-icon
          style="margin-top: 14px"
          :closable="false"
        />
      </el-form>
    </template>

  </el-dialog>
</template>

<style scoped>
.dlg-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-regular);
  margin-bottom: 10px;
}
.prov-dir-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.prov-dir-filters {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}
.dir-chip {
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--v2n-text-dim);
  border-radius: 14px;
  padding: 4px 10px;
  font-size: 12px;
  cursor: pointer;
  font-family: inherit;
}
.dir-chip.on {
  background: var(--v2n-accent);
  border-color: var(--v2n-accent);
  color: #fff;
}
.preset-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(196px, 1fr));
  gap: 10px;
}
.preset-tile {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  padding: 10px 12px;
  border: 1.5px solid var(--el-border-color-lighter);
  border-radius: 12px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}
.preset-tile:hover {
  border-color: var(--el-border-color);
}
.preset-tile.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.preset-logo {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  user-select: none;
}
.preset-logo.has-logo {
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
}
.preset-logo img {
  width: 70%;
  height: 70%;
  object-fit: contain;
  display: block;
}
.preset-tile-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.tile-name {
  font-size: 13px;
  line-height: 1.35;
  color: var(--el-text-color-primary);
  white-space: normal;
  overflow: visible;
  text-overflow: clip;
  overflow-wrap: anywhere;
}
.tile-kinds {
  font-size: 10.5px;
  color: var(--v2n-text-dim);
  line-height: 1.25;
  text-align: left;
  white-space: normal;
}
.form-model-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 12px;
}
.form-model-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.form-model-row .el-input {
  flex: 1;
}
@media (max-width: 768px) {
  .preset-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
  }
  .preset-tile {
    padding: 9px 10px;
    gap: 8px;
  }
  .preset-logo {
    width: 34px;
    height: 34px;
    border-radius: 9px;
  }
  .tile-name {
    font-size: 12.5px;
  }
  .tile-kinds {
    font-size: 10px;
  }
  .form-model-row {
    flex-wrap: wrap;
  }
}
</style>
