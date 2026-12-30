<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed } from 'vue'
import { Delete, Plus } from '@element-plus/icons-vue'
import { injectProviderSettings } from '@/composables/useProviderSettings'

/**
 * 编辑供应商弹层：供应商信息 + 已有模型管理（添加/删除/获取远程模型列表）+ 测试并保存。
 * 状态与操作由 useProviderSettings 提供；DOM 结构与 class 保持不变（.edit-model-list / .edit-model-row 等）。
 */
const ps = injectProviderSettings()
const {
  provDialog,
  dialogPreset,
  provTitle,
  apiKeyPlaceholder,
  baseUrlPlaceholder,
  modelText,
  rolesOfModel,
  saveProv,
  testProv,
  provSaving,
  provTesting,
  provTestResult,
  editModel,
  editModelKinds,
  editModelAllowsBlank,
  onEditModelKindChange,
  pickRemoteModel,
  fetchRemoteModelsForEdit,
  addModelInEdit,
  removeModelInEdit,
} = ps
const visible = computed({
  get: () => provDialog.visible && !!provDialog.editing,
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
    <template v-if="provDialog.editing && provDialog.presetKey && dialogPreset">
      <div class="dlg-label" style="margin-top: 18px">{{ $t('settings.d34ed377') }}</div>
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

        <div class="dlg-label" style="margin-top: 6px">{{ $t('settings.af906ff6') }}{{ provDialog.editing.models.length }}{{ $t('common.punct.rparen') }}</div>
        <div class="edit-model-list">
          <div v-for="m in provDialog.editing.models" :key="m.id" class="edit-model-row">
            <div class="edit-model-main">
              <span class="prov-model-name">{{ modelText(m, provDialog.editing) }}</span>
              <el-tag size="small" :type="m.kind === 'llm' ? 'primary' : 'success'" effect="plain" round>{{ m.kind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}</el-tag>
              <el-tag v-for="r in rolesOfModel(m)" :key="r.role" size="small" type="warning" effect="light" round>{{ r.label }}</el-tag>
            </div>
            <el-button v-if="provDialog.editing.preset !== 'local'" circle text :icon="Delete" :title="$t('settings.5b0a722e')" @click="removeModelInEdit(m)" />
          </div>
          <div v-if="!provDialog.editing.models.length" class="muted" style="font-size: 12px">{{ $t('settings.38f29155') }}</div>
        </div>
        <template v-if="provDialog.editing.preset !== 'local'">
          <div class="edit-add-model">
            <el-select v-if="editModelKinds.length > 1" v-model="editModel.kind" style="width: 112px" @change="onEditModelKindChange">
              <el-option :label="$t('settings.23b366c2')" value="llm" />
              <el-option :label="$t('settings.e574e523')" value="asr" />
            </el-select>
            <el-tag v-else size="small" effect="plain" style="flex-shrink: 0">{{ editModel.kind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}</el-tag>
            <el-input v-model="editModel.model" :placeholder="$t('settings.bafe150e')" autocomplete="off" @keyup.enter="addModelInEdit" />
            <el-button type="primary" plain round :icon="Plus" @click="addModelInEdit">{{ $t('settings.004224e4') }}</el-button>
          </div>
          <div class="model-remote-row" style="margin-bottom: 10px">
            <el-button size="small" round :loading="editModel.remoteLoading" @click="fetchRemoteModelsForEdit">{{ $t('settings.99ebd940') }}</el-button>
            <span v-if="editModel.remoteMessage" class="muted" style="font-size: 12px">{{ editModel.remoteMessage }}</span>
          </div>
          <div
            v-if="editModel.remoteGroups.llm.length || editModel.remoteGroups.asr.length || editModel.remoteGroups.other.length"
            class="remote-groups"
          >
            <div v-if="editModel.remoteGroups.llm.length" class="remote-group">
              <div class="remote-group-title">{{ $t('settings.7130ad29') }}{{ editModel.remoteGroups.llm.length }}{{ $t('common.punct.rparen') }}</div>
              <div class="model-remote-list">
                <button
                  v-for="id in editModel.remoteGroups.llm"
                  :key="id"
                  type="button"
                  class="model-remote-chip"
                  :class="{ on: editModel.kind === 'llm' && editModel.model === id }"
                  @click="pickRemoteModel('llm', id)"
                >{{ id }}</button>
              </div>
            </div>
            <div v-if="editModel.remoteGroups.asr.length" class="remote-group">
              <div class="remote-group-title">{{ $t('settings.71745e66') }}{{ editModel.remoteGroups.asr.length }}{{ $t('common.punct.rparen') }}</div>
              <div class="model-remote-list">
                <button
                  v-for="id in editModel.remoteGroups.asr"
                  :key="id"
                  type="button"
                  class="model-remote-chip"
                  :class="{ on: editModel.kind === 'asr' && editModel.model === id }"
                  @click="pickRemoteModel('asr', id)"
                >{{ id }}</button>
              </div>
            </div>
            <div v-if="editModel.remoteGroups.other.length" class="remote-group">
              <div class="remote-group-title">{{ $t('settings.8afcbee5') }}{{ editModel.remoteGroups.other.length }}{{ $t('common.punct.rparen') }}<span class="muted">{{ $t('settings.f122c518') }}</span></div>
              <div class="model-remote-list">
                <span
                  v-for="id in editModel.remoteGroups.other"
                  :key="id"
                  class="model-remote-chip is-dim"
                  :title="$t('settings.2f347db1') + id"
                >{{ id }}</span>
              </div>
            </div>
          </div>
          <div
            v-if="(editModel.remoteGroups.llm.length || editModel.remoteGroups.asr.length) && !editModel.remoteGroups[editModel.kind].length"
            class="muted"
            style="font-size: 12px; margin-bottom: 8px"
          >
            {{ $t('settings.4eb151fb') }}{{ editModel.kind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}{{ $t('settings.11b9796f') }}
          </div>
          <div v-if="editModelAllowsBlank" class="muted" style="font-size: 12px; margin-bottom: 10px">{{ $t('settings.7e2f7ee9') }}</div>
        </template>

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
.prov-model-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text);
  word-break: normal;
  overflow-wrap: break-word;
}
.edit-model-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 10px;
}
.edit-model-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  background: var(--v2n-panel-2, var(--v2n-fill));
}
.edit-model-main {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.edit-add-model {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.edit-add-model .el-input {
  flex: 1;
  min-width: 0;
}
.model-remote-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.model-remote-list {
  margin-top: 8px;
  max-height: 180px;
  overflow-y: auto;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 8px;
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  background: var(--v2n-panel-2, var(--v2n-fill));
}
.model-remote-chip {
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--v2n-text);
  border-radius: 12px;
  padding: 3px 9px;
  font-size: 12px;
  cursor: pointer;
  font-family: inherit;
  word-break: break-all;
}
.model-remote-chip:hover,
.model-remote-chip.on {
  border-color: var(--v2n-accent);
  color: var(--v2n-accent);
}
.model-remote-chip.is-dim {
  opacity: 0.55;
  cursor: default;
}
.remote-groups {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 12px;
}
.remote-group-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--v2n-text-dim);
  margin-bottom: 4px;
}
.remote-group .model-remote-list {
  margin-top: 0;
}
@media (max-width: 768px) {
  .edit-add-model {
    flex-wrap: wrap;
  }
  .edit-add-model .el-input {
    flex: 1 1 100%;
  }
  .edit-add-model .el-button {
    margin-left: auto;
  }
}
</style>
