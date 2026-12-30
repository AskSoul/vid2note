<script setup lang="ts">
import { ArrowLeft, ChatDotRound, Check, Search } from '@element-plus/icons-vue'
import { injectRolePicker } from '@/composables/useRolePicker'
import { injectProviderSettings } from '@/composables/useProviderSettings'

/**
 * 用途选择弹层（2026-12-22 方案 A）：桌面左右分栏（供应商列表 / 模型列表），手机端两步切换。
 * DOM 结构与 class 保持不变（.role-picker-split / .role-prov-pane / .role-model-pane 等）。
 */
const {
  roleDialog,
  roleDialogTitle,
  roleGroups,
  roleSelectedGroup,
  roleCurrentProviderId,
  roleProviderLogo,
  selectRoleProvider,
  backToRoleProviders,
  chooseRoleModel,
} = injectRolePicker()
const { roles, providerSub, modelText } = injectProviderSettings()
</script>

<template>
  <el-dialog v-model="roleDialog.visible" :title="$t('settings.a2c18ad0', [roleDialogTitle])" width="760px" destroy-on-close :persistent="false">
    <div class="role-pick-tools">
      <el-input v-model="roleDialog.query" :prefix-icon="Search" clearable :placeholder="$t('settings.225a4886')" size="small" />
    </div>
    <div class="role-picker-split" :class="{ 'stage-models': roleDialog.stage === 'models' }">
      <!-- 左栏：跟随选项（助手对话）+ 供应商列表 -->
      <div class="role-pane role-prov-pane">
        <button
          v-if="roleDialog.role === 'chat'"
          type="button"
          class="role-prov-row role-follow-row"
          :class="{ on: roles.chat == null }"
          @click="chooseRoleModel(null)"
        >
          <span class="role-prov-logo follow"><el-icon :size="16"><ChatDotRound /></el-icon></span>
          <span class="role-prov-main">
            <span class="role-prov-name">{{ $t('settings.f8091b4c') }}</span>
            <span class="role-prov-sub">{{ $t('settings.2fb1c285') }}</span>
          </span>
          <el-icon v-if="roles.chat == null" class="role-pick-check" :size="15"><Check /></el-icon>
        </button>
        <div class="role-pane-title">{{ $t('settings.db6146ee') }}</div>
        <div class="role-prov-list">
          <button
            v-for="g in roleGroups"
            :key="g.provider.id"
            type="button"
            class="role-prov-row"
            :class="{ on: roleSelectedGroup?.provider.id === g.provider.id }"
            :title="`${g.provider.name} · ${providerSub(g.provider)}`"
            @click="selectRoleProvider(g.provider)"
          >
            <span class="role-prov-logo">
              <img v-if="roleProviderLogo(g.provider)" :src="roleProviderLogo(g.provider)" alt="" />
              <template v-else>{{ (g.provider.name || '?').slice(0, 1) }}</template>
            </span>
            <span class="role-prov-main">
              <span class="role-prov-name">{{ g.provider.name }}</span>
              <span class="role-prov-sub">
                {{ g.models.length === g.total ? $t('settings.552f0c7b', [g.total]) : $t('settings.510445bf', [g.models.length, g.total]) }}
              </span>
            </span>
            <el-icon v-if="roleCurrentProviderId === g.provider.id" class="role-pick-check" :size="15"><Check /></el-icon>
            <span v-else class="role-prov-go" aria-hidden="true">›</span>
          </button>
          <div v-if="!roleGroups.length" class="role-pane-empty">
            {{ roleDialog.role === 'chat' ? $t('settings.2c4e565c') : $t('settings.4a37d1ec') }}
          </div>
        </div>
      </div>
      <!-- 右栏：当前选中供应商的模型列表 -->
      <div class="role-pane role-model-pane">
        <div class="role-model-head">
          <button type="button" class="role-model-back" @click="backToRoleProviders">
            <el-icon :size="15"><ArrowLeft /></el-icon><span>{{ $t('settings.272759c7') }}</span>
          </button>
          <template v-if="roleSelectedGroup">
            <span class="role-prov-logo sm">
              <img v-if="roleProviderLogo(roleSelectedGroup.provider)" :src="roleProviderLogo(roleSelectedGroup.provider)" alt="" />
              <template v-else>{{ (roleSelectedGroup.provider.name || '?').slice(0, 1) }}</template>
            </span>
            <span class="role-model-head-main">
              <span class="role-model-prov-name">{{ roleSelectedGroup.provider.name }}</span>
              <span class="role-model-prov-url">{{ providerSub(roleSelectedGroup.provider) }}</span>
            </span>
          </template>
        </div>
        <div v-if="roleSelectedGroup" class="role-model-list">
          <button
            v-for="m in roleSelectedGroup.models"
            :key="m.id"
            type="button"
            class="role-pick-row"
            :class="{ on: roles[roleDialog.role] === m.id }"
            :title="`${roleSelectedGroup.provider.name} · ${modelText(m, roleSelectedGroup.provider)}`"
            @click="chooseRoleModel(m.id)"
          >
            <div class="role-pick-main">
              <div class="role-pick-title">{{ modelText(m, roleSelectedGroup.provider) }}</div>
              <div class="role-pick-sub">
                <span>{{ m.kind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}</span>
                <span v-if="m.kind === 'llm' && m.visionSupported" class="role-cap" :title="$t('settings.c0fdbc50')">{{ $t('settings.374ab82b') }}</span>
                <span v-if="m.kind === 'llm' && m.webSearchSupported" class="role-cap" :title="$t('settings.61db1ad3')">{{ $t('settings.6240e00f') }}</span>
              </div>
            </div>
            <el-icon v-if="roles[roleDialog.role] === m.id" class="role-pick-check" :size="16"><Check /></el-icon>
          </button>
        </div>
        <div v-else class="role-pane-empty">
          {{ roleDialog.role === 'chat' ? $t('settings.2c4e565c') : $t('settings.ddd34ae1') }}
        </div>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.role-pick-tools {
  margin-bottom: 10px;
}
.role-picker-split {
  display: grid;
  grid-template-columns: 236px minmax(0, 1fr);
  gap: 12px;
  height: min(460px, 60vh);
  min-height: 300px;
}
.role-pane {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
  border: 1px solid var(--v2n-border);
  border-radius: 12px;
  background: var(--v2n-panel);
  overflow: hidden;
}
.role-prov-pane {
  padding: 8px;
  gap: 4px;
}
.role-pane-title {
  flex: none;
  padding: 4px 6px 2px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--v2n-text-dim);
}
.role-prov-list,
.role-model-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-right: 2px;
}
.role-prov-row {
  flex: none;
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  box-sizing: border-box;
  padding: 8px 9px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: var(--v2n-text);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
}
.role-prov-row:hover {
  background: var(--v2n-panel-2, var(--v2n-fill));
}
.role-prov-row.on {
  background: color-mix(in srgb, var(--v2n-accent) 9%, transparent);
  border-color: color-mix(in srgb, var(--v2n-accent) 45%, transparent);
}
.role-follow-row {
  border-color: var(--v2n-border);
  margin-bottom: 4px;
}
.role-prov-logo {
  flex: none;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background: #fff;
  border: 1px solid var(--v2n-border);
  color: var(--v2n-text-dim);
  font-size: 13px;
  font-weight: 600;
}
.role-prov-logo.sm {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  font-size: 12px;
}
.role-prov-logo.follow {
  background: color-mix(in srgb, var(--v2n-accent) 12%, #fff);
  border-color: transparent;
  color: var(--v2n-accent);
}
.role-prov-logo img {
  width: 72%;
  height: 72%;
  object-fit: contain;
  display: block;
}
.role-prov-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.role-prov-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-heading);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.role-prov-sub {
  font-size: 11px;
  color: var(--v2n-text-dim);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.role-prov-go {
  flex: none;
  color: var(--v2n-text-dim);
  font-size: 16px;
  line-height: 1;
}
.role-pick-check {
  color: var(--el-color-primary, var(--v2n-accent));
  flex: none;
}
.role-model-pane {
  padding: 10px 10px 8px;
}
.role-model-head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 2px 10px;
  border-bottom: 1px solid color-mix(in srgb, var(--v2n-border) 65%, transparent);
  margin-bottom: 6px;
}
.role-model-back {
  display: none;
  flex: none;
  align-items: center;
  gap: 2px;
  border: none;
  background: transparent;
  color: var(--v2n-text);
  font-family: inherit;
  font-size: 12.5px;
  padding: 4px 4px 4px 0;
  cursor: pointer;
}
.role-model-back:hover {
  color: var(--el-color-primary);
}
.role-model-head-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}
.role-model-prov-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-heading);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.role-model-prov-url {
  font-size: 11px;
  color: var(--v2n-text-dim);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.role-model-list .role-pick-row {
  margin-top: 0;
}
.role-pick-main {
  flex: 1;
  min-width: 0;
}
.role-pane-empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 20px 12px;
  font-size: 12.5px;
  color: var(--v2n-text-dim);
  line-height: 1.6;
}
.role-pick-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  text-align: left;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  border-radius: 8px;
  padding: 8px 12px;
  margin-top: 4px;
  cursor: pointer;
  font-family: inherit;
  color: var(--v2n-text);
}
.role-pick-row:hover {
  border-color: var(--v2n-accent);
}
.role-pick-row.on {
  border-color: var(--v2n-accent);
  background: var(--v2n-accent-soft, rgba(58, 111, 240, 0.06));
}
.role-pick-title {
  font-size: 13px;
  font-weight: 600;
  word-break: break-all;
}
.role-pick-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  font-size: 11.5px;
  color: var(--v2n-text-dim);
  margin-top: 2px;
}
.role-cap {
  display: inline-flex;
  align-items: center;
  padding: 1px 5px;
  border-radius: 999px;
  border: 1px solid color-mix(in srgb, var(--v2n-border) 88%, transparent);
  background: color-mix(in srgb, var(--v2n-panel-2) 55%, transparent);
  color: var(--v2n-text-dim);
  font-size: 10px;
  line-height: 1.35;
  white-space: nowrap;
}
@media (max-width: 768px) {
  .role-picker-split {
    grid-template-columns: minmax(0, 1fr);
    height: min(56vh, 440px);
    min-height: 260px;
  }
  .role-picker-split .role-model-pane {
    display: none;
  }
  .role-picker-split.stage-models .role-prov-pane {
    display: none;
  }
  .role-picker-split.stage-models .role-model-pane {
    display: flex;
  }
  .role-model-back {
    display: inline-flex;
  }
}
</style>
