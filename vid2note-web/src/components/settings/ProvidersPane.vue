<script setup lang="ts">
import { onMounted, ref, toRef, watch } from 'vue'
import { ArrowDown, ArrowRight, ChatDotRound, Check, CircleClose, Cpu, Delete, Download, Microphone, Plus, Refresh, Upload, VideoPlay } from '@element-plus/icons-vue'
import ProviderCard from './ProviderCard.vue'
import AddProviderDialog from './AddProviderDialog.vue'
import ProviderEditDialog from './ProviderEditDialog.vue'
import RolePickerDialog from './RolePickerDialog.vue'
import SummaryModeOption from './SummaryModeOption.vue'
import { ROLE_META } from '@/composables/providerMeta'
import { injectProviderSettings } from '@/composables/useProviderSettings'
import { injectRolePicker } from '@/composables/useRolePicker'
import { injectTaskPrefs } from '@/composables/useTaskPrefs'
import { useAsrExtension } from '@/composables/useAsrExtension'
import { useLlmUsage } from '@/composables/useLlmUsage'
import { injectAiProfileSettings } from '@/composables/useAiProfileSettings'
import { injectCardDrag } from '@/composables/useCardDrag'
import type { ProviderDetailVO, ProviderRole } from '@/api/providers'

/**
 * 设置→供应商页签（2026-12-25 从 Settings.vue 拆出）：用途选择 + 供应商列表 + 本地语音识别扩展包
 * + 任务行为开关 + AI 助手名称/推荐问题/人设/长期记忆 + Token 用量。
 * 状态由 useProviderSettings / useRolePicker / useTaskPrefs / useAsrExtension / useLlmUsage /
 * useAiProfileSettings / useCardDrag 管理（Settings.vue 创建并提供，保持与常规页签共享的偏好一致）。
 */
const props = defineProps<{ activeTab: string }>()
const providerSettings = injectProviderSettings()
const {
  providers,
  modelText,
  roleInfo,
  rolesOfModel,
  providerAvatar,
  providerSub,
  asrDiarizationSupported,
  asrDiarizationReason,
  modelMenu,
  modelMenuProvider,
  menuCurrentModelId,
  selectMenuModel,
  displayModelOf,
  currentModelText,
  currentModelKind,
  currentModelVision,
  currentModelWebSearch,
  currentModelRoles,
  toggleProviderModels,
  testCurrentModel,
  testingModelId,
  openAddProvider,
  openEditProvider,
  removeProvider,
} = providerSettings
const { openRolePicker, setModelAs } = injectRolePicker()
const { pref, genSummary, savePrefs, setSubBilingualLink, setTsMode } = injectTaskPrefs()
const llmAdvOpen = ref(false)
const {
  asrExt,
  asrExtActing,
  asrExtUploading,
  asrExtUploadPct,
  asrExtFileInput,
  asrExtPortable,
  asrExtInstalled,
  asrExtBusy,
  asrExtStateText,
  asrExtTagType,
  asrExtBytes,
  onAsrExtInstall,
  onAsrExtCancel,
  onAsrExtUninstall,
  onAsrExtActivate,
  onAsrExtSidecar,
  pickAsrExtFile,
  onAsrExtFileChange,
} = useAsrExtension({ activeTab: toRef(props, 'activeTab'), reloadProviders: providerSettings.loadProviders })
const {
  LLM_USAGE_RANGES,
  llmUsage,
  llmUsageLoading,
  llmUsageRange,
  llmUsageFrom,
  llmUsageTo,
  llmUsageProvider,
  loadLlmUsage,
  setLlmUsageRange,
  toggleLlmUsageProvider,
  llmUsageRangeLabel,
  fmtUsageTokens,
  usageShare,
  llmUsageMax,
  usageBarPct,
  usageBucketLabel,
  llmUsageModels,
} = useLlmUsage()
const {
  aiPersona,
  personaDraft,
  personaSaving,
  personaSavedHint,
  aiNameDraft,
  aiNameSaving,
  aiNameSavedHint,
  aiSuggestionsDraft,
  aiSuggestionsSaving,
  aiSuggestionsSavedHint,
  aiTipsDragIndex,
  aiTipsListEl,
  savePersona,
  resetPersona,
  saveAiName,
  resetAiName,
  saveAiSuggestions,
  resetAiSuggestions,
  addAiSuggestion,
  removeAiSuggestion,
  onAiTipGrabDown,
  memories,
  memLoading,
  memScopeLabel,
  loadMemories,
  removeMemory,
  clearAllMemories,
  editMemory,
} = injectAiProfileSettings()
const { cardDrag, onGrabDown } = injectCardDrag()

watch(asrDiarizationSupported, (ok) => {
  if (!ok && pref.speakerDiarization) {
    pref.speakerDiarization = false
    void savePrefs()
  }
})
watch(() => props.activeTab, (t) => {
  if (t === 'providers') void loadLlmUsage()
})
onMounted(() => {
  void loadLlmUsage()
})

function setCurrentAs(p: ProviderDetailVO, role: ProviderRole) {
  const m = displayModelOf(p)
  if (m) void setModelAs(m, role)
}
</script>

<template>
          <h3 class="set-group-title" style="margin-top: 4px">{{ $t('settings.892ced99') }}</h3>
          <p class="muted" style="margin: 4px 0 12px; font-size: 13px">
            {{ $t('settings.34f27598') }}
          </p>
          <div class="role-cards">
            <button
              v-for="r in ROLE_META"
              :key="r.role"
              type="button"
              class="role-card"
              :data-role="r.role"
              @click="openRolePicker(r.role)"
            >
              <div class="role-icon">
                <el-icon :size="18">
                  <Cpu v-if="r.role === 'llm'" />
                  <ChatDotRound v-else-if="r.role === 'chat'" />
                  <Microphone v-else />
                </el-icon>
              </div>
              <div class="role-main">
                <div class="role-title">{{ r.title }}</div>
                <div class="role-desc">{{ r.desc }}</div>
              </div>
              <div class="role-value">
                <span v-if="!roleInfo(r.role).unset" class="role-model">{{ roleInfo(r.role).provider }} · {{ roleInfo(r.role).model }}</span>
                <span v-else class="role-unset">{{ roleInfo(r.role).text }}</span>
                <el-icon class="role-arrow" :size="14"><ArrowRight /></el-icon>
              </div>
            </button>
          </div>

          <div class="list-head" style="margin-top: 20px">
            <h3 style="margin: 0">{{ $t('settings.eecf4174') }}{{ providers.length }}{{ $t('common.punct.rparen') }}</h3>
            <el-button type="primary" round :icon="Plus" @click="openAddProvider">{{ $t('settings.c4719e4a') }}</el-button>
          </div>
          <p class="muted" style="margin: 4px 0 14px; font-size: 13px">
            {{ $t('settings.d3469b85') }} <b>⠿</b> {{ $t('settings.8b81e3ab') }}
          </p>

          <div v-if="!providers.length" class="empty-card">
            {{ $t('settings.1ce1a2bb') }}
          </div>

          <ProviderCard
            v-for="(p, i) in providers"
            :key="p.id"
            :provider="p"
            :drag-float="cardDrag?.kind === 'prov' && cardDrag.index === i"
            :menu-open="modelMenu.providerId === p.id"
            :current-model="displayModelOf(p)"
            :current-model-text="currentModelText(p)"
            :current-model-kind="currentModelKind(p)"
            :current-model-vision="currentModelVision(p)"
            :current-model-web-search="currentModelWebSearch(p)"
            :current-model-roles="currentModelRoles(p)"
            :avatar="providerAvatar(p)"
            :sub="providerSub(p)"
            :testing="testingModelId === displayModelOf(p)?.id"
            @grab="(ev) => onGrabDown(ev, 'prov', i)"
            @edit="openEditProvider"
            @remove="removeProvider"
            @toggle-models="toggleProviderModels(p, $event)"
            @test="testCurrentModel"
            @set-role="setCurrentAs(p, $event)"
          />

          <!-- 便携版本地语音识别扩展包（仅 portable 显示） -->
          <div v-if="asrExtPortable" class="asr-ext-card">
            <div class="asr-ext-head">
              <div class="asr-ext-title">
                <el-icon><Microphone /></el-icon>
                <span>{{ $t('settings.fb81534a') }}</span>
                <el-tag :type="asrExtTagType" size="small" effect="light" round>{{ asrExtStateText }}</el-tag>
                <el-tag v-if="asrExtInstalled && asrExt?.localActive" type="primary" size="small" effect="light" round>{{ $t('settings.c165f0e6') }}</el-tag>
              </div>
              <div class="asr-ext-actions">
                <template v-if="!asrExtInstalled && !asrExtBusy && !asrExtUploading">
                  <el-button type="primary" round :icon="Download" :loading="asrExtActing" @click="onAsrExtInstall">
                    {{ $t('settings.8514df57') }}
                  </el-button>
                  <el-button round :icon="Upload" @click="pickAsrExtFile">{{ $t('settings.441d356d') }}</el-button>
                </template>
                <el-button v-if="asrExtBusy" round :icon="CircleClose" @click="onAsrExtCancel">{{ $t('settings.0764d69a') }}</el-button>
                <template v-if="asrExtInstalled && !asrExtBusy">
                  <el-button v-if="!asrExt?.localActive" type="primary" round :icon="VideoPlay" @click="onAsrExtActivate">
                    {{ $t('settings.091859e8') }}
                  </el-button>
                  <el-button v-if="asrExt?.sidecarHealthy || asrExt?.sidecarAlive" round @click="onAsrExtSidecar(false)">
                    {{ $t('settings.50741599') }}
                  </el-button>
                  <el-button v-else round :icon="Refresh" @click="onAsrExtSidecar(true)">{{ $t('settings.4d032c36') }}</el-button>
                  <el-button type="danger" text :icon="Delete" :loading="asrExtActing" @click="onAsrExtUninstall">
                    {{ $t('settings.ec6455c3') }}
                  </el-button>
                </template>
                <input
                  ref="asrExtFileInput"
                  type="file"
                  accept=".zip,application/zip"
                  style="display: none"
                  @change="onAsrExtFileChange"
                />
              </div>
            </div>

            <template v-if="asrExtUploading">
              <div class="asr-ext-progress">
                <el-progress :percentage="asrExtUploadPct" :stroke-width="8" />
              </div>
              <div class="asr-ext-meta">{{ $t('settings.72c41e01') }} {{ asrExtUploadPct }}{{ $t('settings.93da6bad') }}</div>
            </template>
            <template v-else-if="asrExtBusy">
              <div class="asr-ext-progress">
                <el-progress :percentage="asrExt?.progress || 0" :stroke-width="8" />
              </div>
              <div class="asr-ext-meta">
                {{ asrExt?.message || $t('settings.8b10d0e3') }}
                <template v-if="asrExt?.state === 'DOWNLOADING'">
                  {{ $t('settings.ca273b7a') }} {{ asrExtBytes(asrExt?.downloadedBytes) }} / {{ asrExt?.totalBytes ? asrExtBytes(asrExt?.totalBytes) : $t('settings.9d931517') }}
                </template>
              </div>
            </template>
            <template v-else-if="asrExtInstalled">
              <div class="asr-ext-meta">
                <template v-if="asrExt?.version">{{ $t('settings.3252f3f6') }} {{ asrExt.version }} · </template>
                {{ $t('settings.d919a08a') }} {{ asrExtBytes(asrExt?.installedBytes) }}{{ $t('settings.a8986ab0') }}
              </div>
              <div class="asr-ext-meta">
                <template v-if="asrExt?.sidecarHealthy && asrExt?.modelLoaded">
                  {{ $t('settings.78079249') }}{{ asrExt?.device || 'cpu' }}{{ $t('common.punct.rparen') }}{{ asrExt?.stub ? $t('settings.17304ed5') : '' }}
                </template>
                <template v-else-if="asrExt?.sidecarHealthy">
                  {{ $t('settings.e0d27b3c') }}
                </template>
                <template v-else-if="asrExt?.sidecarAlive">
                  {{ $t('settings.76c16fdc') }}
                </template>
                <template v-else>
                  {{ $t('settings.dd2e313d') }}{{ asrExt?.sidecarError ? '：' + asrExt.sidecarError : '' }}
                </template>
              </div>
              <div v-if="!asrExt?.localActive" class="asr-ext-hint">
                {{ $t('settings.20c27200') }}
              </div>
            </template>
            <template v-else>
              <div class="asr-ext-desc">
                {{ $t('settings.817a5384') }}
              </div>
              <el-alert
                v-if="asrExt?.state === 'FAILED'"
                type="error"
                :closable="false"
                show-icon
                class="asr-ext-alert"
                :title="asrExt?.error || $t('settings.9149f4f0')"
                :description="asrExt?.message || $t('settings.ff22a2bd')"
              />
            </template>

            <div v-if="asrExt?.portable" class="asr-ext-hint">
              {{ $t('settings.3084ff98') }}
              <code>data/config/asr-extension-urls.txt</code>{{ $t('settings.6743f1ce') }}
              <code>VID2NOTE_ASR_EXTENSION_URL</code> {{ $t('settings.7a087e38') }}
            </div>
          </div>
          <h3 class="set-group-title">{{ $t('settings.600af099') }}</h3>
          <div class="opts-card">
            <div class="opt-row">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.eae2156a') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.4acebc63') }}
                  <b>{{ $t('settings.8b285fff') }}</b>{{ $t('settings.ef665e46') }}
                </div>
              </div>
              <el-switch v-model="pref.noThinking" @change="savePrefs" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.95d4d34a') }}</div>
                <div class="opt-desc">{{ $t('settings.bd52d0af') }}</div>
              </div>
              <el-switch v-model="genSummary" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.de33caa1') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.f5397694') }}
                </div>
              </div>
              <el-switch v-model="pref.bilingualSubAuto" @change="savePrefs" />
            </div>
            <!-- 高级选项折叠（2026-12-15 设置页瘦身）：双语关联 / 文稿标点优先，低频 -->
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter); cursor: pointer" @click="llmAdvOpen = !llmAdvOpen">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.5a2f8893') }}</div>
                <div class="opt-desc">{{ $t('settings.043f7082') }}</div>
              </div>
              <el-icon class="adv-arrow" :class="{ open: llmAdvOpen }"><ArrowDown /></el-icon>
            </div>
            <div v-show="llmAdvOpen" class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.540f21a7') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.e50f425d') }}
                </div>
              </div>
              <el-switch :model-value="pref.subBilingualLink" @change="setSubBilingualLink" />
            </div>
            <div v-show="llmAdvOpen" class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.57dcc1b0') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.be629fe4') }}
                </div>
              </div>
              <el-switch v-model="pref.punctPreferAsr" @change="savePrefs" />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.d06182df') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.d956e281') }}
                </div>
              </div>
              <el-switch :model-value="pref.summaryTsMode === 'range'" @change="setTsMode" />
            </div>
            <SummaryModeOption />
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.4dab6016') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.f0da40a8') }}
                  <b>{{ $t('settings.9bcfc3f4') }}</b>{{ $t('settings.ed81068c') }}
                  <span v-if="asrDiarizationReason" style="display: block; margin-top: 4px; color: #e6a23c">
                    {{ asrDiarizationReason }}
                  </span>
                </div>
              </div>
              <el-switch
                v-model="pref.speakerDiarization"
                :disabled="!asrDiarizationSupported"
                :title="asrDiarizationReason"
                @change="savePrefs"
              />
            </div>
            <div class="opt-row" style="border-top: 1px solid var(--el-border-color-lighter)">
              <div style="flex: 1">
                <div class="opt-title">{{ $t('settings.cb7a9dc9') }}</div>
                <div class="opt-desc">
                  {{ $t('settings.79026fc5') }}
                </div>
              </div>
              <el-switch v-model="pref.chunkAnnotation" @change="savePrefs" />
            </div>
          </div>
          <!-- AI 助手名称与空会话推荐问题（2026-12-18 用户需求） -->
          <div class="panel pref-panel ai-profile-panel" style="margin-top: 22px">
            <div class="pref-row" style="align-items: flex-start">
              <div class="pref-text" style="flex: 1">
                <div class="pref-title">{{ $t('settings.86547a71') }}</div>
                <div class="pref-desc">{{ $t('settings.5bb6a0d9') }}</div>
              </div>
            </div>
            <div class="ai-name-row">
              <el-input v-model="aiNameDraft" maxlength="20" show-word-limit placeholder="Vino" style="max-width: 240px" @keyup.enter="saveAiName" />
              <el-button type="primary" :loading="aiNameSaving" @click="saveAiName">{{ $t('settings.351b8e44') }}</el-button>
              <el-button @click="resetAiName">{{ $t('settings.08ee5780') }}</el-button>
              <span class="muted ai-saved-hint">{{ aiNameSavedHint }}</span>
            </div>
            <div class="pref-row ai-tips-head" style="align-items: flex-start">
              <div class="pref-text" style="flex: 1">
                <div class="pref-title">{{ $t('settings.c437eee9') }}{{ aiSuggestionsDraft.length }}/20{{ $t('common.punct.rparen') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.7c911a4b') }} <b>⠿</b> {{ $t('settings.dba47958') }}
                </div>
              </div>
              <el-button :icon="Plus" @click="addAiSuggestion">{{ $t('settings.193bc91d') }}</el-button>
            </div>
            <div ref="aiTipsListEl" class="ai-tip-edit-list">
              <div
                v-for="(q, i) in aiSuggestionsDraft"
                :key="q + ':' + i"
                class="ai-tip-edit-row"
                :class="{ 'is-dragging': aiTipsDragIndex === i }"
              >
                <span class="drag-handle ai-tip-drag" :title="$t('settings.8c0ba569')" @pointerdown="onAiTipGrabDown($event, i)">⠿</span>
                <span class="ai-tip-idx">{{ i + 1 }}</span>
                <el-input v-model="aiSuggestionsDraft[i]" maxlength="120" :placeholder="$t('settings.82fadea3')" />
                <el-button circle text :icon="Delete" :title="$t('settings.ac19f557')" @click="removeAiSuggestion(i)" />
              </div>
              <div v-if="!aiSuggestionsDraft.length" class="muted ai-tip-empty">{{ $t('settings.28fe0006') }}</div>
            </div>
            <div class="ai-tips-actions">
              <el-button type="primary" :loading="aiSuggestionsSaving" @click="saveAiSuggestions">{{ $t('settings.82c904f1') }}</el-button>
              <el-button @click="resetAiSuggestions">{{ $t('settings.08ee5780') }}</el-button>
              <span class="muted ai-saved-hint">{{ aiSuggestionsSavedHint }}</span>
            </div>
          </div>

          <!-- AI 助手人设（#65 L3 2026-12-04）：账号设置落库，只作用于 AI 助手对话，不影响总结/判级/查词 -->
          <div class="panel pref-panel" style="margin-top: 22px">
            <div class="pref-row" style="align-items: flex-start">
              <div class="pref-text" style="flex: 1">
                <div class="pref-title">{{ $t('settings.cbfb75b7') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.527669dc') }}
                </div>
              </div>
            </div>
            <el-input
              v-model="personaDraft"
              type="textarea"
              :rows="4"
              maxlength="2000"
              show-word-limit
              :placeholder="$t('settings.a0723b1a')"
              style="margin-top: 8px"
            />
            <div style="display: flex; gap: 10px; margin-top: 10px; align-items: center">
              <el-button type="primary" :loading="personaSaving" @click="savePersona">{{ $t('settings.9c667849') }}</el-button>
              <el-button :disabled="!personaDraft && !aiPersona" @click="resetPersona">{{ $t('settings.08ee5780') }}</el-button>
              <span class="muted" style="font-size: 12px">{{ personaSavedHint }}</span>
            </div>
          </div>

          <!-- AI 助手长期记忆（#65 P0 2026-12-04）：L2 记忆条目管理 -->
          <div class="panel pref-panel" style="margin-top: 18px">
            <div class="pref-row" style="align-items: flex-start">
              <div class="pref-text" style="flex: 1">
                <div class="pref-title">{{ $t('settings.a4b5fb43') }}{{ memories.length }}/200{{ $t('common.punct.rparen') }}</div>
                <div class="pref-desc">
                  {{ $t('settings.7054fb37') }}
                </div>
              </div>
              <el-button :loading="memLoading" @click="loadMemories">{{ $t('settings.27e81dfd') }}</el-button>
              <el-button type="danger" text :disabled="!memories.length" @click="clearAllMemories">{{ $t('settings.fa932199') }}</el-button>
            </div>
            <el-empty v-if="!memLoading && !memories.length" :description="$t('settings.98a8f132')" :image-size="56" />
            <div v-for="m in memories" :key="m.id" class="mem-row">
              <div class="mem-main">
                <div class="mem-head">
                  <el-tag size="small" :type="m.scope === 'global' ? 'primary' : 'info'" effect="plain">{{ memScopeLabel(m.scope) }}</el-tag>
                  <b class="mem-title">{{ m.title }}</b>
                  <span class="muted mem-meta">{{ $t('settings.73106366') }} {{ m.hitCount }} {{ $t('settings.669070fd') }} {{ m.source === 'manual' ? $t('settings.7a2b47c7') : $t('settings.c5379f4f') }}</span>
                </div>
                <div class="mem-content">{{ m.content }}</div>
              </div>
              <div class="mem-acts">
                <el-button size="small" text @click="editMemory(m)">{{ $t('settings.4de58ed5') }}</el-button>
                <el-button size="small" text type="danger" @click="removeMemory(m)">{{ $t('settings.ac19f557') }}</el-button>
              </div>
            </div>
          </div>

          <!-- Token 用量（2026-12-18）：统计每次成功调用大模型服务商返回的 usage -->
          <h3 class="set-group-title">{{ $t('settings.62152a2e') }}</h3>
          <div class="panel pref-panel tu-panel" v-loading="llmUsageLoading">
            <div class="tu-range-row">
              <div class="tu-ranges">
                <button
                  v-for="opt in LLM_USAGE_RANGES"
                  :key="opt.key"
                  type="button"
                  class="tu-range-btn"
                  :class="{ on: llmUsageRange === opt.key }"
                  @click="setLlmUsageRange(opt.key)"
                >{{ opt.label }}</button>
              </div>
              <div class="tu-range-right">
                <span v-if="llmUsageRangeLabel" class="tu-range-label">{{ llmUsageRangeLabel }}</span>
                <el-button text size="small" :loading="llmUsageLoading" @click="loadLlmUsage">{{ $t('settings.27e81dfd') }}</el-button>
              </div>
            </div>
            <div v-if="llmUsageRange === 'custom'" class="tu-custom">
              <input v-model="llmUsageFrom" type="date" class="tu-date" :max="llmUsageTo || undefined" />
              <span class="muted">{{ $t('settings.7df85d9c') }}</span>
              <input v-model="llmUsageTo" type="date" class="tu-date" :min="llmUsageFrom || undefined" />
              <el-button size="small" type="primary" @click="loadLlmUsage">{{ $t('settings.71ba6ba6') }}</el-button>
            </div>

            <template v-if="llmUsage">
              <template v-if="llmUsage.summary.calls > 0">
                <div class="tu-summary">
                  <div class="tu-sum-label">{{ $t('settings.719f6cf0') }}</div>
                  <div class="tu-sum-total">
                    <b>{{ fmtUsageTokens(llmUsage.summary.totalTokens) }}</b><span>Token</span>
                  </div>
                  <div class="tu-stats">
                    <div class="tu-stat"><span>{{ $t('settings.0a09d288') }}</span><b>{{ fmtUsageTokens(llmUsage.summary.promptTokens) }}</b></div>
                    <div class="tu-stat"><span>{{ $t('settings.e74f6382') }}</span><b>{{ fmtUsageTokens(llmUsage.summary.completionTokens) }}</b></div>
                    <div class="tu-stat"><span>{{ $t('settings.2303698b') }}</span><b>{{ fmtUsageTokens(llmUsage.summary.cacheHitTokens) }}</b></div>
                    <div class="tu-stat"><span>{{ $t('settings.3596af45') }}</span><b>{{ llmUsage.summary.calls.toLocaleString() }} {{ $t('settings.b46950a7') }}</b></div>
                  </div>
                </div>

                <div class="tu-card">
                  <div class="tu-card-head">
                    <b>{{ $t('settings.431f7d79') }}</b>
                    <span class="tu-legend"><i />{{ llmUsageProvider === 'all' ? $t('settings.ae44263f') : llmUsageProvider }}</span>
                  </div>
                  <div class="tu-chart">
                    <div class="tu-yaxis">
                      <span>{{ fmtUsageTokens(llmUsageMax) }}</span>
                      <span>{{ fmtUsageTokens(Math.round(llmUsageMax / 2)) }}</span>
                      <span>0</span>
                    </div>
                    <div class="tu-plot">
                      <div class="tu-bars">
                        <div
                          v-for="b in llmUsage.buckets"
                          :key="b.key"
                          class="tu-bar-col"
                          :title="$t('settings.0a16f872', [b.label, fmtUsageTokens(b.totalTokens), b.calls])"
                        >
                          <i class="tu-bar" :style="{ height: usageBarPct(b.totalTokens) + '%' }" />
                        </div>
                      </div>
                      <div class="tu-xaxis">
                        <span v-for="(b, i) in llmUsage.buckets" :key="b.key">{{ usageBucketLabel(i) }}</span>
                      </div>
                    </div>
                  </div>
                </div>

                <div class="tu-card">
                  <div class="tu-card-head">
                    <b>{{ $t('settings.4b3352b1') }}</b>
                    <span class="tu-hint">{{ $t('settings.ac705775') }}</span>
                  </div>
                  <div v-if="!llmUsage.providers.length" class="tu-empty-inline">{{ $t('settings.ce3115dd') }}</div>
                  <button
                    v-for="p in llmUsage.providers"
                    :key="p.provider"
                    type="button"
                    class="tu-row"
                    :class="{ active: llmUsageProvider === p.provider }"
                    :title="$t('settings.b4a69c69', [p.provider, fmtUsageTokens(p.totalTokens), p.calls])"
                    @click="toggleLlmUsageProvider(p.provider)"
                  >
                    <div class="tu-row-top">
                      <span class="tu-row-name">{{ p.provider }}</span>
                      <span class="tu-row-val"><b>{{ fmtUsageTokens(p.totalTokens) }}</b><small>{{ usageShare(p.totalTokens, llmUsage.summary.totalTokens) }}%</small></span>
                    </div>
                    <div class="tu-track"><i :style="{ width: usageShare(p.totalTokens, llmUsage.summary.totalTokens) + '%' }" /></div>
                  </button>
                </div>

                <div class="tu-card">
                  <div class="tu-card-head">
                    <b>{{ $t('settings.64cd5244') }}</b>
                  </div>
                  <div class="tu-pills">
                    <button type="button" class="tu-pill" :class="{ on: llmUsageProvider === 'all' }" @click="llmUsageProvider = 'all'">{{ $t('settings.6eeacc18') }}</button>
                    <button
                      v-for="p in llmUsage.providers"
                      :key="p.provider"
                      type="button"
                      class="tu-pill"
                      :class="{ on: llmUsageProvider === p.provider }"
                      @click="llmUsageProvider = p.provider"
                    >{{ p.provider }}</button>
                  </div>
                  <div v-if="!llmUsageModels.length" class="tu-empty-inline">{{ $t('settings.15ec44a6') }}</div>
                  <div
                    v-for="m in llmUsageModels"
                    :key="m.provider + '|' + (m.model || '')"
                    class="tu-row static"
                    :title="$t('settings.dd435f46', [m.provider, m.model || $t('settings.41a59e3d'), fmtUsageTokens(m.totalTokens), m.calls])"
                  >
                    <div class="tu-row-top">
                      <span class="tu-row-name">{{ m.model || $t('settings.41a59e3d') }}</span>
                      <span class="tu-row-val"><b>{{ fmtUsageTokens(m.totalTokens) }}</b><small>{{ usageShare(m.totalTokens, llmUsage.summary.totalTokens) }}%</small></span>
                    </div>
                    <div class="tu-track"><i :style="{ width: usageShare(m.totalTokens, llmUsage.summary.totalTokens) + '%' }" /></div>
                  </div>
                </div>

                <div class="tu-foot">
                  <div v-if="llmUsage.summary.unreportedCalls > 0">{{ $t('settings.ccbda1e6') }} {{ llmUsage.summary.unreportedCalls }} {{ $t('settings.268d4713') }}</div>
                  <div>{{ $t('settings.bd99dc0f') }}</div>
                </div>
              </template>
              <div v-else class="tu-empty">
                {{ llmUsageRangeLabel }} {{ $t('settings.435f53e1') }}
              </div>
            </template>
            <div v-else-if="!llmUsageLoading" class="tu-empty">{{ $t('settings.2452ba2a') }}</div>
          </div>

    <!-- 模型切换浮层：固定在供应商卡片上层（fixed + teleport），不撑开卡片 -->
    <Teleport to="body">
      <div
        v-if="modelMenuProvider"
        class="prov-model-overlay"
        :style="{ top: modelMenu.top + 'px', left: modelMenu.left + 'px', width: modelMenu.width + 'px' }"
        @click.stop
      >
        <div class="prov-model-list">
          <button
            v-for="m in modelMenuProvider.models"
            :key="m.id"
            type="button"
            class="prov-model-opt"
            :class="{ on: menuCurrentModelId === m.id }"
            @click="selectMenuModel(m)"
          >
            <span class="prov-model-opt-main">
              <span class="prov-model-name">{{ modelText(m, modelMenuProvider) }}</span>
              <el-tag size="small" :type="m.kind === 'llm' ? 'primary' : 'success'" effect="plain" round>{{ m.kind === 'llm' ? $t('settings.23b366c2') : $t('settings.e574e523') }}</el-tag>
              <el-tag v-if="m.kind === 'llm' && m.visionSupported" size="small" type="info" effect="plain" round>{{ $t('settings.374ab82b') }}</el-tag>
              <el-tag v-if="m.kind === 'llm' && m.webSearchSupported" size="small" type="info" effect="plain" round>{{ $t('settings.6240e00f') }}</el-tag>
              <el-tag v-for="r in rolesOfModel(m)" :key="r.role" size="small" type="warning" effect="light" round>{{ r.label }}</el-tag>
            </span>
            <el-icon v-if="menuCurrentModelId === m.id" class="prov-model-opt-check" :size="14"><Check /></el-icon>
          </button>
        </div>
      </div>
    </Teleport>

  <AddProviderDialog />
  <ProviderEditDialog />
  <RolePickerDialog />
</template>


<style scoped>
.pref-panel {
  padding: 4px 20px;
  margin-bottom: 16px;
}

.pref-row {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 14px 0;
}
.pref-row + .pref-row {
  border-top: 1px solid var(--v2n-border, #ebeef5);
}

.set-group-title {
  margin: 20px 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text-dim);
  letter-spacing: 0.02em;
}
.set-group-title:first-of-type {
  margin-top: 4px;
}

.adv-arrow {
  margin-left: auto;
  font-size: 12px;
  color: var(--v2n-text-dim, #8b93a5);
  transition: transform 0.18s;
}
.adv-arrow.open {
  transform: rotate(180deg);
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

.list-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 4px;
}

.asr-ext-card {
  margin: 4px 0 16px;
  padding: 14px 16px;
  border: 1.5px solid var(--el-border-color-lighter);
  border-radius: 14px;
  background: var(--el-bg-color);
  box-sizing: border-box;
}
.asr-ext-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.asr-ext-title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.asr-ext-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.asr-ext-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.asr-ext-desc {
  margin-top: 8px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--el-text-color-secondary);
  word-break: break-word;
}
.asr-ext-meta {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.65;
  color: var(--el-text-color-secondary);
  word-break: break-word;
}
.asr-ext-progress {
  margin-top: 10px;
}
.asr-ext-hint {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--el-text-color-secondary);
  word-break: break-word;
}
.asr-ext-hint code {
  padding: 0 4px;
  border-radius: 4px;
  background: var(--el-fill-color-light);
  font-size: 11.5px;
}
.asr-ext-alert {
  margin-top: 10px;
}
@media (max-width: 600px) {
  .asr-ext-card {
    padding: 12px;
  }
  .asr-ext-actions {
    width: 100%;
  }
}

.empty-card {
  margin-top: 12px;
  border: 1.5px dashed var(--el-border-color);
  border-radius: 14px;
  padding: 28px 18px;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 14px;
  margin-bottom: 12px;
}

.opts-card {
  margin-top: 18px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 14px;
  padding: 4px 18px;
}
.opt-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 0;
}
.opt-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.opt-desc {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

@media (max-width: 768px) {
  .panel {
    padding: 14px;
  }
  .pref-panel {
    padding: 2px 14px;
  }
  .panel h3 {
    font-size: 15px;
  }
  .pref-row,
  .opt-row {
    padding: 11px 0;
    gap: 12px;
  }
  .pref-title,
  .opt-title {
    font-size: 13.5px;
  }
  .pref-desc,
  .opt-desc {
    font-size: 11.5px;
    line-height: 1.5;
  }
  .opts-card {
    padding: 2px 14px;
    margin-top: 14px;
  }
}

.mem-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--v2n-border, #e5e7eb);
  border-radius: 10px;
  margin-top: 8px;
}
.mem-main { flex: 1; min-width: 0; }
.mem-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.mem-title { font-size: 13.5px; }
.mem-meta { font-size: 12px; }
.mem-content {
  margin-top: 4px;
  font-size: 13px;
  color: var(--v2n-text-dim, #6b7280);
  white-space: pre-wrap;
  word-break: break-word;
}
.mem-acts { display: flex; flex-shrink: 0; gap: 2px; }
@media (max-width: 768px) {
  .mem-row { flex-direction: column; }
  .mem-acts { align-self: flex-end; }
}

/* Token 用量（2026-12-18）：设置→大模型板块 */
.tu-panel { padding: 14px 20px 16px; }
.tu-range-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.tu-ranges { display: inline-flex; gap: 2px; padding: 3px; border-radius: 10px; background: var(--v2n-panel-2, #eef1f7); flex-wrap: wrap; }
.tu-range-btn { border: 1px solid transparent; background: transparent; color: var(--v2n-text-dim, #8b93a5); font-size: 12px; padding: 5px 12px; border-radius: 8px; cursor: pointer; white-space: nowrap; font-family: inherit; }
.tu-range-btn:hover { color: var(--v2n-text, #303133); }
.tu-range-btn.on { background: var(--v2n-panel, #ffffff); border-color: var(--v2n-border, #d9dee8); color: var(--v2n-heading, #1a2233); font-weight: 600; box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08); }
.tu-range-right { display: flex; align-items: center; gap: 6px; }
.tu-range-label { font-size: 12px; color: var(--v2n-text-dim, #8b93a5); white-space: nowrap; }
.tu-custom { display: flex; align-items: center; gap: 8px; margin-top: 10px; flex-wrap: wrap; }
.tu-date { background: var(--v2n-panel, #ffffff); border: 1px solid var(--v2n-border, #d9dee8); border-radius: 8px; padding: 5px 8px; font-size: 12px; color: var(--v2n-text, #303133); font-family: inherit; }
html.dark .tu-date { color-scheme: dark; }

.tu-summary { margin-top: 12px; padding: 12px 14px; border-radius: 10px; background: var(--v2n-panel-2, #eef1f7); }
.tu-sum-label { font-size: 12px; color: var(--v2n-text-dim, #8b93a5); }
.tu-sum-total { margin-top: 2px; display: flex; align-items: baseline; gap: 6px; }
.tu-sum-total b { font-size: 26px; line-height: 1.2; font-weight: 700; color: var(--v2n-heading, #1a2233); }
.tu-sum-total span { font-size: 12px; color: var(--v2n-text-dim, #8b93a5); }
.tu-stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-top: 12px; padding-top: 10px; border-top: 1px solid var(--v2n-border, #d9dee8); }
.tu-stat span { display: block; font-size: 11px; color: var(--v2n-text-dim, #8b93a5); }
.tu-stat b { display: block; margin-top: 2px; font-size: 13px; font-weight: 600; color: var(--v2n-text, #303133); white-space: nowrap; }

.tu-card { margin-top: 10px; padding: 12px 14px; border-radius: 10px; background: var(--v2n-panel-2, #eef1f7); }
.tu-card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 10px; }
.tu-card-head b { font-size: 13px; color: var(--v2n-heading, #1a2233); }
.tu-hint { font-size: 11.5px; color: var(--v2n-text-dim, #8b93a5); }
.tu-legend { display: inline-flex; align-items: center; gap: 5px; font-size: 11.5px; color: var(--v2n-text-dim, #8b93a5); min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tu-legend i { width: 7px; height: 7px; border-radius: 50%; background: var(--v2n-accent, #3a6ff0); display: inline-block; flex: none; }

.tu-chart { display: flex; gap: 8px; }
.tu-yaxis { width: 42px; flex: none; height: 148px; display: flex; flex-direction: column; justify-content: space-between; font-size: 10.5px; color: var(--v2n-text-dim, #8b93a5); text-align: right; }
.tu-plot { flex: 1; min-width: 0; }
.tu-bars { height: 148px; display: flex; align-items: flex-end; gap: 2px; padding-top: 2px; border-bottom: 1px solid var(--v2n-border, #d9dee8); }
.tu-bar-col { flex: 1 1 0; height: 100%; display: flex; align-items: flex-end; justify-content: center; min-width: 0; }
.tu-bar { display: block; width: 70%; max-width: 22px; min-width: 2px; border-radius: 4px 4px 0 0; background: var(--v2n-accent, #3a6ff0); transition: height 0.2s; }
.tu-xaxis { display: flex; margin-top: 6px; }
.tu-xaxis span { flex: 1 1 0; min-width: 0; font-size: 10px; color: var(--v2n-text-dim, #8b93a5); text-align: center; white-space: nowrap; }
.tu-xaxis span:first-child { text-align: left; }
.tu-xaxis span:last-child { text-align: right; }

.tu-row { display: block; width: 100%; text-align: left; border: none; background: transparent; padding: 8px 6px; border-radius: 8px; color: inherit; cursor: pointer; font: inherit; }
.tu-row + .tu-row { margin-top: 2px; }
.tu-row:hover { background: var(--v2n-panel, #ffffff); }
.tu-row.active { background: var(--v2n-panel, #ffffff); box-shadow: inset 0 0 0 1px var(--v2n-accent, #3a6ff0); }
.tu-row.static { cursor: default; }
.tu-row.static:hover { background: transparent; }
.tu-row-top { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; }
.tu-row-name { font-size: 13px; color: var(--v2n-text, #303133); min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tu-row-val { display: inline-flex; align-items: baseline; gap: 6px; flex: none; }
.tu-row-val b { font-size: 12.5px; font-weight: 600; color: var(--v2n-heading, #1a2233); }
.tu-row-val small { font-size: 11px; color: var(--v2n-text-dim, #8b93a5); min-width: 28px; text-align: right; }
.tu-track { height: 4px; border-radius: 2px; background: var(--v2n-border, #d9dee8); margin-top: 6px; overflow: hidden; }
.tu-track i { display: block; height: 100%; border-radius: 2px; background: var(--v2n-accent, #3a6ff0); }

.tu-pills { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 8px; }
.tu-pill { border: 1px solid var(--v2n-border, #d9dee8); background: transparent; color: var(--v2n-text-dim, #8b93a5); font-size: 11.5px; padding: 4px 10px; border-radius: 999px; cursor: pointer; max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-family: inherit; }
.tu-pill:hover { color: var(--v2n-text, #303133); }
.tu-pill.on { background: var(--v2n-accent, #3a6ff0); border-color: var(--v2n-accent, #3a6ff0); color: #fff; }

.tu-foot { margin-top: 10px; font-size: 11.5px; line-height: 1.7; color: var(--v2n-text-dim, #8b93a5); }
.tu-empty { padding: 18px 4px; text-align: center; font-size: 12.5px; color: var(--v2n-text-dim, #8b93a5); }
.tu-empty-inline { padding: 8px 4px; font-size: 12px; color: var(--v2n-text-dim, #8b93a5); }

@media (max-width: 768px) {
  .tu-panel { padding: 12px 14px 14px; }
  .tu-summary { padding: 10px 12px; }
  .tu-sum-total b { font-size: 23px; }
  .tu-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px 10px; }
  .tu-ranges { width: 100%; justify-content: space-between; }
  .tu-range-btn { flex: 1; padding: 6px 4px; font-size: 11.5px; }
  .tu-range-right { width: 100%; justify-content: flex-end; }
  .tu-card { padding: 10px 12px; }
  .tu-chart { gap: 6px; }
  .tu-yaxis { width: 36px; height: 128px; font-size: 10px; }
  .tu-bars { height: 128px; }
  .tu-custom { gap: 6px; }
  .tu-date { flex: 1; min-width: 0; }
}

/* AI 助手名称与空会话推荐问题（2026-12-18） */
.ai-name-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 8px;
}
.ai-name-row .el-input {
  flex: 1 1 180px;
  max-width: 240px;
}
.ai-saved-hint {
  font-size: 12px;
}
.ai-tips-head {
  border-top: 1px solid var(--v2n-border, #ebeef5);
  margin-top: 14px;
}
.ai-tip-edit-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 4px;
}
.ai-tip-edit-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border: 1px solid var(--v2n-border, #d9dee8);
  border-radius: 10px;
  background: var(--v2n-panel-2, #eef1f7);
  transition: background 0.15s, border-color 0.15s, box-shadow 0.15s;
}
.ai-tip-edit-row.is-dragging {
  border-color: var(--v2n-accent, #3a6ff0);
  background: var(--v2n-panel, #ffffff);
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.12);
}
.ai-tip-drag {
  flex: none;
  width: 26px;
  height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  color: var(--v2n-text-dim, #8b93a5);
  cursor: grab;
  touch-action: none;
  user-select: none;
  -webkit-user-select: none;
  font-size: 16px;
}
.ai-tip-drag:active,
.ai-tip-edit-row.is-dragging .ai-tip-drag {
  cursor: grabbing;
  color: var(--v2n-accent, #3a6ff0);
}
.ai-tip-idx {
  flex: none;
  width: 18px;
  text-align: center;
  font-size: 12px;
  color: var(--v2n-text-dim, #8b93a5);
  font-variant-numeric: tabular-nums;
}
.ai-tip-edit-row .el-input {
  flex: 1;
  min-width: 0;
}
.ai-tip-empty {
  padding: 8px 4px;
  font-size: 12px;
}
.ai-tips-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-top: 12px;
}
@media (max-width: 768px) {
  .ai-name-row .el-input {
    max-width: none;
    flex: 1 1 160px;
  }
  .ai-tip-edit-row {
    gap: 6px;
    padding: 6px;
  }
  .ai-tip-drag {
    width: 30px;
    height: 36px;
  }
  .ai-tip-edit-row .el-button {
    flex: none;
  }
  .ai-tips-head {
    flex-wrap: wrap;
    gap: 8px;
  }
  .ai-tips-head .el-button {
    margin-left: auto;
  }
}

.role-cards {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.role-card {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  text-align: left;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  border-radius: 10px;
  padding: 10px 14px;
  cursor: pointer;
  font-family: inherit;
  color: var(--v2n-text);
  transition: border-color 0.15s, box-shadow 0.15s;
}
.role-card:hover {
  border-color: var(--v2n-accent);
  box-shadow: 0 3px 12px rgba(0, 0, 0, 0.06);
}
.role-icon {
  width: 34px;
  height: 34px;
  border-radius: 9px;
  background: var(--v2n-fill);
  color: var(--v2n-accent);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.role-main {
  min-width: 0;
  flex: 1;
}
.role-title {
  font-weight: 600;
  font-size: 14px;
}
.role-desc {
  margin-top: 2px;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.role-value {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  max-width: 48%;
  font-size: 13px;
  color: var(--v2n-accent);
  justify-content: flex-end;
}
.role-model {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.role-unset {
  color: var(--v2n-text-dim);
}
.role-arrow {
  flex-shrink: 0;
  color: var(--v2n-text-dim);
}

.prov-model-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text);
  word-break: normal;
  overflow-wrap: break-word;
}

.prov-model-overlay {
  position: fixed;
  z-index: 2600;
}
.prov-model-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 4px;
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  background: var(--v2n-panel);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.18);
  max-height: min(300px, 60vh);
  overflow-y: auto;
  box-sizing: border-box;
}
.prov-model-opt {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  text-align: left;
  border: 1px solid transparent;
  background: transparent;
  padding: 7px 8px;
  border-radius: 6px;
  cursor: pointer;
  font-family: inherit;
  color: var(--v2n-text);
}
.prov-model-opt:hover { background: var(--v2n-fill); }
.prov-model-opt.on {
  background: var(--v2n-accent-soft, rgba(58, 111, 240, 0.08));
  border-color: var(--v2n-accent);
}
.prov-model-opt-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 0;
}
.prov-model-opt-check { color: var(--v2n-accent); flex-shrink: 0; }

@media (max-width: 768px) {
  .role-card {
    flex-wrap: wrap;
  }
  .role-value {
    max-width: 100%;
    width: 100%;
    justify-content: flex-start;
    padding-left: 46px;
  }
}
</style>
