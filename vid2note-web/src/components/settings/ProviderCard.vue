<script setup lang="ts">
import { Connection, Delete, Edit } from '@element-plus/icons-vue'
import type { ModelKind, ProviderDetailVO, ProviderModelVO, ProviderRole } from '@/api/providers'

/**
 * 供应商卡片（纯展示 + 事件上抛）：保持原 .prov-card.prov-card-multi DOM 结构与 class 不变，
 * 卡片内模型切换/用作/测试/编辑/删除通过事件交给 ProvidersPane / useProviderSettings 处理。
 */
defineProps<{
  provider: ProviderDetailVO
  dragFloat: boolean
  menuOpen: boolean
  currentModel: ProviderModelVO | null
  currentModelText: string
  currentModelKind: ModelKind
  currentModelVision: boolean
  currentModelWebSearch: boolean
  currentModelRoles: { role: ProviderRole; label: string }[]
  avatar: { style: Record<string, string | undefined>; glyph: string; logo: string }
  sub: string
  testing: boolean
}>()

defineEmits<{
  (e: 'grab', ev: PointerEvent): void
  (e: 'edit', p: ProviderDetailVO): void
  (e: 'remove', p: ProviderDetailVO): void
  (e: 'toggle-models', ev: MouseEvent): void
  (e: 'test', p: ProviderDetailVO): void
  (e: 'set-role', role: ProviderRole): void
}>()
</script>

<template>
  <div
    class="prov-card prov-card-multi"
    :data-provider-id="provider.id"
    :class="{ 'prov-drag-float': dragFloat }"
  >
    <span class="drag-handle" :title="$t('settings.8c0ba569')" @pointerdown="$emit('grab', $event)">⠿</span>
    <div class="avatar" :class="{ 'has-logo': !!avatar.logo }" :style="avatar.style">
      <img v-if="avatar.logo" :src="avatar.logo" alt="" loading="lazy" />
      <template v-else>{{ avatar.glyph }}</template>
    </div>
    <div class="prov-main">
      <div class="prov-name">
        <span class="prov-title">{{ provider.name }}</span>
        <el-tag v-if="provider.preset === 'local'" type="success" size="small" effect="light" round>{{ $t('settings.aebf3405') }}</el-tag>
      </div>
      <div class="prov-sub">{{ sub }}</div>
    </div>
    <div class="prov-actions prov-actions-top">
      <el-button circle text :icon="Edit" :title="$t('settings.b63f56af')" @click="$emit('edit', provider)" />
      <el-button v-if="provider.preset !== 'local'" circle text :icon="Delete" :title="$t('settings.14321aed')" @click="$emit('remove', provider)" />
    </div>
    <div class="prov-models">
      <template v-if="currentModel">
        <div
          class="prov-model-row prov-model-current"
          :class="{ open: menuOpen }"
          @click="$emit('toggle-models', $event)"
        >
          <div class="prov-model-main">
            <span class="prov-model-name">{{ currentModelText }}</span>
            <span v-if="provider.models.length > 1" class="prov-model-caret" :class="{ open: menuOpen }" aria-hidden="true">▾</span>
            <el-tag size="small" :type="currentModelKind === 'llm' ? 'primary' : 'success'" effect="plain" round>{{ currentModelKind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}</el-tag>
            <el-tag v-if="currentModelVision" size="small" type="info" effect="plain" round>{{ $t('settings.374ab82b') }}</el-tag>
            <el-tag v-if="currentModelWebSearch" size="small" type="info" effect="plain" round>{{ $t('settings.6240e00f') }}</el-tag>
            <el-tag v-for="r in currentModelRoles" :key="r.role" size="small" type="warning" effect="light" round>{{ r.label }}</el-tag>
          </div>
          <div class="prov-model-actions" @click.stop>
            <el-button v-if="provider.preset !== 'local'" circle text size="small" :icon="Connection" :title="$t('settings.f3ca7c1b')" :loading="testing" @click="$emit('test', provider)" />
            <el-dropdown trigger="click">
              <el-button size="small" text class="prov-use-btn" :title="$t('settings.814bb6bf')">{{ $t('settings.bfef18b8') }}</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item v-if="currentModelKind === 'llm'" command="llm" @click="$emit('set-role', 'llm')">{{ $t('settings.b4ce60c8') }}</el-dropdown-item>
                  <el-dropdown-item v-if="currentModelKind === 'llm'" command="chat" @click="$emit('set-role', 'chat')">{{ $t('settings.46c7d267') }}</el-dropdown-item>
                  <el-dropdown-item v-if="currentModelKind === 'asr'" command="asr" @click="$emit('set-role', 'asr')">{{ $t('settings.a69f52e5') }}</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
        </div>
      </template>
      <div v-else class="muted" style="font-size: 12px">{{ $t('settings.38f29155') }}</div>
    </div>
  </div>
</template>

<style scoped>
.prov-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 18px;
  margin-top: 12px;
  margin-bottom: 12px;
  background: var(--el-bg-color);
  border: 1.5px solid var(--el-border-color-lighter);
  border-radius: 14px;
  transition: border-color 0.15s, background 0.15s;
  box-sizing: border-box;
}
.prov-card:hover {
  border-color: var(--el-border-color);
}
.avatar {
  width: 42px;
  height: 42px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 17px;
  font-weight: 600;
  flex-shrink: 0;
  user-select: none;
}
.avatar.has-logo {
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  overflow: hidden;
}
.avatar.has-logo img {
  width: 68%;
  height: 68%;
  object-fit: contain;
  display: block;
}
.prov-main {
  flex: 1;
  min-width: 0;
}
.prov-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.prov-sub {
  margin-top: 3px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.prov-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}
.drag-handle {
  flex-shrink: 0;
  cursor: grab;
  color: var(--el-text-color-secondary);
  font-size: 15px;
  line-height: 1;
  padding: 8px 2px;
  user-select: none;
  touch-action: none;
}
.drag-handle:active {
  cursor: grabbing;
}
.prov-card.prov-drag-float {
  position: fixed;
  z-index: 2600;
  margin: 0;
  pointer-events: none;
  opacity: 0.92;
  box-shadow: var(--el-box-shadow);
}
.prov-card-multi {
  display: grid;
  grid-template-columns: auto auto minmax(0, 1fr) auto;
  grid-template-areas:
    "drag avatar main actions"
    "models models models models";
  align-items: center;
  gap: 8px 12px;
}
.prov-card-multi > .drag-handle { grid-area: drag; align-self: center; }
.prov-card-multi > .avatar { grid-area: avatar; }
.prov-card-multi > .prov-main { grid-area: main; min-width: 0; }
.prov-card-multi > .prov-actions-top { grid-area: actions; }
.prov-card-multi > .prov-models { grid-area: models; }
.prov-title { min-width: 0; }
.prov-models {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.prov-model-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  background: var(--v2n-panel-2, var(--v2n-fill));
}
.prov-model-current {
  cursor: pointer;
  transition: border-color 0.15s;
}
.prov-model-current:hover { border-color: var(--v2n-accent); }
.prov-model-main {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.prov-model-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text);
  word-break: normal;
  overflow-wrap: break-word;
}
.prov-model-caret {
  flex: none;
  display: inline-flex;
  align-items: center;
  font-size: 11px;
  line-height: 1;
  color: var(--v2n-accent);
  transition: transform 0.15s ease;
}
.prov-model-caret.open {
  transform: rotate(180deg);
}
.prov-model-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}
.prov-use-btn {
  font-size: 12px;
  padding: 4px 6px;
}
.prov-actions-top {
  align-items: center;
  flex-shrink: 0;
}
@media (max-width: 768px) {
  .prov-card {
    flex-wrap: wrap;
    row-gap: 8px;
  }
  .prov-main {
    min-width: 150px;
  }
  .prov-actions {
    margin-left: auto;
  }
  .prov-sub {
    white-space: normal;
    word-break: break-all;
  }
  .prov-card-multi {
    grid-template-columns: auto auto minmax(0, 1fr);
    grid-template-areas:
      "drag avatar main"
      "models models models"
      "actions actions actions";
    gap: 8px 10px;
    padding: 12px;
  }
  .prov-card-multi > .drag-handle { padding: 6px 0; }
  .prov-card-multi > .avatar { width: 36px; height: 36px; font-size: 15px; }
  .prov-card-multi .prov-name { flex-wrap: wrap; row-gap: 4px; font-size: 14.5px; }
  .prov-card-multi .prov-sub {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    word-break: normal;
    font-size: 12px;
  }
  .prov-actions-top {
    width: 100%;
    margin-left: 0;
    justify-content: flex-end;
    flex-wrap: wrap;
  }
  .prov-model-row {
    flex-wrap: wrap;
    align-items: flex-start;
    padding: 8px 10px;
  }
  .prov-model-main { flex: 1 1 100%; }
  .prov-model-actions { margin-left: auto; }
}
</style>
