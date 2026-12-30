<script setup lang="ts">
import { onBeforeUnmount, onMounted } from 'vue'
import DevicePairGate from './DevicePairGate.vue'
import { deviceAuth, deviceAuthGateVisible, handleDeviceUnauthorized, initDeviceAuth } from '@/composables/useDeviceAuth'

/**
 * 设备配对访问壳（#98）：独立异步 chunk（不占入口包体积）。
 * 启动查询本机/配对状态；非本机未配对渲染全屏配对门禁，已授权/本机渲染默认插槽（AI 助手 + 路由视图）。
 */
const onUnauthorized = () => handleDeviceUnauthorized()
onMounted(() => {
  window.addEventListener('v2n-device-unauthorized', onUnauthorized)
  void initDeviceAuth()
})
onBeforeUnmount(() => window.removeEventListener('v2n-device-unauthorized', onUnauthorized))
</script>

<template>
  <div v-if="!deviceAuth.ready" class="device-auth-boot">{{ $t('device.0cd322d7') }}</div>
  <DevicePairGate v-else-if="deviceAuthGateVisible()" />
  <template v-else>
    <slot />
  </template>
</template>

<style scoped>
.device-auth-boot {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  color: var(--v2n-text-dim, #6b7280);
}
</style>
