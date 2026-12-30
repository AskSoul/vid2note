import { computed, inject, onBeforeUnmount, onMounted, ref, watch, type InjectionKey, type Ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  activateLocalExtension,
  cancelLocalExtension,
  fetchLocalExtensionStatus,
  installLocalExtension,
  startLocalSidecar,
  stopLocalSidecar,
  uninstallLocalExtension,
  uploadLocalExtension,
  type AsrLocalExtensionStatus,
} from '@/api/asr'
import { t as tr } from '@/i18n'

export interface AsrExtensionCtx {
  activeTab: Ref<string>
  /** 本地识别安装/启停改变供应商列表后刷新 */
  reloadProviders: () => Promise<void>
}

/** 便携版本地语音识别（FunASR）扩展包（仅 portable 显示；设置→供应商页签） */
export function useAsrExtension(ctx: AsrExtensionCtx) {
  const { activeTab, reloadProviders } = ctx

  const asrExt = ref<AsrLocalExtensionStatus | null>(null)
  const asrExtActing = ref(false)
  const asrExtUploading = ref(false)
  const asrExtUploadPct = ref(0)
  const asrExtFileInput = ref<HTMLInputElement | null>(null)
  let asrExtTimer: number | undefined
  const ASR_EXT_BUSY = ['DOWNLOADING', 'VERIFYING', 'EXTRACTING']
  const asrExtPortable = computed(() => asrExt.value?.portable === true)
  const asrExtInstalled = computed(() => asrExt.value?.installed === true)
  const asrExtBusy = computed(() => !!asrExt.value && ASR_EXT_BUSY.includes(asrExt.value.state))
  const asrExtStateText = computed(() => {
    const s = asrExt.value
    if (!s) return ''
    if (s.state === 'DOWNLOADING') return tr('ui.10aef67c', [s.progress])
    if (s.state === 'VERIFYING') return tr('ui.9e184511')
    if (s.state === 'EXTRACTING') return tr('ui.3b13cd9c')
    if (s.state === 'INSTALLED') return tr('ui.6ad49d37')
    if (s.state === 'FAILED') return tr('ui.c36553b1')
    return tr('ui.0eb16c7c')
  })
  const asrExtTagType = computed<'info' | 'primary' | 'success' | 'danger'>(() => {
    const st = asrExt.value?.state
    if (st === 'INSTALLED') return 'success'
    if (st === 'FAILED') return 'danger'
    if (st && ASR_EXT_BUSY.includes(st)) return 'primary'
    return 'info'
  })
  function asrExtBytes(n: number | null | undefined): string {
    if (!n || n <= 0) return '0 MB'
    if (n >= 1073741824) return (n / 1073741824).toFixed(2) + ' GB'
    return (n / 1048576).toFixed(1) + ' MB'
  }
  async function refreshAsrExt() {
    try {
      const wasInstalled = asrExt.value?.installed === true
      const s = await fetchLocalExtensionStatus()
      asrExt.value = s
      if (s.installed && !wasInstalled) {
        void reloadProviders()
      }
      if (!s.portable) {
        stopAsrExtPoll()
      }
    } catch {
      /* 接口不可用（旧后端/非便携）：不显示卡片 */
    }
  }
  function startAsrExtPoll() {
    if (asrExtTimer) return
    asrExtTimer = window.setInterval(() => {
      if (activeTab.value !== 'providers') return
      void refreshAsrExt()
    }, 1500)
  }
  function stopAsrExtPoll() {
    if (asrExtTimer) {
      window.clearInterval(asrExtTimer)
      asrExtTimer = undefined
    }
  }
  watch(activeTab, (t) => {
    if (t === 'providers') {
      void refreshAsrExt()
      startAsrExtPoll()
    } else {
      stopAsrExtPoll()
    }
  })
  onMounted(() => {
    if (activeTab.value === 'providers') {
      void refreshAsrExt()
      startAsrExtPoll()
    }
  })
  async function onAsrExtInstall() {
    if (asrExtActing.value) return
    asrExtActing.value = true
    try {
      asrExt.value = await installLocalExtension()
      startAsrExtPoll()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.a52a383f'))
    } finally {
      asrExtActing.value = false
    }
  }
  async function onAsrExtCancel() {
    try {
      asrExt.value = await cancelLocalExtension()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.6227352f'))
    }
  }
  async function onAsrExtUninstall() {
    try {
      await ElMessageBox.confirm(
        tr('ui.5a6a85d1'),
        tr('ui.d81c43b7'),
        { type: 'warning', confirmButtonText: tr('ui.e7ba72a5'), cancelButtonText: tr('ui.f2dd4d01') },
      )
    } catch {
      return
    }
    asrExtActing.value = true
    try {
      asrExt.value = await uninstallLocalExtension()
      void reloadProviders()
      ElMessage.success(tr('ui.daffd3ba'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.87659dc6'))
    } finally {
      asrExtActing.value = false
    }
  }
  async function onAsrExtActivate() {
    try {
      asrExt.value = await activateLocalExtension()
      void reloadProviders()
      ElMessage.success(tr('ui.cf40fee9'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.f413d3fb'))
    }
  }
  async function onAsrExtSidecar(start: boolean) {
    try {
      asrExt.value = start ? await startLocalSidecar() : await stopLocalSidecar()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.5be933c7'))
    }
  }
  function pickAsrExtFile() {
    asrExtFileInput.value?.click()
  }
  async function onAsrExtFileChange(e: Event) {
    const input = e.target as HTMLInputElement
    const file = input.files?.[0]
    input.value = ''
    if (!file) return
    if (!/\.zip$/i.test(file.name)) {
      ElMessage.warning(tr('ui.2c191e86'))
      return
    }
    asrExtUploading.value = true
    asrExtUploadPct.value = 0
    try {
      asrExt.value = await uploadLocalExtension(file, (p) => {
        asrExtUploadPct.value = p
      })
      startAsrExtPoll()
    } catch (err) {
      ElMessage.error(err instanceof Error ? err.message : tr('ui.08cdd43b'))
    } finally {
      asrExtUploading.value = false
    }
  }
  onBeforeUnmount(() => stopAsrExtPoll())

  return {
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
    refreshAsrExt,
    startAsrExtPoll,
    stopAsrExtPoll,
    onAsrExtInstall,
    onAsrExtCancel,
    onAsrExtUninstall,
    onAsrExtActivate,
    onAsrExtSidecar,
    pickAsrExtFile,
    onAsrExtFileChange,
  }
}

export type AsrExtensionApi = ReturnType<typeof useAsrExtension>
export const ASR_EXTENSION_KEY: InjectionKey<AsrExtensionApi> = Symbol('asrExtension')

export function injectAsrExtension(): AsrExtensionApi {
  const api = inject(ASR_EXTENSION_KEY)
  if (!api) throw new Error(tr('ui.667409e6'))
  return api
}
