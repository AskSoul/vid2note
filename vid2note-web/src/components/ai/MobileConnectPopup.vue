<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Close, CopyDocument } from '@element-plus/icons-vue'
import { getLanStatus, getTailscaleStatus } from '@/api/settings'
import { createDevicePairingCode } from '@/api/device'
import { buildPairUrl } from '@/utils/devicePairing'
import { loadMobileTailscaleUrl, saveMobileTailscaleUrl, uiPrefs } from '@/stores/uiPrefs'
import { placePopupNearAnchor, type RectLike } from './ballMenuPosition'
import { buildCaUrl, buildLanUrl, copyText, normalizeTailscaleUrl, resolveLanIp } from './mobileConnectHelpers'

/**
 * 手机连接悬浮弹窗（#99 2026-12-26）：
 * - 局域网直连：二维码 https://<LAN IP>:8443/ + 地址复制 + CA 证书下载与 Android/iPhone 安装步骤（可折叠）；
 * - Tailscale 远程：后端自动检测（Windows 便携版本机 CLI）优先、其次 uiPrefs 手动保存地址（服务端单一数据源）；
 *   无地址时展示开启步骤与引导（不使用 funnel）；两页签始终可切换，已配置/检测到 Tailscale 时默认展示。
 * 弹窗随锚点子球自动左右/上下翻转并钳制在视口内，不遮挡主球、不裁切。
 */
const props = defineProps<{
  anchorRect: RectLike
  ballRect: RectLike
}>()
const emit = defineEmits<{ (e: 'close'): void }>()

const tab = ref<'lan' | 'tailscale'>('lan')
const tabTouched = ref(false)
const lanIp = ref('')
const lanLoading = ref(true)
const lanChecking = ref(false)
const lanStatus = ref<{ reachable: boolean; certMatchesIp: boolean } | null>(null)
const detectedUrl = ref('')
const tailscaleLoaded = ref(false)
const inputUrl = ref('')
const saving = ref(false)
const qrDataUrl = ref('')
const pairCode = ref('')
const pairLoading = ref(false)
const pairError = ref('')
const popupEl = ref<HTMLElement | null>(null)
const popupStyle = ref<Record<string, string>>({})
let qrSeq = 0
let resizeRo: ResizeObserver | undefined
let lanPollTimer: number | undefined
let pairTimer: number | undefined

const POPUP_W = 264
const DEFAULT_H = 430
const CA_STEPS = computed(() => [
  { label: 'Android', text: tr('ai.0be1a1ee') },
  { label: 'iPhone', text: tr('ai.68bfd9a2') },
])
const TS_STEPS = computed(() => [
  tr('ai.41570334'),
  tr('ai.b3bd8bd3'),
  tr('ai.6d58a74c'),
  tr('ai.510d75ec'),
  tr('ai.f934a189'),
])

const manualUrl = computed(() => (uiPrefs.mobileTailscaleUrl || '').trim())
const tailscaleUrl = computed(() => detectedUrl.value || manualUrl.value)
const caUrl = computed(() => (lanIp.value ? buildCaUrl(lanIp.value) : ''))
const lanUrl = computed(() => (lanIp.value ? buildLanUrl(lanIp.value) : ''))
const activeUrl = computed(() => (tab.value === 'lan' ? lanUrl.value : tailscaleUrl.value))
const pairUrl = computed(() => (activeUrl.value ? buildPairUrl(activeUrl.value, pairCode.value) : ''))

function applyPosition() {
  const el = popupEl.value
  const w = el?.offsetWidth || POPUP_W
  const h = el?.offsetHeight || DEFAULT_H
  const p = placePopupNearAnchor(props.anchorRect, [props.ballRect], w, h, window.innerWidth, window.innerHeight)
  popupStyle.value = { left: `${p.left}px`, top: `${p.top}px` }
}
function schedulePosition() {
  void nextTick(applyPosition)
}

async function checkLan() {
  const ip = lanIp.value
  if (!ip) {
    lanStatus.value = null
    return
  }
  lanChecking.value = true
  try {
    const st = await getLanStatus(ip)
    if (lanIp.value === ip) lanStatus.value = { reachable: !!st?.reachable, certMatchesIp: !!st?.certMatchesIp }
  } catch {
    if (lanIp.value === ip) lanStatus.value = null
  } finally {
    if (lanIp.value === ip) lanChecking.value = false
  }
}
async function loadLan() {
  lanLoading.value = true
  const prev = lanIp.value
  lanIp.value = await resolveLanIp()
  lanLoading.value = false
  if (lanIp.value !== prev || !lanStatus.value) void checkLan()
}
/** 弹窗打开期间轮询 /lan-ip.txt：电脑重签证书/IP 变化后二维码与状态自动刷新，无需关重开 */
async function pollLan() {
  const next = await resolveLanIp()
  if (next && next !== lanIp.value) {
    lanIp.value = next
    void checkLan()
  }
}
async function loadTailscale() {
  try {
    const st = await getTailscaleStatus()
    detectedUrl.value = st?.detected && st.url ? st.url : ''
  } catch {
    detectedUrl.value = ''
  }
  tailscaleLoaded.value = true
}
async function initLoad() {
  applyPosition()
  await Promise.all([loadLan(), loadMobileTailscaleUrl(), loadTailscale()])
  inputUrl.value = manualUrl.value
  if (!tabTouched.value) tab.value = tailscaleUrl.value ? 'tailscale' : 'lan'
  schedulePosition()
}

async function refreshQr() {
  const text = pairUrl.value
  const seq = ++qrSeq
  if (!text) {
    qrDataUrl.value = ''
    return
  }
  try {
    const QRCode = await import('qrcode')
    const data = await QRCode.toDataURL(text, { width: 200, margin: 1 })
    if (seq === qrSeq) qrDataUrl.value = data
  } catch {
    if (seq === qrSeq) qrDataUrl.value = ''
  }
}

function selectTab(next: 'lan' | 'tailscale') {
  tabTouched.value = true
  tab.value = next
}

async function copyAddr() {
  if (!activeUrl.value) return
  const ok = await copyText(activeUrl.value)
  if (ok) ElMessage.success(tr('ai.cb95091d'))
  else ElMessage.warning(tr('ai.a33f3ff3'))
}

async function saveManual() {
  const res = normalizeTailscaleUrl(inputUrl.value)
  if (!res.ok) {
    ElMessage.warning(res.error)
    return
  }
  saving.value = true
  try {
    await saveMobileTailscaleUrl(res.url)
    inputUrl.value = res.url
    ElMessage.success(tr('ai.cd1d3c93'))
  } catch {
    ElMessage.error(tr('ai.22695073'))
  } finally {
    saving.value = false
  }
}

async function clearManual() {
  saving.value = true
  try {
    await saveMobileTailscaleUrl(null)
    inputUrl.value = ''
    ElMessage.success(tr('ai.aebf4d5a'))
  } catch {
    ElMessage.error(tr('ai.87159e6e'))
  } finally {
    saving.value = false
  }
}

async function loadPairCode() {
  if (pairTimer !== undefined) {
    window.clearTimeout(pairTimer)
    pairTimer = undefined
  }
  pairLoading.value = true
  try {
    const r = await createDevicePairingCode()
    pairCode.value = r.code
    pairError.value = ''
    const refreshMs = Math.max(15000, (r.expiresInSeconds - 20) * 1000)
    pairTimer = window.setTimeout(() => {
      void loadPairCode()
    }, refreshMs)
  } catch (e) {
    pairCode.value = ''
    pairError.value = e instanceof Error ? e.message : tr('ai.763691ea')
  } finally {
    pairLoading.value = false
  }
}
watch(pairUrl, () => {
  void refreshQr()
}, { immediate: true })
watch([tab, lanIp, lanLoading, tailscaleLoaded, detectedUrl, manualUrl, qrDataUrl], schedulePosition)

onMounted(() => {
  inputUrl.value = manualUrl.value
  void initLoad()
  void loadPairCode()
  lanPollTimer = window.setInterval(() => { void pollLan() }, 2000)
  if (typeof ResizeObserver !== 'undefined' && popupEl.value) {
    resizeRo = new ResizeObserver(() => applyPosition())
    resizeRo.observe(popupEl.value)
  }
})
onBeforeUnmount(() => {
  resizeRo?.disconnect()
  resizeRo = undefined
  if (lanPollTimer !== undefined) window.clearInterval(lanPollTimer)
  lanPollTimer = undefined
  if (pairTimer !== undefined) window.clearTimeout(pairTimer)
  pairTimer = undefined
})
</script>

<template>
  <div
    ref="popupEl"
    class="ai-mobile-connect-pop"
    role="dialog"
    :aria-label="$t('ai.f6ef1549')"
    :style="popupStyle"
    :data-pair-url="pairUrl"
    @click.stop
    @pointerdown.stop
  >
    <div class="mc-head">
      <span class="mc-title">{{ $t('ai.f6ef1549') }}</span>
      <button type="button" class="mc-close" :title="$t('ai.6e203f27')" :aria-label="$t('ai.6e203f27')" @click="emit('close')">
        <el-icon :size="14"><Close /></el-icon>
      </button>
    </div>
    <div class="mc-tabs" role="tablist">
      <button
        type="button"
        class="mc-tab"
        :class="{ 'is-active': tab === 'lan' }"
        data-tab="lan"
        role="tab"
        :aria-selected="tab === 'lan'"
        @click="selectTab('lan')"
      >{{ $t('ai.78654fbb') }}</button>
      <button
        type="button"
        class="mc-tab"
        :class="{ 'is-active': tab === 'tailscale' }"
        data-tab="tailscale"
        role="tab"
        :aria-selected="tab === 'tailscale'"
        @click="selectTab('tailscale')"
      >{{ $t('ai.d43553e7') }}</button>
    </div>

    <div class="mc-pair-box">
      <template v-if="pairLoading && !pairCode"><span class="mc-hint">{{ $t('ai.53eaeba0') }}</span></template>
      <template v-else-if="pairCode">
        <span class="mc-hint">{{ $t('ai.0de8f191') }}</span>
        <code class="mc-pair-code">{{ pairCode }}</code>
        <span class="mc-hint">{{ $t('ai.d794f02d') }}</span>
      </template>
      <span v-else class="mc-pair-error">{{ pairError || $t('ai.a21ea310') }}</span>
    </div>

    <div v-if="tab === 'lan'" class="mc-body mc-pane-lan" role="tabpanel">
      <div v-if="lanLoading" class="mc-hint">{{ $t('ai.d8dc6c52') }}</div>
      <div v-else-if="!lanIp" class="mc-error mc-lan-error">
        {{ $t('ai.5d670d6f') }}
      </div>
      <template v-else>
        <div v-if="lanChecking && !lanStatus" class="mc-hint">{{ $t('ai.8622c3f7') }}</div>
        <div v-else-if="lanStatus && (!lanStatus.reachable || !lanStatus.certMatchesIp)" class="mc-warn mc-lan-warn">
          {{ lanStatus.reachable ? $t('ai.8d349bda') : $t('ai.9cc51f9a') }}{{ $t('ai.6c0d9e19') }}
        </div>
        <div v-else-if="lanStatus && lanStatus.reachable && lanStatus.certMatchesIp" class="mc-hint mc-lan-ok">{{ $t('ai.5a572e54') }}</div>
        <div class="mc-qr">
          <img v-if="qrDataUrl" :src="qrDataUrl" :alt="$t('ai.2d5ba348')" width="200" height="200" />
          <div v-else class="mc-qr-empty">{{ $t('ai.a309816d') }}</div>
        </div>
        <div class="mc-addr-row">
          <code class="mc-addr">{{ lanUrl }}</code>
          <el-button size="small" :icon="CopyDocument" @click="copyAddr">{{ $t('ai.84f2f51b') }}</el-button>
        </div>
        <div class="mc-hint">{{ $t('ai.866e5023') }}</div>
        <details class="mc-ca-steps">
          <summary>{{ $t('ai.90430ddd') }}</summary>
          <div class="mc-ca-body">
            <div class="mc-hint">{{ $t('ai.510b867b') }}</div>
            <a class="mc-ca-link" :href="caUrl" target="_blank" rel="noopener">{{ caUrl }}</a>
            <div v-for="s in CA_STEPS" :key="s.label" class="mc-step-row"><b>{{ s.label }}</b>{{ $t('common.punct.colon') }}{{ s.text }}</div>
          </div>
        </details>
      </template>
    </div>

    <div v-else class="mc-body mc-pane-tailscale" role="tabpanel">
      <div v-if="!tailscaleLoaded" class="mc-hint">{{ $t('ai.5ae60247') }}</div>
      <template v-else>
        <template v-if="tailscaleUrl">
          <div class="mc-qr">
            <img v-if="qrDataUrl" :src="qrDataUrl" :alt="$t('ai.41f14ac6')" width="200" height="200" />
            <div v-else class="mc-qr-empty">{{ $t('ai.a309816d') }}</div>
          </div>
          <div class="mc-addr-row">
            <code class="mc-addr mc-ts-url">{{ tailscaleUrl }}</code>
            <el-button size="small" :icon="CopyDocument" @click="copyAddr">{{ $t('ai.84f2f51b') }}</el-button>
          </div>
          <div class="mc-hint">{{ $t('ai.658d4a99') }}</div>
          <div v-if="detectedUrl" class="mc-hint">{{ $t('ai.edb30109') }}</div>
        </template>
        <template v-else>
          <ol class="mc-steps">
            <li v-for="(s, i) in TS_STEPS" :key="i">{{ s }}</li>
          </ol>
          <div class="mc-warn">{{ $t('ai.c2c9f7b9') }} <code>tailscale funnel</code>{{ $t('ai.8b234ea0') }} <code>tailscale serve reset</code>{{ $t('ai.0095b615') }}</div>
        </template>
        <div class="mc-manual">
          <div class="mc-manual-title">{{ $t('ai.a4d354ae') }}</div>
          <div class="mc-manual-row">
            <el-input
              v-model="inputUrl"
              size="small"
              placeholder="https://xxx.ts.net"
              class="mc-ts-input"
              @keyup.enter="saveManual"
            />
            <el-button size="small" type="primary" :loading="saving" @click="saveManual">{{ $t('ai.810fbaea') }}</el-button>
          </div>
          <div class="mc-manual-actions">
            <el-button v-if="manualUrl" size="small" text type="danger" @click="clearManual">{{ $t('ai.145900bc') }}</el-button>
            <span class="mc-hint">{{ $t('ai.cf1bafcb') }}</span>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.ai-mobile-connect-pop {
  position: fixed;
  z-index: 3001;
  box-sizing: border-box;
  width: 264px;
  max-height: calc(100vh - 20px);
  overflow-y: auto;
  padding: 10px 12px 12px;
  border-radius: 14px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--v2n-text);
  box-shadow: 0 10px 30px rgba(0, 0, 0, 0.22);
  font-size: 12px;
  line-height: 1.45;
}
.mc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.mc-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-heading);
}
.mc-close {
  border: none;
  background: transparent;
  color: var(--v2n-text-dim);
  cursor: pointer;
  padding: 2px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}
.mc-tabs {
  display: flex;
  gap: 6px;
  padding: 2px;
  border-radius: 9px;
  background: var(--el-fill-color-light);
  margin-bottom: 10px;
}
.mc-tab {
  flex: 1;
  border: none;
  background: transparent;
  color: var(--v2n-text-dim);
  border-radius: 7px;
  padding: 5px 4px;
  font-size: 12px;
  cursor: pointer;
}
.mc-tab.is-active {
  background: var(--v2n-panel);
  color: var(--el-color-primary);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}
.mc-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.mc-qr {
  width: 208px;
  height: 208px;
  margin: 0 auto;
  padding: 4px;
  border-radius: 10px;
  background: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--v2n-border);
}
.mc-qr img {
  width: 200px;
  height: 200px;
  display: block;
}
.mc-qr-empty {
  color: #666;
  font-size: 12px;
}
.mc-addr-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.mc-addr {
  flex: 1;
  min-width: 0;
  font-size: 11px;
  word-break: break-all;
  padding: 4px 6px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  color: var(--v2n-text);
  user-select: all;
}
.mc-pair-box {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 8px;
  padding: 6px 8px;
  border-radius: 8px;
  background: var(--el-fill-color-light);
}
.mc-pair-code {
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 1.5px;
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--v2n-panel);
  color: var(--el-color-primary);
  font-family: ui-monospace, Consolas, monospace;
  user-select: all;
}
.mc-pair-error {
  color: var(--el-color-danger);
  font-size: 11px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}
.mc-hint {
  color: var(--v2n-text-dim);
  font-size: 11px;
  line-height: 1.45;
}
.mc-error {
  color: var(--el-color-danger);
  font-size: 12px;
}
.mc-ca-steps {
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  padding: 6px 8px;
  background: var(--el-fill-color-lighter);
}
.mc-ca-steps summary {
  cursor: pointer;
  font-size: 12px;
  color: var(--v2n-text);
  outline: none;
}
.mc-ca-body {
  margin-top: 6px;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.mc-ca-link {
  color: var(--el-color-primary);
  word-break: break-all;
  font-size: 11px;
}
.mc-step-row {
  font-size: 11px;
  color: var(--v2n-text-dim);
  line-height: 1.45;
}
.mc-step-row b {
  color: var(--v2n-text);
}
.mc-steps {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 11px;
  color: var(--v2n-text);
}
.mc-warn {
  font-size: 11px;
  color: var(--el-color-warning);
  line-height: 1.45;
}
.mc-manual {
  border-top: 1px dashed var(--v2n-border);
  padding-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.mc-manual-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--v2n-text);
}
.mc-manual-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.mc-ts-input {
  flex: 1;
  min-width: 0;
}
.mc-manual-actions {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}
</style>
