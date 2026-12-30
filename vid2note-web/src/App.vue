<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import en from 'element-plus/es/locale/lang/en'
import { AiAssistantShell } from '@/components/ai'
import { useAuthStore } from '@/stores/auth'
import { uiPrefs, syncUiPrefsFromServer } from '@/stores/uiPrefs'
import { i18n, getLocale, applyHtmlLang, t } from '@/i18n'
import { currentPipTaskId } from '@/composables/pipKeepalive'

/** 全局 AI 助手（2026-11-16 一期）：开源单用户版对本地用户恒定可见，受设置开关控制 */
const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const elLocale = computed(() => (i18n.global.locale.value === 'en-US' ? en : zhCn))
watch(() => i18n.global.locale.value, () => {
  applyHtmlLang(getLocale())
  const key = (route.meta.title as string) ?? 'ui.92fe60c4'
  if (document.title.endsWith(' · Vid2Note')) document.title = `${t(key)} · Vid2Note`
})

// 界面偏好账号级同步（2026-12-06）：本地用户资料就绪后拉一次服务端设置并覆盖本地
watch(
  () => auth.user,
  (u) => {
    if (u) void syncUiPrefsFromServer()
  },
  { immediate: true },
)

/* #35（2026-11-23 用户真机反馈：横屏页面顶部出现与导航栏同色横条）缓解措施：部分壳浏览器横竖旋转
 * 伴随地址栏收放，layout/visual viewport 旧值在过渡期错位、顶部露 html 背景（与导航栏同色=背景一致
 * 的旁证）。旋转后等两帧（壳浏览器视口更新完，旋转瞬间 innerHeight 常为旧值）强制一次 reflow 并按
 * 当前滚动位重新锚定，让残留窗口内的渲染误差下一帧自愈。横屏横向溢出已专项扫描排除（844/800/768×390
 * 三档 docOver=0，probe-landscape-overflow.mjs），本措施为嫌疑二的低成本缓解；根因定死待真机
 * chrome://inspect（docs/05 挂账） */
const onOrientationChange = () => {
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      void document.documentElement.offsetHeight // 强制 reflow：视口新值重算布局
      window.scrollTo(window.scrollX, window.scrollY) // 按当前位重新锚定，消除过渡期错位残留
    }),
  )
}
onMounted(() => window.addEventListener('orientationchange', onOrientationChange))
onBeforeUnmount(() => window.removeEventListener('orientationchange', onOrientationChange))

/* #98 设备配对访问壳异步加载（不占入口包体积） */
const DeviceAuthShell = defineAsyncComponent(() => import('@/components/device/DeviceAuthShell.vue'))

/* 画中画返回标签页自动回播放器（2026-12-05 用户需求）：
 * 用户在播放器开了小窗后切走标签页（去别的网页/应用），切回来时若小窗仍在播，直接落到该视频的
 * 播放器页——小窗是「边走边看」的形态，人回来就是要继续在页面里看/记笔记，停在别的页面还得手动找。
 * 判定口径（必须严格，否则会打断正常站内导航）：
 *   ① 必须是真正的「隐藏 → 可见」转换（记录上一次 visibilityState，值变了才算；
 *      SPA 路由跳转不改变 visibilityState，不能被误判）；
 *   ② 当前存在 PiP 且能确定来源任务；
 *   ③ 当前不在该播放器页（已在则不打扰）。
 * 注：visibilityState 是 document 的不可配置自有属性，无法用 JS 模拟 hidden→visible，
 * 本逻辑的端到端验证只能靠真实浏览器手动切标签页（自动化只能测「不误跳」回归）。 */
let lastVisibility: DocumentVisibilityState = document.visibilityState
function onPipReturnVisibility() {
  const prev = lastVisibility
  lastVisibility = document.visibilityState
  if (document.visibilityState !== 'visible' || prev === 'visible') return // 只认 hidden→visible
  const taskId = currentPipTaskId()
  if (!taskId) return
  const cur = Number(route.params?.id)
  if (cur === taskId) return // 已在对应播放器页：不打扰
  router.push(`/player/${taskId}`).catch(() => {})
}
onMounted(() => document.addEventListener('visibilitychange', onPipReturnVisibility))
onBeforeUnmount(() => document.removeEventListener('visibilitychange', onPipReturnVisibility))
</script>

<template>
  <el-config-provider :locale="elLocale">
    <DeviceAuthShell>
      <!-- #52（2026-12-04）：AI 助手受设置→常规「显示 AI 助手」开关控制；同步悬浮球外壳 + 异步面板主体 -->
      <AiAssistantShell v-if="auth.user && uiPrefs.aiAssistant" />
      <router-view />
    </DeviceAuthShell>
  </el-config-provider>
</template>
