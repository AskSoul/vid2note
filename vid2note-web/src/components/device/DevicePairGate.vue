<script setup lang="ts">
import { t } from '@/i18n'
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { completePairing, deviceAuth } from '@/composables/useDeviceAuth'
import { parsePairCodeFromSearch } from '@/utils/devicePairing'

/**
 * 设备配对门禁（#98 2026-12-26）：非本机且未配对的浏览器访问时全屏显示。
 * 支持扫码直达（URL ?pair=CODE 自动配对）与手动输入配对码；配对成功后才加载正常路由视图。
 */
const code = ref('')
const deviceName = ref(defaultDeviceName())
const autoPairing = ref(false)
const route = useRoute()
const router = useRouter()

async function cleanPairQuery() {
  if (route.query.pair == null) return
  const q = { ...route.query }
  delete q.pair
  await router.replace({ path: route.path, query: q, hash: route.hash })
}

function defaultDeviceName(): string {
  try {
    const ua = navigator.userAgent || ''
    if (/iPad/i.test(ua)) return 'iPad'
    if (/iPhone/i.test(ua)) return 'iPhone'
    if (/Android/i.test(ua)) return t('device.2ca2946a')
    if (/Macintosh|Mac OS X/i.test(ua)) return 'Mac'
    if (/Windows/i.test(ua)) return t('device.5fe33615')
    return t('device.ec64ab48')
  } catch {
    return t('device.ec64ab48')
  }
}

async function submit() {
  if (deviceAuth.checking) return
  if (await completePairing(code.value, deviceName.value)) await cleanPairQuery()
}

onMounted(async () => {
  await router.isReady()
  const fromUrl = parsePairCodeFromSearch(window.location.search)
  if (!fromUrl) {
    await cleanPairQuery()
    return
  }
  code.value = fromUrl
  autoPairing.value = true
  await cleanPairQuery()
  await completePairing(fromUrl, deviceName.value)
  autoPairing.value = false
})
</script>

<template>
  <div class="device-gate">
    <div class="dg-card">
      <div class="dg-logo">Vid2Note</div>
      <h1 class="dg-title">{{ $t('device.2cc7473f') }}</h1>
      <p class="dg-desc">
        {{ $t('device.ee20615f') }} <code>scripts\mobile-url.bat</code>{{ $t('device.60e8994f') }}
      </p>
      <div v-if="deviceAuth.notice" class="dg-notice">{{ deviceAuth.notice }}</div>
      <div v-if="autoPairing" class="dg-auto">{{ $t('device.42c672ee') }}</div>
      <form class="dg-form" @submit.prevent="submit">
        <label class="dg-label" for="dg-code-input">{{ $t('device.9aa66b55') }}</label>
        <el-input
          id="dg-code-input"
          v-model="code"
          class="dg-code"
          size="large"
          maxlength="16"
          :placeholder="$t('device.67cde973')"
          autocomplete="off"
          autocapitalize="characters"
          :disabled="deviceAuth.checking"
        />
        <label class="dg-label" for="dg-name-input">{{ $t('device.7e340f8a') }}</label>
        <el-input
          id="dg-name-input"
          v-model="deviceName"
          class="dg-name"
          maxlength="32"
          :placeholder="$t('device.ec64ab48')"
          :disabled="deviceAuth.checking"
        />
        <div v-if="deviceAuth.error" class="dg-error">{{ deviceAuth.error }}</div>
        <el-button
          class="dg-submit"
          type="primary"
          size="large"
          round
          native-type="submit"
          :loading="deviceAuth.checking"
          :disabled="autoPairing"
        >
          {{ $t('device.c6a1806d') }}
        </el-button>
      </form>
      <div class="dg-foot">
        {{ $t('device.6a3895e5') }}
      </div>
    </div>
  </div>
</template>

<style scoped>
.device-gate {
  min-height: 100vh;
  min-height: 100dvh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 18px;
  box-sizing: border-box;
  background: var(--v2n-bg, #f5f6fa);
  color: var(--v2n-text, #1f2328);
}
.dg-card {
  width: 100%;
  max-width: 420px;
  padding: 24px 22px 20px;
  border-radius: 16px;
  border: 1px solid var(--v2n-border, #e3e7ef);
  background: var(--v2n-panel, #fff);
  box-shadow: 0 10px 32px rgba(0, 0, 0, 0.08);
  box-sizing: border-box;
}
.dg-logo {
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 0.4px;
  color: var(--v2n-accent, #3a6ff0);
}
.dg-title {
  margin: 8px 0 8px;
  font-size: 20px;
  line-height: 1.35;
}
.dg-desc {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--v2n-text-dim, #6b7280);
  overflow-wrap: anywhere;
}
.dg-desc code {
  font-size: 12px;
  word-break: break-all;
}
.dg-notice {
  margin-bottom: 10px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--el-color-warning-light-9);
  color: #b45309;
  font-size: 12px;
  line-height: 1.5;
}
.dg-auto {
  margin-bottom: 10px;
  font-size: 12px;
  color: var(--el-color-primary);
}
.dg-form {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.dg-label {
  margin-top: 6px;
  font-size: 12px;
  color: var(--v2n-text-dim, #6b7280);
}
.dg-code {
  letter-spacing: 2px;
  font-family: ui-monospace, Consolas, monospace;
}
.dg-error {
  margin-top: 4px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.dg-submit {
  margin-top: 12px;
  width: 100%;
}
.dg-foot {
  margin-top: 14px;
  font-size: 11px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #6b7280);
}
@media (max-width: 480px) {
  .device-gate {
    align-items: flex-start;
    padding: 14px 10px;
  }
  .dg-card {
    padding: 18px 14px 16px;
  }
}
</style>
