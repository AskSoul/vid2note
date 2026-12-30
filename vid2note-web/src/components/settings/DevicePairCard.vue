<script setup lang="ts">
import { t as tr } from '@/i18n'
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CopyDocument, Delete, EditPen, Key, Refresh } from '@element-plus/icons-vue'
import {
  createPairingCodeForDisplay,
  deviceAuth,
  refreshPairedDevices,
  renameDeviceById,
  revokeAllDevices,
  revokeDeviceById,
} from '@/composables/useDeviceAuth'
import type { DevicePairingCodeVO, PairedDeviceVO } from '@/api/device'
import { copyText } from '@/components/ai/mobileConnectHelpers'

/**
 * 设置→常规：设备配对与访问（#98 2026-12-26）。
 * 生成一次性配对码（5 分钟）、查看已配对设备（含当前设备）、撤销单个/全部失效；本机免配对状态展示。
 */
const pairInfo = ref<DevicePairingCodeVO | null>(null)
const generating = ref(false)
const errorMsg = ref('')
let expireTimer: number | undefined

function fmtTime(v: string | null | undefined): string {
  if (!v) return '—'
  return v.replace('T', ' ').slice(0, 19)
}
function expiresText(): string {
  const p = pairInfo.value
  if (!p) return ''
  const left = Math.max(0, Math.round((new Date(p.expiresAt).getTime() - Date.now()) / 1000))
  if (left <= 0) return tr('settings.e472e82d')
  return tr('settings.c0314cc6', [Math.floor(left / 60), left % 60])
}
async function generateCode() {
  if (generating.value) return
  generating.value = true
  errorMsg.value = ''
  try {
    pairInfo.value = await createPairingCodeForDisplay()
    scheduleExpire()
  } catch (e) {
    errorMsg.value = e instanceof Error ? e.message : tr('settings.d2b35e1c')
  } finally {
    generating.value = false
  }
}
function scheduleExpire() {
  if (expireTimer !== undefined) window.clearTimeout(expireTimer)
  const p = pairInfo.value
  if (!p) return
  expireTimer = window.setTimeout(() => {
    pairInfo.value = null
    expireTimer = undefined
  }, Math.max(1000, p.expiresInSeconds * 1000))
}
async function copyCode() {
  if (!pairInfo.value) return
  const ok = await copyText(pairInfo.value.code)
  if (ok) ElMessage.success(tr('settings.3cc2d64d'))
  else ElMessage.warning(tr('settings.03681688'))
}
async function onRename(d: PairedDeviceVO) {
  let value = ''
  try {
    const res = await ElMessageBox.prompt(tr('settings.35e20938'), tr('settings.84d5772a'), {
      inputValue: d.name,
      confirmButtonText: tr('settings.26a6641a'),
      cancelButtonText: tr('settings.0764d69a'),
      inputValidator: (v: string) => {
        const s = (v || '').trim()
        if (!s) return tr('settings.a914bd4f')
        if (s.length > 32) return tr('settings.59e75215')
        return true
      },
    })
    value = String(res.value || '').trim()
  } catch {
    return
  }
  if (!value) return
  const ok = await renameDeviceById(d.id, value)
  if (ok) ElMessage.success(tr('settings.1c85509c'))
  else ElMessage.error(deviceAuth.error || tr('settings.d4db3c69'))
}

async function onRevoke(d: PairedDeviceVO) {
  try {
    await ElMessageBox.confirm(
      tr('settings.ee3c729b', [d.name]),
      tr('settings.d0c37b9b'),
      { type: 'warning', confirmButtonText: tr('settings.c15d51ac'), cancelButtonText: tr('settings.0764d69a') },
    )
  } catch {
    return
  }
  const ok = await revokeDeviceById(d.id)
  if (ok) ElMessage.success(tr('settings.a14fce1c'))
  else ElMessage.error(deviceAuth.error || tr('settings.acccf0f3'))
}
async function onRevokeAll() {
  try {
    await ElMessageBox.confirm(
      tr('settings.102c70e8'),
      tr('settings.19fb8301'),
      { type: 'warning', confirmButtonText: tr('settings.09a4a520'), cancelButtonText: tr('settings.0764d69a') },
    )
  } catch {
    return
  }
  const n = await revokeAllDevices(false)
  if (n >= 0) ElMessage.success(tr('settings.457b2ecd', [n]))
  else ElMessage.error(deviceAuth.error || tr('settings.3bfe2a05'))
}

onMounted(() => {
  void refreshPairedDevices()
})
onBeforeUnmount(() => {
  if (expireTimer !== undefined) window.clearTimeout(expireTimer)
})
</script>

<template>
  <div class="device-pair-card">
    <div class="dp-head">
      <div class="dp-title">
        <el-icon><Key /></el-icon>
        <span>{{ $t('settings.ba52a26d') }}</span>
        <el-tag size="small" effect="light" round :type="deviceAuth.loopback ? 'success' : deviceAuth.paired ? 'primary' : 'warning'">
          {{ deviceAuth.loopback ? $t('settings.a959d860') : deviceAuth.paired ? $t('settings.46291079', [deviceAuth.deviceName || $t('settings.255a7b99')]) : $t('settings.8954c464') }}
        </el-tag>
      </div>
      <el-button size="small" circle text :icon="Refresh" :title="$t('settings.3315052d')" :loading="deviceAuth.devicesLoading" @click="refreshPairedDevices" />
    </div>
    <div class="dp-note">
      {{ $t('settings.9458466b') }} <code>scripts\mobile-url.bat</code> {{ $t('settings.69a34a1d') }}
    </div>

    <div class="dp-generate-row">
      <el-button type="primary" size="small" round :icon="Key" :loading="generating" @click="generateCode">
        {{ $t('settings.f3eb4050') }}
      </el-button>
      <template v-if="pairInfo">
        <code class="dp-code">{{ pairInfo.code }}</code>
        <el-button size="small" round :icon="CopyDocument" @click="copyCode">{{ $t('settings.b0399c09') }}</el-button>
        <span class="dp-expire">{{ expiresText() }}</span>
      </template>
      <span v-else class="dp-expire">{{ $t('settings.826acd90') }}</span>
    </div>
    <div v-if="errorMsg" class="dp-error">{{ errorMsg }}</div>

    <div class="dp-list-head">
      <span>{{ $t('settings.c57e821d') }}{{ deviceAuth.devices.length }}{{ $t('common.punct.rparen') }}</span>
      <el-button
        v-if="deviceAuth.devices.length > 0"
        size="small"
        type="danger"
        text
        :icon="Delete"
        @click="onRevokeAll"
      >
        {{ $t('settings.09a4a520') }}
      </el-button>
    </div>
    <div v-if="deviceAuth.devicesLoading && deviceAuth.devices.length === 0" class="dp-empty">{{ $t('settings.c54f087b') }}</div>
    <div v-else-if="deviceAuth.devices.length === 0" class="dp-empty">{{ $t('settings.af9325e0') }}</div>
    <div v-for="d in deviceAuth.devices" :key="d.id" class="dp-device" :data-device-id="d.id">
      <div class="dp-device-main">
        <div class="dp-device-name">
          {{ d.name }}
          <el-tag v-if="d.current" size="small" type="primary" effect="light" round>{{ $t('settings.80407003') }}</el-tag>
        </div>
        <div class="dp-device-meta">
          {{ $t('settings.068e91e7') }} {{ fmtTime(d.createdAt) }} {{ $t('settings.fa410f79') }} {{ fmtTime(d.lastSeenAt) }}
        </div>
      </div>
      <div class="dp-actions">
        <el-button size="small" text :icon="EditPen" class="dp-rename" @click="onRename(d)">
          {{ $t('settings.2b69aa47') }}
        </el-button>
        <el-button size="small" type="danger" text :icon="Delete" class="dp-revoke" @click="onRevoke(d)">
          {{ $t('settings.c15d51ac') }}
        </el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.device-pair-card {
  margin: 14px 0 18px;
  padding: 14px 16px;
  border: 1px solid var(--v2n-border);
  border-radius: 12px;
  background: var(--v2n-panel);
  box-sizing: border-box;
}
.dp-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.dp-title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-weight: 600;
  font-size: 14px;
  color: var(--v2n-heading);
  min-width: 0;
}
.dp-note {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.55;
  color: var(--v2n-text-dim);
  overflow-wrap: anywhere;
}
.dp-generate-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 10px;
}
.dp-code {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 2px;
  padding: 3px 10px;
  border-radius: 8px;
  background: var(--el-fill-color-light);
  color: var(--v2n-text);
  user-select: all;
  font-family: ui-monospace, Consolas, monospace;
}
.dp-expire {
  font-size: 11px;
  color: var(--v2n-text-dim);
}
.dp-error {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
  font-size: 12px;
  overflow-wrap: anywhere;
}
.dp-list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 12px;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.dp-empty {
  margin-top: 6px;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.dp-device {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 8px;
  padding: 8px 10px;
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  background: var(--v2n-panel-2, var(--el-fill-color-lighter));
  min-width: 0;
}
.dp-device-main {
  min-width: 0;
  flex: 1;
}
.dp-device-name {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text);
  overflow-wrap: anywhere;
}
.dp-device-meta {
  margin-top: 3px;
  font-size: 11px;
  color: var(--v2n-text-dim);
  overflow-wrap: anywhere;
}
.dp-actions {
  flex: none;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 2px;
}
@media (max-width: 768px) {
  .device-pair-card {
    padding: 12px;
  }
  .dp-device {
    flex-wrap: wrap;
  }
}
</style>
