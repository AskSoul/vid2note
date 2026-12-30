<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Link, Microphone, Setting } from '@element-plus/icons-vue'
import { getProviderSettings } from '@/api/providers'
import { fetchAsrStatus, type AsrStatusVO } from '@/api/asr'
import { withBack } from '@/utils/nav'

/**
 * 首次打开引导（开源版一步启动配套）：
 * - 本地无 LLM / ASR 供应商时弹出，引导去设置对应页签；两项都配好则自动标记不再打扰。
 * - 本地 ASR 额外显示 Sidecar 状态（模型已就绪 / 下载中）；云端 ASR 用户可忽略。
 * - 「开始使用 / 不再提示」写 localStorage v2n_first_run_done；?firstRun 或 localStorage
 *   v2n_first_run_force=1 可强制显示（探针用，不改真实数据）。
 */
const DONE_KEY = 'v2n_first_run_done'
const FORCE_KEY = 'v2n_first_run_force'

const route = useRoute()
const router = useRouter()
const visible = ref(false)
const llmOk = ref(false)
const asrOk = ref(false)
const asrStatus = ref<AsrStatusVO | null>(null)
const force = ref(false)

const asrHint = computed(() => {
  const s = asrStatus.value
  if (!s || !s.available) return tr('ui.ea28788c')
  if (s.stub) return tr('ui.66ef60e3')
  if (s.modelLoaded) return tr('ui.37b5a364', [s.device || 'cpu'])
  return tr('ui.e1bc925e')
})

async function check() {
  force.value = localStorage.getItem(FORCE_KEY) === '1'
  if (!force.value && localStorage.getItem(DONE_KEY) === '1') return
  const [settings, status] = await Promise.all([
    getProviderSettings().catch(() => null),
    fetchAsrStatus().catch(() => null),
  ])
  llmOk.value = !!settings?.roles?.llm
  asrOk.value = !!settings?.roles?.asr
  asrStatus.value = status
  // 两项都配好：不打扰，直接标记完成（强制模式除外）
  if (!force.value && llmOk.value && asrOk.value) {
    localStorage.setItem(DONE_KEY, '1')
    return
  }
  visible.value = true
}

function finish() {
  visible.value = false
  localStorage.setItem(DONE_KEY, '1')
  localStorage.removeItem(FORCE_KEY)
}

function go(_tab: 'llm' | 'asr') {
  visible.value = false
  router.push(withBack('/settings?tab=providers', route.fullPath))
}

onMounted(check)
</script>

<template>
  <el-dialog
    v-model="visible"
    width="560px"
    style="max-width: 92vw"
    :show-close="false"
    :close-on-click-modal="false"
    append-to-body
  >
    <div class="fr-head">
      <div class="fr-title">{{ $t('ui.de2a0cb7') }}</div>
      <div class="fr-sub">{{ $t('ui.308ca2be') }}</div>
    </div>

    <div class="fr-step">
      <div class="fr-icon" :class="{ ok: llmOk }"><el-icon><Setting /></el-icon></div>
      <div class="fr-body">
        <div class="fr-step-title">
          {{ $t('ui.4ff8d95b') }}
          <span class="fr-tag" :class="{ ok: llmOk }">{{ llmOk ? $t('ui.543bfcdc') : $t('ui.20e8a1de') }}</span>
        </div>
        <div class="fr-desc">{{ $t('ui.a6dc1ee4') }}</div>
      </div>
      <el-button size="small" :type="llmOk ? 'default' : 'primary'" @click="go('llm')">
        {{ llmOk ? $t('ui.9eb65be5') : $t('ui.f5b68b24') }}
      </el-button>
    </div>

    <div class="fr-step">
      <div class="fr-icon" :class="{ ok: asrOk }"><el-icon><Microphone /></el-icon></div>
      <div class="fr-body">
        <div class="fr-step-title">
          {{ $t('ui.84ca6799') }}
          <span class="fr-tag" :class="{ ok: asrOk }">{{ asrOk ? $t('ui.543bfcdc') : $t('ui.20e8a1de') }}</span>
        </div>
        <div class="fr-desc">{{ $t('ui.eeb63dd6') }}</div>
        <div class="fr-hint">{{ asrHint }}</div>
      </div>
      <el-button size="small" :type="asrOk ? 'default' : 'primary'" @click="go('asr')">
        {{ asrOk ? $t('ui.9eb65be5') : $t('ui.f5b68b24') }}
      </el-button>
    </div>

    <div class="fr-step">
      <div class="fr-icon ok"><el-icon><Link /></el-icon></div>
      <div class="fr-body">
        <div class="fr-step-title">{{ $t('ui.43763646') }}</div>
        <div class="fr-desc">{{ $t('ui.20ec7453') }}</div>
      </div>
    </div>

    <template #footer>
      <el-button text @click="finish">{{ $t('ui.d6afebcf') }}</el-button>
      <el-button type="primary" @click="finish">{{ $t('ui.81360a47') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.fr-head {
  margin-bottom: 16px;
}
.fr-title {
  font-size: 19px;
  font-weight: 600;
  color: var(--v2n-text, #303133);
}
.fr-sub {
  margin-top: 6px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #909399);
}
.fr-step {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 12px 0;
  border-top: 1px solid var(--v2n-border, #ebeef5);
}
.fr-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 34px;
  height: 34px;
  border-radius: 9px;
  color: #909399;
  background: var(--v2n-fill, #f5f7fa);
}
.fr-icon.ok {
  color: #2f9e6e;
  background: rgba(47, 158, 110, 0.12);
}
.fr-body {
  flex: 1;
  min-width: 0;
}
.fr-step-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 600;
  color: var(--v2n-text, #303133);
}
.fr-tag {
  padding: 1px 7px;
  border-radius: 9px;
  font-size: 11px;
  font-weight: 500;
  color: #b26a00;
  background: rgba(230, 162, 60, 0.14);
}
.fr-tag.ok {
  color: #2f9e6e;
  background: rgba(47, 158, 110, 0.12);
}
.fr-desc {
  margin-top: 4px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--v2n-text-dim, #909399);
}
.fr-hint {
  margin-top: 3px;
  font-size: 12px;
  color: var(--v2n-text-dim, #a8abb2);
}
@media (max-width: 480px) {
  .fr-step {
    gap: 9px;
  }
  .fr-icon {
    flex-basis: 30px;
    height: 30px;
  }
}
</style>
