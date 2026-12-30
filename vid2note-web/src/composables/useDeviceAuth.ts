import { reactive } from 'vue'
import {
  createDevicePairingCode,
  getDeviceAuthStatus,
  listPairedDevices,
  pairDevice,
  renamePairedDevice,
  revokeAllPairedDevices,
  revokePairedDevice,
  type PairedDeviceVO,
} from '@/api/device'
import {
  clearDeviceToken,
  isValidPairCode,
  loadDeviceToken,
  normalizePairCode,
  saveDeviceToken,
  shouldShowPairGate,
  stripPairParam,
} from '@/utils/devicePairing'
import { t as tr } from '@/i18n'

/** #98 设备配对全局状态（单例）：启动门禁、配对、已配对设备列表与撤销 */
export const deviceAuth = reactive({
  ready: false,
  checking: false,
  loopback: false,
  paired: false,
  deviceId: null as string | null,
  deviceName: null as string | null,
  error: '',
  notice: '',
  devices: [] as PairedDeviceVO[],
  devicesLoading: false,
})

export function deviceAuthGateVisible(): boolean {
  return deviceAuth.ready && shouldShowPairGate(deviceAuth)
}

/** 启动/刷新时查询当前设备授权状态（auth-status 免鉴权；带有效 token 时后端会返回 paired=true） */
export async function initDeviceAuth(): Promise<void> {
  if (deviceAuth.ready || deviceAuth.checking) return
  deviceAuth.checking = true
  try {
    const st = await getDeviceAuthStatus()
    deviceAuth.loopback = !!st.loopback
    deviceAuth.paired = !!st.paired
    deviceAuth.deviceId = st.deviceId ?? null
    deviceAuth.deviceName = st.deviceName ?? null
    deviceAuth.error = ''
    if (!st.paired) clearDeviceToken()
  } catch (e) {
    deviceAuth.error = e instanceof Error ? e.message : tr('ui.b3ebab2e')
    deviceAuth.loopback = false
    deviceAuth.paired = false
  } finally {
    deviceAuth.checking = false
    deviceAuth.ready = true
  }
}

/** 用一次性配对码换取长期设备 token；成功后保存凭证并移除 URL 上的 ?pair= */
export async function completePairing(rawCode: string, rawDeviceName: string): Promise<boolean> {
  const code = normalizePairCode(rawCode)
  if (!isValidPairCode(code)) {
    deviceAuth.error = tr('ui.ead9884f')
    return false
  }
  const name = (rawDeviceName || '').trim() || tr('ui.33a19c49')
  deviceAuth.checking = true
  deviceAuth.error = ''
  try {
    const res = await pairDevice(code, name)
    saveDeviceToken(res.token)
    deviceAuth.paired = true
    deviceAuth.deviceId = res.deviceId
    deviceAuth.deviceName = res.deviceName
    deviceAuth.notice = ''
    if (typeof window !== 'undefined' && window.location?.search) {
      window.history.replaceState(window.history.state, '', stripPairParam(window.location.href))
    }
    return true
  } catch (e) {
    deviceAuth.error = e instanceof Error ? e.message : tr('ui.5acae360')
    return false
  } finally {
    deviceAuth.checking = false
  }
}

export async function refreshPairedDevices(): Promise<void> {
  deviceAuth.devicesLoading = true
  try {
    deviceAuth.devices = await listPairedDevices()
  } catch (e) {
    deviceAuth.error = e instanceof Error ? e.message : tr('ui.be7f8073')
  } finally {
    deviceAuth.devicesLoading = false
  }
}

export async function renameDeviceById(id: string, rawName: string): Promise<boolean> {
  const name = (rawName || '').trim()
  if (!name) return false
  try {
    deviceAuth.devices = await renamePairedDevice(id, name)
    if (deviceAuth.deviceId === id) {
      const cur = deviceAuth.devices.find((d) => d.id === id)
      if (cur) deviceAuth.deviceName = cur.name
    }
    return true
  } catch (e) {
    deviceAuth.error = e instanceof Error ? e.message : tr('ui.8db735e0')
    return false
  }
}

export async function revokeDeviceById(id: string): Promise<boolean> {
  try {
    deviceAuth.devices = await revokePairedDevice(id)
    if (deviceAuth.deviceId === id) {
      clearDeviceToken()
      deviceAuth.paired = false
      deviceAuth.deviceId = null
      deviceAuth.deviceName = null
    }
    return true
  } catch (e) {
    deviceAuth.error = e instanceof Error ? e.message : tr('ui.dc805daa')
    return false
  }
}

/** 全部失效：默认同时清除当前设备凭证（本机回环不受影响） */
export async function revokeAllDevices(keepCurrent = false): Promise<number> {
  try {
    const res = await revokeAllPairedDevices(keepCurrent)
    deviceAuth.devices = res.devices
    if (!keepCurrent && !deviceAuth.loopback) {
      clearDeviceToken()
      deviceAuth.paired = false
      deviceAuth.deviceId = null
      deviceAuth.deviceName = null
    } else if (!keepCurrent) {
      clearDeviceToken()
    }
    return res.revoked
  } catch (e) {
    deviceAuth.error = e instanceof Error ? e.message : tr('ui.5be933c7')
    return -1
  }
}

export async function createPairingCodeForDisplay() {
  return createDevicePairingCode()
}

/** 接口返回 40101（设备凭证被撤销/失效）时回到配对门禁 */
export function handleDeviceUnauthorized(): void {
  if (deviceAuth.loopback || !deviceAuth.ready) return
  clearDeviceToken()
  deviceAuth.paired = false
  deviceAuth.deviceId = null
  deviceAuth.deviceName = null
  deviceAuth.notice = tr('ui.711fa248')
  deviceAuth.error = ''
}

export function currentDeviceToken(): string {
  return loadDeviceToken()
}
